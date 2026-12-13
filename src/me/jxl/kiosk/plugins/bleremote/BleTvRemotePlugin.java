// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * TV BLE remote (HID 0x1d5a:0xc580 class) for stock Kiosk Satellite.
 *
 * Mirrors VACA {@code TvVolumeRouter} / {@code MainActivity.dispatchKeyEvent}, and adds the
 * Sendspin player to the same routing:
 * <ul>
 *   <li>SEARCH → ks://voice, or ks://voice/stop while a turn is running; the TV is muted for the
 *       turn through the Home Assistant turn-silence script (webhook as fallback)</li>
 *   <li>Music playing → volume keys step the music, D-pad left/right skip, OK pauses and resumes</li>
 *   <li>TV on → volume/key webhooks (and HA fire_event + triggers); switching the TV on pauses music</li>
 *   <li>TV off with nothing playing → volume keys step the kiosk's own master volume</li>
 *   <li>TV off → Compass absolute jumps for d-pad</li>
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
    /** HA scripts that own the turn-silence guards (TV off, already muted, assist not live). */
    private static final String DEFAULT_TURN_MUTE_SCRIPT = "script.ks_tv_turn_mute";
    private static final String DEFAULT_TURN_UNMUTE_SCRIPT = "script.ks_tv_turn_unmute";
    private static final String HA_EVENT = "vaca_tv_remote";
    /**
     * Pause verification: Sendspin pauses through Music Assistant, so allow a few seconds.
     * Sized to the slowest hop in the path, not to the local stop: the engine stops at once but
     * Music Assistant reported "playing" 2.4 s later once, so a 2.4 s window published "pause
     * FAILED" for a pause that had worked.
     */
    private static final long PAUSE_CHECK_GAP_MS = 700L;
    private static final int PAUSE_CHECK_TRIES = 7;
    /** One cache refresh per this window; adaptive volume raises device.volume constantly. */
    private static final long KS_VOLUME_REFRESH_MS = 10000L;
    /** KS allows ≤64 entity publishes/sec; HID hold repeats can be far faster. */
    private static final long PUBLISH_GAP_MS = 200L;

    private PluginHost host;
    private boolean enabled;
    private boolean startVoiceDirectly = true;
    private boolean voiceToggleStop = true;
    private boolean fireTriggers = true;
    private boolean showLastKey = true;
    /** Click on an accepted press (VACA parity), through Android's own sound-effect path. */
    private boolean keyFeedback = true;
    private boolean keyReject = true;
    private boolean voiceThinkingCue = true;
    private double keyFeedbackVolume = 0.4;
    private KeyClick click;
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
    /** At least one action setting holds a choice, so a press has a route the router cannot see. */
    private boolean tvActionsArmed;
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
    private Set<String> voiceKeys = KeyRouter.parseKeys(DEFAULT_VOICE_KEYS);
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
    /** Native Voice Satellite state: idle | listening | processing | responding. */
    private String voiceState = "unknown";
    /** Last ks://voice press that started a turn, so a press cannot start twice. */
    private long lastVoiceStartAt;

    // ---- now playing (Sendspin) -------------------------------------------
    private boolean musicPauseOnTvOn = true;
    private boolean musicKeys = true;
    private boolean ksVolumeWhenIdle = true;
    private int musicVolumeStep = 5;
    private int ksVolumeStep = 5;
    private String turnMuteScript = DEFAULT_TURN_MUTE_SCRIPT;
    private String turnUnmuteScript = DEFAULT_TURN_UNMUTE_SCRIPT;
    /** Now Playing as KS reports it: idle | playing | paused. */
    private String musicState = "idle";
    private boolean musicActive;
    private boolean musicPlaying;
    /**
     * Outcome of requirement 1 ("the TV coming on stops the music"): none | requested | paused |
     * STILL PLAYING. A silent failure here is exactly what "TV on, music still playing" looks like.
     */
    private String tvMusicPause = "none";
    /** Volume of the shown player, 0-100, or -1 while unknown. */
    private int musicVolume = -1;
    private String musicTitle = "";
    /** Master (STREAM_MUSIC) volume, 0-100, or -1 while unknown. */
    private int ksVolume = -1;
    private long lastMusicVolumeAt;
    private long lastKsVolumeAt;
    private long lastKsRefreshAt;
    /** Last outcome of the turn-silence gate, for the Turn mute reading. */
    private String turnGate = "none";

    @Override
    public synchronized void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        configure(settings);
        refreshHaBase();
        if (discoverWebhooks) maybeDiscoverWebhooks();
        refreshIntercomState();
        maybeDiscoverEsphomeNode();
        refreshVoiceState();
        click = KeyClick.create(host);
        refreshMusicState();
        refreshKsVolume();
        host.log("BLE TV Remote started (VACA-compatible routing + intercom OK + music keys)");
        host.status(statusLine(), false);
    }

    @Override
    public synchronized void configure(Map<String, Object> settings) {
        if (host == null || settings == null) return;
        enabled = !Boolean.FALSE.equals(settings.get("enabled"));
        startVoiceDirectly = !Boolean.FALSE.equals(settings.get("startVoiceDirectly"));
        voiceToggleStop = !Boolean.FALSE.equals(settings.get("voiceToggleStop"));
        keyFeedback = !Boolean.FALSE.equals(settings.get("keyFeedback"));
        keyReject = !Boolean.FALSE.equals(settings.get("keyReject"));
        voiceThinkingCue = !Boolean.FALSE.equals(settings.get("voiceThinkingCue"));
        keyFeedbackVolume = num(settings.get("keyFeedbackVolume"), 0.4);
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
        musicPauseOnTvOn = !Boolean.FALSE.equals(settings.get("musicPauseOnTvOn"));
        musicKeys = !Boolean.FALSE.equals(settings.get("musicKeys"));
        ksVolumeWhenIdle = !Boolean.FALSE.equals(settings.get("ksVolumeWhenIdle"));
        musicVolumeStep = clampStep(asInt(settings.get("musicVolumeStep"), 5));
        ksVolumeStep = clampStep(asInt(settings.get("ksVolumeStep"), 5));
        turnMuteScript = str(settings.get("turnMuteScript"), DEFAULT_TURN_MUTE_SCRIPT).trim();
        turnUnmuteScript = str(settings.get("turnUnmuteScript"), DEFAULT_TURN_UNMUTE_SCRIPT).trim();
        voiceKeys = KeyRouter.parseKeys(str(settings.get("voiceKeys"), DEFAULT_VOICE_KEYS));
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
        // Any armed action setting is a way for a press to reach the TV that the router cannot see,
        // so it counts as reachable. Derived from the settings map rather than a key list, which
        // would have to be kept in step with the manifest.
        tvActionsArmed = false;
        for (Map.Entry<String, Object> entry : settings.entrySet()) {
            if (entry.getKey() != null && entry.getKey().endsWith("Action") && armed(entry.getValue())) {
                tvActionsArmed = true;
                break;
            }
        }

        if (enabled) {
            host.subscribe("device.key");
            host.subscribe("voice.state");
            subscribeSafe("player.state");
            subscribeSafe("sendspin.player");
            subscribeSafe("device.volume");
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
            unsubscribeSafe("player.state");
            unsubscribeSafe("sendspin.player");
            unsubscribeSafe("device.volume");
            try { host.unsubscribe("intercom.state"); } catch (RuntimeException ignored) {}
            unsubscribeAllEntities();
            voiceState = "unknown";
            musicState = "idle";
            musicActive = false;
            musicPlaying = false;
            tvMusicPause = "none";
            clearReadings();
            host.removeStatusTile("remote");
        }
    }

    @Override
    public synchronized void execute(String command, Map<String, Object> arguments) {
        if ("rediscoverWebhooks".equals(command)) {
            discovering = false;
            maybeDiscoverWebhooks();
            return;
        }
        if ("testClick".equals(command)) {
            clickKey(true);
            return;
        }
        if ("testReject".equals(command)) {
            rejectKey(true);
        }
        if ("testThinkingCue".equals(command)) {
            thinkingCue(true);
        }
        if ("testTurnMute".equals(command)) {
            requestTurnMute();
        }
        if ("testTurnUnmute".equals(command)) {
            requestTurnUnmute();
        }
        if ("testPauseMusic".equals(command)) {
            pauseMusicForTv("command");
        }
    }

    @Override
    public synchronized void onEvent(String event, Map<String, Object> payload) {
        if (host == null || !enabled || payload == null) return;

        if (subscribedPower.length() > 0 && event.equals("ks.ha.entity." + subscribedPower)) {
            String next = stateOf(payload);
            boolean wasOn = tvIsOn();
            boolean wasOff = isOffState(tvPowerState);
            tvPowerState = next;
            boolean cameOn = !wasOn && wasOff && tvIsOn();
            if (cameOn && musicPauseOnTvOn) {
                host.log("TV on → music " + musicState
                    + (musicPlaying ? ", pausing" : ", nothing to pause"));
                pauseMusicForTv("TV on");
            }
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
        if ("ks.player.state".equals(event)) {
            applyNowPlaying(payload);
            return;
        }
        if ("ks.sendspin.player".equals(event)) {
            applySendspin(payload);
            return;
        }
        if ("ks.device.volume".equals(event)) {
            refreshKsVolume();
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

        String key = String.valueOf(payload.get("key"));
        Object scanObj = payload.get("scanCode");
        Object codeObj = payload.get("code");
        int scan = asInt(scanObj, -1);
        int code = asInt(codeObj, -1);
        boolean repeat = !Integer.valueOf(0).equals(payload.get("repeat"));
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
            String named = KeyRouter.namedTrigger(key);
            if (named != null) fireSafe(named);
        }

        // The policy lives in KeyRouter; this method only carries it out. The state snapshot is
        // copied in and the guard timestamps copied back, so routing stays reproducible off-device.
        RouterState state = snapshot();
        RouteDecision decision = KeyRouter.route(KeyEvent.down(key, scan, code, repeat), state);
        adoptTimers(state);

        lastAction = decision.action == null ? "pass" : decision.action;
        apply(decision);
        if (decision.accepted()) clickKey(false);
        else if (decision.rejected()) rejectKey(false);
        // A hold repeat or a rate-limited press gets no reading churn and no log line: the log is
        // read when something is reported broken, and a rattle of repeat lines hides the one press that
        // did something.
        publishReadings(!decision.quiet() && !repeat);
        if (!decision.quiet()) {
            host.log("key " + lastKeyLabel + " tv=" + tvPowerState + " → " + lastAction
                + (decision.reason == null ? "" : " (" + decision.reason + ")"));
        }
    }

    @Override
    public synchronized void stop() {
        if (host != null) {
            try { host.unsubscribe("device.key"); } catch (RuntimeException ignored) {}
            try { host.unsubscribe("voice.state"); } catch (RuntimeException ignored) {}
            unsubscribeSafe("player.state");
            unsubscribeSafe("sendspin.player");
            unsubscribeSafe("device.volume");
            try { host.unsubscribe("intercom.state"); } catch (RuntimeException ignored) {}
            unsubscribeAllEntities();
            clearReadings();
            try { host.removeStatusTile("remote"); } catch (RuntimeException ignored) {}
        }
        host = null;
        enabled = false;
    }

    // ---- reading the host state into a router snapshot ---------------------

    /** Copy the fields the routing rules may read into a plain snapshot. */
    private RouterState snapshot() {
        RouterState s = new RouterState();
        s.enabled = enabled;
        s.tvOn = tvIsOn();
        s.tvOnRouting = tvOnRouting;
        s.compassWhenTvOff = compassWhenTvOff;
        s.tvNavRouting = tvNavRouting;
        s.activeApp = activeAppState;
        s.tvNavApps = tvNavApps;
        s.hasTvPowerEntity = subscribedPower.length() > 0;
        s.musicKeys = musicKeys;
        s.musicActive = musicActive;
        s.musicPlaying = musicPlaying;
        s.ksVolumeWhenIdle = ksVolumeWhenIdle;
        s.voiceKeys = voiceKeys;
        s.voiceState = voiceState;
        s.voiceToggleStop = voiceToggleStop;
        s.startVoiceDirectly = startVoiceDirectly;
        s.silenceState = silenceState;
        s.intercomState = intercomState;
        s.intercomOkRemap = intercomOkRemap;
        s.hasVolumeWebhook = volumeWebhookId.length() > 0;
        s.hasKeyWebhook = keyWebhookId.length() > 0;
        s.postHaEvent = postHaEvent;
        s.fireTriggers = fireTriggers;
        s.tvActionsArmed = tvActionsArmed;
        s.nowMs = now();
        s.lastVoiceStartAt = lastVoiceStartAt;
        s.lastVolumeAt = lastVolumeAt;
        s.lastMuteAt = lastMuteAt;
        s.lastChannelAt = lastChannelAt;
        s.lastDpadAt = lastDpadAt;
        s.lastTvModeAt = lastTvModeAt;
        s.lastMusicVolumeAt = lastMusicVolumeAt;
        s.lastKsVolumeAt = lastKsVolumeAt;
        return s;
    }

    /** Take back the guard timestamps the router advanced, so the next press sees them. */
    private void adoptTimers(RouterState s) {
        lastVoiceStartAt = s.lastVoiceStartAt;
        lastVolumeAt = s.lastVolumeAt;
        lastMuteAt = s.lastMuteAt;
        lastChannelAt = s.lastChannelAt;
        lastDpadAt = s.lastDpadAt;
        lastTvModeAt = s.lastTvModeAt;
        lastMusicVolumeAt = s.lastMusicVolumeAt;
        lastKsVolumeAt = s.lastKsVolumeAt;
    }

    // ---- effects: everything the decision cannot do itself ------------------

    /** Carry out one decision. No policy here — KeyRouter already decided. */
    private void apply(RouteDecision d) {
        switch (d.channel) {
            case VOICE_START:
                startVoiceTurn(d.muteForTurn, d.reason);
                break;
            case VOICE_STOP:
                stopVoice();
                break;
            case MUSIC_VOLUME:
                stepMusicVolume("up".equals(d.direction));
                break;
            case MUSIC_PAUSE:
                sendMusicCommand("pause", "music pause");
                musicPlaying = false;
                musicState = "paused";
                setReadingSoon();
                break;
            case MUSIC_PLAY:
                sendMusicCommand("play", "music play");
                musicPlaying = true;
                musicState = "playing";
                setReadingSoon();
                break;
            case MUSIC_SKIP:
                skipMusic(d.direction);
                break;
            case KS_VOLUME:
                stepKsVolume("up".equals(d.direction));
                break;
            case TV_VOLUME:
                postVolume(d.direction);
                fireSafe("tvVolume" + KeyRouter.capitalize(d.direction));
                runActionSafe("tvVolume" + KeyRouter.capitalize(d.direction) + "Action");
                break;
            case TV_MUTE:
                postKeyJson("{\"type\":\"mute\"}");
                fireSafe("tvMute");
                runActionSafe("tvMuteAction");
                break;
            case TV_CHANNEL:
                postKeyJson("{\"type\":\"channel\",\"direction\":\"" + d.direction + "\"}");
                break;
            case TV_DPAD:
                postKeyJson("{\"type\":\"dpad\",\"direction\":\"" + d.direction + "\"}");
                // Trigger only: the host caps a manifest at 50 settings, and the tvDpad* triggers
                // (declared since 0.3.19 and working) already give Home Assistant this press. A
                // second action slot per direction never had a value anywhere.
                fireSafe("tvDpad" + KeyRouter.capitalize(d.direction));
                break;
            case TV_NAV:
                applyTvNav(d.direction);
                break;
            case TV_OK:
                postKeyJson("{\"type\":\"ok\"}");
                fireSafe("tvOk");
                runActionSafe("tvOkAction");
                break;
            case TV_BACK:
                postKeyJson("{\"type\":\"prev_channel\"}");
                fireSafe("tvPrevChannel");
                runActionSafe("tvPrevChannelAction");
                break;
            case TV_MODE:
                postKeyJson("{\"type\":\"tv_mode\"}");
                fireSafe("tvMode");
                runActionSafe("tvModeAction");
                break;
            case TV_BOOKMARK:
                postKeyJson("{\"type\":\"bookmark\"}");
                break;
            case TV_UNKNOWN_KEY:
                postUnknown(d.code, d.repeat);
                break;
            case COMPASS:
                if (fireTriggers) fireSafe("dpad" + KeyRouter.capitalize(d.direction));
                runActionSafe("dpad" + KeyRouter.capitalize(d.direction) + "Action");
                break;
            case COMPASS_CENTER:
                if (fireTriggers) fireSafe("dpadCenter");
                runActionSafe("dpadCenterAction");
                break;
            case INTERCOM_ANSWER:
                handleIntercomAnswer();
                break;
            case INTERCOM_HANGUP:
                handleIntercomHangup();
                break;
            case NONE:
                break;
            default:
                // A Channel the router can return but this switch does not handle would otherwise
                // read as an accepted press that does nothing. Say so instead.
                host.log("unhandled route: " + d);
                break;
        }
    }

    /** Hisense in-app nav (Plex): the IR path, plus the same triggers/actions Home Assistant expects. */
    private void applyTvNav(String command) {
        sendHisenseNav(command);
        if ("ok".equals(command)) {
            fireSafe("tvOk");
            runActionSafe("tvOkAction");
        } else if ("back".equals(command)) {
            fireSafe("tvPrevChannel");
            runActionSafe("tvPrevChannelAction");
        } else {
            fireSafe("tvDpad" + KeyRouter.capitalize(command));
        }
    }

    /** The voice key, minus the decision: mute for the turn when the gate says so, then start it. */
    private void startVoiceTurn(boolean muted, String skipReason) {
        if (muted) {
            requestTurnMute();
        } else if (skipReason != null) {
            turnGate = skipReason;
        }
        if (startVoiceDirectly) startVoice();
        runActionSafe("voiceAction");
        fireSafe("voice");
        publishReadings(true);
    }

    /**
     * Mute the TV for the turn. {@code script.ks_tv_turn_mute} owns the guards (assist mode,
     * set off, set already muted by someone else, ownership flag), so the plugin only decides
     * <em>whether</em> to ask. The webhook is the fallback when the script is unset or refuses,
     * which is how this worked before the scripts existed.
     */
    private void requestTurnMute() {
        if (!callTurnScript(turnMuteScript, "turn mute", "mute")) {
            if (turnWebhookId.length() > 0) {
                postTurn("mute");
                turnGate = "webhook mute";
            } else {
                turnGate = "failed: no script and no webhook";
                if (host != null) host.log("turn mute: no script and no turn webhook set");
            }
        }
        publishReadings(true);
    }

    /** Undo the turn mute once the turn ends. Same script-owns-the-guards rule. */
    private void requestTurnUnmute() {
        if (!callTurnScript(turnUnmuteScript, "turn unmute", "unmute")) {
            if (turnWebhookId.length() > 0) {
                postTurn("unmute");
                turnGate = "webhook unmute";
            } else {
                turnGate = "failed: no script and no webhook";
            }
        }
        publishReadings(true);
    }

    /** Returns false when the call could not be made at all (no HA, empty or refused name). */
    private boolean callTurnScript(final String entityId, final String label, final String webhookType) {
        if (host == null) return false;
        if (entityId == null) return false;
        String id = entityId.trim();
        if (id.startsWith("script.")) id = id.substring("script.".length());
        if (id.length() == 0) return false;
        Map<String, Object> msg = new HashMap<String, Object>();
        msg.put("type", "call_service");
        msg.put("domain", "script");
        msg.put("service", id);
        msg.put("service_data", new HashMap<String, Object>());
        final String service = id;
        try {
            host.haCall(msg, new PluginHost.CommandCallback() {
                @Override
                public void onResult(boolean ok, Object data, String error) {
                    synchronized (BleTvRemotePlugin.this) {
                        turnGate = ok ? label + " ok" : label + " failed: " + error;
                        if (host != null) host.log("script." + service + " → " + turnGate);
                        if (!ok && turnWebhookId.length() > 0) {
                            postTurn(webhookType);
                            turnGate = turnGate + " → webhook " + webhookType;
                        }
                        publishReadings(true);
                    }
                }
            });
        } catch (UnsupportedOperationException e) {
            return false;
        } catch (RuntimeException e) {
            if (host != null) host.log("script." + service + ": " + e.getMessage());
            return false;
        }
        return true;
    }

    /** A turn is running: listening, waiting on Home Assistant, or speaking. */
    private boolean voiceBusy() {
        return KeyRouter.voiceBusy(voiceState);
    }

    private void stopVoice() {
        lastVoiceStartAt = 0;
        lastAction = "voice-stop";
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("url", "ks://voice/stop");
        host.executeCommand("openKioskLink", args, new PluginHost.CommandCallback() {
            @Override
            public void onResult(boolean ok, Object data, String error) {
                if (!ok) host.status(error == null ? "ks://voice/stop failed" : error, true);
                else host.status("Voice turn stopped from remote", false);
            }
        });
        runActionSafe("voiceStopAction");
    }

    private void onVoiceState(String state) {
        if (state == null) return;
        String next = state.toLowerCase(Locale.US);
        boolean changed = !next.equals(voiceState);
        voiceState = next;
        if (changed) {
            publishReadings(true);
            try { host.status(statusLine(), false); } catch (RuntimeException ignored) {}
            // The voice key's answer: processing means the turn was heard and the work started.
            // Nothing else is audible until the reply arrives, so this is the difference between
            // "working on it" and "nothing happened".
            if ("processing".equals(next)) thinkingCue(false);
        }
        if ("idle".equals(next) && "on".equals(silenceState) && tvIsOn()) {
            requestTurnUnmute();
            host.log("voice idle → turn unmute");
        }
    }

    // ---- now playing (Sendspin) ------------------------------------------

    private void applyNowPlaying(Map<String, Object> payload) {
        if (payload == null) return;
        boolean active = truthful(payload.get("active"));
        boolean playing = truthful(payload.get("playing"));
        Object vol = payload.get("volume");
        if (vol instanceof Number) musicVolume = ((Number) vol).intValue();
        else if (vol == null) musicVolume = -1;
        Object title = payload.get("title");
        musicTitle = title == null ? "" : String.valueOf(title);
        musicActive = active;
        musicPlaying = active && playing;
        // Music playing means there is no TV pause in force any more.
        if (musicPlaying) tvMusicPause = "none";
        musicState = !active ? "idle" : (musicPlaying ? "playing" : "paused");
        publishReadings(false);
    }

    /** Only the connection and enabled flags are read here; playing comes from player.state. */
    private void applySendspin(Map<String, Object> payload) {
        if (payload == null) return;
        publishReadings(false);
    }

    private void refreshMusicState() {
        if (host == null) return;
        try {
            host.executeCommand("getNowPlaying", new HashMap<String, Object>(),
                new PluginHost.CommandCallback() {
                    @Override
                    public void onResult(boolean ok, Object data, String error) {
                        synchronized (BleTvRemotePlugin.this) {
                            if (!ok || !(data instanceof Map)) {
                                if (host != null) host.log("getNowPlaying: " + error);
                                return;
                            }
                            @SuppressWarnings("unchecked")
                            Map<String, Object> map = (Map<String, Object>) data;
                            applyNowPlaying(map);
                        }
                    }
                });
        } catch (UnsupportedOperationException e) {
            if (host != null) host.log("getNowPlaying unavailable");
        } catch (RuntimeException e) {
            if (host != null) host.log("getNowPlaying: " + e.getMessage());
        }
    }

    /**
     * A volume key while music plays. The shown player's own volume is the lever (for the local
     * Sendspin player that is the media fader, which is what the music is heard at).
     */
    private void stepMusicVolume(boolean up) {
        if (host == null) return;
        if (musicVolume < 0) {
            // Unknown level: read it, then move it, rather than guessing a target.
            host.executeCommand("getNowPlaying", new HashMap<String, Object>(),
                new PluginHost.CommandCallback() {
                    @Override
                    public void onResult(boolean ok, Object data, String error) {
                        synchronized (BleTvRemotePlugin.this) {
                            if (!ok || !(data instanceof Map)) return;
                            Object vol = ((Map<?, ?>) data).get("volume");
                            if (!(vol instanceof Number)) {
                                if (host != null) host.log("music volume unknown; key ignored");
                                return;
                            }
                            musicVolume = ((Number) vol).intValue();
                            applyMusicVolume(up);
                        }
                    }
                });
            return;
        }
        applyMusicVolume(up);
    }

    private void applyMusicVolume(boolean up) {
        if (host == null) return;
        final int target = clampVolume(musicVolume + (up ? musicVolumeStep : -musicVolumeStep));
        musicVolume = target;
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("percent", String.valueOf(target));
        try {
            host.executeCommand("setPlayerVolume", args, new PluginHost.CommandCallback() {
                @Override
                public void onResult(boolean ok, Object data, String error) {
                    synchronized (BleTvRemotePlugin.this) {
                        if (!ok && host != null) host.log("music volume " + target + ": " + error);
                        publishReadings(true);
                    }
                }
            });
        } catch (RuntimeException e) {
            if (host != null) host.log("setPlayerVolume: " + e.getMessage());
        }
        publishReadings(true);
    }

    /** A volume key with nothing playing and the TV off: the kiosk's own master volume. */
    private void stepKsVolume(final boolean up) {
        if (host == null) return;
        if (ksVolume < 0) {
            host.executeCommand("getVolume", masterChannelArgs(null),
                new PluginHost.CommandCallback() {
                    @Override
                    public void onResult(boolean ok, Object data, String error) {
                        synchronized (BleTvRemotePlugin.this) {
                            if (!ok) return;
                            int cur = asInt(data, -1);
                            if (cur < 0) return;
                            ksVolume = cur;
                            applyKsVolume(clampVolume(cur + (up ? ksVolumeStep : -ksVolumeStep)));
                        }
                    }
                });
            return;
        }
        applyKsVolume(clampVolume(ksVolume + (up ? ksVolumeStep : -ksVolumeStep)));
    }

    private void applyKsVolume(final int percent) {
        if (host == null) return;
        ksVolume = percent;
        try {
            host.executeCommand("setVolume", masterChannelArgs(String.valueOf(percent)),
                quietCallback("ks volume " + percent));
        } catch (RuntimeException e) {
            if (host != null) host.log("setVolume: " + e.getMessage());
        }
        publishReadings(true);
    }

    private static Map<String, Object> masterChannelArgs(String percent) {
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("channel", "master");
        if (percent != null) args.put("percent", percent);
        return args;
    }

    private void refreshKsVolume() {
        if (host == null) return;
        // device.volume fires on every adaptive-volume trim and every step we make; one read per
        // window is enough to keep the cache honest and keeps the log readable.
        long t = now();
        if (ksVolume >= 0 && t - lastKsRefreshAt < KS_VOLUME_REFRESH_MS) return;
        lastKsRefreshAt = t;
        try {
            host.executeCommand("getVolume", masterChannelArgs(null),
                new PluginHost.CommandCallback() {
                    @Override
                    public void onResult(boolean ok, Object data, String error) {
                        synchronized (BleTvRemotePlugin.this) {
                            if (!ok) return;
                            int v = asInt(data, -1);
                            if (v >= 0) {
                                ksVolume = v;
                                publishReadings(false);
                            }
                        }
                    }
                });
        } catch (RuntimeException e) {
            if (host != null) host.log("getVolume: " + e.getMessage());
        }
    }

    private void skipMusic(String command) {
        sendMusicCommand(command, "music " + command);
        setReadingSoon();
    }

    private void sendMusicCommand(String command, final String label) {
        if (host == null) return;
        Map<String, Object> args = new HashMap<String, Object>();
        args.put("command", command);
        try {
            host.executeCommand("sendspinControl", args, new PluginHost.CommandCallback() {
                @Override
                public void onResult(boolean ok, Object data, String error) {
                    if (!ok && host != null) host.log(label + ": " + error);
                }
            });
        } catch (RuntimeException e) {
            if (host != null) host.log("sendspinControl " + command + ": " + e.getMessage());
        }
    }

    /**
     * The TV came on: stop whatever the Sendspin player was playing (requirement 1). The pause is
     * verified, because a pause that silently does not land is indistinguishable from the bug this
     * behaviour exists to fix — music playing under the set.
     */
    private void pauseMusicForTv(String reason) {
        if (host == null) return;
        tvMusicPause = "requested (" + reason + ")";
        sendMusicCommand("pause", "music pause (" + reason + ")");
        host.log("music: pause requested (" + reason + ")");
        publishReadings(true);
        verifyPauseForTv(reason, 1);
    }

    /** Read the player back after a pause; retries for a few seconds, then says so in the reading. */
    private void verifyPauseForTv(final String reason, final int attempt) {
        final PluginHost activeHost = host;
        if (activeHost == null) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(PAUSE_CHECK_GAP_MS); } catch (InterruptedException ignored) { return; }
                synchronized (BleTvRemotePlugin.this) {
                    if (host == null) return;
                    try {
                        host.executeCommand("getNowPlaying", new HashMap<String, Object>(),
                            new PluginHost.CommandCallback() {
                                @Override
                                public void onResult(boolean ok, Object data, String error) {
                                    synchronized (BleTvRemotePlugin.this) {
                                        if (host == null) return;
                                        if (!ok || !(data instanceof Map)) {
                                            if (attempt < PAUSE_CHECK_TRIES) {
                                                verifyPauseForTv(reason, attempt + 1);
                                            } else {
                                                tvMusicPause = "unconfirmed (" + reason + ")";
                                                publishReadings(true);
                                            }
                                            return;
                                        }
                                        Object playing = ((Map<?, ?>) data).get("playing");
                                        if (!truthful(playing)) {
                                            tvMusicPause = "paused (" + reason + ")";
                                            host.log("music: paused for " + reason
                                                + " (confirmed after " + attempt + ")");
                                            publishReadings(true);
                                            return;
                                        }
                                        // Sendspin pauses through Music Assistant and can take
                                        // seconds to report it; ask again rather than crying fail.
                                        if (attempt == 2) {
                                            host.log("music: still playing after pause ("
                                                + reason + "), asking again");
                                            sendMusicCommand("pause", "music pause retry (" + reason + ")");
                                        }
                                        if (attempt < PAUSE_CHECK_TRIES) {
                                            verifyPauseForTv(reason, attempt + 1);
                                        } else {
                                            tvMusicPause = "STILL PLAYING (" + reason + ")";
                                            host.log("music: pause not confirmed after "
                                                + PAUSE_CHECK_TRIES + " checks (" + reason + ")");
                                            publishReadings(true);
                                        }
                                    }
                                }
                            });
                    } catch (RuntimeException e) {
                        tvMusicPause = "unconfirmed (" + reason + ")";
                        host.log("pause check: " + e.getMessage());
                    }
                }
            }
        }, "ble-tv-pause-check").start();
    }

    private void refreshVoiceState() {
        if (host == null) return;
        try {
            host.executeCommand("getVoiceState", new HashMap<String, Object>(),
                new PluginHost.CommandCallback() {
                    @Override
                    public void onResult(boolean ok, Object data, String error) {
                        synchronized (BleTvRemotePlugin.this) {
                            if (!ok || !(data instanceof Map)) return;
                            Object st = ((Map<?, ?>) data).get("state");
                            if (st != null) voiceState = String.valueOf(st).toLowerCase(Locale.US);
                            publishReadings(true);
                        }
                    }
                });
        } catch (UnsupportedOperationException ignored) {
        } catch (RuntimeException e) {
            host.log("getVoiceState: " + e.getMessage());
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
        if (last != null && t - last < KeyRouter.UNKNOWN_GAP_MS) return;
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
        final String label = body.length() > 40 ? body.substring(0, 40) : body;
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
                        // A drifted webhook id answers 404 and used to look exactly like success:
                        // the press was swallowed upstream and the viewer saw nothing happen.
                        if (host != null) host.log("webhook " + code + " for " + label);
                    }
                } catch (Exception e) {
                    // fire-and-forget, but say when it never arrived
                    if (host != null) host.log("webhook failed for " + label + ": " + e.getMessage());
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
        return KeyRouter.matchesNavApp(activeAppState, tvNavApps);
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
        // Named apart from the field: a local called voiceState shadowed the
        // satellite state and the reading showed the key label instead.
        String lastVoiceKey = lastKeyLabel.toUpperCase(Locale.US).contains("SEARCH")
            ? lastKeyLabel : "none";
        publishText("last_key", "Last hardware key", lastKeyLabel);
        publishText("last_voice", "Last voice key", lastVoiceKey);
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
        publishText("voice", "Voice Satellite state",
            voiceState + (voiceBusy() && voiceToggleStop ? " [press stops]" : ""));
        publishText("webhooks", "Webhook ids",
            "vol=" + (volumeWebhookId.length() > 0 ? "set" : "missing")
                + " key=" + (keyWebhookId.length() > 0 ? "set" : "missing")
                + " turn=" + (turnWebhookId.length() > 0 ? "set" : "missing"));
        publishText("silence", "Turn silence switch", silenceEntity + " = " + silenceState);
        publishText("turn_gate", "Turn mute", turnGate);
        publishText("music", "Music (now playing)",
            (musicActive ? musicState : "idle")
                + (musicVolume >= 0 ? " vol=" + musicVolume : " vol=?")
                + (musicTitle.length() > 0 ? " · " + shorten(musicTitle, 28) : "")
                + (tvMusicPause.startsWith("STILL")
                    ? " [TV on, pause FAILED]"
                    : (tvMusicPause.startsWith("paused") ? " [paused for TV]" : ""))
                + (musicKeys ? "" : " [keys off]"));
        publishText("ks_volume", "Kiosk master volume",
            (ksVolume < 0 ? "unknown" : String.valueOf(ksVolume)) + (ksVolumeWhenIdle ? "" : " [keys off]"));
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
            "active_app", "last_action", "webhooks", "silence", "intercom", "voice",
            "turn_gate", "music", "ks_volume"
        }) {
            try { host.removeTextSensor(id); } catch (RuntimeException ignored) {}
        }
    }

    private String statusLine() {
        return "TV " + tvPowerState
            + (isTvNavApp() ? "/" + activeAppState : "")
            + "; IC " + intercomState + (intercomActive() ? "*" : "")
            + "; voice " + voiceState
            + "; music " + (musicActive ? musicState : "idle")
            + "; vol/key webhooks "
            + (volumeWebhookId.length() > 0 && keyWebhookId.length() > 0 ? "ready" : "need ids");
    }

    private boolean tvIsOn() {
        return "on".equals(tvPowerState) || "true".equals(tvPowerState);
    }

    /** A TV power reading that positively said off, so the next on is a real switch-on. */
    private static boolean isOffState(String state) {
        return "off".equals(state) || "false".equals(state);
    }

    // ---- helpers ----------------------------------------------------------

    /**
     * The click that says a press registered. Android's own sound-effect path is the only audio a
     * plugin can reach: the KS plugin API has no sound call, its command allowlist refuses
     * playChime/playSound ("Command is not available through this plugin session"), and a published
     * player's openAudio would take Now Playing from whatever is playing. force skips the setting and
     * the microphone gate, for the testClick command.
     */
    private void rejectKey(boolean force) {
        if (host == null) return;
        if (!force && !keyReject) return;
        if (!force && microphoneBusy()) return;
        if (click == null) click = KeyClick.create(host);
        if (click != null) click.rejected(keyFeedbackVolume);
    }

    /**
     * A soft fall when the assistant starts working. Silent while the microphone is still open
     * (listening) - only the processing window earns it - and silence if the sample did not load.
     */
    private void thinkingCue(boolean force) {
        if (host == null) return;
        if (!force && !voiceThinkingCue) return;
        if (click == null) click = KeyClick.create(host);
        if (click != null) {
            click.working(keyFeedbackVolume);
            host.log("voice thinking cue");
        }
    }

    private boolean microphoneBusy() {
        String voice = voiceState == null ? "" : voiceState.toLowerCase(Locale.US);
        return voice.indexOf("listening") >= 0 || voice.indexOf("processing") >= 0;
    }

    private void clickKey(boolean force) {
        if (host == null) return;
        if (!force && !keyFeedback) return;
        if (!force && microphoneBusy()) return;
        if (click == null) click = KeyClick.create(host);
        if (click != null) click.accepted(keyFeedbackVolume);
    }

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

    private static String stateOf(Map<?, ?> payload) {
        String status = String.valueOf(payload.get("status"));
        Object state = payload.get("state");
        if ("available".equals(status) && state != null) {
            return String.valueOf(state).toLowerCase(Locale.US);
        }
        return status == null ? "unknown" : status.toLowerCase(Locale.US);
    }

    private static String str(Object v, String def) {
        return v == null ? def : String.valueOf(v);
    }

    /** An action setting holds a choice: the host stores {} when nothing is chosen. */
    private static boolean armed(Object value) {
        if (value == null) return false;
        if (value instanceof Map) return !((Map<?, ?>) value).isEmpty();
        String s = String.valueOf(value).trim();
        return s.length() > 2 && !"{}".equals(s) && !"null".equals(s);
    }

    private static boolean truthful(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v == null) return false;
        String s = String.valueOf(v).trim().toLowerCase(Locale.US);
        return "true".equals(s) || "on".equals(s) || "1".equals(s);
    }

    private static int clampVolume(int percent) {
        if (percent < 0) return 0;
        if (percent > 100) return 100;
        return percent;
    }

    /** A percent step a setting can ask for, kept inside something a finger-length hold can use. */
    private static int clampStep(int step) {
        if (step < 1) return 1;
        if (step > 25) return 25;
        return step;
    }

    private static String shorten(String text, int max) {
        if (text == null) return "";
        String t = text.trim();
        return t.length() <= max ? t : t.substring(0, Math.max(0, max - 1)) + "…";
    }

    private void subscribeSafe(String event) {
        if (host == null) return;
        try { host.subscribe(event); } catch (RuntimeException e) {
            host.log("subscribe " + event + ": " + e.getMessage());
        }
    }

    private void unsubscribeSafe(String event) {
        if (host == null) return;
        try { host.unsubscribe(event); } catch (RuntimeException ignored) {}
    }

    /** The player reports its own change right after a command; do not wait for it to paint. */
    private void setReadingSoon() {
        publishReadings(true);
    }

    private static String secret(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v).trim();
        if ("__set__".equals(s) || s.length() == 0) return "";
        return s;
    }

    private static double num(Object v, double def) {
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return def; }
    }

    private static int asInt(Object v, int def) {
        if (v instanceof Number) return ((Number) v).intValue();
        try { return Integer.parseInt(String.valueOf(v)); } catch (Exception e) { return def; }
    }

    private static long now() { return System.currentTimeMillis(); }
}
