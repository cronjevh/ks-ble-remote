// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The voice key's turn mute: the Home Assistant script owns the guards, the plugin only decides
 * whether to ask.
 *
 * Why the script and not the webhook: a webhook id that drifts from Home Assistant answers 404 into
 * a void, and a plugin's saved secrets are readable by no admin command, so the failure had no
 * observable trace anywhere. The script answers with its result, and the webhook is the fallback
 * only when the call itself fails.
 */
class TurnMuteTest {

    @Test
    @DisplayName("turn mute calls script.ks_tv_turn_mute and reports it, without posting a webhook")
    void turn_mute_calls_the_script_first() {
        Fixture f = new Fixture();
        f.start();

        f.plugin.execute("testTurnMute", FakePluginHost.map());

        Map<String, Object> call = f.host.serviceCall("script", "ks_tv_turn_mute");
        assertNotNull(call, "no script call: " + f.host.haMessages());
        assertTrue(f.sensor("turn_gate").indexOf("turn mute ok") >= 0, f.sensor("turn_gate"));
        assertTrue(f.host.events("vaca_tv_remote").isEmpty(),
            "a successful script call needs no webhook event: " + f.host.events("vaca_tv_remote"));
    }

    @Test
    @DisplayName("turn mute falls back to the turn webhook only when the script call fails")
    void turn_mute_falls_back_to_the_webhook_when_the_script_fails() {
        Fixture f = new Fixture();
        f.host.serviceCallsOk = false;
        // A turn webhook is configured: the fallback exists, and with no Home Assistant URL the
        // post refuses locally, so the attempt is visible without leaving the test host.
        f.start("turnWebhookId", "test-turn-webhook");

        f.plugin.execute("testTurnMute", FakePluginHost.map());

        assertNotNull(f.host.serviceCall("script", "ks_tv_turn_mute"), "the script was still tried first");
        assertTrue(f.sensor("turn_gate").indexOf("webhook mute") >= 0,
            "the fallback is named in the reading: " + f.sensor("turn_gate"));
        List<Map<String, Object>> events = f.host.events("vaca_tv_remote");
        assertTrue(!events.isEmpty(), "the fallback fired the turn event");
        Map<String, Object> data = dataOf(events.get(0));
        assertEquals("mute", data.get("type"));
    }

    @Test
    @DisplayName("turn unmute happens only with the silence switch on and the TV on")
    void turn_unmute_needs_the_switch_on_and_the_tv_on() {
        Fixture withSwitch = new Fixture();
        withSwitch.start();
        withSwitch.tvComesOn();
        withSwitch.silenceSwitchOn();
        withSwitch.voiceState("processing");
        withSwitch.voiceState("idle");
        assertNotNull(withSwitch.host.serviceCall("script", "ks_tv_turn_unmute"),
            "switch on + TV on must unmute at the end of the turn");

        Fixture withoutSwitch = new Fixture();
        withoutSwitch.start();
        withoutSwitch.tvComesOn();
        withoutSwitch.voiceState("processing");
        withoutSwitch.voiceState("idle");
        assertNull(withoutSwitch.host.serviceCall("script", "ks_tv_turn_unmute"),
            "switch off: nothing was muted, so nothing may be unmuted");

        Fixture tvOff = new Fixture();
        tvOff.start();
        tvOff.silenceSwitchOn();
        tvOff.voiceState("processing");
        tvOff.voiceState("idle");
        assertNull(tvOff.host.serviceCall("script", "ks_tv_turn_unmute"),
            "TV off: the script's own guards own this, and the plugin must not ask");
    }

    @Test
    @DisplayName("the voice key asks for the turn mute when the silence switch is on")
    void the_voice_key_asks_for_the_turn_mute() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();
        f.silenceSwitchOn();

        f.press("SEARCH");

        assertNotNull(f.host.serviceCall("script", "ks_tv_turn_mute"),
            "voice key did not mute: " + f.host.haMessages());
        assertTrue(!f.host.calls("openKioskLink").isEmpty(), "the turn was started");
        assertEquals("voice+turn-mute", f.sensor("last_action"));
    }

    @Test
    @DisplayName("the voice key leaves the set alone when the switch is off, and says so")
    void the_voice_key_skips_the_mute_when_the_switch_is_off() {
        Fixture f = new Fixture();
        f.start();
        f.tvComesOn();

        f.press("SEARCH");

        assertNull(f.host.serviceCall("script", "ks_tv_turn_mute"), "the switch is off");
        assertTrue(f.sensor("turn_gate").indexOf("skipped") >= 0, f.sensor("turn_gate"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> dataOf(Map<String, Object> event) {
        Object data = event.get("event_data");
        return data instanceof Map ? (Map<String, Object>) data : FakePluginHost.map();
    }
}
