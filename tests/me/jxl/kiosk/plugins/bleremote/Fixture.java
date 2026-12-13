// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.util.LinkedHashMap;
import java.util.Map;

import me.jxl.kiosk.plugins.PluginHost;

/**
 * A started plugin wired to {@link FakePluginHost}, with the device state a test can move.
 *
 * The fixture answers the host commands the plugin polls (`getHaEntityState`, `getNowPlaying`,
 * `getVolume`, `getVoiceState`, `getIntercomState`) from plain fields, so "the TV came on" is one
 * assignment and "Music Assistant caught up with the pause" is one flag. Home Assistant has no
 * URL here, so a webhook post refuses instead of leaving the test host — what the plugin *would*
 * have posted is visible in {@link FakePluginHost#allCalls()} and nothing goes on the wire.
 */
final class Fixture {

    static final String TV = "binary_sensor.example_tv_on";
    static final String SILENCE = "input_boolean.example_turn_silence";

    final FakePluginHost host = new FakePluginHost();
    final BleTvRemotePlugin plugin = new BleTvRemotePlugin();

    /** Canned device state. Move these, then push the event, exactly as Kiosk Satellite would. */
    volatile String tvState = "off";
    volatile String silenceState = "off";
    volatile String voiceState = "idle";
    volatile String intercomState = "idle";
    volatile boolean musicActive;
    volatile boolean musicPlaying;
    /** Shown player's volume; null models "the host did not tell us". */
    volatile Integer musicVolume;
    volatile Integer masterVolume;
    /** The first getNowPlaying answers without a volume, so a test can prove the read-back. */
    volatile boolean firstNowPlayingHasNoVolume;
    /**
     * A provider that keeps reporting "playing" after the pause, which is what Music Assistant did
     * for ~2.4 s and what once made a working pause read as a failure.
     */
    volatile boolean providerNeverCatchesUp;
    volatile boolean sendspinControlOk = true;

    private int nowPlayingCalls;

