/**
 * Authorizer
 *
 *  Licensed under GNU General Public License 3.0.
 *
 * @license GPL-3.0 <https://opensource.org/licenses/GPL-3.0>
 */

package com.kunzisoft.keepass.hid;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.preference.PreferenceManager;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;

import net.tjado.authorizer.HidKeyboardOutput;

/** What "Type clipboard" turns into keystrokes. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = android.app.Application.class)
public class HidPayloadBuilderClipboardTest
{
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
    }

    private static byte[] concat(byte[]... parts) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.write(part);
        }
        return out.toByteArray();
    }

    private HidPayloadBuilder.Result build(String text) {
        return HidPayloadBuilder.INSTANCE.buildClipboard(context, text.toCharArray());
    }

    @Test
    public void lineBreaksAndTabsAreTypedAsKeys() throws Exception {
        HidKeyboardOutput keyboard = new HidKeyboardOutput(HidKeyboardOutput.Language.en_US);

        HidPayloadBuilder.Result result = build("a\nb\r\nc\td");

        assertTrue(result instanceof HidPayloadBuilder.Result.Ready);
        assertArrayEquals(
                concat(
                        keyboard.convert("a").getScancodes(),
                        keyboard.getReturn(),
                        keyboard.convert("b").getScancodes(),
                        keyboard.getReturn(),
                        keyboard.convert("c").getScancodes(),
                        keyboard.getTabulator(),
                        keyboard.convert("d").getScancodes()),
                ((HidPayloadBuilder.Result.Ready) result).getScancodes());
    }

    @Test
    public void noEnterIsAddedAtTheEndEvenWhenEntryFieldsGetOne() {
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putBoolean(
                        context.getString(com.kunzisoft.keepass.R.string.bluetooth_hid_append_enter_key),
                        true)
                .commit();

        HidPayloadBuilder.Result result = build("word");

        assertTrue(result instanceof HidPayloadBuilder.Result.Ready);
        byte[] scancodes = ((HidPayloadBuilder.Result.Ready) result).getScancodes();
        HidKeyboardOutput keyboard = new HidKeyboardOutput(HidKeyboardOutput.Language.en_US);
        // One 8-byte report per character: the key press. Key releases are added when sent.
        assertEquals(4 * 8, scancodes.length);
        assertArrayEquals(keyboard.convert("word").getScancodes(), scancodes);
    }

    @Test
    public void aCharacterTheLayoutCannotTypeRefusesTheWholeText() {
        HidPayloadBuilder.Result result = build("ok\u0001?");

        assertTrue(result instanceof HidPayloadBuilder.Result.Unmappable);
        assertEquals(1, ((HidPayloadBuilder.Result.Unmappable) result).getCount());
    }

    @Test
    public void everyUnmappableCharacterIsCounted() {
        HidPayloadBuilder.Result result = build("a\u0001b\u0002c");

        assertTrue(result instanceof HidPayloadBuilder.Result.Unmappable);
        assertEquals(2, ((HidPayloadBuilder.Result.Unmappable) result).getCount());
    }

    @Test
    public void emptyClipboardTextProducesNoKeystrokes() {
        HidPayloadBuilder.Result result = build("\r");

        assertTrue(result instanceof HidPayloadBuilder.Result.Ready);
        assertEquals(0, ((HidPayloadBuilder.Result.Ready) result).getScancodes().length);
    }
}
