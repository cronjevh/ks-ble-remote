// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.COMPASS;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.COMPASS_CENTER;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.INTERCOM_ANSWER;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.INTERCOM_HANGUP;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.KS_VOLUME;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.MUSIC_PAUSE;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.MUSIC_PLAY;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.MUSIC_SKIP;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.MUSIC_VOLUME;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.TV_DPAD;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.TV_MODE;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.TV_OK;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.TV_VOLUME;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.VOICE_START;
import static me.jxl.kiosk.plugins.bleremote.RouteDecision.Channel.VOICE_STOP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The routing policy, with no device, no host and no clock.
 *
 * Every test is named after the incident or the requirement that put the rule there. Each one fails
 * if the rule is removed: that is the whole point of pulling the decisions out of the 1 800-line
 * plugin — before this file, "which key does what" could only be answered by pressing the remote at
 * a room with a family in it.
 */
class KeyRoutingTest {

    private static RouterState state() {
        RouterState s = new RouterState();
        s.nowMs = 1_000_000L;
        s.hasTvPowerEntity = true;
        s.hasKeyWebhook = true;
        s.hasVolumeWebhook = true;
        s.voiceKeys = KeyRouter.parseKeys("SEARCH,VOICE_ASSIST,ASSIST");
        return s;
    }

    private static RouteDecision press(RouterState state, String key) {
        return KeyRouter.route(KeyEvent.down(key, -1, -1, false), state);
    }

    private static RouteDecision hold(RouterState state, String key) {
        return KeyRouter.route(KeyEvent.down(key, -1, -1, true), state);
    }

    // ---- volume -----------------------------------------------------------

    @Test
    @DisplayName("volume while music plays routes to the music, not the TV, even with the set on")
    void volume_while_music_plays_routes_to_the_music_not_the_tv() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        RouteDecision up = press(s, "VOLUME_UP");