    Fixture() {
        host.reply("getHaEntityState", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                String entity = call.arg("entityId");
                String state = SILENCE.equals(entity) ? silenceState : tvState;
                return FakePluginHost.Answer.ok(FakePluginHost.map("status", "available", "state", state));
            }
        });
        host.reply("getNowPlaying", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                nowPlayingCalls++;
                boolean playing = musicPlaying;
                Object volume = musicVolume;
                if (firstNowPlayingHasNoVolume && nowPlayingCalls == 1) volume = null;
                if (providerNeverCatchesUp) playing = true;
                else if (!host.calls("sendspinControl").isEmpty()) playing = false;
                return FakePluginHost.Answer.ok(FakePluginHost.map(
                    "active", Boolean.valueOf(musicActive),
                    "playing", Boolean.valueOf(playing),
                    "volume", volume,
                    "title", "Test track"));
            }
        });
        host.reply("getVolume", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                return FakePluginHost.Answer.ok(masterVolume);
            }
        });
        host.reply("getVoiceState", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                return FakePluginHost.Answer.ok(FakePluginHost.map("state", voiceState));
            }
        });
        host.reply("getIntercomState", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                return FakePluginHost.Answer.ok(FakePluginHost.map("state", intercomState));
            }
        });
        host.reply("getDashboardState", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                // No URL: the plugin must refuse to post rather than reach for a real Home Assistant.
                return FakePluginHost.Answer.ok(FakePluginHost.map("view", "overview"));
            }
        });
        host.reply("sendspinControl", new FakePluginHost.Reply() {
            @Override public FakePluginHost.Answer answer(FakePluginHost.Call call) {
                return sendspinControlOk
                    ? FakePluginHost.Answer.ok(Boolean.TRUE)
                    : FakePluginHost.Answer.fail("500: sendspin refused");
            }
        });
        host.replyData("setPlayerVolume", Boolean.TRUE);
        host.replyData("setVolume", Boolean.TRUE);
        host.replyData("openKioskLink", Boolean.TRUE);
    }

    /** The settings a test starts the plugin with: everything declared, secrets empty. */
    static Map<String, Object> settings(Object... overrides) {
        Map<String, Object> s = new LinkedHashMap<String, Object>();
        s.put("enabled", Boolean.TRUE);
        s.put("tvPowerEntity", TV);
        s.put("silenceEntity", SILENCE);
        s.put("activeAppEntity", "");
        s.put("tvOnRouting", Boolean.TRUE);
        s.put("compassWhenTvOff", Boolean.TRUE);
        s.put("discoverWebhooks", Boolean.FALSE);
        s.put("postHaEvent", Boolean.TRUE);
        s.put("fireTriggers", Boolean.TRUE);
        s.put("musicPauseOnTvOn", Boolean.TRUE);
        s.put("musicKeys", Boolean.TRUE);
        s.put("ksVolumeWhenIdle", Boolean.TRUE);
        s.put("musicVolumeStep", 5);
        s.put("ksVolumeStep", 5);
        s.put("turnMuteScript", "script.ks_tv_turn_mute");
        s.put("turnUnmuteScript", "script.ks_tv_turn_unmute");
        // A turn webhook would be posted into a Home Assistant that does not exist here.
        s.put("turnWebhookId", "");
        // The key/volume webhooks are declared set so the TV route has a path; with no Home
        // Assistant URL the post refuses locally and the attempt stays visible in allCalls().
        s.put("keyWebhookId", "test-key-webhook");
        s.put("volumeWebhookId", "test-volume-webhook");
        for (int i = 0; i + 1 < overrides.length; i += 2) {
            s.put(String.valueOf(overrides[i]), overrides[i + 1]);
        }
        return s;
    }

    Fixture start(Object... overrides) {
        plugin.start(host, settings(overrides));
        return this;
    }

    // ---- device state changes, pushed as the host pushes them -------------

    void tvComesOn() {
        tvState = "on";
        plugin.onEvent("ks.ha.entity." + TV, FakePluginHost.map("status", "available", "state", "on"));
    }

    void silenceSwitchOn() {
        silenceState = "on";
        plugin.onEvent("ks.ha.entity." + SILENCE, FakePluginHost.map("status", "available", "state", "on"));
    }

    void musicPlays() {
        musicActive = true;
        musicPlaying = true;
        pushNowPlaying(true);
    }

    /** A track that is loaded and playing, with the player not reporting its level. */
    void musicPlaysWithoutVolume() {
        musicActive = true;
        musicPlaying = true;
        plugin.onEvent("ks.player.state", FakePluginHost.map(
            "active", Boolean.TRUE, "playing", Boolean.TRUE, "volume", null, "title", "Test track"));
    }

    /** Push the TV power entity's current state as an event (an "on" that is not an edge). */
    void tvStateEvent(String state) {
        tvState = state;
        plugin.onEvent("ks.ha.entity." + TV, FakePluginHost.map("status", "available", "state", state));
    }

    void silenceSwitchEvent(String state) {
        silenceState = state;
        plugin.onEvent("ks.ha.entity." + SILENCE, FakePluginHost.map("status", "available", "state", state));
    }

    void musicPaused() {
        musicActive = true;
        musicPlaying = false;
        pushNowPlaying(false);
    }

    void pushNowPlaying(boolean playing) {
        plugin.onEvent("ks.player.state", FakePluginHost.map(
            "active", Boolean.valueOf(musicActive),
            "playing", Boolean.valueOf(playing),
            "volume", musicVolume,
            "title", "Test track"));
    }

    void voiceState(String state) {
        voiceState = state;
        plugin.onEvent("ks.voice.state", FakePluginHost.map("state", state));
    }

    /** One press, as the host delivers it. */
    void press(String key) {
        plugin.onEvent("ks.device.key", FakePluginHost.map(
            "action", "down", "key", key, "code", Integer.valueOf(-1),
            "scanCode", Integer.valueOf(-1), "repeat", Integer.valueOf(0)));
    }

    /** One press of a held key. */
    void pressRepeat(String key) {
        plugin.onEvent("ks.device.key", FakePluginHost.map(
            "action", "down", "key", key, "code", Integer.valueOf(-1),
            "scanCode", Integer.valueOf(-1), "repeat", Integer.valueOf(1)));
    }

    /**
     * Wait past the plugin's reading-publish gap (200 ms). Readings are coalesced, so a press in the
     * first moments after start would not repaint them; tests that assert a reading wait here first.
     */
    void settle() {
        try {
            Thread.sleep(260);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** How many times the plugin has asked the player for its state. */
    int nowPlayingCalls() {
        return nowPlayingCalls;
    }

    String sensor(String key) {
        return host.sensor(key);
    }

    /** Wait for a reading to say something, and fail with the readings when it never does. */
    String awaitSensor(String key, String needle, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String last = null;
        while (System.currentTimeMillis() < deadline) {
            last = host.sensor(key);
            if (last != null && last.indexOf(needle) >= 0) return last;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("reading " + key + " never said \"" + needle + "\" within "
            + timeoutMs + " ms; last was: " + last + "\nreadings: " + host.sensors()
            + "\nlog: " + host.logs());
    }
}
