// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * TV BLE remote (HID 0x1d5a:0xc580 class) for stock Kiosk Satellite.
 *
 * Mirrors VACA {@code TvVolumeRouter} / {@code MainActivity.dispatchKeyEvent}:
 * <ul>
 *   <li>SEARCH → ks://voice (always)</li>
 *   <li>TV on → volume/key webhooks (and HA fire_event + triggers)</li>
 *   <li>TV off → Compass absolute jumps for d-pad; Echo volume/mute fall through</li>
 * </ul>
 * Keys are observational: pair <b>Disable volume buttons</b> in Kiosk Mode so
 * volume does not also move the Echo while the TV is on.
 */
public final class BleTvRemotePlugin implements KioskPlugin {
    private static final String DEFAULT_VOICE_KEYS = "SEARCH,VOICE_ASSIST,ASSIST";
    private static final String DEFAULT_TV_POWER = "";
    private static final String DEFAULT_SILENCE = "";
    private static final String DEFAULT_ACTIVE_APP = "";
    private static final String DEFAULT_TV_NAV_APPS = "plex";
    private static final String DEFAULT_TV_NAV_DEVICE = "hisense_tv";
    private static final String HA_EVENT = "vaca_tv_remote";
    /** Hold-to-ramp for volume (±); channel/dpad keep {@link #REPEAT_GAP_MS}. */
    private static final long VOLUME_REPEAT_GAP_MS = 200L;
    private static final long REPEAT_GAP_MS = 250L;
    private static final long MUTE_GUARD_MS = 3000L;
    private static final long TV_MODE_GUARD_MS = 12000L;
    private static final long UNKNOWN_GAP_MS = 400L;
    /** KS allows ≤64 entity publishes/sec; HID hold repeats can be far faster. */
    private static final long PUBLISH_GAP_MS = 200L;

    private PluginHost host;
    private boolean enabled;
    private boolean startVoiceDirectly = true;
    private boolean fireTriggers = true;
    private boolean showLastKey = true;
    private boolean statusTile;
    private boolean compassWhenTvOff = true;
    private boolean tvOnRouting = true;
    private boolean postHaEvent = true;
    private boolean discoverWebhooks = true;
    private String tvPowerEntity = DEFAULT_TV_POWER;
    private String silenceEntity = DEFAULT_SILENCE;
    private String activeAppEntity = DEFAULT_ACTIVE_APP;
    private String tvNavApps = DEFAULT_TV_NAV_APPS;
    private String tvNavDevice = DEFAULT_TV_NAV_DEVICE;
    private boolean tvNavRouting = true;
    private String subscribedPower = "";
    private String subscribedSilence = "";
    private String subscribedActiveApp = "";
    private String tvPowerState = "unknown";
    private String silenceState = "unknown";
    private String activeAppState = "unknown";
    private String haBaseUrl = "";
    private String volumeWebhookId = "";
    private String keyWebhookId = "";
    private String turnWebhookId = "";
    private String audioWebhookId = "";
    private Set<String> voiceKeys = parseKeys(DEFAULT_VOICE_KEYS);
    private int presses;
    private String lastKeyLabel = "none";
    private String lastAction = "none";
    private long lastVolumeAt;
    private long lastMuteAt;
    private long lastChannelAt;
    private long lastDpadAt;
    private long lastTvModeAt;
    private long lastPublishAt;
    private final Map<String, String> lastPublished = new HashMap<String, String>();
    private final Map<String, Long> lastUnknownAt = new HashMap<String, Long>();
    private boolean discovering;
    private boolean intercomOkRemap = true;
    private boolean intercomEsphome = true;
    private String esphomeNode = "";
    private String intercomState = "idle";
    private String intercomKiosk = "";
    private boolean intercomDnd;