        assertEquals(MUSIC_VOLUME, up.channel);
        assertEquals("music-volume-up", up.action);
        assertEquals(RouteDecision.Kind.ACT, up.kind);
    }

    @Test
    @DisplayName("volume with the TV on and music not playing routes to the TV")
    void volume_with_the_tv_on_and_nothing_playing_routes_to_the_tv() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = false;

        RouteDecision down = press(s, "VOLUME_DOWN");

        assertEquals(TV_VOLUME, down.channel);
        assertEquals("tv-volume-down", down.action);
    }

    @Test
    @DisplayName("volume with the TV off and nothing playing steps the kiosk's own master volume")
    void volume_with_the_tv_off_and_nothing_playing_steps_the_master() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = false;

        RouteDecision up = press(s, "VOLUME_UP");

        assertEquals(KS_VOLUME, up.channel);
        assertEquals("ks-volume-up", up.action);
    }

    // ---- d-pad ------------------------------------------------------------

    @Test
    @DisplayName("d-pad left and right skip only while music plays")
    void dpad_left_right_skip_only_while_music_plays() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        assertEquals(MUSIC_SKIP, press(s, "DPAD_RIGHT").channel);
        assertEquals("next", press(s, "DPAD_RIGHT").direction);
        assertEquals(MUSIC_SKIP, press(s, "DPAD_LEFT").channel);
        assertEquals("previous", press(s, "DPAD_LEFT").direction);

        s.musicPlaying = false;
        assertEquals(TV_DPAD, press(s, "DPAD_RIGHT").channel);
    }

    @Test
    @DisplayName("d-pad up and down never change the track, even while music plays")
    void dpad_up_down_never_change_the_track() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        assertEquals(TV_DPAD, press(s, "DPAD_UP").channel);
        assertEquals(TV_DPAD, press(s, "DPAD_DOWN").channel);
    }

    // ---- OK ---------------------------------------------------------------

    @Test
    @DisplayName("OK pauses playing music instead of pressing the TV's OK")
    void ok_pauses_playing_music() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        assertEquals(MUSIC_PAUSE, press(s, "DPAD_CENTER").channel);
    }

    @Test
    @DisplayName("OK keeps the TV's OK while the set is on and the music is not playing")
    void ok_keeps_the_tvs_ok_while_the_set_is_on() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = false;

        assertEquals(TV_OK, press(s, "DPAD_CENTER").channel);
    }

    @Test
    @DisplayName("OK resumes paused music with the TV off, so a TV pause never strands the track")
    void ok_resumes_paused_music_with_the_tv_off() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = true;
        s.musicPlaying = false;

        assertEquals(MUSIC_PLAY, press(s, "DPAD_CENTER").channel);
    }

    @Test
    @DisplayName("intercom answer and hangup still beat music, the TV and the Compass")
    void intercom_answer_and_hangup_beat_everything() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        s.intercomState = "ringing";
        assertEquals(INTERCOM_ANSWER, press(s, "DPAD_CENTER").channel);

        s.intercomState = "in_call";
        assertEquals(INTERCOM_HANGUP, press(s, "DPAD_CENTER").channel);
    }

    @Test
    @DisplayName("the Compass keeps the TV-off d-pad when nothing is playing")
    void compass_keeps_the_dpad_with_the_tv_off() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = false;

        assertEquals(COMPASS, press(s, "DPAD_LEFT").channel);
        assertEquals(COMPASS_CENTER, press(s, "DPAD_CENTER").channel);
    }

    // ---- the hold ---------------------------------------------------------

    @Test
    @DisplayName("a 3 s hold on volume moves the fader at most one step per 500 ms (the 82 -> 0 ramp)")
    void a_hold_ramps_the_fader_at_most_one_step_per_gap() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;
        s.musicVolumeStep = 5;

        long start = s.nowMs;
        int steps = 0;
        int points = 0;
        // A held key arrives far faster than a hand can press: 60 ms apart for two seconds.
        for (int elapsed = 0; elapsed < 2000; elapsed += 60) {
            s.nowMs = start + elapsed;
            RouteDecision d = press(s, "VOLUME_DOWN");
            if (d.channel == MUSIC_VOLUME) {
                steps++;
                points += s.musicVolumeStep;
            }
        }

        // 2 s of pressing may move the level four steps (5% each), never to the floor.
        assertEquals(4, steps, "steps taken over a 2 s hold");
        assertEquals(20, points, "percent moved over a 2 s hold");
        assertEquals(start + 1620L, s.lastMusicVolumeAt, "the last step credited to the fader");
    }

    @Test
    @DisplayName("a fast double tap ramps the fader as fast as a hold, so the throttle is not repeat-only")
    void a_fast_double_tap_is_throttled_too() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        RouteDecision first = press(s, "VOLUME_DOWN");
        s.nowMs += 100;
        RouteDecision second = press(s, "VOLUME_DOWN");

        assertEquals(MUSIC_VOLUME, first.channel, "the first press acts");
        assertEquals(RouteDecision.Kind.THROTTLED, second.kind, "a press 100 ms later is dropped");
        assertEquals("music-volume-throttle", second.action);
        assertFalse(second.accepted(), "a throttled press does not tick");
    }

    @Test
    @DisplayName("the kiosk master gets the same 500 ms gap as the music")
    void the_master_volume_ramps_at_the_same_rate() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = false;

        assertEquals(KS_VOLUME, press(s, "VOLUME_DOWN").channel);
        s.nowMs += 60;
        assertEquals(RouteDecision.Kind.THROTTLED, press(s, "VOLUME_DOWN").kind);
    }

    // ---- prerequisites ----------------------------------------------------

    @Test
    @DisplayName("a press with no way to reach the TV is refused, never silently dropped")
    void a_press_with_no_route_to_the_tv_is_refused() {
        RouterState s = state();
        s.tvOn = true;
        s.hasKeyWebhook = false;
        s.hasVolumeWebhook = false;
        s.postHaEvent = false;
        s.fireTriggers = false;

        RouteDecision d = press(s, "VOLUME_UP");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertTrue(d.reason.indexOf("no webhook") >= 0, d.reason);
        assertTrue(d.rejected(), "a refused press thuds, so the people in the room knows it arrived");
    }

    @Test
    @DisplayName("without a TV power entity the set's keys are refused: the state is unknown, not off")
    void without_a_tv_power_entity_tv_keys_are_refused() {
        RouterState s = state();
        s.tvOn = false;
        s.hasTvPowerEntity = false;

        RouteDecision d = press(s, "TV_POWER");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertTrue(d.reason.indexOf("power entity") >= 0, d.reason);
    }

    @Test
    @DisplayName("a disabled plugin refuses every press instead of dropping it")
    void a_disabled_plugin_refuses() {
        RouterState s = state();
        s.enabled = false;

        RouteDecision d = press(s, "VOLUME_UP");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertEquals("refused-disabled", d.action);
    }

    // ---- voice ------------------------------------------------------------

    @Test
    @DisplayName("the voice key starts a turn and asks for the turn mute when the switch says so")
    void the_voice_key_starts_a_turn_and_mutes_for_it() {
        RouterState s = state();
        s.tvOn = true;
        s.silenceState = "on";

        RouteDecision d = press(s, "SEARCH");

        assertEquals(VOICE_START, d.channel);
        assertTrue(d.muted, "the turn should mute the set");
        assertEquals("voice+turn-mute", d.action);
    }

    @Test
    @DisplayName("the voice key cancels a running turn instead of starting a second one")
    void the_voice_key_cancels_a_running_turn() {
        RouterState s = state();
        s.tvOn = true;
        s.silenceState = "on";
        s.voiceState = "processing";

        RouteDecision d = press(s, "SEARCH");

        assertEquals(VOICE_STOP, d.channel);
        assertEquals("voice-stop", d.action);
    }

    @Test
    @DisplayName("the power key is refused while the set already reads off and is starting")
    void the_power_key_is_refused_while_the_set_is_starting() {
        RouterState s = state();
        s.tvOn = false;
        s.lastTvModeAt = s.nowMs - 13000L; // past the 12 s guard, inside the 30 s start window

        RouteDecision d = press(s, "TV_POWER");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertEquals("tv-mode-starting", d.action);
    }

    @Test
    @DisplayName("the power key acts once the start window has passed")
    void the_power_key_acts_after_the_start_window() {
        RouterState s = state();
        s.tvOn = false;
        s.lastTvModeAt = s.nowMs - 31000L;

        RouteDecision d = press(s, "TV_POWER");

        assertEquals(TV_MODE, d.channel);
        assertEquals(RouteDecision.Kind.ACT, d.kind);
    }
}
