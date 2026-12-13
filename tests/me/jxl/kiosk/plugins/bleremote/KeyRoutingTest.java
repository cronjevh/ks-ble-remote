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
 * Every test is named after the incident or the requirement that put the rule there, and every one
 * of them fails if the rule is removed — that property is what makes this file worth having. A test
 * that only re-states what a factory method hardcodes (the channel of a voice press, say) does not
 * belong here.
 *
 * Holds arrive as repeats (`repeat = true`), because that is what the host sends; a rapid series of
 * fresh presses is a different input and has its own test.
 */
class KeyRoutingTest {

    private static RouterState state() {
        RouterState s = new RouterState();
        s.nowMs = 1_000_000L;
        s.hasKeyWebhook = true;
        s.hasVolumeWebhook = true;
        s.voiceKeys = KeyRouter.parseKeys("SEARCH,VOICE_ASSIST,ASSIST");
        return s;
    }

    private static RouteDecision press(RouterState state, String key) {
        return KeyRouter.route(KeyEvent.down(key, -1, -1, false), state);
    }

    private static RouteDecision repeat(RouterState state, String key) {
        return KeyRouter.route(KeyEvent.down(key, -1, -1, true), state);
    }

    @Test
    @DisplayName("an armed Compass or voice action is not a way to reach the TV")
    void only_the_channels_own_action_counts_as_a_route() {
        RouterState s = state();
        s.tvOn = true;
        // No webhook, no event, no trigger: only action settings are left.
        s.hasKeyWebhook = false;
        s.hasVolumeWebhook = false;
        s.postHaEvent = false;
        s.fireTriggers = false;
        s.armedActions = new java.util.HashSet<String>(java.util.Arrays.asList(
            "dpadUpAction", "voiceAction", "voiceStopAction", "intercomHangupAction"));

        assertEquals(RouteDecision.Kind.REFUSED, press(s, "CHANNEL_UP").kind,
            "a Compass action does not carry a channel press to the set");
        assertEquals(RouteDecision.Kind.REFUSED, press(s, "DPAD_CENTER").kind,
            "a voice action does not carry OK to the set");

        s.armedActions = new java.util.HashSet<String>(java.util.Collections.singletonList("tvOkAction"));
        assertEquals(RouteDecision.Kind.ACT, press(s, "DPAD_CENTER").kind,
            "the channel's own action setting does open it");
        assertEquals(RouteDecision.Kind.REFUSED, press(s, "CHANNEL_UP").kind,
            "TV_CHANNEL runs no action, so an action can never be its route");

        s.armedActions = new java.util.HashSet<String>(java.util.Collections.singletonList("tvVolumeUpAction"));
        assertEquals(RouteDecision.Kind.ACT, press(s, "VOLUME_UP").kind);
        assertEquals(RouteDecision.Kind.REFUSED, press(s, "VOLUME_DOWN").kind,
            "the action is per direction, so the other way is still unreachable");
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

    @Test
    @DisplayName("musicKeys off gives the volume keys back to the TV while the music plays")
    void music_keys_off_gives_the_volume_keys_back_to_the_tv() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;
        s.musicKeys = false;

        assertEquals(TV_VOLUME, press(s, "VOLUME_UP").channel);
    }

    // ---- d-pad ------------------------------------------------------------

    @Test
    @DisplayName("d-pad left and right skip only while music plays")
    void dpad_left_right_skip_only_while_music_plays() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        RouteDecision right = press(s, "DPAD_RIGHT");
        assertEquals(MUSIC_SKIP, right.channel);
        assertEquals("next", right.direction);

        RouteDecision left = press(s, "DPAD_LEFT");
        assertEquals(MUSIC_SKIP, left.channel);
        assertEquals("previous", left.direction);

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

        for (String busy : new String[] {"calling", "in_call", "broadcasting", "listening"}) {
            s.intercomState = busy;
            assertEquals(INTERCOM_HANGUP, press(s, "DPAD_CENTER").channel, busy);
        }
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

    @Test
    @DisplayName("compassWhenTvOff off leaves the d-pad to the kiosk")
    void compass_off_leaves_the_dpad_to_the_kiosk() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = false;
        s.compassWhenTvOff = false;

