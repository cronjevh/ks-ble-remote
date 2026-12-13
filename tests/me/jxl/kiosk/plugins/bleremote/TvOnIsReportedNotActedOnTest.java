// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The TV coming on is <em>observed</em> by this plugin and acted on by Home Assistant
 * (`automation.tv_on_pause_the_music`). Until 0.3.21 the plugin paused the Show's Sendspin player
 * itself, which put a device decision inside the remote and made every install inherit this
 * install's idea of "music" and its retry ladder.
 *
 * These tests hold the line in the other direction: if someone adds the pause back, the plugin has
 * to act on the player, and that is visible here.
 */
class TvOnIsReportedNotActedOnTest {

    @Test
    @DisplayName("the TV coming on touches nothing: no pause, and the reading says so")
    void the_tv_coming_on_does_not_touch_the_player() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();

        f.tvComesOn();

        assertEquals(0, f.host.count("sendspinControl"),
            "the plugin must not drive the player when the TV comes on: " + f.host.allCalls());
        assertTrue(f.host.logsContaining("Home Assistant decides").size() >= 1,
            "the log names where the decision lives: " + f.host.logs());
        assertTrue(String.valueOf(f.sensor("tv_power")).contains("on"),
            "the TV state is still published for Home Assistant to trigger on: " + f.sensor("tv_power"));
    }

    @Test
    @DisplayName("the remote answers at once, and the music still owns the keys until Home Assistant pauses")
    void the_remote_answers_right_after_the_tv_comes_on() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();
        f.tvComesOn();

        long started = System.currentTimeMillis();
        f.press("DPAD_LEFT");
        long elapsed = System.currentTimeMillis() - started;

        // The consequence of moving the pause out, stated as a test: the plugin no longer stops the
        // music, so a press right after the TV comes on still goes to the player (skip) until the
        // Home Assistant automation pauses it. That is the trade: one owner for the decision, and a
        // press that stays honest about which state the room is in.
        java.util.List<FakePluginHost.Call> music = f.host.calls("sendspinControl");
        assertEquals(1, music.size(), "the press went to the player, not the TV: " + f.host.allCalls());
        assertEquals("previous", music.get(0).arg("command"), "D-pad left skips the track");
        assertTrue(f.host.logsContaining("tv=on").size() >= 1,
            "the log still reports the TV state on the press: " + f.host.logs());
        assertTrue(elapsed < 250, "the press did not wait on anything: " + elapsed + " ms");
    }
}
