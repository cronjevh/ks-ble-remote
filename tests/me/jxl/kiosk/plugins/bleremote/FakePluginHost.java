// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import me.jxl.kiosk.plugins.PluginHost;

/**
 * A {@link PluginHost} that does nothing and remembers everything.
 *
 * What it proves: which command the plugin issued, with which arguments, in which order — the
 * decision half of every behaviour. What it cannot prove: that the device or Home Assistant acts on
 * that command. A fake host agreeing with the plugin is two halves of one assumption, so anything
 * that ends on the set, the speaker or the TV has to be graded on the device (docs/testing.md).
 *
 * Commands answer from canned replies (`reply(...)`), so a test can model a slow provider, an
 * unknown volume, or a script call that fails without touching a network.
 */
public final class FakePluginHost implements PluginHost {

    /** One command the plugin issued. */
    public static final class Call {
        public final String command;
        public final Map<String, Object> args;
        public final long atMs = System.currentTimeMillis();

        Call(String command, Map<String, Object> args) {
            this.command = command;
            this.args = args == null ? new LinkedHashMap<String, Object>() : args;
        }

        public String arg(String key) {
            Object v = args.get(key);
            return v == null ? null : String.valueOf(v);
        }

        @Override
        public String toString() {
            return command + " " + args;
        }
    }

    /** What a command answers. */
    public static final class Answer {
        public final boolean ok;
        public final Object data;
        public final String error;

        private Answer(boolean ok, Object data, String error) {
            this.ok = ok;
            this.data = data;
            this.error = error;
        }

        public static Answer ok(Object data) {
            return new Answer(true, data, null);
        }

        public static Answer fail(String error) {
            return new Answer(false, null, error);
        }
    }

    /** A canned answer, evaluated at call time so it can count calls or change its mind. */
    public interface Reply {
        Answer answer(Call call);
    }

    private final List<Call> commands = new CopyOnWriteArrayList<Call>();
    private final List<Map<String, Object>> haMessages =
        new CopyOnWriteArrayList<Map<String, Object>>();
    private final List<String> triggers = new CopyOnWriteArrayList<String>();
    private final List<String> actions = new CopyOnWriteArrayList<String>();
    private final List<String> logs = new CopyOnWriteArrayList<String>();
    private final List<String> subscriptions = new CopyOnWriteArrayList<String>();
    private final Map<String, String> textSensors = new ConcurrentHashMap<String, String>();
    private final Map<String, Reply> replies = new ConcurrentHashMap<String, Reply>();

    /** Whether a script/service call reports success. A failed script is what earns the webhook fallback. */
    public volatile boolean serviceCallsOk = true;
    /** Where Home Assistant lives. Empty keeps webhook posts off the network in tests. */
    public volatile String haBaseUrl = "";
    /** Seconds-scaled delay for every command, to model a slow provider. */
    public volatile long commandDelayMs;

    // ---- arranging answers ------------------------------------------------

    public FakePluginHost reply(String command, Reply reply) {
        replies.put(command, reply);
        return this;
    }

    public FakePluginHost replyData(String command, final Object data) {
        return reply(command, new Reply() {
            @Override public Answer answer(Call call) { return Answer.ok(data); }
        });
    }

    // ---- reading what happened --------------------------------------------

    public List<Call> calls(String command) {
        List<Call> out = new ArrayList<Call>();
        for (Call call : commands) {
            if (call.command.equals(command)) out.add(call);
        }
        return out;
    }

    public int count(String command) {
        return calls(command).size();
    }

    public List<Call> allCalls() {
        return Collections.unmodifiableList(new ArrayList<Call>(commands));
    }

    public List<Map<String, Object>> haMessages() {
        return Collections.unmodifiableList(new ArrayList<Map<String, Object>>(haMessages));
    }

    public List<String> triggers() {
        return Collections.unmodifiableList(new ArrayList<String>(triggers));
    }

