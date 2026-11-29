package com.byd.dglab.integration.v4;

import static com.byd.dglab.integration.SocketProtocolHelper.*;
import com.google.gson.JsonObject;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.InvalidDataException;
import org.java_websocket.exceptions.InvalidHandshakeException;
import org.java_websocket.framing.Framedata;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.handshake.HandshakeBuilder;
import org.java_websocket.handshake.ServerHandshakeBuilder;
import org.java_websocket.server.WebSocketServer;

/** A LAN V4 relay. Application payloads remain opaque to the relay. */
public final class V4RelayServer extends WebSocketServer {
    private static final class UpgradeConnectionDraft extends Draft_6455 {
        @Override public HandshakeBuilder postProcessHandshakeResponseAsServer(
                ClientHandshake request, ServerHandshakeBuilder response) throws InvalidHandshakeException {
            HandshakeBuilder result = super.postProcessHandshakeResponseAsServer(request, response);
            // DG-LAB's Android interceptor appends Connection: close. Do not echo it:
            // OkHttp requires the upgrade response to contain only Connection: Upgrade.
            result.put("Connection", "Upgrade");
            return result;
        }
        @Override public Draft copyInstance() { return new UpgradeConnectionDraft(); }
    }
    public interface Listener {
        void onStarted();
        void onFailure(Exception error);
        default void onDiagnostic(String message) { }
    }
    private static final class Session {
        final String id = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        final Map<String, WebSocket> clients = new LinkedHashMap<>();
        WebSocket controller;
        boolean isController;
        long idleSince = System.nanoTime();
        int missedPongs;
        final long openedAt = System.nanoTime();
        int receivedFrames;
        int sentFrames;
    }
    private final String path;
    private final Listener listener;
    private final Map<WebSocket, Session> sessions = new LinkedHashMap<>();
    private final Map<String, WebSocket> controllers = new LinkedHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "dglab-v4-relay"); t.setDaemon(true); return t;
    });
    private final long idleTimeoutMs;
    private long lastPingNanos = System.nanoTime();

    public V4RelayServer(InetSocketAddress address, String path, Listener listener) {
        this(address, path, listener, 300000);
    }

    public V4RelayServer(InetSocketAddress address, String path, Listener listener, long idleTimeoutMs) {
        super(address, 2, Collections.<Draft>singletonList(new UpgradeConnectionDraft()));
        this.path = path == null || path.isEmpty() ? "/" : path;
        this.listener = listener;
        this.idleTimeoutMs = idleTimeoutMs;
        setReuseAddr(true);
        setConnectionLostTimeout(0);
    }

    @Override public ServerHandshakeBuilder onWebsocketHandshakeReceivedAsServer(
            WebSocket conn, Draft draft, ClientHandshake request) throws InvalidDataException {
        try {
            if (!path.equals(URI.create(request.getResourceDescriptor()).getPath()))
                throw new IllegalArgumentException("Unknown WebSocket path");
        } catch (IllegalArgumentException e) { throw new InvalidDataException(1008, e.getMessage()); }
        return super.onWebsocketHandshakeReceivedAsServer(conn, draft, request);
    }

    private static String target(String descriptor) {
        String query = URI.create(descriptor).getRawQuery();
        String tid = "";
        if (query == null) return tid;
        for (String pair : query.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length != 2) continue;
            try {
                String key = URLDecoder.decode(parts[0], "UTF-8");
                String value = URLDecoder.decode(parts[1], "UTF-8");
                if ("targetId".equals(key)) return value;
                if ("tid".equals(key)) tid = value;
            } catch (Exception e) { throw new IllegalArgumentException("Invalid query", e); }
        }
        return tid;
    }

    private static JsonObject identified(String type, String id) {
        JsonObject frame = packet(type); frame.addProperty("clientId", id); return frame;
    }
    private void diagnostic(String message) {
        if (listener != null) listener.onDiagnostic(message);
    }
    private static String preview(String value) {
        String line = value.replace('\n', ' ').replace('\r', ' ');
        return line.length() <= 1024 ? line : line.substring(0, 1024) + "…";
    }
    private void send(WebSocket conn, JsonObject frame) {
        if (conn != null && conn.isOpen()) {
            Session s = sessions.get(conn);
            if (s != null && !s.isController && s.controller != null && s.sentFrames++ < 3)
                diagnostic("V4 WS 发送 client=" + s.id + " " + preview(frame.toString()));
            conn.send(frame.toString());
        }
    }
    @Override public synchronized void onOpen(WebSocket conn, ClientHandshake handshake) {
        Session s = new Session();
        while (sessions.values().stream().anyMatch(other -> other.id.equals(s.id))) {
            conn.close(1011, "id_collision"); return;
        }
        sessions.put(conn, s);
        send(conn, identified("hello", s.id));
        String tid;
        try { tid = target(handshake.getResourceDescriptor()); }
        catch (IllegalArgumentException e) { conn.close(1008, "invalid_query"); return; }
        if (tid.isEmpty()) {
            s.isController = true;
            controllers.put(s.id, conn);
            return;
        }
        WebSocket controller = controllers.get(tid);
        if (controller == null || !controller.isOpen()) {
            JsonObject error = packet("error"); error.addProperty("code", "controller_not_found");
            send(conn, error); conn.close(4001, "controller_not_found"); return;
        }
        s.controller = controller;
        diagnostic("V4 WS 接入 client=" + s.id + " remote=" + conn.getRemoteSocketAddress()
                + " target=" + tid);
        Session owner = sessions.get(controller);
        owner.clients.put(s.id, conn);
        owner.idleSince = 0;
        send(conn, identified("controller_attached", owner.id));
        send(controller, identified("client_attached", s.id));
    }

    @Override public synchronized void onMessage(WebSocket conn, String text) {
        Session source = sessions.get(conn);
        if (source != null && !source.isController && source.receivedFrames++ < 3)
            diagnostic("V4 WS 接收 client=" + source.id + " " + preview(text));
        if (text.length() > 262144) { conn.close(1009, "message_too_large"); return; }
        JsonObject frame = parse(text);
        if (frame == null) return;
        String type = string(frame, "type");
        if ("ping".equals(type)) {
            JsonObject pong = packet("pong"); pong.addProperty("ts", System.currentTimeMillis());
            send(conn, pong); return;
        }
        if (!"message".equals(type)) return;
        Session s = sessions.get(conn);
        if (s == null) return;
        JsonObject forwarded = packet("message");
        if (frame.has("data")) forwarded.add("data", frame.get("data"));
        if (s.isController) {
            String id = string(frame, "clientId");
            WebSocket peer = s.clients.get(id);
            if (peer == null || !peer.isOpen()) {
                JsonObject error = packet("error");
                error.addProperty("code", id.isEmpty() ? "bad_request" : "client_not_found");
                if (!id.isEmpty()) error.addProperty("clientId", id);
                else error.addProperty("message", "message.clientId is required");
                send(conn, error); return;
            }
            send(peer, forwarded);
        } else if (s.controller != null) {
            // Always derive the source from this socket, never from caller-supplied IDs.
            forwarded.addProperty("clientId", s.id);
            send(s.controller, forwarded);
        }
    }

    @Override public synchronized void onClose(WebSocket conn, int code, String reason, boolean remote) {
        Session s = sessions.remove(conn);
        if (s == null) return;
        diagnostic("V4 WS 断开 role=" + (s.isController ? "controller" : "APP")
                + " client=" + s.id + " code=" + code + " initiator=" + (remote ? "remote" : "local")
                + " reason=" + preview(reason == null || reason.isEmpty() ? "(empty)" : reason)
                + " durationMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - s.openedAt)
                + " receivedFrames=" + s.receivedFrames);
        if (s.isController) {
            controllers.remove(s.id);
            for (WebSocket peer : new ArrayList<>(s.clients.values())) {
                Session child = sessions.get(peer);
                if (child != null) child.controller = null;
                send(peer, identified("controller_disconnected", s.id));
                peer.close(4000, "controller_disconnected");
            }
        } else if (s.controller != null) {
            Session owner = sessions.get(s.controller);
            if (owner != null) {
                owner.clients.remove(s.id);
                if (owner.clients.isEmpty()) owner.idleSince = System.nanoTime();
                send(s.controller, identified("client_disconnected", s.id));
            }
        }
    }
    @Override public synchronized void onWebsocketPong(WebSocket conn, Framedata frame) {
        Session s = sessions.get(conn); if (s != null) s.missedPongs = 0;
        super.onWebsocketPong(conn, frame);
    }
    private synchronized void heartbeat() {
        for (WebSocket conn : new ArrayList<>(sessions.keySet())) send(conn, packet("heartbeat"));
    }
    private synchronized void maintenance() {
        long now = System.nanoTime();
        boolean pingDue = now - lastPingNanos >= TimeUnit.SECONDS.toNanos(10);
        if (pingDue) lastPingNanos = now;
        for (Map.Entry<WebSocket, Session> entry : new ArrayList<>(sessions.entrySet())) {
            WebSocket conn = entry.getKey(); Session s = entry.getValue();
            if (!conn.isOpen()) continue;
            if (s.isController && s.idleSince != 0
                    && TimeUnit.NANOSECONDS.toMillis(now - s.idleSince) >= idleTimeoutMs) {
                send(conn, packet("idle_timeout")); conn.close(4002, "idle_timeout");
            } else if (pingDue) {
                if (++s.missedPongs > 3) conn.closeConnection(1006, "pong_timeout");
                else conn.sendPing();
            }
        }
    }
    @Override public void onStart() {
        if (timer.isShutdown()) return;
        timer.scheduleAtFixedRate(this::heartbeat, 30, 30, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(this::maintenance, 100, 100, TimeUnit.MILLISECONDS);
        if (listener != null) listener.onStarted();
    }
    @Override public void onError(WebSocket conn, Exception error) {
        diagnostic("V4 WS 异常 remote=" + (conn == null ? "server" : conn.getRemoteSocketAddress())
                + " " + error.getClass().getSimpleName() + ": " + preview(String.valueOf(error.getMessage())));
        if (conn == null) { timer.shutdownNow(); if (listener != null) listener.onFailure(error); }
    }
    public void shutdown() throws InterruptedException { timer.shutdownNow(); stop(1000); }
}
