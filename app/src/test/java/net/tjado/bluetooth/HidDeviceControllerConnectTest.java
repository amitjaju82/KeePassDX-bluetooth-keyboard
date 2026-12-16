/**
 * Authorizer
 *
 *  Licensed under GNU General Public License 3.0.
 *
 * @license GPL-3.0 <https://opensource.org/licenses/GPL-3.0>
 */

package net.tjado.bluetooth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Looper;
import android.os.Parcel;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * How the controller books a connect request, in terms of what it asks the stack to do.
 *
 * <p>These cover the bug where the Bluetooth keyboard stopped working until the computer was
 * paired again. A connect that failed was asked for again on every disconnect, so a page was
 * always in flight when the service was torn down; the teardown then unregistered the keyboard
 * with that page still pending, which leaves the stack refusing every later connect.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class HidDeviceControllerConnectTest
{
    private static final String HOST = "00:11:22:33:44:55";
    private static final String OTHER = "00:11:22:33:44:66";

    /** Everything the controller asked of the stack, in order. */
    private final List<String> calls = new ArrayList<>();

    private RecordingProfile profile;
    private RecordingApp app;
    private HidDeviceApp.DeviceStateListener stackEvents;
    private HidDeviceController.ProfileListener service;
    private HidDeviceController controller;

    /** Stands in for the profile proxy: records calls and replays the stack's state. */
    private static class RecordingProfile extends HidDeviceProfile {
        final List<String> calls;
        List<BluetoothDevice> connected = new ArrayList<>();
        List<BluetoothDevice> busy = new ArrayList<>();
        boolean resetRefused = false;

        RecordingProfile(List<String> calls) {
            this.calls = calls;
        }

        @Override
        void registerServiceListener(Context context, ServiceStateListener listener) {}

        @Override
        void unregisterServiceListener() {
            calls.add("unregisterServiceListener");
        }

        @Override
        void connect(BluetoothDevice device) {
            calls.add("connect");
        }

        @Override
        void disconnect(BluetoothDevice device) {
            calls.add("disconnect");
        }

        @Override
        boolean resetConnection(BluetoothDevice device) {
            calls.add("reset");
            return !resetRefused;
        }

        @Override
        boolean connectUnconditionally(BluetoothDevice device) {
            calls.add("connect");
            return true;
        }

        @Override
        List<BluetoothDevice> getConnectedDevices() {
            return connected;
        }

        @Override
        List<BluetoothDevice> getDevicesMatchingConnectionStates(int[] states) {
            return busy;
        }
    }

    /** Stands in for the HID app: keeps the listener the stack would call. */
    private static class RecordingApp extends HidDeviceApp {
        final List<String> calls;
        DeviceStateListener listener;

        RecordingApp(List<String> calls) {
            this.calls = calls;
        }

        @Override
        void registerDeviceListener(DeviceStateListener listener) {
            this.listener = listener;
        }

        @Override
        void unregisterDeviceListener() {
            calls.add("unregisterDeviceListener");
        }

        @Override
        public void setDevice(BluetoothDevice device) {}

        @Override
        void unregisterApp() {
            calls.add("unregisterApp");
        }
    }

    @Before
    public void setUp() {
        profile = new RecordingProfile(calls);
        app = new RecordingApp(calls);
        controller = new HidDeviceController(app, profile);
        service = new NoOpProfileListener();
        controller.register(context(), service, Constants.MODE_KEYBOARD);
        stackEvents = app.listener;

        // The SDP record is live, as far as these tests are concerned.
        stackEvents.onAppStatusChanged(true);
        drainMainLooper();
        calls.clear();
    }

    @After
    public void tearDown() {
        controller.unregister(service);
    }

    private static Context context() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    /** A fresh object every time: the stack hands out new instances in each callback. */
    private static BluetoothDevice host() {
        return BluetoothAdapter.getDefaultAdapter().getRemoteDevice(HOST);
    }

    /**
     * The same computer as a different object, as a Binder callback delivers it. The adapter
     * caches one object per address, so a plain getRemoteDevice is not enough.
     */
    private static BluetoothDevice hostAsDeliveredByTheStack() {
        Parcel parcel = Parcel.obtain();
        parcel.writeParcelable(host(), 0);
        byte[] flat = parcel.marshall();
        parcel.recycle();

        Parcel roundTrip = Parcel.obtain();
        roundTrip.unmarshall(flat, 0, flat.length);
        roundTrip.setDataPosition(0);
        BluetoothDevice device = roundTrip.readParcelable(BluetoothDevice.class.getClassLoader());
        roundTrip.recycle();
        return device;
    }

    private void stackConnectionState(BluetoothDevice device, int state) {
        stackEvents.onConnectionStateChanged(device, state);
        drainMainLooper();
    }

    /** The computer as the stack's callback would name it. */
    private void stackSaysHostIs(int state) {
        stackConnectionState(hostAsDeliveredByTheStack(), state);
    }

    private static void drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void aFailedConnectIsNotAskedForAgain() {
        controller.requestConnect(host());
        stackSaysHostIs(BluetoothProfile.STATE_CONNECTING);
        stackSaysHostIs(BluetoothProfile.STATE_DISCONNECTED);

        assertEquals("the one request, and no retry after the stack gave up",
                Arrays.asList("connect"), calls);
    }

    @Test
    public void theStacksCallbackNamesTheSameComputerByAddressNotByObject() {
        // The bookkeeping must not depend on getting the same BluetoothDevice object back.
        assertFalse(host() == hostAsDeliveredByTheStack());
        assertEquals(host(), hostAsDeliveredByTheStack());
    }

    @Test
    public void aLinkStillDroppingDoesNotCountAsAFailedAttempt() {
        // The previous send's link has been told to drop but has not finished: the new request
        // has to wait for it, then be made. No CONNECTING was ever sent for this request.
        profile.busy = Arrays.asList(host());
        controller.requestConnect(host());
        assertEquals("nothing to do while the old link is still dropping",
                new ArrayList<>(), calls);

        // The stack no longer lists the old link as busy once it is down.
        profile.busy = new ArrayList<>();
        stackSaysHostIs(BluetoothProfile.STATE_DISCONNECTED);
        assertEquals("made once the old link is down", Arrays.asList("connect"), calls);
    }

    @Test
    public void aDisconnectOfAnotherComputerLeavesTheRequestAlone() {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        controller.requestConnect(host());
        stackConnectionState(host(), BluetoothProfile.STATE_CONNECTING);
        stackConnectionState(adapter.getRemoteDevice(OTHER), BluetoothProfile.STATE_DISCONNECTED);

        assertTrue(controller.recoverConnect(host()));
        assertEquals("the attempt in flight is not asked for twice",
                Arrays.asList("connect", "reset", "connect"), calls);
    }

    @Test
    public void aSuccessfulConnectStaysConnected() {
        BluetoothDevice host = host();
        controller.requestConnect(host);
        stackConnectionState(host, BluetoothProfile.STATE_CONNECTING);
        profile.connected = Arrays.asList(host);
        stackConnectionState(host, BluetoothProfile.STATE_CONNECTED);

        assertTrue(controller.isConnected());
        assertEquals(Arrays.asList("connect"), calls);
    }

    @Test
    public void unregisteringRestsAConnectStillInFlightFirst() {
        controller.requestConnect(host());

        controller.unregister(service);

        assertEquals("the attempt is reset, then the keyboard is unregistered",
                Arrays.asList(
                        "connect",
                        "reset",
                        "unregisterDeviceListener",
                        "unregisterApp",
                        "unregisterServiceListener"),
                calls);
    }

    @Test
    public void recoverAsksForAResetThenANewConnect() {
        controller.requestConnect(host());
        calls.clear();

        assertTrue(controller.recoverConnect(host()));

        assertEquals(Arrays.asList("reset", "connect"), calls);
    }

    @Test
    public void recoverIsRefusedForAComputerNobodyAskedFor() {
        controller.requestConnect(host());
        calls.clear();

        assertFalse(controller.recoverConnect(
                BluetoothAdapter.getDefaultAdapter().getRemoteDevice(OTHER)));

        assertEquals(new ArrayList<>(), calls);
    }

    @Test
    public void recoverIsRefusedWithoutARequest() {
        assertFalse(controller.recoverConnect(host()));
        assertEquals(new ArrayList<>(), calls);
    }

    @Test
    public void recoverWaitsWhileAnotherComputersLinkIsStillUp() {
        // Re-plugging the target now would relabel the other computer's link as the target's.
        profile.busy = Arrays.asList(
                BluetoothAdapter.getDefaultAdapter().getRemoteDevice(OTHER));
        controller.requestConnect(host());
        calls.clear();

        assertFalse(controller.recoverConnect(host()));

        assertEquals(new ArrayList<>(), calls);
    }

    @Test
    public void recoverDoesNotConnectWhenTheStackRefusedTheReset() {
        controller.requestConnect(host());
        calls.clear();
        profile.resetRefused = true;

        assertFalse(controller.recoverConnect(host()));

        assertEquals(Arrays.asList("reset"), calls);
    }

    /** The service's side of the listener; the controller must be able to call it freely. */
    private static final class NoOpProfileListener implements HidDeviceController.ProfileListener {
        @Override
        public void onConnectionStateChanged(BluetoothDevice device, int state) {}

        @Override
        public void onAppStatusChanged(boolean registered) {}

        @Override
        public void onInterruptData(
                BluetoothDevice device,
                int reportId,
                byte[] data,
                android.bluetooth.BluetoothHidDevice inputHost) {}

        @Override
        public void onServiceStateChanged(BluetoothProfile proxy) {}
    }
}
