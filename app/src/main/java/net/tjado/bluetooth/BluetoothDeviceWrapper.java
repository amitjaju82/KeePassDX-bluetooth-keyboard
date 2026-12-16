package net.tjado.bluetooth;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.util.Log;

import java.util.Objects;


import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

@SuppressLint({"RestrictedApi", "MissingPermission"})
public final class BluetoothDeviceWrapper {
    private static final String TAG = "BluetoothDeviceWrapper";

    final private BluetoothDevice device;

    final private String devName;
    final private String devAddress;
    public String devString;
    private String devType;
    private boolean isDefault = false;


    public BluetoothDeviceWrapper(BluetoothDevice device) {
        this(device, BluetoothDeviceListing.HID_UNKNOWN_HOST);
    }

    public BluetoothDeviceWrapper(BluetoothDevice device, String type) {
        Objects.requireNonNull(device);

        this.device = device;
        devType = type;
        devName = device.getName();
        devAddress = device.getAddress();
        // The class is not always cached, and null used to crash the whole device list here.
        BluetoothClass bluetoothClass = device.getBluetoothClass();
        String devMajorDeviceClass = bluetoothClass != null
                ? Integer.toString(bluetoothClass.getMajorDeviceClass()) : "unknown";
        String devDeviceClass = bluetoothClass != null
                ? Integer.toString(bluetoothClass.getDeviceClass()) : "unknown";
        devString = devName + devAddress + devMajorDeviceClass + devDeviceClass;
    }

    public void setDefault(boolean isDefault) {
        this.isDefault = isDefault;
    }

    public boolean isDefault() {
        return isDefault;
    }

    public void setType(String type) {
        devType = type;
    }

    public String getType() {
        return devType;
    }

    public BluetoothDevice getDevice() {
        return device;
    }

    public String getName() {
        return devName;
    }

    public String getAddress() {
        return devAddress;
    }

    @Override
    public boolean equals(Object obj) {

        if (obj == null || obj.getClass() != this.getClass()) {
            return false;
        }

        final BluetoothDeviceWrapper other = (BluetoothDeviceWrapper) obj;

        // A computer is its address. Its name can change, or not be cached at all.
        return this.devAddress.equals(other.getAddress());
    }

    /**
     * The key a chosen computer is stored under: its Bluetooth address.
     *
     * <p>Kept under the name getHash() for compatibility with the Authorizer-derived callers.
     * The first release hashed the name and class in as well, which made a renamed computer -
     * or one whose name was not cached - vanish from the list. The address is the only stable
     * part, and this is a private preferences file, so hashing bought nothing.
     */
    public String getHash() {
        return devAddress;
    }

    /** The key the first release stored this device under. Used only to migrate that entry. */
    public String getLegacyHash() {
        String devHash;
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
            messageDigest.update(devString.getBytes());
            devHash = bytesToHexString(messageDigest.digest());
        } catch (NoSuchAlgorithmException e) {
            Log.d(TAG, "Failed to use SHA-256 for hashing - using literal representation");
            devHash = devString;
        }

        return devHash;
    }

    /**
     * Local replacement for the Authorizer-specific hex helper, byte-for-byte identical to
     * net.tjado.passwdsafe.lib.Utils.bytesToHexString.
     *
     * Deliberately uses Integer.toHexString rather than String.format("%02x"): this value is
     * used as a SharedPreferences key, and String.format is locale-sensitive for numeric
     * conversions, so a locale with non-ASCII digits could produce a different key for the
     * same device and orphan the stored pairing.
     */
    private static String bytesToHexString(byte[] bytes) {
        StringBuilder hexString = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            String hex = Integer.toHexString(0xFF & b);
            if (hex.length() == 1) hexString.append('0');
            hexString.append(hex);
        }
        return hexString.toString();
    }
}
