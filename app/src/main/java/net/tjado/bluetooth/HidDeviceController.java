/*
 * Copyright 2018 Google LLC All Rights Reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package net.tjado.bluetooth;


import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.SystemClock;
import java.util.HashSet;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import androidx.annotation.MainThread;
import androidx.annotation.Nullable;



/** Central point for enabling the HID SDP record and sending all data. */
@SuppressLint("MissingPermission")
public class HidDeviceController
        implements KeyboardReport.KeyboardDataSender {

    private static final String TAG = "HidDeviceController";

    /** Compound interface that listens to both device and service state changes. */
    public interface ProfileListener
            extends HidDeviceApp.DeviceStateListener, HidDeviceProfile.ServiceStateListener {

        /**
         * The stack refused to register the keyboard: another app owns the HID device role, or
         * this app was not in the foreground. The caller must not wait for a connection.
         */
        default void onRegistrationRefused() {}
    }

    static final class InstanceHolder {
        static final HidDeviceController INSTANCE = createInstance();

        private static HidDeviceController createInstance() {
            return new HidDeviceController(new HidDeviceApp(), new HidDeviceProfile());
        }
    }

    private final HidDeviceApp hidDeviceApp;
    private final HidDeviceProfile hidDeviceProfile;

    private final Object lock = new Object();

    /** Serialises Auto-Type transmissions without blocking the profile callbacks. */
    private final Object transmitLock = new Object();

    @SuppressLint("NewApi")
    private final Set<ProfileListener> listeners = new HashSet<>();

    @Nullable
    private BluetoothDevice connectedDevice;

    @Nullable
    private BluetoothDevice waitingForDevice;

    private boolean isAppRegistered;

    private boolean registerAppReturnStatus;

    /**
     * Address of the connect request the stack has acknowledged with a CONNECTING callback, or
     * null. A DISCONNECTED for an acknowledged request means the attempt was made and failed;
     * for an unacknowledged one it only means the previous link went down.
     */
    @Nullable
    private String acknowledgedRequest;

    private int currentMode = Constants.MODE_KEYBOARD;

    /**
     * @param hidDeviceApp HID Device App interface.
     * @param hidDeviceProfile Interface to manage paired HID Host devices.
     *
     * Package-private so tests can supply fake app and profile layers.
     */
    HidDeviceController(HidDeviceApp hidDeviceApp, HidDeviceProfile hidDeviceProfile) {
        this.hidDeviceApp = hidDeviceApp;
        this.hidDeviceProfile = hidDeviceProfile;
    }


    public boolean isHidKeyboardMode() {
        return currentMode == Constants.MODE_KEYBOARD;
    }

    /**
     * Retrieve the singleton instance of the class.
     *
     * @return Singleton instance.
     */
    public static HidDeviceController getInstance() {
        return InstanceHolder.INSTANCE;
    }

    public HidDeviceProfile registerKeyboard(Context context, ProfileListener listener) {
        Log.i(TAG, "registerKeyboard");
        return register(context, listener, Constants.MODE_KEYBOARD);
    }

    /**
     * Ensure that the HID Device SDP record is registered and start listening for the profile proxy
     * and HID Host connection state changes.
     *
     * @param context Context that is required to listen for battery charge.
     * @param listener Callback that will receive the profile events.
     * @return Interface for managing the paired HID Host devices.
     */
    @MainThread
    public HidDeviceProfile register(Context context, ProfileListener listener, int mode) {
        synchronized (lock) {
            Log.i(TAG, "register");
            if (!listeners.add(listener)) {
                Log.w(TAG, "user already registered");
                return hidDeviceProfile;
            }
            if (listeners.size() > 1) {
                Log.w(TAG, "too many registered");
                return hidDeviceProfile;
            }

            currentMode = mode;

            context = (context).getApplicationContext();
            hidDeviceProfile.registerServiceListener(context, profileListener);
            hidDeviceApp.registerDeviceListener(profileListener);
        }
        return hidDeviceProfile;
    }

    /**
     * Stop listening for the profile events. When the last listener is unregistered, the SD record
     * for HID Device will also be unregistered.
     *
     * @param listener Callback to unregisterDeviceListener.
     */
    @MainThread
    public void unregister(ProfileListener listener) {
        Log.i(TAG, "unregister");

        synchronized (lock) {
            if (!listeners.remove(listener)) {
                // This user was removed before
                Log.w(TAG, "user already removed");
                return;
            }
            if (!listeners.isEmpty()) {
                // Some users are still left
                Log.w(TAG, "listeners are still registered");
                return;
            }

            // Rest the link before the SDP record goes away. unregisterApp() makes the stack
            // drop its HID L2CAP registrations, and a channel that is still connecting is then
            // released without telling the HID layer, which refuses every later connect until
            // the bond is removed or Bluetooth restarts.
            restLinkLocked();

            hidDeviceApp.unregisterDeviceListener();

            for (BluetoothDevice device : hidDeviceProfile.getConnectedDevices()) {
                hidDeviceProfile.disconnect(device);
            }

            hidDeviceApp.setDevice(null);
            hidDeviceApp.unregisterApp();

            hidDeviceProfile.unregisterServiceListener();

            connectedDevice = null;
            waitingForDevice = null;
            acknowledgedRequest = null;
            isAppRegistered = false;
        }
    }

    /**
     * Ask the stack to drop whatever HID connection state it holds for the device a connect was
     * requested for, then request the connect again.
     *
     * <p>Used when the stack never acknowledged a connect: that is the signature of a HID link
     * left half open by an earlier teardown, which the stack refuses to reconnect until the bond
     * is removed or Bluetooth restarts. disconnect() is its way out: for a connection attempt
     * still in flight it resets that state itself.
     *
     * @return true if the reset and the new request were issued.
     */
    @MainThread
    public boolean recoverConnect(BluetoothDevice device) {
        if (device == null) {
            return false;
        }
        synchronized (lock) {
            boolean waiting = isWaitingFor(device);
            boolean connected = connectedDevice != null && connectedDevice.equals(device);
            if (!isAppRegistered || (!waiting && !connected)) {
                return false;
            }
            // Another computer's link is still up or dropping. Re-plugging the target now
            // would relabel that link as the target's, and the keystrokes would go there.
            for (BluetoothDevice busy : hidDeviceProfile.getDevicesMatchingConnectionStates(
                    new int[] {
                        BluetoothProfile.STATE_CONNECTED,
                        BluetoothProfile.STATE_CONNECTING,
                        BluetoothProfile.STATE_DISCONNECTING
                    })) {
                if (busy != null && !busy.equals(device)) {
                    Log.w(TAG, "recoverConnect: another computer's link is still up, waiting");
                    return false;
                }
            }
            Log.w(TAG, "recoverConnect: the stack never took the connect, resetting the link");
            acknowledgedRequest = null;
            connectedDevice = null;
            waitingForDevice = device;
            if (!hidDeviceProfile.resetConnection(device)) {
                // The stack did not take the reset, so the link is not known to be at rest.
                return false;
            }
            // Not updateDeviceList(): the stack may still list the device as disconnecting.
            hidDeviceProfile.connectUnconditionally(device);
            return true;
        }
    }

    private boolean isWaitingFor(@Nullable BluetoothDevice device) {
        return device != null && waitingForDevice != null
                && waitingForDevice.equals(device);
    }

    /** Bring any connection or connection attempt to the requested device to rest. */
    private void restLinkLocked() {
        BluetoothDevice device = waitingForDevice != null ? waitingForDevice : connectedDevice;
        if (device != null) {
            hidDeviceProfile.resetConnection(device);
        }
    }

    /**
     * Check if there is any active connection present.
     *
     * @return {@code true} if HID Host is connected, {@code false} otherwise.
     */
    public boolean isConnected() {
        return (connectedDevice != null);
    }

    public BluetoothDevice getConnectedDevice() {
        return connectedDevice;
    }

    /**
     * Initiate connection sequence for the specified HID Host. If another device is already
     * connected, it will be disconnected first. If the parameter is {@code null}, then the service
     * will only disconnect from the current device.
     *
     * @param device New HID Host to connect to or {@code null} to disconnect.
     */
    @MainThread
    public boolean requestConnect(BluetoothDevice device) {
        // No name in the log: device identifiers are not logged in this fork.
        Log.i(TAG, "requestConnect: " + (device != null));

        synchronized (lock) {
            waitingForDevice = device;
            acknowledgedRequest = null;
            if (!isAppRegistered) {
                // Request will be fulfilled as soon the as app becomes registered.
                Log.e(TAG, "App Is Not Registered");
                return false;
            }

            connectedDevice = null;
            updateDeviceList();

            if (device != null && device.equals(connectedDevice)) {
                for (ProfileListener listener : listeners) {
                    listener.onConnectionStateChanged(device, BluetoothProfile.STATE_CONNECTED);
                }
            }
        }

        return true;
    }

    public void disconnect() {
        if (isConnected()) {
            requestConnect(null);
        }
    }

    public int getMode() {
        return currentMode;
    }

    public boolean getRegisterAppStatus() {
        return registerAppReturnStatus;
    }


    public void sendKeyboard(
            int modifier, int key1, int key2, int key3, int key4, int key5, int key6) {
        synchronized (lock) {
            if (connectedDevice != null) {
                hidDeviceApp.sendKeyboard(modifier, key1, key2, key3, key4, key5, key6);
            }
        }
    }

    /**
     * Type a whole Auto-Type sequence to the connected HID host.
     *
     * <p>Blocking: it paces the reports and only returns once the host has been driven back to
     * an all-keys-up state. Must therefore be called from a worker thread, never from the main
     * thread.
     *
     * <p>The connection lock is deliberately not held for the duration of the transmission -
     * it guards the connection state and is taken by the profile callbacks, which must stay
     * responsive while we are typing.
     */
    public HidReportTransmitter.Result sendToKeyboardHost(byte[] keyboardOutput) {
        return sendToKeyboardHost(keyboardOutput, HidReportTransmitter.INTER_REPORT_DELAY_MS);
    }

    /**
     * @param interReportDelayMs pacing between reports; raise it for a host that drops
     *                           keystrokes at the default rate.
     */
    public HidReportTransmitter.Result sendToKeyboardHost(byte[] keyboardOutput,
                                                          long interReportDelayMs) {
        if (keyboardOutput == null) {
            return null;
        }

        synchronized (transmitLock) {
            Log.d(TAG, "sendToKeyboardHost: " +
                       HidKeyboardReportSequence.completeReportCount(keyboardOutput) +
                       " keystroke(s)");
            return new HidReportTransmitter(reportSink, interReportDelayMs)
                    .transmit(keyboardOutput);
        }
    }

    /**
     * Bridges {@link HidReportTransmitter} to the Bluetooth stack. Log messages carry counters
     * and status only - never report content, which is the password in scancode form.
     */
    private final HidReportTransmitter.ReportSink reportSink =
            new HidReportTransmitter.ReportSink() {
                @Override
                public boolean sendReport(byte[] report) {
                    return sendScancode(report);
                }

                @Override
                public void sleep(long millis) throws InterruptedException {
                    Thread.sleep(millis);
                }

                @Override
                public void log(String message) {
                    if (Log.isLoggable(TAG, Log.DEBUG)) {
                        Log.d(TAG, "hid-tx: " + message);
                    }
                }
            };

    /**
     * Send one raw 8-byte report.
     *
     * @return true if the Bluetooth stack accepted it for transmission. False means the report
     *         never reached the host and the caller has to retry it.
     */
    public boolean sendScancode(byte[] scancode) {
        synchronized (lock) {
            if (connectedDevice == null) {
                return false;
            }
            return hidDeviceApp.sendScancode(scancode);
        }
    }

    private final ProfileListener profileListener =
            new ProfileListener() {
                @Override
                @MainThread
                public void onServiceStateChanged(BluetoothProfile proxy) {
                    Log.i(TAG, "Internal profileListener - onServiceStateChanged");
                    synchronized (lock) {
                        if (proxy == null) {
                            if (isAppRegistered) {
                                // Service has disconnected before we could unregister the app.
                                // Notify listeners, update the UI and internal state.
                                onAppStatusChanged(false);
                            }
                        } else {
                            registerAppReturnStatus = hidDeviceApp.registerApp(proxy, currentMode);
                            Log.i(TAG, "Internal profileListener - registerApp return value: " + registerAppReturnStatus);
                            if (!registerAppReturnStatus) {
                                Log.e(TAG, "the stack refused to register the keyboard");
                                for (ProfileListener listener : listeners) {
                                    listener.onRegistrationRefused();
                                }
                            }
                        }

                        updateDeviceList();
                        for (ProfileListener listener : listeners) {
                            Log.d(TAG, "Internal profileListener - onServiceStateChanged - exec listener");
                            listener.onServiceStateChanged(proxy);
                        }
                    }
                }

                @Override
                @MainThread
                public void onConnectionStateChanged(BluetoothDevice device, int state) {
                    Log.i(TAG, "Internal profileListener - onConnectionStateChanged: " + state);
                    synchronized (lock) {
                        if (state == BluetoothProfile.STATE_CONNECTED) {
                            // A new connection was established. If we weren't expecting that, it
                            // must be an incoming one. In that case, we shouldn't try to disconnect
                            // from it.
                            waitingForDevice = device;
                        } else if (state == BluetoothProfile.STATE_CONNECTING) {
                            if (isWaitingFor(device)) {
                                // The stack has taken the request and is paging the host.
                                acknowledgedRequest = device.getAddress();
                            }
                        } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                            // An attempt the stack made for us has ended without a connection:
                            // stop here. Re-issuing the connect on every DISCONNECTED paged a
                            // host that is off or asleep until the service was torn down.
                            if (isWaitingFor(device)
                                    && device.getAddress().equals(acknowledgedRequest)) {
                                waitingForDevice = null;
                            }
                        }

                        updateDeviceList();
                        for (ProfileListener listener : listeners) {
                            listener.onConnectionStateChanged(device, state);
                        }
                    }
                }

                @Override
                @MainThread
                public void onAppStatusChanged(boolean registered) {
                    Log.i(TAG, "Internal profileListener - onAppStatusChanged: " + registered);
                    synchronized (lock) {
                        if (isAppRegistered == registered) {
                            // We are4 already in the correct state.
                            return;
                        }
                        isAppRegistered = registered;

                        for (ProfileListener listener : listeners) {
                            listener.onAppStatusChanged(registered);
                        }

                        if (registered && waitingForDevice != null) {
                            // Fulfill the postponed request to connect.
                            Log.d(TAG, "Fulfill the postponed request to connect");
                            requestConnect(waitingForDevice);
                        }
                    }
                }

                @Override
                @MainThread
                public void onInterruptData(BluetoothDevice device,
                                            int reportId, byte[] data,
                                            BluetoothHidDevice inputHost) {
                    Log.i(TAG, "Internal profileListener - onInterruptData");
                    synchronized (lock) {
                        if (data == null) {
                            // No data to process - nothing to do
                            return;
                        }

                        for (ProfileListener listener : listeners) {
                            if (listener != null) {
                                listener.onInterruptData(device, reportId, data, inputHost);
                            }
                        }
                    }
                }
            };

    @MainThread
    private void updateDeviceList() {
        synchronized (lock) {
            BluetoothDevice connected = null;

            // If we are connected to some device, but want to connect to another (or disconnect
            // completely), then we should disconnect all other devices first.
            for (BluetoothDevice device : hidDeviceProfile.getConnectedDevices()) {
                if (device.equals(waitingForDevice) || device.equals(connectedDevice)) {
                    connected = device;
                } else {
                    Log.i(TAG, "updateDeviceList: disconnecting a device that is not the target");
                    hidDeviceProfile.disconnect(device);
                    SystemClock.sleep(50);
                }
            }

            // If there is nothing going on, and we want to connect, then do it.
            List<BluetoothDevice> connectionStateDevices = hidDeviceProfile.getDevicesMatchingConnectionStates(
                        new int[] {
                                BluetoothProfile.STATE_CONNECTED,
                                BluetoothProfile.STATE_CONNECTING,
                                BluetoothProfile.STATE_DISCONNECTING
                        });
            if (connectionStateDevices.isEmpty() && waitingForDevice != null
                    && acknowledgedRequest == null) {
                // Not while the stack is already on it: a second request for an attempt in
                // flight is refused.
                hidDeviceProfile.connect(waitingForDevice);
            } else if(waitingForDevice == null) {
                Log.i(TAG, "updateDeviceList: waitingForDevice is null");
            } else {
                Log.i(TAG, "updateDeviceList: getDevicesMatchingConnectionStates is not empty: " );
                for (BluetoothDevice device : connectionStateDevices) {
                    Log.i(TAG, "updateDeviceList: a link is still up: " +
                            (device.equals(waitingForDevice) ? "the target" : "another device"));
                }
            }

            if (connectedDevice == null && connected != null) {
                connectedDevice = connected;
                waitingForDevice = null;
            } else if (connectedDevice != null && connected == null) {
                connectedDevice = null;
            }
            hidDeviceApp.setDevice(connectedDevice);
        }
    }

}
