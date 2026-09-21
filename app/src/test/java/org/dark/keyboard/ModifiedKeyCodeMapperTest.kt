package org.dark.keyboard

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for modifier-key mapping.
 *
 * The IME must dispatch Ctrl+1 as KEYCODE_1 with Ctrl's meta state, not call
 * commitText("1") (which drops Ctrl and merely types the digit).
 */
class ModifiedKeyCodeMapperTest {

    @Test
    fun `digits map to their Android keycodes for modified shortcuts`() {
        assertEquals(KeyEvent.KEYCODE_0, ModifiedKeyCodeMapper.fromAscii('0'.code))
        assertEquals(KeyEvent.KEYCODE_1, ModifiedKeyCodeMapper.fromAscii('1'.code))
        assertEquals(KeyEvent.KEYCODE_9, ModifiedKeyCodeMapper.fromAscii('9'.code))
    }

    @Test
    fun `letters stay case insensitive for modified shortcuts`() {
        assertEquals(KeyEvent.KEYCODE_A, ModifiedKeyCodeMapper.fromAscii('a'.code))
        assertEquals(KeyEvent.KEYCODE_A, ModifiedKeyCodeMapper.fromAscii('A'.code))
        assertEquals(KeyEvent.KEYCODE_Z, ModifiedKeyCodeMapper.fromAscii('z'.code))
    }

    @Test
    fun `space keeps its dedicated keycode`() {
        assertEquals(KeyEvent.KEYCODE_SPACE, ModifiedKeyCodeMapper.fromAscii(' '.code))
    }

    @Test
    fun `unsupported punctuation remains unmapped instead of guessing a shortcut`() {
        assertNull(ModifiedKeyCodeMapper.fromAscii('/'.code))
        assertNull(ModifiedKeyCodeMapper.fromAscii('@'.code))
    }
}
