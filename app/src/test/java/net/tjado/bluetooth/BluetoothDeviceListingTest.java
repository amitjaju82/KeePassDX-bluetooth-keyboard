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

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;

import static org.robolectric.Shadows.shadowOf;

/**
 * The list of computers the user chose: what it is keyed on, and that an upgrade from the
 * name-and-class key keeps the computers already added.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = android.app.Application.class)
public class BluetoothDeviceListingTest
{
    private static final String ADDRESS = "00:11:22:33:44:55";
    private static final String OTHER_ADDRESS = "00:11:22:33:44:66";

    private Context context;
    private BluetoothDevice computer;
    private BluetoothDeviceListing listing;
    private SharedPreferences preferences;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        computer = adapter.getRemoteDevice(ADDRESS);
        shadowOf(adapter).setBondedDevices(Collections.singleton(computer));
        preferences = context.getSharedPreferences("keepassdx_hid_bt", Context.MODE_PRIVATE);
        preferences.edit().clear().commit();
        listing = new BluetoothDeviceListing(context);
    }

    @Test
    public void aComputerIsKeyedByItsAddressNotItsName() {
        listing.cacheHidDeviceAsKeyboard(computer);

        assertEquals(ADDRESS, new BluetoothDeviceWrapper(computer).getHash());
        assertEquals(BluetoothDeviceListing.HID_KEYBOARD_HOST, preferences.getString(ADDRESS, null));
    }

    @Test
    public void anEntryUnderTheOldNameHashIsKeptOnUpgrade() {
        // What the first release stored, before keys became addresses.
        String legacy = new BluetoothDeviceWrapper(computer).getLegacyHash();
        preferences.edit()
                .putString(legacy, BluetoothDeviceListing.HID_KEYBOARD_HOST)
                .putString(BluetoothDeviceListing.HID_PREFERRED_HOST, legacy)
                .commit();

        assertTrue("still offered after the upgrade",
                listing.isKeyboardHost(computer));
        assertTrue("the default computer is still the default",
                listing.isHidDefaultDevice(computer));
        assertEquals("the entry has moved to the address key",
                BluetoothDeviceListing.HID_KEYBOARD_HOST,
                preferences.getString(ADDRESS, null));
        assertEquals("the default has moved too",
                ADDRESS, preferences.getString(BluetoothDeviceListing.HID_PREFERRED_HOST, null));
        assertFalse("the old key is gone", preferences.contains(legacy));
    }

    @Test
    public void aDeviceWithNoCachedClassIsStillListed() {
        // getBluetoothClass() is null for the Robolectric device, which is exactly the case
        // that used to throw while building the list.
        preferences.edit()
                .putString(ADDRESS, BluetoothDeviceListing.HID_KEYBOARD_HOST)
                .commit();

        assertEquals(1, listing.getAvailableKeyboardHostDevices().size());
        assertEquals(ADDRESS, listing.getAvailableKeyboardHostDevices().get(0).getAddress());
    }

    @Test
    public void anUnmatchedLegacyDefaultIsNotThrownAway() {
        // The old hash cannot be reversed. Keep it: clearing it would forget the user's choice
        // just because the computer was renamed or its class is no longer cached.
        preferences.edit()
                .putString(BluetoothDeviceListing.HID_PREFERRED_HOST,
                        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                .commit();

        listing.getHidDefaultDevice();

        assertTrue(preferences.contains(BluetoothDeviceListing.HID_PREFERRED_HOST));
    }
}
