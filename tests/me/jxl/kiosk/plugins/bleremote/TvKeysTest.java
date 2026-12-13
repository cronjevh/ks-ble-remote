// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The TV half of the remote, graded as commands rather than as decisions.
 *
 * The decision layer is covered by {@link KeyRoutingTest}; this file answers the other question —
 * when the router says "TV volume up", does the plugin actually fire the trigger, run the action and
 * post the key webhook with the VACA payload? Nothing in the suite did, which meant the whole
 * "TV on → key webhook" contract was checked only against the manifest.
 *
 * Home Assistant has no URL in this fixture, so a webhook post refuses locally; the attempt is
 * visible as "HA URL unknown" in the log, which is enough to prove the path was taken.
 */
class TvKeysTest {

    @Test
    @DisplayName("a TV volume press fires the trigger, runs the action and posts the VACA volume payload")
    void a_tv_volume_press_fires_trigger_action_and_event() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();
        f.settle();

        f.press("VOLUME_DOWN");

        assertTrue(f.host.triggers().contains("tvVolumeDown"), f.host.triggers().toString());
        assertTrue(f.host.actions().contains("tvVolumeDownAction"), f.host.actions().toString());
        Map<String, Object> data = eventData(f, "volume");
        assertNotNull(data, "no volume event: " + f.host.events("vaca_tv_remote"));
        assertEquals("down", data.get("direction"));
        assertEquals("volume", data.get("channel"));
        assertEquals("tv-volume-down", f.sensor("last_action"));
        assertTrue(f.host.logsContaining("HA URL unknown").size() >= 1,
            "the webhook path was entered and refused locally: " + f.host.logs());
    }

    @Test
    @DisplayName("a mute press posts the mute key payload and runs its trigger and action")
    void a_mute_press_posts_the_mute_key() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();
        f.settle();

        f.press("VOLUME_MUTE");

        Map<String, Object> data = eventData(f, "mute");
        assertNotNull(data, "no mute event: " + f.host.events("vaca_tv_remote"));
        assertTrue(f.host.triggers().contains("tvMute"), f.host.triggers().toString());
        assertTrue(f.host.actions().contains("tvMuteAction"), f.host.actions().toString());
        assertEquals("tv-mute", f.sensor("last_action"));
    }

    @Test
    @DisplayName("channel up and Back post the channel and prev_channel key payloads")
    void channel_and_back_post_their_key_payloads() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();
        f.settle();

        f.press("CHANNEL_UP");
        Map<String, Object> channel = eventData(f, "channel");
        assertNotNull(channel, "no channel event: " + f.host.events("vaca_tv_remote"));
        assertEquals("up", channel.get("direction"));

        f.press("BACK");
        Map<String, Object> back = eventData(f, "prev_channel");
        assertNotNull(back, "no prev_channel event: " + f.host.events("vaca_tv_remote"));
        assertTrue(f.host.triggers().contains("tvPrevChannel"), f.host.triggers().toString());
        assertEquals("tv-prev-channel", f.sensor("last_action"));
    }

    @Test
    @DisplayName("a key the manifest does not name reaches HA as unknown_key with its code")
    void an_unmapped_key_reports_unknown_key_with_its_code() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();
        f.settle();

        f.plugin.onEvent("ks.device.key", FakePluginHost.map(
            "action", "down", "key", "MENU", "code", Integer.valueOf(82),
            "scanCode", Integer.valueOf(-1), "repeat", Integer.valueOf(0)));

        Map<String, Object> data = eventData(f, "unknown_key");
        assertNotNull(data, "no unknown_key event: " + f.host.events("vaca_tv_remote"));
        assertEquals(Integer.valueOf(82), data.get("code"));
    }

    @Test
    @DisplayName("a d-pad press with the set off reaches the Compass trigger and action")
    void dpad_with_the_set_off_reaches_the_compass() {
        Fixture f = new Fixture();
        f.start();
        f.settle();

        f.press("DPAD_LEFT");

        assertTrue(f.host.triggers().contains("dpadLeft"), f.host.triggers().toString());
        assertTrue(f.host.actions().contains("dpadLeftAction"), f.host.actions().toString());
        assertEquals("compass-left", f.sensor("last_action"));
    }

    @Test
    @DisplayName("OK during an intercom call hangs up through the trigger and the ESPHome service")
    void ok_during_an_intercom_call_hangs_up() {
        Fixture f = new Fixture();
        f.intercomState = "in_call";
        f.start("esphomeNode", "kiosk-satellite");
        f.settle();

        f.press("DPAD_CENTER");

        assertTrue(f.host.triggers().contains("intercomHangup"), f.host.triggers().toString());
        assertTrue(f.host.actions().contains("intercomHangupAction"), f.host.actions().toString());
        assertNotNull(f.host.serviceCall("esphome", "kiosk_satellite_intercom_hangup"),
            "no esphome hangup call: " + f.host.haMessages());
        assertEquals("intercom-hangup", f.sensor("last_action"));
    }

    @Test
    @DisplayName("fireTriggers off stops the TV triggers too, and the webhook still carries the press")
    void fire_triggers_off_stops_tv_triggers_too() {
        Fixture f = new Fixture();
        f.start("fireTriggers", Boolean.FALSE);
        f.tvComesOn();
        f.settle();

        f.press("VOLUME_DOWN");

        // The Compass path honoured this setting and the TV path did not, so one switch meant two
        // things depending on where a press landed. A trigger is the user's to switch off.
        assertTrue(f.host.triggers().isEmpty(), "no trigger with the setting off: " + f.host.triggers());
        assertTrue(f.host.logsContaining("HA URL unknown").size() >= 1,
            "the webhook path was still taken: " + f.host.logs());
        assertEquals("tv-volume-down", f.sensor("last_action"));
    }

    @Test
    @DisplayName("a press with no route to the TV reaches nothing and says so in the log")
    void a_press_with_no_route_reaches_nothing() {
        Fixture f = new Fixture();
        f.start("keyWebhookId", "", "volumeWebhookId", "", "postHaEvent", Boolean.FALSE,
                "fireTriggers", Boolean.FALSE);
        f.tvComesOn();
        f.settle();

        f.press("VOLUME_UP");

        assertTrue(f.host.triggers().isEmpty(), f.host.triggers().toString());
        assertTrue(f.host.events("vaca_tv_remote").isEmpty(), f.host.events("vaca_tv_remote").toString());
        assertFalse(f.host.logsContaining("no webhook id").isEmpty(), f.host.logs().toString());
        assertEquals("tv-volume-up", f.sensor("last_action"), "the label still says what was refused");
    }

    @SuppressWarnings("unchecked")
    /**
     * The event whose `type` (or, for the volume channel, whose `channel`) is {@code kind}. VACA's
     * volume payload carries a channel and a direction and no type, so both keys are matched.
     */
    private static Map<String, Object> eventData(Fixture f, String kind) {
        for (Map<String, Object> message : f.host.events("vaca_tv_remote")) {
            Object data = message.get("event_data");
            if (!(data instanceof Map)) continue;
            Map<String, Object> map = (Map<String, Object>) data;
            if (kind.equals(map.get("type")) || kind.equals(map.get("channel"))) return map;
        }
        return null;
    }
}
