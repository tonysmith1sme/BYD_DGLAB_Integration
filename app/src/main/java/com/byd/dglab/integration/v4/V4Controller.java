package com.byd.dglab.integration.v4;

import static com.byd.dglab.integration.SocketProtocolHelper.*;
import static com.byd.dglab.integration.v4.V4DeviceStore.*;
import com.google.gson.JsonObject;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

/** V4 controller with correlated task RPCs and one active Coyote 3.0 output target. */
public final class V4Controller extends WebSocketClient {
    public interface Listener {
        void onEvent(String type, String data);
        void onError(String message);
        void onSent(String method, String data);
    }
    private interface Reply { void accept(JsonObject response, String error); }
    private static final class Pending {
        final String client;
        final String method;
        final long deadline;
        final Reply reply;
        Pending(String client, String method, long timeoutMs, Reply reply) {
            this.client = client; this.method = method; this.reply = reply;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        }
    }
    private final Listener listener;
    private final Map<String, V4DeviceStore> apps = new LinkedHashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final int[] desired = {-1, -1};
    private final boolean[] busy = new boolean[2];
    private final boolean[] awaitingFeedback = new boolean[2];
    private final boolean[] forceZero = new boolean[2];
    private final int[] feedbackBaseline = new int[2];
    private final int[] feedbackTarget = new int[2];
    private final long[] feedbackDeadline = new long[2];
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "dglab-v4-rpc"); t.setDaemon(true); return t;
    });
    private final long rpcTimeoutMs;
    private String controllerId;
    private String pinnedApp;
    private String pinnedSlot;
    private String selectedApp;
    private String selectedSlot;
    private long selectionGeneration;
    private boolean faulted;
    private boolean closing;

    public V4Controller(URI uri, Listener listener) { this(uri, listener, 5000); }
    public V4Controller(URI uri, Listener listener, long rpcTimeoutMs) {
        super(uri);
        this.listener = listener;
        this.rpcTimeoutMs = rpcTimeoutMs;
        setConnectionLostTimeout(40);
    }
    @Override public synchronized void onOpen(ServerHandshake handshake) {
        if (closing) { close(); return; }
        timer.scheduleAtFixedRate(this::expire, 100, 100, TimeUnit.MILLISECONDS);
    }
    @Override public synchronized void onMessage(String text) {
        if (closing || text.length() > 262144) return;
        JsonObject frame = parse(text);
        if (frame == null) return;
        try {
            String type = string(frame, "type");
            String client = string(frame, "clientId");
            switch (type) {
                case "hello":
                    if (controllerId == null && !client.isEmpty()) {
                        controllerId = client; listener.onEvent("ready", client);
                    }
                    break;
                case "client_attached":
                    if (client.isEmpty() || apps.containsKey(client)) break;
                    if (apps.isEmpty()) { pinnedApp = null; pinnedSlot = null; }
                    apps.put(client, new V4DeviceStore());
                    listener.onEvent("peer", "attached");
                    refresh(client, null);
                    break;
                case "client_disconnected":
                    apps.remove(client);
                    pending.entrySet().removeIf(e -> e.getValue().client.equals(client));
                    if (client.equals(selectedApp)) resetSelection();
                    if (apps.isEmpty()) listener.onEvent("peer", "detached");
                    break;
                case "message":
                    JsonObject data = object(frame, "data");
                    if (data == null || !apps.containsKey(client)) break;
                    if ("resp".equals(string(data, "t"))) response(client, data);
                    else if ("ev".equals(string(data, "t"))) event(client, data);
                    break;
                case "error":
                    if ("client_not_found".equals(string(frame, "code"))) {
                        apps.remove(client);
                        if (client.equals(selectedApp)) resetSelection();
                        pending.entrySet().removeIf(e -> e.getValue().client.equals(client));
                    }
                    listener.onError("V4 relay: " + frame);
                    break;
                case "idle_timeout": listener.onError("V4 idle_timeout"); break;
                case "heartbeat": break;
                default: break;
            }
        } catch (RuntimeException e) { listener.onError("Invalid V4 frame: " + e.getMessage()); }
    }
    private void response(String client, JsonObject data) {
        String id = string(data, "reqId");
        Pending call = pending.get(id);
        if (call == null || !call.client.equals(client)) return;
        if (!data.has("result") && string(data, "error").isEmpty()) return;
        pending.remove(id);
        call.reply.accept(data, string(data, "error"));
    }
    private void event(String client, JsonObject data) {
        V4DeviceStore store = apps.get(client);
        switch (string(data, "ev")) {
            case "devices.snapshot":
                if (array(data, "devices") == null) return;
                store.snapshot(array(data, "devices")); break;
            case "devices.patch": store.devicesPatch(data); break;
            case "slots.patch": store.slotsPatch(array(data, "slots")); break;
            case "custom.action":
                if (data.has("action") && data.get("action").isJsonPrimitive()
                        && data.get("action").getAsJsonPrimitive().isNumber()) {
                    double n = data.get("action").getAsDouble();
                    if (n >= 0 && n <= 9 && n == Math.floor(n))
                        listener.onEvent("diagnostic", "V4 custom.action client=" + client + " action=" + (int) n);
                }
                return;
            default: return;
        }
        selectTarget();
        acceptFeedback(0); acceptFeedback(1);
        pump(0); pump(1);
    }
    private void refresh(String client, Reply after) {
        call(client, "devices.get", null, rpcTimeoutMs, (response, error) -> {
            JsonObject result = response == null ? null : object(response, "result");
            if (error.isEmpty() && array(result, "devices") != null && apps.containsKey(client)) {
                apps.get(client).snapshot(array(result, "devices"));
                selectTarget();
                if (after != null) after.accept(response, "");
            } else {
                String reason = error.isEmpty() ? "invalid_devices_response" : error;
                if (after != null) after.accept(response, reason);
                else listener.onError("V4 devices.get: " + reason);
            }
        });
    }
    private void selectTarget() {
        if (selectedApp != null) {
            V4DeviceStore store = apps.get(selectedApp);
            if (store != null && usable(store.get(selectedSlot))) return;
            // Clear the old slot before dropping its target, when the app is reachable.
            stopOutput();
            resetSelection();
        }
        if (pinnedApp != null) {
            V4DeviceStore store = apps.get(pinnedApp);
            if (store != null && usable(store.get(pinnedSlot))) {
                selectedApp = pinnedApp; selectedSlot = pinnedSlot; faulted = false;
            }
            return;
        }
        for (Map.Entry<String, V4DeviceStore> entry : apps.entrySet()) {
            String slot = entry.getValue().firstUsable();
            if (slot == null) continue;
            selectedApp = entry.getKey(); selectedSlot = slot; faulted = false;
            pinnedApp = selectedApp; pinnedSlot = selectedSlot;
            listener.onEvent("diagnostic", "V4 output target client=" + selectedApp + " slot=" + slot + " type=COYOTE_030");
            return;
        }
    }
    private void resetSelection() {
        selectionGeneration++;
        if (selectedApp != null) {
            String oldApp = selectedApp;
            pending.entrySet().removeIf(e -> e.getValue().client.equals(oldApp)
                    && !"devices.get".equals(e.getValue().method));
        }
        selectedApp = null; selectedSlot = null;
        Arrays.fill(desired, -1); Arrays.fill(busy, false);
        Arrays.fill(awaitingFeedback, false); Arrays.fill(forceZero, false);
        listener.onEvent("outputReset", "");
    }
    public synchronized boolean isPaired() { return !apps.isEmpty(); }
    public synchronized boolean isOutputReady() {
        return isOpen() && selectedApp != null && !faulted && !closing;
    }
    public synchronized void setStrength(int a, int b) {
        if (!isOutputReady()) return;
        if (a <= 0 && b <= 0 && (busy[0] || busy[1])) { stopOutput(); return; }
        forceZero[0] = a <= 0 && desired[0] != 0;
        forceZero[1] = b <= 0 && desired[1] != 0;
        desired[0] = Math.max(0, Math.min(200, a));
        desired[1] = Math.max(0, Math.min(200, b));
        pump(0); pump(1);
    }
    private void pump(int channel) {
        if (!isOutputReady() || busy[channel] || desired[channel] < 0) return;
        JsonObject device = apps.get(selectedApp).get(selectedSlot);
        if (!usable(device)) return;
        int target = limit(device, channel, desired[channel]);
        int actual = intensity(device, channel);
        if (target == actual && !(target == 0 && forceZero[channel])) return;
        final String app = selectedApp;
        final long generation = selectionGeneration;
        JsonObject params = operationParams(selectedSlot,
                intensity(channel, target == 0 ? 7 : 3, target == 0 ? 0 : target - actual));
        busy[channel] = true;
        forceZero[channel] = false;
        feedbackBaseline[channel] = actual;
        feedbackTarget[channel] = target;
        call(app, "device.op", params, rpcTimeoutMs, (response, error) -> {
            if (generation != selectionGeneration) return;
            JsonObject result = response == null ? null : object(response, "result");
            if (!error.isEmpty() || !"completed".equals(string(result, "reason"))) {
                halt("intensity: " + (!error.isEmpty() ? error : string(result, "reason")));
                return;
            }
            // Task completion can precede Bluetooth feedback. An unchanged baseline is
            // not permission to send the same increment again.
            awaitingFeedback[channel] = true;
            feedbackDeadline[channel] = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(rpcTimeoutMs);
            refresh(app, (snapshot, failure) -> {
                if (generation != selectionGeneration) return;
                if (!failure.isEmpty()) { halt("intensity feedback: " + failure); return; }
                acceptFeedback(channel);
            });
        });
    }
    private void acceptFeedback(int channel) {
        if (!awaitingFeedback[channel] || selectedApp == null) return;
        V4DeviceStore store = apps.get(selectedApp);
        int actual = store == null ? -1 : intensity(store.get(selectedSlot), channel);
        if (actual >= 0 && (actual != feedbackBaseline[channel]
                || (feedbackTarget[channel] == 0 && actual == 0))) {
            awaitingFeedback[channel] = false;
            busy[channel] = false;
        }
    }
    public synchronized void sendWaveform(int uiChannel, String waveform, int seconds) {
        if (!isOutputReady()) return;
        JsonObject params = operationParams(selectedSlot, pulse(channel(uiChannel), waveform, seconds));
        long generation = selectionGeneration;
        call(selectedApp, "device.op", params, seconds * 1000L + rpcTimeoutMs, (response, error) -> {
            if (generation != selectionGeneration) return;
            JsonObject result = response == null ? null : object(response, "result");
            String reason = string(result, "reason");
            if (!error.isEmpty() || !("completed".equals(reason) || "replaced".equals(reason)
                    || "cleared".equals(reason) || "cancelled".equals(reason)))
                halt("pulse: " + (error.isEmpty() ? "invalid_task_response" : error));
        });
    }
    public synchronized void stopOutput() {
        Arrays.fill(desired, -1); Arrays.fill(busy, false);
        Arrays.fill(awaitingFeedback, false); Arrays.fill(forceZero, false);
        selectionGeneration++;
        pending.entrySet().removeIf(e -> "device.op".equals(e.getValue().method));
        if (selectedApp == null || !isOpen()) return;
        JsonObject clear = new JsonObject(); clear.addProperty("s", selectedSlot);
        call(selectedApp, "device.op.clear", clear, rpcTimeoutMs, this::stopReply);
        for (int c = 0; c < 2; c++)
            call(selectedApp, "device.op", operationParams(selectedSlot, intensity(c, 7, 0)),
                    rpcTimeoutMs, this::stopReply);
    }
    private void stopReply(JsonObject response, String error) {
        if (!error.isEmpty()) listener.onError("V4 stop: " + error);
    }
    private void halt(String error) {
        if (faulted) return;
        faulted = true;
        listener.onError("V4 output halted: " + error);
        stopOutput();
    }
    private void call(String app, String method, JsonObject params, long timeout, Reply reply) {
        if (closing || !isOpen() || !apps.containsKey(app)) { reply.accept(null, "disconnected"); return; }
        if (pending.size() >= 256) { reply.accept(null, "too_many_pending_requests"); return; }
        JsonObject frame = request(app, method, params);
        String id = string(object(frame, "data"), "reqId");
        pending.put(id, new Pending(app, method, timeout, reply));
        try {
            send(frame.toString());
            listener.onSent(method, frame.toString());
        } catch (RuntimeException e) {
            pending.remove(id); reply.accept(null, "send_failed: " + e.getMessage());
        }
    }
    private synchronized void expire() {
        long now = System.nanoTime();
        for (int c = 0; c < 2; c++)
            if (awaitingFeedback[c] && now >= feedbackDeadline[c]) {
                halt("intensity_feedback_timeout"); break;
            }
        for (Map.Entry<String, Pending> entry : new ArrayList<>(pending.entrySet())) {
            if (entry.getValue().deadline <= now && pending.remove(entry.getKey()) != null)
                entry.getValue().reply.accept(null, "rpc_timeout");
        }
    }
    @Override public synchronized void onClose(int code, String reason, boolean remote) {
        pending.clear(); apps.clear(); resetSelection(); timer.shutdownNow();
        listener.onEvent("closed", code + ":" + reason);
    }
    @Override public void onError(Exception error) { listener.onError("V4 connection: " + error.getMessage()); }
    public synchronized void shutdown() {
        if (closing) return;
        stopOutput();
        closing = true;
        pending.clear(); timer.shutdownNow(); close();
    }
}
