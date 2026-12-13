// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The whole key-routing policy, as one function of a press and a state snapshot.
 *
 * Nothing here talks to the device: no {@code PluginHost}, no webhook, no sound, no clock read (the
 * caller supplies {@link RouterState#nowMs}). The side effects all live in
 * {@code BleTvRemotePlugin}, which does what the returned {@link RouteDecision} says. That
 * separation is the point: every decision below is a line a test can call.
 *
 * <h2>The three assumptions this file has already been burned by</h2>
 * <ol>
 *   <li>A percent-of-fader ramp is not an IR increment. TV volume steps are one IR key each; the
 *       music and kiosk steps write whole percent of a setting, so reusing the IR gap (5% every
 *       200 ms = 25%/s) took the media level to zero in one three-second hold. Hence
 *       {@link #STEP_REPEAT_GAP_MS}, applied to <em>every</em> press rather than only to events
 *       carrying {@code repeat > 0} — a fast double tap ramps just as fast as a hold.</li>
 *   <li>Provider state propagates with latency. A press right after "TV on" still reads the old
 *       state, so the power key keeps a guard window sized from the measured path
 *       ({@link #POWER_START_WINDOW_MS}).</li>
 *   <li>A latch invented to disambiguate keys strands the thing it paused. Precedence here is
 *       stateless — music playing owns the keys, then the set, then the Compass — and paused music
 *       is resumed by OK with the TV off, so no press can leave it unreachable.</li>
 * </ol>
 */
public final class KeyRouter {

    /** Hold-to-ramp for TV volume (±): one IR increment per repeat, as VACA did. */
    public static final long VOLUME_REPEAT_GAP_MS = 200L;
    /**
     * Music and kiosk volume ramp far slower than the TV's. 5% every 200 ms is 25%/s; at 500 ms a
     * three-second hold moves the fader four steps instead of emptying it.
     */
    public static final long STEP_REPEAT_GAP_MS = 500L;
    public static final long REPEAT_GAP_MS = 250L;
    public static final long MUTE_GUARD_MS = 3000L;
    public static final long TV_MODE_GUARD_MS = 12000L;
    /**
     * How long after a power press the TV still reading off counts as "already starting". The IR
     * path here ends about 22 s after the press, VIDAA's under 8 s, so a press inside this window
     * cannot act: it is refused rather than silently dropped.
     */
    public static final long POWER_START_WINDOW_MS = 30000L;
    /** After a start, a second voice press is a stop even before the host publishes the state. */
    public static final long VOICE_START_GRACE_MS = 1200L;
    public static final long UNKNOWN_GAP_MS = 400L;

    private KeyRouter() {
    }

    public static RouteDecision route(KeyEvent event, RouterState state) {
        if (event == null || state == null) return RouteDecision.pass("pass");
        if (!state.enabled) {
            // Not subscribed in practice, so this decision is unreachable on the device; the test
            // asserts the rule so "disabled" can never become a silent drop if that changes.
            return RouteDecision.refused("refused-disabled", "plugin disabled");
        }
        String k = event.normalized();
        boolean repeat = event.repeat;
        long now = state.nowMs;

        if (state.voiceKeys != null && state.voiceKeys.contains(k)) {
            return routeVoice(repeat, state, now);
        }

        boolean tvOn = state.tvOn;
        boolean tvRouted = tvOn && state.tvOnRouting;

        // ---- volume -------------------------------------------------------
        if ("VOLUME_UP".equals(k) || "VOLUME_DOWN".equals(k)) {
            boolean up = "VOLUME_UP".equals(k);
            String dir = up ? "up" : "down";
            // Music playing owns the volume keys ("volume should control music").
            if (musicTakesKeys(state) && state.musicPlaying) {
                if (now - state.lastMusicVolumeAt < STEP_REPEAT_GAP_MS) {
                    return RouteDecision.throttled("music-volume-throttle");
                }
                state.lastMusicVolumeAt = now;
                return RouteDecision.act(RouteDecision.Channel.MUSIC_VOLUME, "music-volume-" + dir, dir, repeat);
            }
            if (!tvRouted) {
                if (!state.ksVolumeWhenIdle) return RouteDecision.pass("echo-volume");
                if (now - state.lastKsVolumeAt < STEP_REPEAT_GAP_MS) {
                    return RouteDecision.throttled("ks-volume-throttle");
                }
                state.lastKsVolumeAt = now;
                return RouteDecision.act(RouteDecision.Channel.KS_VOLUME, "ks-volume-" + dir, dir, repeat);
            }
            RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_VOLUME,
                dir, "tv-volume-" + dir, repeat);
            if (blocked != null) return blocked;
            if (repeat && now - state.lastVolumeAt < VOLUME_REPEAT_GAP_MS) {
                return RouteDecision.throttled("tv-volume-throttle");
            }
            state.lastVolumeAt = now;
            return RouteDecision.act(RouteDecision.Channel.TV_VOLUME, "tv-volume-" + dir, dir, repeat);
        }

        // ---- mute ---------------------------------------------------------
        if ("VOLUME_MUTE".equals(k) || "MUTE".equals(k)
            || ("UNKNOWN".equals(k) && event.scanCode == 145)) {
            if (repeat) return RouteDecision.ignored("mute-repeat");
            if (!tvRouted) return RouteDecision.pass("echo-mute");
            RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_MUTE,
                null, "tv-mute", repeat);
            if (blocked != null) return blocked;
            if (now - state.lastMuteAt < MUTE_GUARD_MS) {
                return RouteDecision.refused("tv-mute-guard", "muted under 3 s ago", repeat);
            }
            state.lastMuteAt = now;
            return RouteDecision.act(RouteDecision.Channel.TV_MUTE, "tv-mute");
        }

        // ---- channels -----------------------------------------------------
        if ("CHANNEL_UP".equals(k) || "CHANNEL_DOWN".equals(k)) {
            if (!tvRouted) return RouteDecision.pass("pass-channel");
            RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_CHANNEL,
                null, "tv-channel", repeat);
            if (blocked != null) return blocked;
            if (repeat && now - state.lastChannelAt < REPEAT_GAP_MS) {
                return RouteDecision.throttled("tv-channel-throttle");
            }
            state.lastChannelAt = now;
            String dir = "CHANNEL_UP".equals(k) ? "up" : "down";
            return RouteDecision.act(RouteDecision.Channel.TV_CHANNEL, "tv-channel-" + dir, dir, repeat);
        }

        // ---- d-pad --------------------------------------------------------
        if ("DPAD_UP".equals(k) || "DPAD_DOWN".equals(k)
            || "DPAD_LEFT".equals(k) || "DPAD_RIGHT".equals(k)) {
            String dir = dpadDir(k);
            // Left/right skip while music plays; up/down stay with the TV / Compass.
            if (musicTakesKeys(state) && state.musicPlaying
                && ("DPAD_LEFT".equals(k) || "DPAD_RIGHT".equals(k))) {
                if (repeat) return RouteDecision.ignored("music-skip-repeat");
                boolean next = "DPAD_RIGHT".equals(k);
                return RouteDecision.act(RouteDecision.Channel.MUSIC_SKIP,
                    next ? "music-next" : "music-previous", next ? "next" : "previous", repeat);
            }
            if (tvRouted) {
                RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_DPAD,
                    null, "tv-dpad-" + dir, repeat);
                if (blocked != null) return blocked;
                if (repeat && now - state.lastDpadAt < REPEAT_GAP_MS) {
                    return RouteDecision.throttled("tv-dpad-throttle");
                }
                state.lastDpadAt = now;
                if (isTvNavApp(state)) {
                    return RouteDecision.act(RouteDecision.Channel.TV_NAV, "tv-nav-" + dir, dir, repeat);
                }
                return RouteDecision.act(RouteDecision.Channel.TV_DPAD, "tv-dpad-" + dir, dir, repeat);
            }
            if (state.compassWhenTvOff && !tvOn) {
                if (repeat) return RouteDecision.ignored("compass-repeat");
                return RouteDecision.act(RouteDecision.Channel.COMPASS, "compass-" + dir, dir, repeat);
            }
            return RouteDecision.pass("pass-dpad");
        }

        // ---- OK -----------------------------------------------------------
        if ("DPAD_CENTER".equals(k) || "ENTER".equals(k) || "NUMPAD_ENTER".equals(k)
            || "BUTTON_SELECT".equals(k)) {
            if (repeat) return RouteDecision.ignored("ok-repeat");
            String intercom = routeIntercom(state);
            if ("answer".equals(intercom)) {
                return RouteDecision.act(RouteDecision.Channel.INTERCOM_ANSWER, "intercom-answer");
            }
            if ("hangup".equals(intercom)) {
                return RouteDecision.act(RouteDecision.Channel.INTERCOM_HANGUP, "intercom-hangup");
            }
            // Music playing -> OK pauses it. Paused music is resumed with the TV off, so a set that
            // is on keeps its own OK; a pause for the TV never strands the music.
            if (musicTakesKeys(state) && state.musicPlaying) {
                return RouteDecision.act(RouteDecision.Channel.MUSIC_PAUSE, "music-pause");
            }
            if (tvRouted) {
                RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_OK,
                    null, "tv-ok", repeat);
                if (blocked != null) return blocked;
                if (isTvNavApp(state)) {
                    return RouteDecision.act(RouteDecision.Channel.TV_NAV, "tv-nav-ok", "ok", false);
                }
                return RouteDecision.act(RouteDecision.Channel.TV_OK, "tv-ok");
            }
            if (state.compassWhenTvOff && !tvOn) {
                // TV off and a track is loaded but paused: OK resumes it.
                if (musicTakesKeys(state)) {
                    return RouteDecision.act(RouteDecision.Channel.MUSIC_PLAY, "music-play");
                }
                return RouteDecision.act(RouteDecision.Channel.COMPASS_CENTER, "compass-center");
            }
            return RouteDecision.pass("pass-ok");
        }

        // ---- back ---------------------------------------------------------
        if ("BACK".equals(k) || "ESCAPE".equals(k)) {
            if (tvRouted) {
                if (repeat) return RouteDecision.ignored("tv-back-repeat");
                RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_BACK,
                    null, "tv-back", repeat);
                if (blocked != null) return blocked;
                if (isTvNavApp(state)) {
                    // In-app nav (e.g. Plex): Hisense Back, not prev_channel.
                    return RouteDecision.act(RouteDecision.Channel.TV_NAV, "tv-nav-back", "back", false);
                }
                return RouteDecision.act(RouteDecision.Channel.TV_BACK, "tv-prev-channel");
            }
            return RouteDecision.pass("echo-back");
        }

        // ---- TV power -----------------------------------------------------
        if ("TV_POWER".equals(k) || "INSERT".equals(k)
            || ("UNKNOWN".equals(k) && event.scanCode == 427)
            || "STB_POWER".equals(k) || "AVR_POWER".equals(k)) {
            if (repeat) return RouteDecision.ignored("tv-mode-repeat");
            if (now - state.lastTvModeAt < TV_MODE_GUARD_MS) {
                return RouteDecision.refused("tv-mode-guard", "power pressed under 12 s ago", repeat);
            }
            if (!tvOn && now - state.lastTvModeAt < POWER_START_WINDOW_MS) {
                return RouteDecision.refused("tv-mode-starting", "the set is still starting", repeat);
            }
            // Deliberately not gated on the TV power entity: this is the key that must work while
            // the set's state is unknown, which is exactly the state it may be in.
            RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_MODE,
                null, "tv-mode", repeat);
            if (blocked != null) return blocked;
            state.lastTvModeAt = now;
            return RouteDecision.act(RouteDecision.Channel.TV_MODE, "tv-mode");
        }

        if ("BOOKMARK".equals(k)) {
            if (repeat) return RouteDecision.ignored("bookmark-repeat");
            RouteDecision blocked = tvPrerequisite(state, RouteDecision.Channel.TV_BOOKMARK,
                null, "tv-bookmark", repeat);
            if (blocked != null) return blocked;
            return RouteDecision.act(RouteDecision.Channel.TV_BOOKMARK, "tv-bookmark");
        }

        if ("HOME".equals(k) || "MOVE_HOME".equals(k)) {
            if (tvRouted) {
                RouteDecision blocked = tvPrerequisite(state,
                    RouteDecision.Channel.TV_UNKNOWN_KEY, null, "tv-home-as-unknown", repeat);
                if (blocked != null) return blocked;
                return RouteDecision.act(RouteDecision.Channel.TV_UNKNOWN_KEY,
                    "tv-home-as-unknown", null, event.code, repeat);
            }
            return RouteDecision.pass("pass-home");
        }

        if ("CALENDAR".equals(k) || "APP_SWITCH".equals(k) || "MENU".equals(k)
            || "INFO".equals(k) || "GUIDE".equals(k) || "PROG_RED".equals(k)
            || "PROG_GREEN".equals(k) || "PROG_YELLOW".equals(k) || "PROG_BLUE".equals(k)) {
            if (tvRouted) {
                RouteDecision blocked = tvPrerequisite(state,
                    RouteDecision.Channel.TV_UNKNOWN_KEY, null, "tv-unknown-" + k, repeat);
                if (blocked != null) return blocked;
                return RouteDecision.act(RouteDecision.Channel.TV_UNKNOWN_KEY,
                    "tv-unknown-" + k, null, event.code, repeat);
            }
            return RouteDecision.pass("pass-" + k);
        }

        // Other remote keys while TV on -> unknown_key webhook (VACA).
        if (tvRouted) {
            RouteDecision blocked = tvPrerequisite(state,
                RouteDecision.Channel.TV_UNKNOWN_KEY, null, "tv-unknown", repeat);
            if (blocked != null) return blocked;
            return RouteDecision.act(RouteDecision.Channel.TV_UNKNOWN_KEY, "tv-unknown", null,
                event.code, repeat);
        }
        return RouteDecision.pass("pass");
    }

    // ---- pieces -----------------------------------------------------------

    private static RouteDecision routeVoice(boolean repeat, RouterState state, long now) {
        // VACA parity with a cancel: while a turn runs the same key stops it (ks://voice/stop ->
        // voice_stop -> the stop word's path), so a mistaken command can be called off remotely.
        if (state.voiceToggleStop && voiceShouldStop(state, now)) {
            state.lastVoiceStartAt = 0;
            return RouteDecision.act(RouteDecision.Channel.VOICE_STOP, "voice-stop");
        }
        // Turn silence before wake (VACA TurnSilenceController): the TV is muted for the turn.
        boolean muted = state.tvOn && "on".equals(state.silenceState);
        String skip;
        if (!state.tvOn) skip = "skipped: TV off";
        else if ("on".equals(state.silenceState)) skip = "skipped";
        else skip = "skipped: switch " + state.silenceState;
        if (state.startVoiceDirectly) state.lastVoiceStartAt = now;
        return RouteDecision.voice(muted, skip, repeat);
    }

    /** A turn is running: listening, waiting on Home Assistant, or speaking. */
    public static boolean voiceBusy(String voiceState) {
        return "listening".equals(voiceState)
            || "processing".equals(voiceState)
            || "responding".equals(voiceState);
    }

    /** Busy, or a start issued so recently that the host has not published its state yet. */
    public static boolean voiceShouldStop(RouterState state, long now) {
        if (voiceBusy(state.voiceState)) return true;
        return state.lastVoiceStartAt > 0 && now - state.lastVoiceStartAt < VOICE_START_GRACE_MS;
    }

    /**
     * The music is loaded, so the remote may drive it. Deliberately not gated on who paused it: the
     * TV-on pause used to latch and left the music unreachable from the remote.
     */
    public static boolean musicTakesKeys(RouterState state) {
        return state.musicKeys && state.musicActive;
    }

    private static String routeIntercom(RouterState state) {
        if (!state.intercomOkRemap) return null;
        if ("ringing".equals(state.intercomState)) return "answer";
        if ("calling".equals(state.intercomState)
            || "in_call".equals(state.intercomState)
            || "broadcasting".equals(state.intercomState)
            || "listening".equals(state.intercomState)) {
            return "hangup";
        }
        return null;
    }

    /**
     * Prerequisites for a TV-bound press: can this press reach the set at all? Returns null when it
     * may proceed, or a refusal naming what is missing — a press that cannot act must say so, because
     * a silent or falsely-accepted press reads as "the remote is broken".
     *
     * Reachability is per channel, because the channels do not share a path: volume posts through
     * the volume webhook, everything else through the key webhook, and the Home Assistant event, the
     * declared triggers and an armed action setting are each a path of their own. Passing
     * {@code hasVolumeWebhook} as proof for the key channels (or the reverse) would let a press
     * through that then posts nothing — the silent press this gate exists to remove.
     *
     * Deliberately silent on repeats: a hold that cannot act must not thud once per repeat event.
     */
    private static RouteDecision tvPrerequisite(RouterState state, RouteDecision.Channel channel,
                                                String direction, String action, boolean repeat) {
        boolean webhook = channel == RouteDecision.Channel.TV_VOLUME
            ? state.hasVolumeWebhook
            : state.hasKeyWebhook;
        String setting = actionSetting(channel, direction);
        boolean armed = setting != null && state.armedActions.contains(setting);
        boolean canReach = webhook
            || state.postHaEvent
            || (state.fireTriggers && triggerFor(channel) != null)
            || armed;
        if (!canReach) {
            return RouteDecision.refused(action,
                "no webhook id, event, trigger or action setting to reach the TV", repeat);
        }
        return null;
    }

    /**
     * The action setting a channel runs, or null when it runs none. Per channel on purpose: an armed
     * Compass or voice action is not a way to reach the TV, and a {@code tvVolume} press needs the
     * action for its own direction.
     */
    static String actionSetting(RouteDecision.Channel channel, String direction) {
        switch (channel) {
            case TV_VOLUME: return "tvVolume" + capitalize(direction) + "Action";
            case TV_MUTE: return "tvMuteAction";
            case TV_OK: return "tvOkAction";
            case TV_BACK: return "tvPrevChannelAction";
            case TV_MODE: return "tvModeAction";
            default: return null; // TV_CHANNEL, TV_DPAD, TV_BOOKMARK, TV_UNKNOWN_KEY run no action
        }
    }

    /** The trigger a channel fires, or null when it fires none. */
    static String triggerFor(RouteDecision.Channel channel) {
        switch (channel) {
            case TV_VOLUME: return "tvVolume";
            case TV_MUTE: return "tvMute";
            case TV_DPAD: return "tvDpad";
            case TV_OK: return "tvOk";
            case TV_BACK: return "tvPrevChannel";
            case TV_MODE: return "tvMode";
            default: return null;
        }
    }

    /** TV on + active app matches tvNavApps (e.g. plex) -> Hisense IR arrows/OK/Back. */
    public static boolean isTvNavApp(RouterState state) {
        if (!state.tvNavRouting || state.activeApp == null) return false;
        return matchesNavApp(state.activeApp, state.tvNavApps);
    }

    /** The app match on its own, for readings that are published outside a press. */
    public static boolean matchesNavApp(String activeApp, String tvNavApps) {
        String st = activeApp == null ? "" : activeApp.toLowerCase(Locale.US);
        if (st.length() == 0
            || "unknown".equals(st)
            || "unavailable".equals(st)
            || "unset".equals(st)
            || "connecting".equals(st)
            || "none".equals(st)) {
            return false;
        }
        if (tvNavApps == null) return false;
        for (String part : tvNavApps.split(",")) {
            String app = part.trim().toLowerCase(Locale.US);
            if (app.length() > 0 && st.indexOf(app) >= 0) return true;
        }
        return false;
    }

    /** Trigger ids fired for a press, so the manifest cross-check can prove they are declared. */
    public static String namedTrigger(String key) {
        String k = normalize(key);
        if ("SEARCH".equals(k) || "VOICE_ASSIST".equals(k) || "ASSIST".equals(k)) return "voice";
        if ("VOLUME_MUTE".equals(k) || "MUTE".equals(k)) return "mute";
        // home trigger removed in 0.3.4 (20-cap); do not fire an undeclared id.
        if ("BACK".equals(k) || "ESCAPE".equals(k)) return "back";
        return null;
    }

    public static String dpadDir(String k) {
        if ("DPAD_UP".equals(k)) return "up";
        if ("DPAD_DOWN".equals(k)) return "down";
        if ("DPAD_LEFT".equals(k)) return "left";
        return "right";
    }

    public static String normalize(String key) {
        if (key == null) return "";
        String k = key.toUpperCase(Locale.US);
        if (k.startsWith("KEYCODE_")) k = k.substring("KEYCODE_".length());
        return k;
    }

    public static Set<String> parseKeys(String csv) {
        Set<String> out = new HashSet<String>();
        if (csv != null) {
            for (String part : csv.split(",")) {
                String key = normalize(part.trim());
                if (!key.isEmpty()) out.add(key);
            }
        }
        if (out.isEmpty()) {
            out.add("SEARCH");
            out.add("VOICE_ASSIST");
            out.add("ASSIST");
        }
        return out;
    }

    public static String capitalize(String s) {
        if (s == null || s.length() == 0) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
