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
 * only place a wrong step size or a wrong channel can be caught before the people in the room hears the
 * result. The host refuses numbers, so every payload must be a String.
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

        f.press("VOLUME_UP");

        List<FakePluginHost.Call> sets = f.host.calls("setPlayerVolume");
        assertEquals(1, sets.size(), "one set: " + f.host.allCalls());
        assertEquals("45", sets.get(0).arg("percent"));
        assertEquals(2, f.host.count("getNowPlaying"), "the level was read before it was moved");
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
        sleep(600);
        f.press("VOLUME_UP");

        List<FakePluginHost.Call> sets = f.host.calls("setVolume");
        assertEquals(2, sets.size(), "two steps: " + f.host.allCalls());
        assertEquals("master", sets.get(0).arg("channel"));
        assertEquals("100", sets.get(0).arg("percent"));
        assertEquals("100", sets.get(1).arg("percent"), "clamped, so the second step is a no-op");

        f.masterVolume = Integer.valueOf(2);
        Fixture g = new Fixture();
        g.masterVolume = Integer.valueOf(2);
        g.start();
        g.press("VOLUME_DOWN");
        assertEquals("0", g.host.calls("setVolume").get(0).arg("percent"));
        assertEquals("master", g.host.calls("setVolume").get(0).arg("channel"));
    }

    @Test
    @DisplayName("percent payloads are strings, because the host rejects numbers")
    void percent_payloads_are_strings() {
        Fixture f = new Fixture();
        f.musicVolume = Integer.valueOf(50);
        f.masterVolume = Integer.valueOf(50);
        f.start();

        f.musicPlays();
        f.press("VOLUME_UP");
        sleep(600);
        f.press("VOLUME_DOWN");

        boolean sawOne = false;
        for (FakePluginHost.Call call : f.host.calls("setPlayerVolume")) {
            assertTrue(call.args.get("percent") instanceof String, "player percent: " + call.args);
            sawOne = true;
        }
        assertTrue(sawOne, "no setPlayerVolume was issued: " + f.host.allCalls());
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
