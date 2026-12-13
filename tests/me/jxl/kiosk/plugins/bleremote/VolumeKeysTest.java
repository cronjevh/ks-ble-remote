// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The volume keys as commands on the wire: which player, which percent, which channel.
 *
 * The plugin's settings and secrets are readable by no admin command, so these payloads are the
 * only place a wrong step size or a wrong channel can be caught before anyone hears the result. The
 * host refuses numbers, so every payload must be a String.
 */
class VolumeKeysTest {

    @Test
    @DisplayName("a music step reads the player first when the cached level is unknown")
    void music_step_reads_the_player_when_the_level_is_unknown() {
        Fixture f = new Fixture();
        f.musicVolume = Integer.valueOf(40);
        f.firstNowPlayingHasNoVolume = true;
        f.start();
        f.musicPlaysWithoutVolume();

        int readsBefore = f.nowPlayingCalls();
        f.press("VOLUME_UP");

        assertEquals(readsBefore + 1, f.nowPlayingCalls(), "the press read the level before moving it");
        List<FakePluginHost.Call> sets = f.host.calls("setPlayerVolume");
        assertEquals(1, sets.size(), "one set: " + f.host.allCalls());
        assertEquals("45", sets.get(0).arg("percent"));
    }

    @Test
    @DisplayName("a music step clamps at 100 instead of asking for 103")
    void music_step_clamps_at_100() {
        Fixture f = new Fixture();
        f.musicVolume = Integer.valueOf(98);
        f.start();
        f.musicPlays();

        f.press("VOLUME_UP");

        assertEquals("100", f.host.calls("setPlayerVolume").get(0).arg("percent"));
    }

    @Test
    @DisplayName("a music step clamps at 0 instead of asking for -3")
    void music_step_clamps_at_0() {
        Fixture f = new Fixture();
        f.musicVolume = Integer.valueOf(2);
        f.start();
        f.musicPlays();

        f.press("VOLUME_DOWN");

        assertEquals("0", f.host.calls("setPlayerVolume").get(0).arg("percent"));
    }

    @Test
    @DisplayName("the master step sends channel: master and clamps at both ends")
    void master_step_sends_channel_master_and_clamps() {
        Fixture f = new Fixture();
        f.masterVolume = Integer.valueOf(98);
        f.start();

        f.press("VOLUME_UP");
        sleepPastStepGap();
        f.press("VOLUME_UP");

        List<FakePluginHost.Call> sets = f.host.calls("setVolume");
        assertEquals(2, sets.size(), "two steps: " + f.host.allCalls());
        assertEquals("master", sets.get(0).arg("channel"));
        assertEquals("100", sets.get(0).arg("percent"));
        assertEquals("100", sets.get(1).arg("percent"), "clamped, so the second step is a no-op");

        Fixture g = new Fixture();
        g.masterVolume = Integer.valueOf(2);
        g.start();
        g.press("VOLUME_DOWN");
        assertEquals("0", g.host.calls("setVolume").get(0).arg("percent"));
        assertEquals("master", g.host.calls("setVolume").get(0).arg("channel"));
    }

    @Test
    @DisplayName("every percent payload is a string, on both channels, because the host rejects numbers")
    void percent_payloads_are_strings_on_both_channels() {
        Fixture music = new Fixture();
        music.musicVolume = Integer.valueOf(50);
        music.start();
        music.musicPlays();
        music.press("VOLUME_UP");
        // One press: a second one inside the 500 ms step gap is throttled only if the runner is
        // quick enough to deliver it there, which made this assertion depend on test scheduling.
        assertEquals(1, music.host.calls("setPlayerVolume").size(), music.host.allCalls().toString());
        assertTrue(music.host.calls("setPlayerVolume").get(0).args.get("percent") instanceof String,
            "player percent: " + music.host.calls("setPlayerVolume").get(0).args);

        Fixture master = new Fixture();
        master.masterVolume = Integer.valueOf(50);
        master.start();
        master.press("VOLUME_DOWN");
        assertEquals(1, master.host.calls("setVolume").size(), master.host.allCalls().toString());
        assertTrue(master.host.calls("setVolume").get(0).args.get("percent") instanceof String,
            "master percent: " + master.host.calls("setVolume").get(0).args);
    }

    /** The gap the router enforces, plus a margin, so raising the constant does not break the test. */
    private static void sleepPastStepGap() {
        try {
            Thread.sleep(KeyRouter.STEP_REPEAT_GAP_MS + 100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
