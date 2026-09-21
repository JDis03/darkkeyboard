package org.dark.keyboard

import android.view.KeyEvent

/**
 * Convierte caracteres ASCII de teclas físicas/lógicas a keycodes Android
 * cuando se envían con Ctrl, Alt o Fn.
 *
 * commitText() inserta texto literal y descarta los modificadores. Para que
 * Ctrl+1 llegue al editor como un atajo, debe enviarse KEYCODE_1 junto con el
 * meta state de Ctrl, igual que Ctrl+A usa KEYCODE_A.
 */
internal object ModifiedKeyCodeMapper {

    /**
     * @return el keycode Android correspondiente, o null si el carácter no
     * puede representarse como un keycode ASCII soportado por este teclado.
     */
    fun fromAscii(code: Int): Int? = when (val character = code.toChar().lowercaseChar()) {
        in 'a'..'z' -> KeyEvent.KEYCODE_A + (character - 'a')
        in '0'..'9' -> KeyEvent.KEYCODE_0 + (character - '0')
        ' ' -> KeyEvent.KEYCODE_SPACE
        else -> null
    }
}
