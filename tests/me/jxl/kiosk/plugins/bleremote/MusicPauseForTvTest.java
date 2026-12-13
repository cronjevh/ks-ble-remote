// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * "The TV coming on stops the music" — the requirement whose silent half-failure was found in use:
 * the set was on and the music was still playing under it.
 *
 * The effect is graded through the fake host: the plugin must <em>ask</em> for the pause, then
 * <em>read the player back</em>, and only then say "paused". A host that keeps saying "playing" must
 * produce the failure reading, because a pause nobody confirmed is not a pause.
 */
class MusicPauseForTvTest {

    @Test
    @DisplayName("TV on with a track playing asks for the pause, polls, then publishes paused")
    void tv_coming_on_pauses_the_music_and_confirms_it() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();

        int readsBefore = f.nowPlayingCalls();
        f.tvComesOn();

        List<FakePluginHost.Call> pause = f.host.calls("sendspinControl");
        assertEquals(1, pause.size(), "one pause command");
        assertEquals("pause", pause.get(0).arg("command"));
        // The pause must be confirmed by a read-back, not assumed from the command's acceptance.
        f.awaitSensor("music", "[paused for TV]", 8000);
        assertTrue(f.nowPlayingCalls() > readsBefore, "the player was read back after the pause");
        assertTrue(f.host.logsContaining("paused for TV on").size() >= 1,
            "the confirmation is in the log: " + f.host.logs());
    }

    @Test
    @DisplayName("a provider that keeps saying playing publishes STILL PLAYING (the 2.4 s false failure)")
    void a_provider_that_keeps_playing_publishes_still_playing() {
        Fixture f = new Fixture();
        f.providerNeverCatchesUp = true;
        f.start();
        f.musicPlays();

        f.tvComesOn();

        f.awaitSensor("music", "pause FAILED", 15000);
        assertTrue(f.host.logsContaining("pause not confirmed").size() >= 1,
            "the failure is logged, not swallowed: " + f.host.logs());
    }

    @Test
    @DisplayName("an 'on' that is not an edge -- the state it started with, or another entity -- pauses nothing")
    void no_pause_without_an_off_to_on_edge() {
        Fixture f = new Fixture();
        f.tvState = "on";
        f.start();
        f.musicPlays();

        // The edge detector must fire (an event arrives) and still do nothing: the state did not change.
        f.tvStateEvent("on");
        // A different subscribed entity must not be mistaken for the power entity either.
        f.silenceSwitchEvent("on");

        assertEquals(0, f.host.count("sendspinControl"),
            "no pause without an off -> on edge: " + f.host.allCalls());
    }

    @Test
    @DisplayName("the rest of the remote answers while the pause check is still polling")
    void the_rest_of_the_remote_keeps_working_while_the_check_polls() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();
        f.tvComesOn();

        long started = System.currentTimeMillis();
        f.press("DPAD_LEFT");
        long elapsed = System.currentTimeMillis() - started;

        boolean skipped = false;
        for (FakePluginHost.Call call : f.host.calls("sendspinControl")) {
            if ("previous".equals(call.arg("command"))) skipped = true;
        }
        assertTrue(skipped, "the skip was issued: " + f.host.allCalls());
        assertTrue(elapsed < 250, "the press did not wait for the check: " + elapsed + " ms");
        // The pause check sleeps 700 ms before its first read, so a press inside that window is
        // proof the press path is not serialised behind it.
        assertTrue(f.sensor("music") == null || f.sensor("music").indexOf("paused for TV") < 0,
            "the pause was not yet confirmed: " + f.sensor("music"));
    }

    @Test
    @DisplayName("TV on with a loaded but idle player still asks for the pause (pinned, not implied)")
    void tv_on_with_nothing_playing_still_requests_the_pause() {
        Fixture f = new Fixture();
        f.start();
        f.musicPaused(); // loaded, not playing

        f.tvComesOn();

        List<FakePluginHost.Call> pause = f.host.calls("sendspinControl");
        assertEquals(1, pause.size(), "the pause is requested regardless of the current state");
        assertEquals("pause", pause.get(0).arg("command"));
        assertTrue(f.host.logsContaining("nothing to pause").size() >= 1,
            "the log says what it thought: " + f.host.logs());
    }
}