        assertEquals(RouteDecision.Kind.PASS, press(s, "DPAD_LEFT").kind);
        assertEquals(RouteDecision.Kind.PASS, press(s, "DPAD_CENTER").kind);
    }

    // ---- the hold ---------------------------------------------------------

    @Test
    @DisplayName("a 2 s hold of volume repeats moves the music fader at most one step per 500 ms")
    void a_hold_ramps_the_fader_at_most_one_step_per_gap() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = true;
        s.musicPlaying = true;

        long start = s.nowMs;
        int steps = 0;
        // A hold arrives as the first press plus repeats every 60 ms until the key is let go.
        press(s, "VOLUME_DOWN");
        steps++;
        for (int elapsed = 60; elapsed < 2000; elapsed += 60) {
            s.nowMs = start + elapsed;
            if (repeat(s, "VOLUME_DOWN").channel == MUSIC_VOLUME) steps++;
        }

        // 2 s of repeats may move the level four steps: one on the press, then one per 500 ms.
        assertEquals(4, steps, "steps taken over a 2 s hold");
        assertEquals(start + 1620L, s.lastMusicVolumeAt, "the last step credited to the fader");
    }

    @Test
    @DisplayName("a fast series of fresh presses ramps the fader no faster than a hold")
    void a_fast_series_of_presses_is_throttled_too() {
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
    @DisplayName("the kiosk master ramps at the music's rate, not the TV's, and not faster")
    void the_master_volume_ramps_at_the_same_rate_as_the_music() {
        RouterState s = state();
        s.tvOn = false;
        s.musicActive = false;

        long start = s.nowMs;
        int steps = 0;
        press(s, "VOLUME_DOWN");
        steps++;
        for (int elapsed = 60; elapsed < 2000; elapsed += 60) {
            s.nowMs = start + elapsed;
            if (repeat(s, "VOLUME_DOWN").channel == KS_VOLUME) steps++;
        }

        assertEquals(4, steps, "the master moved at the music's 500 ms rate over 2 s");
    }

    @Test
    @DisplayName("a TV volume hold keeps the faster 200 ms IR ramp, one increment per repeat")
    void a_tv_volume_hold_keeps_the_faster_ir_ramp() {
        RouterState s = state();
        s.tvOn = true;
        s.musicActive = false;

        assertEquals(TV_VOLUME, press(s, "VOLUME_UP").channel);
        s.nowMs += 60;
        assertEquals(RouteDecision.Kind.THROTTLED, repeat(s, "VOLUME_UP").kind);
        s.nowMs += 200; // 260 ms after the press: past the 200 ms IR gap
        assertEquals(TV_VOLUME, repeat(s, "VOLUME_UP").channel);
    }

    // ---- guards -----------------------------------------------------------

    @Test
    @DisplayName("a second mute within 3 s is refused, so one press cannot mute and unmute")
    void a_second_mute_within_the_guard_is_refused() {
        RouterState s = state();
        s.tvOn = true;

        assertEquals(RouteDecision.Kind.ACT, press(s, "VOLUME_MUTE").kind);
        s.nowMs += 100;
        RouteDecision second = press(s, "VOLUME_MUTE");
        assertEquals(RouteDecision.Kind.REFUSED, second.kind);
        assertEquals("tv-mute-guard", second.action);
        assertTrue(second.rejected(), "a refused press thuds");

        s.nowMs += 3000;
        assertEquals(RouteDecision.Kind.ACT, press(s, "VOLUME_MUTE").kind, "past the guard it acts");
    }

    @Test
    @DisplayName("a second power press inside 12 s is refused, so it cannot toggle the set back off")
    void a_second_power_press_inside_the_guard_is_refused() {
        RouterState s = state();
        s.tvOn = false;

        assertEquals(TV_MODE, press(s, "TV_POWER").channel);
        s.nowMs += 2000;
        RouteDecision second = press(s, "TV_POWER");
        assertEquals(RouteDecision.Kind.REFUSED, second.kind);
        assertEquals("tv-mode-guard", second.action);

        s.tvOn = true;
        s.nowMs += 11000; // 13 s after the first press: past the 12 s guard
        assertEquals(TV_MODE, press(s, "TV_POWER").channel);
    }

    @Test
    @DisplayName("a key that cannot know the set's state still posts: unknown is not off")
    void a_key_that_cannot_know_the_state_still_posts() {
        RouterState s = state();
        s.tvOn = false;

        RouteDecision bookmark = press(s, "BOOKMARK");
        assertEquals("tv-bookmark", bookmark.action);
        assertEquals(RouteDecision.Kind.ACT, bookmark.kind);

        // The power key is the one pressed first when something looks wrong; it must never be
        // refused because the plugin cannot see the set.
        RouteDecision power = press(s, "TV_POWER");
        assertEquals(TV_MODE, power.channel);
        assertEquals(RouteDecision.Kind.ACT, power.kind);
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
        s.armedActions = java.util.Collections.<String>emptySet();

        RouteDecision d = press(s, "VOLUME_UP");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertTrue(d.reason.indexOf("no webhook") >= 0, d.reason);
        assertTrue(d.rejected(), "a refused press thuds, so the viewer knows it arrived");
    }

    @Test
    @DisplayName("a volume webhook does not make the key channels reachable: they post elsewhere")
    void a_volume_webhook_alone_does_not_reach_the_key_channels() {
        RouterState s = state();
        s.tvOn = true;
        s.hasKeyWebhook = false;
        s.hasVolumeWebhook = true;
        s.postHaEvent = false;
        s.fireTriggers = false;
        s.armedActions = java.util.Collections.<String>emptySet();

        assertEquals(RouteDecision.Kind.ACT, press(s, "VOLUME_UP").kind, "volume has its own path");
        assertEquals(RouteDecision.Kind.REFUSED, press(s, "DPAD_CENTER").kind, "OK does not");
    }

    @Test
    @DisplayName("an armed action setting counts as a route, so a script-only install keeps its keys")
    void an_armed_action_setting_counts_as_a_route() {
        RouterState s = state();
        s.tvOn = true;
        s.hasKeyWebhook = false;
        s.hasVolumeWebhook = false;
        s.postHaEvent = false;
        s.fireTriggers = false;
        // Only the actions this press would actually run count: a Compass or voice action is not a
        // way to reach the TV, which is exactly what the old single boolean got wrong.
        s.armedActions = new java.util.HashSet<String>(java.util.Arrays.asList(
            "tvVolumeUpAction", "tvVolumeDownAction", "tvMuteAction", "tvOkAction",
            "tvPrevChannelAction", "tvModeAction"));

        assertEquals(RouteDecision.Kind.ACT, press(s, "VOLUME_UP").kind);
        assertEquals(RouteDecision.Kind.ACT, press(s, "DPAD_CENTER").kind);
    }

    @Test
    @DisplayName("a refusal during a hold does not thud or log once per repeat event")
    void a_refusal_during_a_hold_is_silent() {
        RouterState s = state();
        s.tvOn = true;
        s.hasKeyWebhook = false;
        s.hasVolumeWebhook = false;
        s.postHaEvent = false;
        s.fireTriggers = false;

        RouteDecision d = repeat(s, "VOLUME_DOWN");

        assertEquals(RouteDecision.Kind.REFUSED, d.kind);
        assertFalse(d.rejected(), "a hold must not machine-gun the refused sound");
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
    @DisplayName("the voice key asks for the turn mute when the switch says so")
    void the_voice_key_asks_for_the_turn_mute_when_the_switch_says_so() {
        RouterState s = state();
        s.tvOn = true;
        s.silenceState = "on";

        RouteDecision d = press(s, "SEARCH");

        assertTrue(d.muteForTurn, "the turn should mute the set");
        assertEquals("voice+turn-mute", d.action);
        assertEquals(VOICE_START, d.channel);
    }

    @Test
    @DisplayName("the voice key leaves the set alone when the switch is off, and says why")
    void the_voice_key_skips_the_mute_when_the_switch_is_off() {
        RouterState s = state();
        s.tvOn = true;
        s.silenceState = "off";

        RouteDecision d = press(s, "SEARCH");

        assertFalse(d.muteForTurn);
        assertEquals("voice", d.action);
        assertTrue(d.reason.indexOf("skipped") >= 0, d.reason);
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
    @DisplayName("a second voice press within the start grace is a stop, before the host reports it")
    void a_second_voice_press_within_the_grace_is_a_stop() {
        RouterState s = state();
        s.tvOn = false;
        s.voiceState = "idle";

        assertEquals(VOICE_START, press(s, "SEARCH").channel);
        s.nowMs += 300;
        assertEquals(VOICE_STOP, press(s, "SEARCH").channel);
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
