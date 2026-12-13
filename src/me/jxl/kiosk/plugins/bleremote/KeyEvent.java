// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

/**
 * One press of a hardware key, as the host reports it.
 *
 * Deliberately free of Android types (compare {@code android.view.KeyEvent}): the routing decision
 * must be reproducible in a plain JVM test, so the event is a value object and nothing more.
 */
public final class KeyEvent {
    /** Raw key name from the payload, such as {@code VOLUME_UP} or {@code KEYCODE_VOLUME_UP}. */
    public final String key;
    /** Linux scan code, or -1 when the payload carried none. */
    public final int scanCode;
    /** Android key code, or -1 when the payload carried none. */
    public final int code;
    /** True for a hold's repeat events; the first press of a hold is not a repeat. */
    public final boolean repeat;

    public KeyEvent(String key, int scanCode, int code, boolean repeat) {
        this.key = key == null ? "" : key;
        this.scanCode = scanCode;
        this.code = code;
        this.repeat = repeat;
    }

    public static KeyEvent down(String key, int scanCode, int code, boolean repeat) {
        return new KeyEvent(key, scanCode, code, repeat);
    }

    /** Uppercased, with a leading {@code KEYCODE_} removed: the form every rule matches on. */
    public String normalized() {
        return KeyRouter.normalize(key);
    }
}