    public List<String> actions() {
        return Collections.unmodifiableList(new ArrayList<String>(actions));
    }

    public List<String> logs() {
        return Collections.unmodifiableList(new ArrayList<String>(logs));
    }

    public List<String> logsContaining(String needle) {
        List<String> out = new ArrayList<String>();
        for (String line : logs) {
            if (line.toLowerCase(Locale.US).indexOf(needle.toLowerCase(Locale.US)) >= 0) out.add(line);
        }
        return out;
    }

    public List<String> subscriptions() {
        return Collections.unmodifiableList(new ArrayList<String>(subscriptions));
    }

    /** The last published state of one text sensor, or null while it has none. */
    public String sensor(String key) {
        return textSensors.get(key);
    }

    public Map<String, String> sensors() {
        return new LinkedHashMap<String, String>(textSensors);
    }

    /** The ha message of a service call, by domain and service, or null. */
    public Map<String, Object> serviceCall(String domain, String service) {
        for (Map<String, Object> msg : haMessages) {
            if (!"call_service".equals(msg.get("type"))) continue;
            if (!domain.equals(msg.get("domain"))) continue;
            if (service.equals(msg.get("service"))) return msg;
        }
        return null;
    }

    /** Custom events fired through Home Assistant, by event type. */
    public List<Map<String, Object>> events(String eventType) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> msg : haMessages) {
            if (!"fire_event".equals(msg.get("type"))) continue;
            if (eventType.equals(msg.get("event_type"))) out.add(msg);
        }
        return out;
    }

    // ---- PluginHost -------------------------------------------------------

    @Override
    public void executeCommand(String command, Map<String, Object> arguments,
                               CommandCallback callback) {
        Call call = new Call(command, arguments == null ? null : new LinkedHashMap<String, Object>(arguments));
        commands.add(call);
        if (commandDelayMs > 0) {
            try {
                Thread.sleep(commandDelayMs);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        Reply reply = replies.get(command);
        Answer answer = reply == null ? Answer.fail("no reply configured for " + command) : reply.answer(call);
        if (callback != null) callback.onResult(answer.ok, answer.data, answer.error);
    }

    @Override
    public void subscribe(String event) {
        subscriptions.add(event);
    }

    @Override
    public void unsubscribe(String event) {
        subscriptions.remove(event);
    }

    @Override
    public void haCall(Map<String, Object> message, CommandCallback callback) {
        haMessages.add(message == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(message));
        if (callback != null) {
            if (serviceCallsOk) callback.onResult(true, null, null);
            else callback.onResult(false, null, "500: script refused");
        }
    }

    @Override
    public void fireTrigger(String id) {
        triggers.add(id);
    }

    @Override
    public void runAction(String setting, CommandCallback callback) {
        actions.add(setting);
        // The device answers exactly this when the action slot holds no choice.
        if (callback != null) callback.onResult(false, null, "No action is chosen");
    }

    @Override
    public void publishTextSensor(String key, String name, String state) {
        textSensors.put(key, state);
    }

    @Override
    public void removeTextSensor(String key) {
        textSensors.remove(key);
    }

    @Override
    public void publishStatusTile(String key, String title, String level, String text) {
        textSensors.put("tile:" + key, level + " " + text);
    }

    @Override
    public void removeStatusTile(String key) {
        textSensors.remove("tile:" + key);
    }

    @Override
    public void updateSettings(Map<String, Object> values) {
        logs.add("updateSettings " + values);
    }

    @Override
    public String assetPath(String name) {
        return null;
    }

    @Override
    public void status(String message, boolean error) {
        logs.add((error ? "status(error) " : "status ") + message);
    }

    @Override
    public void log(String message) {
        logs.add(message);
    }

    @Override
    public void showWindow(String title, String message, String buttonLabel) {
    }

    @Override
    public void hideWindow() {
    }

    // ---- small helpers for building payloads ------------------------------

    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            out.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return out;
    }
}