    @Override
    public synchronized void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        configure(settings);
        refreshHaBase();
        if (discoverWebhooks) maybeDiscoverWebhooks();
        refreshIntercomState();
        maybeDiscoverEsphomeNode();
        host.log("BLE TV Remote started (VACA-compatible routing + intercom OK)");
        host.status(statusLine(), false);
    }

    @Override
    public synchronized void configure(Map<String, Object> settings) {
        if (host == null || settings == null) return;
        enabled = !Boolean.FALSE.equals(settings.get("enabled"));
        startVoiceDirectly = !Boolean.FALSE.equals(settings.get("startVoiceDirectly"));
        fireTriggers = !Boolean.FALSE.equals(settings.get("fireTriggers"));
        showLastKey = !Boolean.FALSE.equals(settings.get("showLastKey"));
        statusTile = Boolean.TRUE.equals(settings.get("statusTile"));
        compassWhenTvOff = !Boolean.FALSE.equals(settings.get("compassWhenTvOff"));
        tvOnRouting = !Boolean.FALSE.equals(settings.get("tvOnRouting"));
        postHaEvent = !Boolean.FALSE.equals(settings.get("postHaEvent"));
        discoverWebhooks = !Boolean.FALSE.equals(settings.get("discoverWebhooks"));
        intercomOkRemap = !Boolean.FALSE.equals(settings.get("intercomOkRemap"));
        intercomEsphome = !Boolean.FALSE.equals(settings.get("intercomEsphome"));
        esphomeNode = str(settings.get("esphomeNode"), "").trim();
        voiceKeys = parseKeys(str(settings.get("voiceKeys"), DEFAULT_VOICE_KEYS));
        volumeWebhookId = secret(settings.get("volumeWebhookId"));
        keyWebhookId = secret(settings.get("keyWebhookId"));
        turnWebhookId = secret(settings.get("turnWebhookId"));
        audioWebhookId = secret(settings.get("audioWebhookId"));
        String nextPower = str(settings.get("tvPowerEntity"), DEFAULT_TV_POWER).trim();
        String nextSilence = str(settings.get("silenceEntity"), DEFAULT_SILENCE).trim();
        String nextActiveApp = str(settings.get("activeAppEntity"), DEFAULT_ACTIVE_APP).trim();
        tvNavApps = str(settings.get("tvNavApps"), DEFAULT_TV_NAV_APPS).trim();
        if (tvNavApps.length() == 0) tvNavApps = DEFAULT_TV_NAV_APPS;
        tvNavDevice = str(settings.get("tvNavDevice"), DEFAULT_TV_NAV_DEVICE).trim();
        if (tvNavDevice.length() == 0) tvNavDevice = DEFAULT_TV_NAV_DEVICE;
        tvNavRouting = !Boolean.FALSE.equals(settings.get("tvNavRouting"));

        if (enabled) {
            host.subscribe("device.key");
            host.subscribe("voice.state");
            try { host.subscribe("intercom.state"); } catch (RuntimeException e) {
                host.log("intercom.state: " + e.getMessage());
            }
            if (nextPower.length() > 0) subscribeEntity(nextPower, true);
            else {
                if (subscribedPower.length() > 0) {
                    try { host.unsubscribe("ha.entity." + subscribedPower); } catch (RuntimeException ignored) {}
                }
                tvPowerEntity = "";
                subscribedPower = "";
                tvPowerState = "unset";
            }
            if (nextSilence.length() > 0) subscribeEntity(nextSilence, false);
            else {
                if (subscribedSilence.length() > 0) {
                    try { host.unsubscribe("ha.entity." + subscribedSilence); } catch (RuntimeException ignored) {}
                }
                silenceEntity = "";
                subscribedSilence = "";
                silenceState = "unset";
            }
            if (nextActiveApp.length() > 0) subscribeActiveApp(nextActiveApp);
            else {
                if (subscribedActiveApp.length() > 0) {
                    try { host.unsubscribe("ha.entity." + subscribedActiveApp); } catch (RuntimeException ignored) {}
                }
                activeAppEntity = "";
                subscribedActiveApp = "";
                activeAppState = "unset";
            }
            publishReadings(true);
            if (statusTile) host.publishStatusTile("remote", "BLE remote", "on", statusLine());
            else host.removeStatusTile("remote");
        } else {
            host.unsubscribe("device.key");
            host.unsubscribe("voice.state");
            try { host.unsubscribe("intercom.state"); } catch (RuntimeException ignored) {}
            unsubscribeAllEntities();
            clearReadings();
            host.removeStatusTile("remote");
        }
    }

    @Override
    public synchronized void execute(String command, Map<String, Object> arguments) {
        if ("rediscoverWebhooks".equals(command)) {
            discovering = false;
            maybeDiscoverWebhooks();
        }
    }

    @Override
    public synchronized void onEvent(String event, Map<String, Object> payload) {
        if (host == null || !enabled || payload == null) return;

        if (subscribedPower.length() > 0 && event.equals("ks.ha.entity." + subscribedPower)) {
            tvPowerState = stateOf(payload);
            publishReadings(false);
            return;
        }
        if (subscribedSilence.length() > 0 && event.equals("ks.ha.entity." + subscribedSilence)) {
            silenceState = stateOf(payload);
            publishReadings(false);
            return;
        }
        if (subscribedActiveApp.length() > 0 && event.equals("ks.ha.entity." + subscribedActiveApp)) {
            activeAppState = stateOf(payload);
            publishReadings(false);
            return;
        }
        if ("ks.voice.state".equals(event)) {
            onVoiceState(String.valueOf(payload.get("state")));
            return;
        }
        if ("ks.intercom.state".equals(event)) {
            applyIntercomPayload(payload);
            return;
        }
        if ("ks.ha.subscription.automations".equals(event)) {
            // discovery replies arrive as haCall callbacks, not here
            return;
        }

        if (!"ks.device.key".equals(event)) return;
        if (!"down".equals(payload.get("action"))) return;
        boolean repeat = !Integer.valueOf(0).equals(payload.get("repeat"));
        // allow throttled repeats for volume/channel/dpad like VACA; mute/ok/power ignore holds
        if (repeat && Integer.valueOf(0).equals(payload.get("repeat"))) return;

        String key = String.valueOf(payload.get("key"));
        Object scanObj = payload.get("scanCode");
        Object codeObj = payload.get("code");
        int scan = asInt(scanObj, -1);
        int code = asInt(codeObj, -1);
        presses++;
        lastKeyLabel = key + " code=" + code + " scan=" + scan
            + " (" + presses + (presses == 1 ? " press)" : " presses)");

        // Do not publish sensors on every HID repeat — KS caps entity updates at
        // 64/s and a held volume key used to blow that and stop the plugin.
        if (statusTile && !repeat) {
            try { host.publishStatusTile("remote", "BLE remote", "on", lastKeyLabel); }
            catch (RuntimeException ignored) {}
        }

        // Only fire triggers declared in the manifest. 0.3.4 dropped anyKey/home
        // for the 20-trigger cap but still called them here; KS then failed the
        // session with "Unknown plugin trigger" before SEARCH could start voice.
        if (fireTriggers && !repeat) {
            String named = namedTrigger(key);
            if (named != null) fireSafe(named);
        }

        // Voice key — always, like VACA SEARCH path
        if (voiceKeys.contains(norm(key))) {
            handleVoiceKey();
            lastAction = lastAction != null && lastAction.startsWith("voice") ? lastAction : "voice";
            publishReadings(true);
            host.log("key " + lastKeyLabel + " → " + lastAction);
            return;
        }

        boolean tvOn = tvIsOn();
        String action = routeKey(key, scan, code, repeat, tvOn);
        lastAction = action == null ? "pass" : action;
        // Throttled/guarded repeats: skip or coalesce publishes so hold-to-ramp
        // cannot trip PluginEntities' 64/s budget and kill the plugin.
        boolean quiet = action != null && (action.contains("throttle")
            || action.contains("guard") || action.endsWith("-repeat"));
        publishReadings(!quiet && !repeat);
        if (!quiet) host.log("key " + lastKeyLabel + " tv=" + tvPowerState + " → " + lastAction);
    }

    @Override
    public synchronized void stop() {
        if (host != null) {
            try { host.unsubscribe("device.key"); } catch (RuntimeException ignored) {}
            try { host.unsubscribe("voice.state"); } catch (RuntimeException ignored) {}
            try { host.unsubscribe("intercom.state"); } catch (RuntimeException ignored) {}
            unsubscribeAllEntities();
            clearReadings();
            try { host.removeStatusTile("remote"); } catch (RuntimeException ignored) {}
        }
        host = null;
        enabled = false;
    }

    // ---- routing (VACA MainActivity + TvVolumeRouter) --------------------

    private String routeKey(String key, int scan, int code, boolean repeat, boolean tvOn) {
        String k = norm(key);

        if ("VOLUME_UP".equals(k) || "VOLUME_DOWN".equals(k)) {
            if (!tvOn || !tvOnRouting) return "echo-volume";
            if (repeat && now() - lastVolumeAt < VOLUME_REPEAT_GAP_MS) return "tv-volume-throttle";
            lastVolumeAt = now();
            String dir = "VOLUME_UP".equals(k) ? "up" : "down";
            postVolume(dir);
            fireSafe("tvVolume" + capitalize(dir));
            runActionSafe("tvVolume" + capitalize(dir) + "Action");
            return "tv-volume-" + dir;
        }

        if ("VOLUME_MUTE".equals(k) || "MUTE".equals(k) || ("UNKNOWN".equals(k) && scan == 145)) {
            if (repeat) return "mute-repeat";
            if (!tvOn || !tvOnRouting) return "echo-mute";
            if (now() - lastMuteAt < MUTE_GUARD_MS) return "tv-mute-guard";
            lastMuteAt = now();
            postKeyJson("{\"type\":\"mute\"}");
            fireSafe("tvMute");
            runActionSafe("tvMuteAction");
            return "tv-mute";
        }

        if ("CHANNEL_UP".equals(k) || "CHANNEL_DOWN".equals(k)) {
            if (!tvOn || !tvOnRouting) return "pass-channel";
            if (repeat && now() - lastChannelAt < REPEAT_GAP_MS) return "tv-channel-throttle";
            lastChannelAt = now();
            String dir = "CHANNEL_UP".equals(k) ? "up" : "down";
            postKeyJson("{\"type\":\"channel\",\"direction\":\"" + dir + "\"}");
            return "tv-channel-" + dir;
        }

        if ("DPAD_UP".equals(k) || "DPAD_DOWN".equals(k) || "DPAD_LEFT".equals(k) || "DPAD_RIGHT".equals(k)) {
            String dir = dpadDir(k);
            if (tvOn && tvOnRouting) {
                if (repeat && now() - lastDpadAt < REPEAT_GAP_MS) return "tv-dpad-throttle";
                lastDpadAt = now();
                if (isTvNavApp()) {
                    sendHisenseNav(dir);
                    fireSafe("tvDpad" + capitalize(dir));
                    runActionSafe("tvDpad" + capitalize(dir) + "Action");
                    return "tv-nav-" + dir;
                }
                postKeyJson("{\"type\":\"dpad\",\"direction\":\"" + dir + "\"}");
                fireSafe("tvDpad" + capitalize(dir));
                runActionSafe("tvDpad" + capitalize(dir) + "Action");
                return "tv-dpad-" + dir;
            }
            if (compassWhenTvOff && !tvOn) {
                if (repeat) return "compass-repeat";
                String trig = "dpad" + capitalize(dir);
                if (fireTriggers) fireSafe(trig);
                runActionSafe(trig + "Action");
                return "compass-" + dir;
            }
            return "pass-dpad";
        }

        if ("DPAD_CENTER".equals(k) || "ENTER".equals(k) || "NUMPAD_ENTER".equals(k) || "BUTTON_SELECT".equals(k)) {
            if (repeat) return "ok-repeat";
            String intercomAct = routeIntercomOk();
            if (intercomAct != null) return intercomAct;
            if (tvOn && tvOnRouting) {
                if (isTvNavApp()) {
                    sendHisenseNav("ok");
                    fireSafe("tvOk");
                    runActionSafe("tvOkAction");
                    return "tv-nav-ok";
                }
                postKeyJson("{\"type\":\"ok\"}");
                fireSafe("tvOk");
                runActionSafe("tvOkAction");
                return "tv-ok";
            }
            if (compassWhenTvOff && !tvOn) {
                if (fireTriggers) fireSafe("dpadCenter");
                runActionSafe("dpadCenterAction");
                return "compass-center";
            }
            return "pass-ok";
        }

        if ("BACK".equals(k) || "ESCAPE".equals(k)) {
            if (tvOn && tvOnRouting) {
                if (repeat) return "tv-back-repeat";
                if (isTvNavApp()) {
                    // In-app nav (e.g. Plex): Hisense Back, not prev_channel
                    sendHisenseNav("back");
                    fireSafe("tvPrevChannel");
                    runActionSafe("tvPrevChannelAction");
                    return "tv-nav-back";
                }
                // VACA: BACK → prev_channel while TV on (live TV / DStv)
                postKeyJson("{\"type\":\"prev_channel\"}");
                fireSafe("tvPrevChannel");
                runActionSafe("tvPrevChannelAction");
                return "tv-prev-channel";
            }
            return "echo-back";
        }

        if ("TV_POWER".equals(k) || "INSERT".equals(k) || ("UNKNOWN".equals(k) && scan == 427)
            || "STB_POWER".equals(k) || "AVR_POWER".equals(k)) {
            if (repeat) return "tv-mode-repeat";
            if (now() - lastTvModeAt < TV_MODE_GUARD_MS) return "tv-mode-guard";
            lastTvModeAt = now();
            postKeyJson("{\"type\":\"tv_mode\"}");
            fireSafe("tvMode");
            runActionSafe("tvModeAction");
            return "tv-mode";
        }

        if ("BOOKMARK".equals(k)) {
            if (repeat) return "bookmark-repeat";
            postKeyJson("{\"type\":\"bookmark\"}");
            return "tv-bookmark";
        }

        if ("HOME".equals(k) || "MOVE_HOME".equals(k)) {
            if (tvOn && tvOnRouting) {
                postUnknown(code, repeat);
                return "tv-home-as-unknown";
            }
            return "pass-home";
        }

        if ("CALENDAR".equals(k) || "APP_SWITCH".equals(k) || "MENU".equals(k)
            || "INFO".equals(k) || "GUIDE".equals(k) || "PROG_RED".equals(k)
            || "PROG_GREEN".equals(k) || "PROG_YELLOW".equals(k) || "PROG_BLUE".equals(k)) {
            if (tvOn && tvOnRouting) {
                postUnknown(code, repeat);
                return "tv-unknown-" + k;
            }
            return "pass-" + k;
        }

        // Other remote keys while TV on → unknown_key webhook (VACA)
        if (tvOn && tvOnRouting) {
            postUnknown(code, repeat);
            return "tv-unknown";
        }
        return "pass";
    }

    private void handleVoiceKey() {
        // Optional turn-silence mute before wake (VACA TurnSilenceController lite)
        if (tvIsOn() && "on".equals(silenceState) && turnWebhookId.length() > 0) {
            postTurn("mute");
            lastAction = "voice+turn-mute";
        } else {
            lastAction = "voice";
        }
        if (startVoiceDirectly) startVoice();
        runActionSafe("voiceAction");
        fireSafe("voice");
    }

    private void onVoiceState(String state) {
        if (state == null) return;
        if (("idle".equals(state) || "Idle".equals(state))
            && turnWebhookId.length() > 0 && "on".equals(silenceState) && tvIsOn()) {
            postTurn("unmute");
            host.log("voice idle → turn unmute");
        }
    }

    // ---- HA / webhooks ----------------------------------------------------

    private void postVolume(String direction) {
        emitHaEvent("{\"direction\":\"" + direction + "\",\"channel\":\"volume\"}");
        if (volumeWebhookId.length() == 0) {
            host.log("volume webhook id empty; event/trigger only");
            return;
        }
        postWebhook(volumeWebhookId, "{\"direction\":\"" + direction + "\"}");
    }

    private void postKeyJson(String json) {
        emitHaEvent(json);
        if (keyWebhookId.length() == 0) {
            host.log("key webhook id empty; event/trigger only");
            return;
        }
        postWebhook(keyWebhookId, json);
    }

    private void postTurn(String type) {
        emitHaEvent("{\"type\":\"" + type + "\",\"channel\":\"turn\"}");
        if (turnWebhookId.length() == 0) return;
        postWebhook(turnWebhookId, "{\"type\":\"" + type + "\"}");
    }

    private void postUnknown(int code, boolean repeat) {
        if (repeat) return;
        String ck = String.valueOf(code);
        Long last = lastUnknownAt.get(ck);
        long t = now();
        if (last != null && t - last < UNKNOWN_GAP_MS) return;
        lastUnknownAt.put(ck, t);
        postKeyJson("{\"type\":\"unknown_key\",\"code\":" + code + "}");
    }

    private void emitHaEvent(String jsonObject) {
        if (!postHaEvent || host == null) return;
        try {
            Map<String, Object> msg = new HashMap<String, Object>();
            msg.put("type", "fire_event");
            msg.put("event_type", HA_EVENT);
            Map<String, Object> data = parseJsonObject(jsonObject);
            data.put("tv_power", tvPowerState);
            msg.put("event_data", data);
            host.haCall(msg, quietCallback("fire_event"));
        } catch (UnsupportedOperationException e) {
            host.log("ha fire_event unavailable");
        } catch (RuntimeException e) {
            host.log("ha fire_event: " + e.getMessage());
        }
    }

    /** Tiny parser for flat VACA webhook JSON objects (string/number values only). */
    private static Map<String, Object> parseJsonObject(String json) {
        Map<String, Object> out = new HashMap<String, Object>();
        if (json == null) return out;
        String s = json.trim();
        if (s.startsWith("{")) s = s.substring(1);
        if (s.endsWith("}")) s = s.substring(0, s.length() - 1);
        for (String part : s.split(",")) {
            String[] kv = part.split(":", 2);
            if (kv.length != 2) continue;
            String k = kv[0].trim().replace("\"", "");
            String v = kv[1].trim();
            if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) {
                out.put(k, v.substring(1, v.length() - 1));
            } else {
                try { out.put(k, Integer.valueOf(v)); }
                catch (Exception e) { out.put(k, v); }
            }
        }
        return out;
    }

    private void postWebhook(final String id, final String body) {
        if (host == null) return;
        refreshHaBase();
        final String base = haBaseUrl;
        if (base == null || base.length() == 0) {
            host.log("HA URL unknown; cannot POST webhook");
            return;
        }
        final String url = base.replaceAll("/+$", "") + "/api/webhook/" + id;
        new Thread(new Runnable() {
            @Override public void run() {
                HttpURLConnection conn = null;
                try {
                    conn = (HttpURLConnection) new URL(url).openConnection();
                    conn.setConnectTimeout(3000);
                    conn.setReadTimeout(3000);
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    conn.setFixedLengthStreamingMode(bytes.length);
                    OutputStream out = conn.getOutputStream();
                    out.write(bytes);
                    out.close();
                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        // volume fallback to Echo setVolume only when volume webhook fails
                    }
                } catch (Exception e) {
                    // fire-and-forget
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }, "ble-tv-webhook").start();
    }

    private void maybeDiscoverWebhooks() {
        if (host == null || discovering) return;
        if (volumeWebhookId.length() > 0 && keyWebhookId.length() > 0) return;
        discovering = true;
        try {
            Map<String, Object> msg = new HashMap<String, Object>();
            msg.put("type", "config/automation/list");
            host.haCall(msg, new PluginHost.CommandCallback() {
                @Override
                public void onResult(boolean ok, Object data, String error) {
                    synchronized (BleTvRemotePlugin.this) {
                        discovering = false;
                        if (!ok) {
                            if (host != null) host.log("webhook discover failed: " + error);
                            return;
                        }
                        applyDiscoveredWebhooks(data);
                    }
                }
            });
        } catch (UnsupportedOperationException e) {
            discovering = false;
            host.log("ha capability required for webhook discovery");
        } catch (RuntimeException e) {
            discovering = false;
            host.log("webhook discover: " + e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    private void applyDiscoveredWebhooks(Object data) {
        if (!(data instanceof List) || host == null) return;
        String vol = volumeWebhookId;
        String key = keyWebhookId;
        String turn = turnWebhookId;
        String audio = audioWebhookId;
        for (Object item : (List<?>) data) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> auto = (Map<?, ?>) item;
            Object cfg = auto.get("config");
            if (!(cfg instanceof Map)) cfg = auto;
            Map<?, ?> config = (Map<?, ?>) cfg;
            Object trigger = config.get("trigger");
            if (trigger == null) trigger = config.get("triggers");
            String webhookId = findWebhookId(trigger);
            if (webhookId == null) continue;
            String blob = String.valueOf(config).toLowerCase(Locale.US)
                + " " + String.valueOf(auto.get("alias")).toLowerCase(Locale.US)
                + " " + String.valueOf(auto.get("id")).toLowerCase(Locale.US);
            if (vol.length() == 0 && (blob.contains("volume") || blob.contains("vol_webhook") || blob.contains("tv_vol"))) {
                vol = webhookId;
            } else if (turn.length() == 0 && (blob.contains("turn") && blob.contains("mute") || blob.contains("silence") || blob.contains("tv_turn"))) {
                turn = webhookId;
            } else if (audio.length() == 0 && (blob.contains("audio") || blob.contains("noise") || blob.contains("tv_audio"))) {
                audio = webhookId;
            } else if (key.length() == 0 && (blob.contains("hisense") || blob.contains("dpad") || blob.contains("tv_key")
                || blob.contains("remote") || blob.contains("ir"))) {
                key = webhookId;
            }
        }
        // If only one webhook found and key empty, don't guess badly
        boolean changed = false;
        Map<String, Object> patch = new HashMap<String, Object>();
        if (vol.length() > 0 && volumeWebhookId.length() == 0) { volumeWebhookId = vol; patch.put("volumeWebhookId", vol); changed = true; }
        if (key.length() > 0 && keyWebhookId.length() == 0) { keyWebhookId = key; patch.put("keyWebhookId", key); changed = true; }
        if (turn.length() > 0 && turnWebhookId.length() == 0) { turnWebhookId = turn; patch.put("turnWebhookId", turn); changed = true; }
        if (audio.length() > 0 && audioWebhookId.length() == 0) { audioWebhookId = audio; patch.put("audioWebhookId", audio); changed = true; }
        if (changed) {
            try {
                host.updateSettings(patch);
                host.log("Discovered webhook ids from HA automations");
                host.status(statusLine(), false);
                publishReadings();
            } catch (RuntimeException e) {
                host.log("save discovered webhooks: " + e.getMessage());
            }
        } else {
            host.log("No webhook ids auto-discovered; set them in plugin settings");
        }
    }

    private static String findWebhookId(Object trigger) {
        if (trigger instanceof List) {
            for (Object t : (List<?>) trigger) {
                String id = findWebhookId(t);
                if (id != null) return id;
            }
            return null;
        }
        if (!(trigger instanceof Map)) return null;
        Map<?, ?> t = (Map<?, ?>) trigger;
        Object platform = t.get("platform");
        if (platform == null) platform = t.get("trigger");
        if ("webhook".equals(String.valueOf(platform))) {
            Object id = t.get("webhook_id");
            if (id == null) id = t.get("webhookId");
            if (id != null) {
                String s = String.valueOf(id).trim();
                if (s.length() >= 8) return s;
            }
        }
        // nested
        for (Object v : t.values()) {
            if (v instanceof Map || v instanceof List) {
                String id = findWebhookId(v);
                if (id != null) return id;
            }
        }
        return null;
    }

    private void refreshHaBase() {
        if (host == null) return;
        host.executeCommand("getDashboardState", new HashMap<String, Object>(), new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                if (!ok || !(data instanceof Map)) return;
                Object url = ((Map<?, ?>) data).get("homeAssistantUrl");
                if (url != null) {
                    String s = String.valueOf(url).trim();
                    if (s.length() > 0) haBaseUrl = s;
                }
            }
        });
    }

    private void startVoice() {
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("url", "ks://voice");
        host.executeCommand("openKioskLink", args, new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                if (!ok) host.status(error == null ? "ks://voice failed" : error, true);
                else host.status("Voice started from remote", false);
            }
        });
    }

    // ---- entity / readings ------------------------------------------------

    private void subscribeEntity(String entityId, boolean power) {
        if (power) {
            if (entityId.equals(subscribedPower)) { tvPowerEntity = entityId; return; }
            if (subscribedPower.length() > 0) {
                try { host.unsubscribe("ha.entity." + subscribedPower); } catch (RuntimeException ignored) {}
            }
            tvPowerEntity = entityId;
            subscribedPower = entityId;
            tvPowerState = "connecting";
        } else {
            if (entityId.equals(subscribedSilence)) { silenceEntity = entityId; return; }
            if (subscribedSilence.length() > 0) {
                try { host.unsubscribe("ha.entity." + subscribedSilence); } catch (RuntimeException ignored) {}
            }
            silenceEntity = entityId;
            subscribedSilence = entityId;
            silenceState = "connecting";
        }
        try { host.subscribe("ha.entity." + entityId); } catch (RuntimeException e) {
            host.log("subscribe " + entityId + ": " + e.getMessage());
        }
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("entityId", entityId);
        final boolean isPower = power;
        final String expected = entityId;
        host.executeCommand("getHaEntityState", args, new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                synchronized (BleTvRemotePlugin.this) {
                    if (!ok || !(data instanceof Map)) return;
                    if (isPower && !expected.equals(subscribedPower)) return;
                    if (!isPower && !expected.equals(subscribedSilence)) return;
                    String st = stateOf((Map<?, ?>) data);
                    if (isPower) tvPowerState = st; else silenceState = st;
                    publishReadings();
                }
            }
        });
    }

    private void unsubscribeAllEntities() {
        if (host != null) {
            if (subscribedPower.length() > 0) {
                try { host.unsubscribe("ha.entity." + subscribedPower); } catch (RuntimeException ignored) {}
            }
            if (subscribedSilence.length() > 0) {
                try { host.unsubscribe("ha.entity." + subscribedSilence); } catch (RuntimeException ignored) {}
            }
            if (subscribedActiveApp.length() > 0) {
                try { host.unsubscribe("ha.entity." + subscribedActiveApp); } catch (RuntimeException ignored) {}
            }
        }
        subscribedPower = "";
        subscribedSilence = "";
        subscribedActiveApp = "";
    }

    private void subscribeActiveApp(String entityId) {
        if (entityId.equals(subscribedActiveApp)) { activeAppEntity = entityId; return; }
        if (subscribedActiveApp.length() > 0) {
            try { host.unsubscribe("ha.entity." + subscribedActiveApp); } catch (RuntimeException ignored) {}
        }
        activeAppEntity = entityId;
        subscribedActiveApp = entityId;
        activeAppState = "connecting";
        try { host.subscribe("ha.entity." + entityId); } catch (RuntimeException e) {
            host.log("subscribe " + entityId + ": " + e.getMessage());
        }
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("entityId", entityId);
        final String expected = entityId;
        host.executeCommand("getHaEntityState", args, new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                synchronized (BleTvRemotePlugin.this) {
                    if (!ok || !(data instanceof Map)) return;
                    if (!expected.equals(subscribedActiveApp)) return;
                    activeAppState = stateOf((Map<?, ?>) data);
                    publishReadings();
                }
            }
        });
    }

    /** TV on + active app matches tvNavApps (e.g. plex) → Hisense IR arrows/OK/Back. */
    private boolean isTvNavApp() {
        if (!tvNavRouting || activeAppEntity.length() == 0) return false;
        String st = activeAppState == null ? "" : activeAppState.toLowerCase(Locale.US);
        if (st.length() == 0
            || "unknown".equals(st)
            || "unavailable".equals(st)
            || "unset".equals(st)
            || "connecting".equals(st)
            || "none".equals(st)) {
            return false;
        }
        for (String part : tvNavApps.split(",")) {
            String app = part.trim().toLowerCase(Locale.US);
            if (app.length() > 0 && st.indexOf(app) >= 0) return true;
        }
        return false;
    }

    private void sendHisenseNav(String command) {
        if (host == null) return;
        Map<String, Object> data = new HashMap<String, Object>();
        data.put("device", tvNavDevice);
        data.put("command", command);
        Map<String, Object> msg = new HashMap<String, Object>();
        msg.put("type", "call_service");
        msg.put("domain", "script");
        msg.put("service", "tv_assist_send");
        msg.put("service_data", data);
        try {
            host.haCall(msg, quietCallback("tv-nav-" + command));
        } catch (UnsupportedOperationException e) {
            host.log("haCall unavailable for tv_assist_send/" + command);
        } catch (RuntimeException e) {
            host.log("tv_assist_send " + command + ": " + e.getMessage());
        }
        // Observability only — must not use type dpad/ok/prev_channel (those open picker).
        emitHaEvent("{\"type\":\"remote_key\",\"key\":\"" + command
            + "\",\"app\":\"" + activeAppState + "\"}");
    }


    // ---- intercom (OK = answer / hang up) ---------------------------------

    private String routeIntercomOk() {
        if (!intercomOkRemap) return null;
        if ("ringing".equals(intercomState)) {
            handleIntercomAnswer();
            return "intercom-answer";
        }
        if ("calling".equals(intercomState)
            || "in_call".equals(intercomState)
            || "broadcasting".equals(intercomState)
            || "listening".equals(intercomState)) {
            handleIntercomHangup();
            return "intercom-hangup";
        }
        return null;
    }

    private void handleIntercomAnswer() {
        if (fireTriggers) fireSafe("intercomAnswer");
        runActionSafe("intercomAnswerAction");
        callEsphomeIntercom("intercom_answer");
        host.log("OK → intercom answer (state=" + intercomState + ")");
    }

    private void handleIntercomHangup() {
        if (fireTriggers) fireSafe("intercomHangup");
        runActionSafe("intercomHangupAction");
        callEsphomeIntercom("intercom_hangup");
        host.log("OK → intercom hangup (state=" + intercomState + ")");
    }

    private void callEsphomeIntercom(String action) {
        if (!intercomEsphome || host == null) return;
        String node = esphomeNode.trim();
        if (node.length() == 0) {
            host.log("esphomeNode empty; set it or wait for discovery for " + action);
            return;
        }
        // HA service: esphome.<node>_intercom_answer|hangup|decline
        String service = sanitizeNode(node) + "_" + action;
        Map<String, Object> msg = new HashMap<String, Object>();
        msg.put("type", "call_service");
        msg.put("domain", "esphome");
        msg.put("service", service);
        msg.put("service_data", new HashMap<String, Object>());
        try {
            host.haCall(msg, quietCallback("esphome." + service));
        } catch (UnsupportedOperationException e) {
            host.log("haCall unavailable for " + service);
        } catch (RuntimeException e) {
            host.log(service + ": " + e.getMessage());
        }
    }

    private static String sanitizeNode(String node) {
        // ESPHome HA services use the node name with non-alnum → underscore
        StringBuilder sb = new StringBuilder();
        String lower = node.toLowerCase(Locale.US);
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
            else sb.append('_');
        }
        return sb.toString();
    }

    private void refreshIntercomState() {
        if (host == null) return;
        host.executeCommand("getIntercomState", new HashMap<String, Object>(), new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                synchronized (BleTvRemotePlugin.this) {
                    if (!ok || !(data instanceof Map)) return;
                    applyIntercomPayload((Map<?, ?>) data);
                }
            }
        });
    }

    private void applyIntercomPayload(Map<?, ?> payload) {
        if (payload == null) return;
        Object st = payload.get("state");
        if (st != null) intercomState = String.valueOf(st);
        Object kiosk = payload.get("kiosk");
        if (kiosk != null) intercomKiosk = String.valueOf(kiosk);
        Object dnd = payload.get("dnd");
        if (dnd instanceof Boolean) intercomDnd = (Boolean) dnd;
        else if (dnd != null) intercomDnd = "true".equalsIgnoreCase(String.valueOf(dnd));
        publishReadings(true);
        try {
            host.status(statusLine(), false);
        } catch (RuntimeException ignored) {}
    }

    private boolean intercomActive() {
        return "ringing".equals(intercomState)
            || "calling".equals(intercomState)
            || "in_call".equals(intercomState)
            || "broadcasting".equals(intercomState)
            || "listening".equals(intercomState);
    }

    private void maybeDiscoverEsphomeNode() {
        if (host == null || esphomeNode.length() > 0 || !intercomEsphome) return;
        Map<String, Object> msg = new HashMap<String, Object>();
        msg.put("type", "get_services");
        try {
            host.haCall(msg, new PluginHost.CommandCallback() {
                @Override
                public void onResult(boolean ok, Object data, String error) {
                    synchronized (BleTvRemotePlugin.this) {
                        if (!ok || esphomeNode.length() > 0) return;
                        String found = findIntercomNode(data);
                        if (found != null && found.length() > 0) {
                            esphomeNode = found;
                            host.log("discovered esphomeNode=" + found);
                            publishReadings(true);
                        }
                    }
                }
            });
        } catch (RuntimeException e) {
            host.log("esphome discover: " + e.getMessage());
        }
    }

    /** From get_services result, find esphome.<node>_intercom_answer → node. */
    @SuppressWarnings("unchecked")
    private static String findIntercomNode(Object data) {
        if (!(data instanceof Map)) return null;
        Object esphome = ((Map<?, ?>) data).get("esphome");
        if (!(esphome instanceof Map)) return null;
        for (Object keyObj : ((Map<?, ?>) esphome).keySet()) {
            String key = String.valueOf(keyObj);
            if (key.endsWith("_intercom_answer") && key.length() > "_intercom_answer".length()) {
                return key.substring(0, key.length() - "_intercom_answer".length());
            }
        }
        return null;
    }


    private void publishReadings() {
        publishReadings(false);
    }

    private void publishReadings(boolean force) {
        if (host == null || !showLastKey) return;
        long t = now();
        if (!force && t - lastPublishAt < PUBLISH_GAP_MS) return;
        lastPublishAt = t;
        String voiceState = lastKeyLabel.toUpperCase(Locale.US).contains("SEARCH")
            ? lastKeyLabel : "none";
        publishText("last_key", "Last hardware key", lastKeyLabel);
        publishText("last_voice", "Last voice key", voiceState);
        publishText("tv_power", "TV power (cached)", tvPowerEntity + " = " + tvPowerState);
        publishText("compass_gate", "Compass d-pad gate",
            !compassWhenTvOff ? "disabled" : (tvIsOn() ? "closed (TV on)" : "open (TV off)"));
        publishText("tv_route", "TV key route",
            !tvOnRouting ? "disabled"
                : (!tvIsOn() ? "echo/compass (TV off)"
                    : (isTvNavApp() ? "nav IR (" + activeAppState + ")" : "webhooks (TV on)")));
        publishText("active_app", "TV active app",
            activeAppEntity.length() == 0 ? "unset"
                : activeAppEntity + " = " + activeAppState
                    + (isTvNavApp() ? " [nav]" : ""));
        publishText("last_action", "Last key action", lastAction);
        publishText("webhooks", "Webhook ids",
            "vol=" + (volumeWebhookId.length() > 0 ? "set" : "missing")
                + " key=" + (keyWebhookId.length() > 0 ? "set" : "missing")
                + " turn=" + (turnWebhookId.length() > 0 ? "set" : "missing"));
        publishText("silence", "Turn silence switch", silenceEntity + " = " + silenceState);
        publishText("intercom", "Intercom state",
            intercomState
                + (intercomKiosk.length() > 0 ? " (" + intercomKiosk + ")" : "")
                + (intercomDnd ? " dnd" : "")
                + (intercomOkRemap ? "" : " remap-off"));
    }

    /** Skip unchanged; never let a publish budget error stop the plugin. */
    private void publishText(String key, String name, String state) {
        if (host == null) return;
        String prev = lastPublished.get(key);
        if (state != null && state.equals(prev)) return;
        try {
            host.publishTextSensor(key, name, state);
            lastPublished.put(key, state);
        } catch (RuntimeException e) {
            try { host.log("publish " + key + " skipped: " + e.getMessage()); }
            catch (RuntimeException ignored) {}
        }
    }

    private void clearReadings() {
        if (host == null) return;
        for (String id : new String[] {
            "last_key", "last_voice", "tv_power", "compass_gate", "tv_route",
            "active_app", "last_action", "webhooks", "silence", "intercom"
        }) {
            try { host.removeTextSensor(id); } catch (RuntimeException ignored) {}
        }
    }

    private String statusLine() {
        return "TV " + tvPowerState
            + (isTvNavApp() ? "/" + activeAppState : "")
            + "; IC " + intercomState + (intercomActive() ? "*" : "")
            + "; vol/key webhooks "
            + (volumeWebhookId.length() > 0 && keyWebhookId.length() > 0 ? "ready" : "need ids");
    }

    private boolean tvIsOn() {
        return "on".equals(tvPowerState) || "true".equals(tvPowerState);
    }

    // ---- helpers ----------------------------------------------------------

    private void fireSafe(String id) {
        try {
            host.fireTrigger(id);
        } catch (UnsupportedOperationException ignored) {
        } catch (IllegalArgumentException e) {
            // Undeclared trigger id — log and continue; never kill the session.
            if (host != null) host.log("trigger " + id + " skipped: " + e.getMessage());
        }
    }

    private void runActionSafe(String setting) {
        try { host.runAction(setting, quietCallback(setting)); }
        catch (UnsupportedOperationException ignored) {}
        catch (RuntimeException e) { host.log(setting + ": " + e.getMessage()); }
    }

    private PluginHost.CommandCallback quietCallback(final String label) {
        return new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                if (!ok && error != null && error.toLowerCase(Locale.US).indexOf("nothing is chosen") < 0) {
                    host.log(label + ": " + error);
                }
            }
        };
    }

    private static String namedTrigger(String key) {
        String k = norm(key);
        if ("SEARCH".equals(k) || "VOICE_ASSIST".equals(k) || "ASSIST".equals(k)) return "voice";
        if ("VOLUME_MUTE".equals(k) || "MUTE".equals(k)) return "mute";
        // home trigger removed in 0.3.4 (20-cap); do not fire an undeclared id.
        if ("BACK".equals(k) || "ESCAPE".equals(k)) return "back";
        return null;
    }

    private static String dpadDir(String k) {
        if ("DPAD_UP".equals(k)) return "up";
        if ("DPAD_DOWN".equals(k)) return "down";
        if ("DPAD_LEFT".equals(k)) return "left";
        return "right";
    }

    private static String stateOf(Map<?, ?> payload) {
        String status = String.valueOf(payload.get("status"));
        Object state = payload.get("state");
        if ("available".equals(status) && state != null) {
            return String.valueOf(state).toLowerCase(Locale.US);
        }
        return status == null ? "unknown" : status.toLowerCase(Locale.US);
    }

    private static String norm(String key) {
        if (key == null) return "";
        String k = key.toUpperCase(Locale.US);
        if (k.startsWith("KEYCODE_")) k = k.substring("KEYCODE_".length());
        return k;
    }

    private static String capitalize(String s) {
        if (s == null || s.length() == 0) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    private static String secret(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).trim();
        if ("__set__".equals(s) || s.length() == 0) return "";
        return s;
    }

    private static int asInt(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        try { return Integer.parseInt(String.valueOf(v)); } catch (Exception e) { return def; }
    }

    private static long now() { return System.currentTimeMillis(); }

    private static Set<String> parseKeys(String csv) {
        Set<String> out = new HashSet<String>();
        if (csv == null) return out;
        for (String part : csv.split(",")) {
            String key = norm(part.trim());
            if (!key.isEmpty()) out.add(key);
        }
        if (out.isEmpty()) {
            out.add("SEARCH");
            out.add("VOICE_ASSIST");
            out.add("ASSIST");
        }
        return out;
    }
}
