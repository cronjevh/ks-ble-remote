// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.util.Collections;
import java.util.Set;

/**
 * Everything {@link KeyRouter} is allowed to know, and nothing it could call.
 *
 * A snapshot of the plugin's own fields: booleans and strings the routing rules read, plus the
 * clock and the guard timestamps they compare against. No Android imports, no {@code PluginHost},
 * no I/O — a test fills it in and calls {@link KeyRouter#route}.
 *
 * {@code nowMs} is passed in rather than read, so a hold can be compressed into microseconds in a
 * test and replayed at real speed on the device.
 */
public final class RouterState {
    // ---- whether the plugin is doing anything at all ----
    public boolean enabled = true;

    // ---- the TV ----
    public boolean tvOn;
    public boolean tvOnRouting = true;
    public boolean compassWhenTvOff = true;
    public boolean tvNavRouting = true;
    public String activeApp = "";
    public String tvNavApps = "plex";

    // ---- the music player ----
    public boolean musicKeys = true;
    public boolean musicActive;
    public boolean musicPlaying;

    // ---- the kiosk's own volume ----
    public boolean ksVolumeWhenIdle = true;

    // ---- voice ----
    public Set<String> voiceKeys;
    public String voiceState = "unknown";
    public boolean voiceToggleStop = true;
    public boolean startVoiceDirectly = true;
    public String silenceState = "unknown";

    // ---- intercom ----
    public String intercomState = "idle";
    public boolean intercomOkRemap = true;

    // ---- what the effect layer could reach if asked ----
    public boolean hasVolumeWebhook;
    public boolean hasKeyWebhook;
    public boolean postHaEvent;
    public boolean fireTriggers;
    /**
     * Ids of the action settings that actually hold something, such as {@code tvMuteAction}. The
     * router asks per channel, because an armed Compass or voice action is not a way to reach the TV.
     */
    public Set<String> armedActions = Collections.emptySet();

    // ---- clock and guard timestamps (route() advances them) ----
    public long nowMs;
    public long lastVoiceStartAt;
    public long lastVolumeAt;
    public long lastMuteAt;
    public long lastChannelAt;
    public long lastDpadAt;
    public long lastTvModeAt;
    public long lastMusicVolumeAt;
    public long lastKsVolumeAt;
}
