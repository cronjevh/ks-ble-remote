// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

/**
 * The routing answer for one press: what to do, and enough detail for the effect layer to do it
 * without re-deciding anything.
 *
 * The {@link Kind} is what the press sounds like, and the three answers stay apart because the
 * viewer relies on them: {@code ACT}/{@code PASS} tick, {@code REFUSED} thuds, and
 * {@code THROTTLED}/{@code IGNORED} stay silent (a hold must not rattle, and a repeat carries no
 * new instruction).
 *
 * {@code action} is the label published in the Last key action reading and written to the log, so
 * the same strings keep appearing in the device's history after this refactor: {@code music-pause},
 * {@code tv-volume-up}, {@code ks-volume-down}, {@code tv-mode-guard} and so on.
 */
public final class RouteDecision {

    public enum Kind {
        /** Do it. */
        ACT,
        /** Nothing for the plugin to do; the press belongs to Kiosk Satellite or the device. */
        PASS,
        /** Received and refused: a guard, a hold on a key that never repeats, or a missing prerequisite. */
        REFUSED,
        /** A hold repeat dropped by a rate limit. Silent on purpose. */
        THROTTLED,
        /** A repeat of a key that does not repeat. Silent on purpose. */
        IGNORED
    }

    /** Which effect layer owns the press. */
    public enum Channel {
        NONE,
        VOICE_START,
        VOICE_STOP,
        MUSIC_VOLUME,
        MUSIC_PAUSE,
        MUSIC_PLAY,
        MUSIC_SKIP,
        KS_VOLUME,
        TV_VOLUME,
        TV_MUTE,
        TV_CHANNEL,
        TV_DPAD,
        TV_NAV,
        TV_OK,
        TV_BACK,
        TV_MODE,
        TV_BOOKMARK,
        TV_UNKNOWN_KEY,
        COMPASS,
        COMPASS_CENTER,
        INTERCOM_ANSWER,
        INTERCOM_HANGUP
    }

    public final Kind kind;
    public final Channel channel;
    /** Label for the reading and the log, matching the pre-refactor action strings. */
    public final String action;
    /** up | down | left | right | next | previous | ok | back, or null. */
    public final String direction;
    /** Key code, for the unknown_key webhook. */
    public final int code;
    /** A hold's repeat event: it may act, but it gets no sound. */
    public final boolean repeat;
    /** The voice turn asked for the TV to be muted for the turn (VOICE_START only). */
    public final boolean muteForTurn;
    /** For a refusal: why, in words the reading can carry. */
    public final String reason;

    private RouteDecision(Kind kind, Channel channel, String action, String direction, int code,
                          boolean repeat, boolean muteForTurn, String reason) {
        this.kind = kind;
        this.channel = channel;
        this.action = action;
        this.direction = direction;
        this.code = code;
        this.repeat = repeat;
        this.muteForTurn = muteForTurn;
        this.reason = reason;
    }

    static RouteDecision act(Channel channel, String action) {
        return new RouteDecision(Kind.ACT, channel, action, null, -1, false, false, null);
    }

    static RouteDecision act(Channel channel, String action, String direction, boolean repeat) {
        return new RouteDecision(Kind.ACT, channel, action, direction, -1, repeat, false, null);
    }

    static RouteDecision act(Channel channel, String action, String direction, int code, boolean repeat) {
        return new RouteDecision(Kind.ACT, channel, action, direction, code, repeat, false, null);
    }

    /** The voice key: whether the turn-silence script should be asked, and why not when it should not. */
    static RouteDecision voice(boolean muteForTurn, String skipReason, boolean repeat) {
        // reason carries the skip note, so the reading and the log can both say why the set was
        // left alone ("skipped: TV off") instead of leaving a silent gap next to the voice key.
        return new RouteDecision(Kind.ACT, Channel.VOICE_START,
            muteForTurn ? "voice+turn-mute" : "voice", null, -1, repeat, muteForTurn, skipReason);
    }

    static RouteDecision pass(String action) {
        return new RouteDecision(Kind.PASS, Channel.NONE, action, null, -1, false, false, null);
    }

    static RouteDecision refused(String action, String reason) {
        return refused(action, reason, false);
    }

    /** A refusal on a hold's repeat still says REFUSED, but it must not thud or log per event. */
    static RouteDecision refused(String action, String reason, boolean repeat) {
        return new RouteDecision(Kind.REFUSED, Channel.NONE, action, null, -1, repeat, false, reason);
    }

    static RouteDecision throttled(String action) {
        return new RouteDecision(Kind.THROTTLED, Channel.NONE, action, null, -1, true, false, null);
    }

    static RouteDecision ignored(String action) {
        return new RouteDecision(Kind.IGNORED, Channel.NONE, action, null, -1, true, false, null);
    }

    /** True when the press should tick: it acted, or it was handed to something that will. */
    public boolean accepted() {
        return !repeat && (kind == Kind.ACT || kind == Kind.PASS);
    }

    /** True when the press should thud: it arrived and was refused. */
    public boolean rejected() {
        return !repeat && kind == Kind.REFUSED;
    }

    /** A hold repeat, or a press dropped by a rate limit: no reading churn, no log line. */
    public boolean quiet() {
        return kind == Kind.THROTTLED || kind == Kind.IGNORED;
    }

    @Override
    public String toString() {
        return kind + " " + channel + " " + action + (direction == null ? "" : " " + direction)
            + (reason == null ? "" : " (" + reason + ")");
    }
}
