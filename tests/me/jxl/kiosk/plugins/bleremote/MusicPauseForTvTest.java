// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * "The TV coming on stops the music" — the requirement whose silent half-failure the people in the room
 * found: the set was on and the music was still playing under it.
 *
 * The effect is graded through the fake host: the plugin must <em>ask</em> for the pause, then
 * <em>read the player back</em>, and only then say "paused". A host that keeps saying "playing"
 * must produce the failure reading, because a pause nobody confirmed is not a pause.
 */
class MusicPauseForTvTest {

    @Test
    @DisplayName("TV on with a track playing asks for the pause, polls, then publishes paused")
    void tv_coming_on_pauses_the_music_and_confirms_it() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();

        f.tvComesOn();

        List<FakePluginHost.Call> pause = f.host.calls("sendspinControl");
        assertEquals(1, pause.size(), "one pause command");
        assertEquals("pause", pause.get(0).arg("command"));
        // The pause must be confirmed, not assumed: the reading says so only after the read-back.
        assertTrue(f.awaitSensor("music", "[paused for TV]", 8000).indexOf("paused") >= 0);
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

        assertTrue(f.awaitSensor("music", "pause FAILED", 15000)
            .indexOf("pause FAILED") >= 0);
        assertTrue(f.host.logsContaining("pause not confirmed").size() >= 1,
            "the failure is logged, not swallowed: " + f.host.logs());
    }

    @Test
    @DisplayName("a plugin that starts with the set already on asks for no pause (no false edge)")
    void no_pause_is_requested_when_the_plugin_starts_with_the_tv_on() throws Exception {
        Fixture f = new Fixture();
        f.tvState = "on";
        f.start();
        f.musicPlays();

        Thread.sleep(1200);

        assertEquals(0, f.host.count("sendspinControl"),
            "no pause without an off -> on edge: " + f.host.allCalls());
    }

    @Test
    @DisplayName("the rest of the remote keeps answering while the pause check polls")
    void the_rest_of_the_remote_keeps_working_while_the_check_polls() {
        Fixture f = new Fixture();
        f.start();
        f.musicPlays();
        f.tvComesOn();

        // The pause check sleeps between polls in its own thread; a press must not wait for it.
        f.press("DPAD_LEFT");

        boolean answered = false;
        for (FakePluginHost.Call call : f.host.calls("sendspinControl")) {
            if ("previous".equals(call.arg("command"))) answered = true;
        }
        assertTrue(answered, "the skip was issued: " + f.host.allCalls());
    }
}
