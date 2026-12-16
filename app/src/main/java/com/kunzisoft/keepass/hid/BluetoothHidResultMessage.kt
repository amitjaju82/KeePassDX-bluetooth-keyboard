/*
 * Copyright 2019 Jeremy Jamet / Kunzisoft.
 *
 * This file is part of KeePassDX.
 *
 *  KeePassDX is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  KeePassDX is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with KeePassDX.  If not, see <http://www.gnu.org/licenses/>.
 *
 */
package com.kunzisoft.keepass.hid

import android.content.Context
import com.kunzisoft.keepass.R

/**
 * The message to show the user for a finished send, shared by every screen that sends.
 *
 * @return null when nothing went wrong and there is nothing to say.
 */
internal fun BluetoothHidManager.SendResult.toUserMessage(context: Context): String? =
    when (status) {
        BluetoothHidManager.SendStatus.SENT -> null
        BluetoothHidManager.SendStatus.NO_DEVICE_SELECTED ->
            context.getString(R.string.bluetooth_hid_error_no_device)
        BluetoothHidManager.SendStatus.NOT_CONNECTED ->
            context.getString(R.string.bluetooth_hid_error_not_connected)
        BluetoothHidManager.SendStatus.CONNECT_TIMEOUT ->
            context.getString(R.string.bluetooth_hid_error_connect_timeout)
        BluetoothHidManager.SendStatus.REFUSED_BY_STACK ->
            context.getString(R.string.bluetooth_hid_error_refused)
        BluetoothHidManager.SendStatus.PROFILE_UNAVAILABLE ->
            context.getString(R.string.bluetooth_hid_error_unavailable)
        BluetoothHidManager.SendStatus.STACK_STUCK ->
            context.getString(R.string.bluetooth_hid_error_stack_stuck)
        BluetoothHidManager.SendStatus.DISABLED ->
            context.getString(R.string.bluetooth_hid_error_disabled)
        BluetoothHidManager.SendStatus.BUSY ->
            context.getString(R.string.bluetooth_hid_error_busy)
        BluetoothHidManager.SendStatus.BLUETOOTH_OFF ->
            context.getString(R.string.bluetooth_hid_error_bluetooth_off)
        BluetoothHidManager.SendStatus.UNMAPPED_CHARACTERS ->
            context.resources.getQuantityString(
                R.plurals.bluetooth_hid_error_unmapped,
                unmappedCount,
                unmappedCount
            )
    }
