package com.droiddeck.keybridge;

import android.view.KeyEvent;

/**
 * Maps printable US-ASCII characters and control characters to Android KeyEvent keycodes
 * compatible with DroidDeck's EvdevKeys.fromKeyCode() -> WaylandCompositor.nativeSendKey().
 */
public final class AsciiKeyMapper {

    public static final class KeyStroke {
        public final int keyCode;
        public final boolean shift;
        public final boolean bypassSoftControl;

        public KeyStroke(int keyCode, boolean shift, boolean bypassSoftControl) {
            this.keyCode = keyCode;
            this.shift = shift;
            this.bypassSoftControl = bypassSoftControl;
        }
    }

    private AsciiKeyMapper() {}

    /**
     * Maps a single character to a hardware keystroke. Returns null for unsupported (non-ASCII) chars.
     */
    public static KeyStroke mapChar(char c) {
        if (c >= 'a' && c <= 'z') {
            return new KeyStroke(KeyEvent.KEYCODE_A + (c - 'a'), false, false);
        }
        if (c >= 'A' && c <= 'Z') {
            return new KeyStroke(KeyEvent.KEYCODE_A + (c - 'A'), true, false);
        }
        if (c >= '0' && c <= '9') {
            return new KeyStroke(KeyEvent.KEYCODE_0 + (c - '0'), false, false);
        }
        switch (c) {
            case ' ':  return new KeyStroke(KeyEvent.KEYCODE_SPACE, false, false);
            case '\n':
            case '\r':
                // KEYCODE_NUMPAD_ENTER (160) maps to evdev KEY_ENTER (28) in EvdevKeys.fromKeyCode
                // and is NOT intercepted by KeyboardHost.softControl().
                return new KeyStroke(KeyEvent.KEYCODE_NUMPAD_ENTER, false, false);
            case '\t':
                return new KeyStroke(KeyEvent.KEYCODE_TAB, false, true);

            // Unshifted US punctuation
            case '`':  return new KeyStroke(KeyEvent.KEYCODE_GRAVE, false, false);
            case '-':  return new KeyStroke(KeyEvent.KEYCODE_MINUS, false, false);
            case '=':  return new KeyStroke(KeyEvent.KEYCODE_EQUALS, false, false);
            case '[':  return new KeyStroke(KeyEvent.KEYCODE_LEFT_BRACKET, false, false);
            case ']':  return new KeyStroke(KeyEvent.KEYCODE_RIGHT_BRACKET, false, false);
            case '\\': return new KeyStroke(KeyEvent.KEYCODE_BACKSLASH, false, false);
            case ';':  return new KeyStroke(KeyEvent.KEYCODE_SEMICOLON, false, false);
            case '\'': return new KeyStroke(KeyEvent.KEYCODE_APOSTROPHE, false, false);
            case ',':  return new KeyStroke(KeyEvent.KEYCODE_COMMA, false, false);
            case '.':  return new KeyStroke(KeyEvent.KEYCODE_PERIOD, false, false);
            case '/':  return new KeyStroke(KeyEvent.KEYCODE_SLASH, false, false);

            // Shifted US punctuation
            case '~':  return new KeyStroke(KeyEvent.KEYCODE_GRAVE, true, false);
            case '!':  return new KeyStroke(KeyEvent.KEYCODE_1, true, false);
            case '@':  return new KeyStroke(KeyEvent.KEYCODE_2, true, false);
            case '#':  return new KeyStroke(KeyEvent.KEYCODE_3, true, false);
            case '$':  return new KeyStroke(KeyEvent.KEYCODE_4, true, false);
            case '%':  return new KeyStroke(KeyEvent.KEYCODE_5, true, false);
            case '^':  return new KeyStroke(KeyEvent.KEYCODE_6, true, false);
            case '&':  return new KeyStroke(KeyEvent.KEYCODE_7, true, false);
            case '*':  return new KeyStroke(KeyEvent.KEYCODE_8, true, false);
            case '(':  return new KeyStroke(KeyEvent.KEYCODE_9, true, false);
            case ')':  return new KeyStroke(KeyEvent.KEYCODE_0, true, false);
            case '_':  return new KeyStroke(KeyEvent.KEYCODE_MINUS, true, false);
            case '+':  return new KeyStroke(KeyEvent.KEYCODE_EQUALS, true, false);
            case '{':  return new KeyStroke(KeyEvent.KEYCODE_LEFT_BRACKET, true, false);
            case '}':  return new KeyStroke(KeyEvent.KEYCODE_RIGHT_BRACKET, true, false);
            case '|':  return new KeyStroke(KeyEvent.KEYCODE_BACKSLASH, true, false);
            case ':':  return new KeyStroke(KeyEvent.KEYCODE_SEMICOLON, true, false);
            case '"':  return new KeyStroke(KeyEvent.KEYCODE_APOSTROPHE, true, false);
            case '<':  return new KeyStroke(KeyEvent.KEYCODE_COMMA, true, false);
            case '>':  return new KeyStroke(KeyEvent.KEYCODE_PERIOD, true, false);
            case '?':  return new KeyStroke(KeyEvent.KEYCODE_SLASH, true, false);
            default:   return null;
        }
    }

    /**
     * Returns true if DroidDeck's KeyboardHost.softControl() intercepts this keycode
     * when unmodified.
     */
    public static boolean isSoftControl(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_TAB
                || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_DEL
                || keyCode == KeyEvent.KEYCODE_FORWARD_DEL;
    }
}
