package com.byd.dglab.integration.v4;

import static org.junit.Assert.*;
import static com.byd.dglab.integration.SocketProtocolHelper.*;
import static com.byd.dglab.integration.v4.V4DeviceStore.object;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class V4LoopbackTest {
    private V4RelayServer server;
    private final List<Peer> peers = new ArrayList<>();
    private V4Controller controller;
    private final BlockingQueue<String> readyIds = new LinkedBlockingQueue<>();
    private final List<String> errors = new CopyOnWriteArrayList<>();
    private final List<String> diagnostics = new CopyOnWriteArrayList<>();
    private String endpoint;

    static void until(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue("Timed out waiting for test peer", condition.getAsBoolean());
    }
    static class Peer extends WebSocketClient {
        final BlockingQueue<JsonObject> frames = new LinkedBlockingQueue<>();
        volatile int closeCode;
        Peer(String endpoint) { super(URI.create(endpoint)); }
        @Override public void onOpen(ServerHandshake handshake) { }
        @Override public void onMessage(String text) { JsonObject frame = parse(text); if (frame != null) frames.add(frame); }
        @Override public void onClose(int code, String reason, boolean remote) { closeCode = code; }
        @Override public void onError(Exception e) { }
        JsonObject frame(String type) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                JsonObject frame = frames.poll(50, TimeUnit.MILLISECONDS);
                if (frame != null && type.equals(string(frame, "type"))) return frame;
            }
            throw new AssertionError("Missing frame " + type);
        }
    }
    static final class FakeApp extends Peer {
        final List<JsonObject> requests = new CopyOnWriteArrayList<>();
        final JsonObject device = V4DeviceStoreTest.descriptor();
        volatile boolean holdIntensity;
        volatile boolean holdPulse;
        volatile boolean staleIntensityFeedback;
        volatile int enforcedMaxA = 200;
        FakeApp(String endpoint) { super(endpoint); }
        synchronized JsonArray devices() { JsonArray a = new JsonArray(); a.add(device.deepCopy()); return a; }
        void snapshot() { JsonObject ev = new JsonObject(); ev.addProperty("t","ev"); ev.addProperty("ev","devices.snapshot"); ev.add("devices",devices()); upload(ev); }
        void upload(JsonObject data) { JsonObject frame = packet("message"); frame.add("data",data); send(frame.toString()); }
        @Override public synchronized void onMessage(String text) {
            super.onMessage(text);
            JsonObject outer = parse(text);
            if ("controller_attached".equals(string(outer,"type"))) { snapshot(); return; }
            JsonObject rpc = object(outer,"data");
            if (rpc == null || !"req".equals(string(rpc,"t"))) return;
            requests.add(rpc.deepCopy());
            String method = string(rpc,"m");
            JsonObject params = object(rpc,"data");
            JsonObject result = new JsonObject();
            if ("devices.get".equals(method)) result.add("devices",devices());
            else if ("device.op".equals(method)) {
                int t = params.get("t").getAsInt();
                int c = params.get("c").getAsInt();
                if (t == 0 && holdPulse) return;
                if ((t == 3 || t == 7) && holdIntensity) return;
                if ((t == 3 || t == 7) && !staleIntensityFeedback) {
                    String key = c == 0 ? "intensityA" : "intensityB";
                    JsonObject props = object(device,"props");
                    int v = params.get("v").getAsInt();
                    props.addProperty(key, t == 7 ? 0 : Math.max(0, Math.min(c == 0 ? enforcedMaxA : 200, props.get(key).getAsInt()+v)));
                }
                result.addProperty("type",t); result.addProperty("channel",c);
                result.addProperty("slotId",string(params,"s")); result.addProperty("reason","completed");
            }
            JsonObject response = new JsonObject(); response.addProperty("t","resp");
            response.addProperty("reqId",string(rpc,"reqId")); response.add("result",result); upload(response);
        }
        List<JsonObject> operations(int type) {
            List<JsonObject> result = new ArrayList<>();
            for (JsonObject rpc : requests) {
                JsonObject params = object(rpc,"data");
                if ("device.op".equals(string(rpc,"m")) && params.get("t").getAsInt() == type) result.add(params);
            }
            return result;
        }
    }
    @Before public void startServer() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        server = new V4RelayServer(new InetSocketAddress("127.0.0.1",0), "/v4/", new V4RelayServer.Listener() {
            @Override public void onStarted() { started.countDown(); }
            @Override public void onFailure(Exception error) { errors.add(error.toString()); started.countDown(); }
            @Override public void onDiagnostic(String message) { diagnostics.add(message); }
        });
        server.start(); assertTrue(started.await(5,TimeUnit.SECONDS));
        assertTrue(errors.toString(),errors.isEmpty());
        endpoint = "ws://127.0.0.1:"+server.getPort()+"/v4/";
    }
    @After public void cleanup() throws Exception {
        if (controller != null) { controller.shutdown(); controller.closeBlocking(); }
        for (Peer peer : peers) peer.closeBlocking();
        if (server != null) server.shutdown();
    }
    @Test public void recordsAppCloseReasonAndFirstFrames() throws Exception {
        Peer owner = peer(endpoint);
        String id = string(owner.frame("hello"), "clientId");
        Peer app = peer(endpoint + "?tid=" + id);
        app.frame("controller_attached");
        app.send("{\"type\":\"ping\"}");
        app.frame("pong");
        app.close(1000, "phone_cancelled");
        until(() -> diagnostics.stream().anyMatch(line -> line.contains("reason=phone_cancelled")));
        assertTrue(diagnostics.toString(), diagnostics.stream().anyMatch(line ->
                line.contains("code=1000 initiator=remote reason=phone_cancelled")
                        && line.contains("receivedFrames=1")));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("V4 WS 接收") && line.contains("ping")));
        assertTrue(diagnostics.stream().anyMatch(line -> line.contains("V4 WS 发送") && line.contains("controller_attached")));
    }
    private Peer peer(String url) throws Exception {
        Peer peer = new Peer(url); peers.add(peer); assertTrue(peer.connectBlocking(5,TimeUnit.SECONDS)); return peer;
    }
    private String controller(long timeout) throws Exception {
        controller = new V4Controller(URI.create(endpoint), new V4Controller.Listener() {
            @Override public void onEvent(String type,String data) { if ("ready".equals(type)) readyIds.add(data); }
            @Override public void onError(String error) { errors.add(error); }
            @Override public void onSent(String method,String data) { }
        },timeout);
        assertTrue(controller.connectBlocking(5,TimeUnit.SECONDS));
        String id = readyIds.poll(5,TimeUnit.SECONDS); assertNotNull(id); return id;
    }
    private FakeApp app(String id) throws Exception {
        FakeApp app = new FakeApp(endpoint+"?tid="+id); peers.add(app);
        assertTrue(app.connectBlocking(5,TimeUnit.SECONDS));
        until(controller::isOutputReady);
        until(() -> app.requests.stream().anyMatch(r -> "devices.get".equals(string(r,"m"))));
        return app;
    }
    @Test public void androidConnectionHeadersProduceStrictUpgradeResponseAndWorkingSession() throws Exception {
        Peer owner = peer(endpoint);
        String ownerId = string(owner.frame("hello"), "clientId");
        for (String connection : new String[]{"Upgrade", "Upgrade; close", "Upgrade\r\nConnection: close"}) {
            try (Socket socket = new Socket("127.0.0.1", server.getPort())) {
                socket.setSoTimeout(5000);
                OutputStream out = socket.getOutputStream();
                out.write(("GET /v4/?tid=" + ownerId + " HTTP/1.1\r\n"
                        + "Host: 127.0.0.1:" + server.getPort() + "\r\n"
                        + "Upgrade: websocket\r\nConnection: " + connection + "\r\n"
                        + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n"
                        + "Sec-WebSocket-Version: 13\r\nUser-Agent: okhttp/3.14.9\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                ByteArrayOutputStream header = new ByteArrayOutputStream();
                String response;
                do {
                    int next = in.read(); assertTrue("Incomplete handshake", next >= 0);
                    header.write(next); assertTrue(header.size() < 8192);
                    response = header.toString("US-ASCII");
                } while (!response.endsWith("\r\n\r\n"));
                assertTrue(response, response.startsWith("HTTP/1.1 101 "));
                String connectionValue = null;
                for (String line : response.split("\r\n")) {
                    if (line.regionMatches(true, 0, "Connection:", 0, 11)) {
                        assertNull("Duplicate Connection response header", connectionValue);
                        connectionValue = line.substring(11).trim();
                    }
                }
                assertEquals(response, "Upgrade", connectionValue);
                assertTrue(response, response.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo="));
                String appId = string(readServerFrame(in), "clientId");
                JsonObject attached = readServerFrame(in);
                assertEquals("controller_attached", string(attached, "type"));
                assertEquals(ownerId, string(attached, "clientId"));
                assertEquals(appId, string(owner.frame("client_attached"), "clientId"));
                byte[] payload = ("{\"type\":\"message\",\"data\":{\"t\":\"ev\","
                        + "\"ev\":\"devices.snapshot\",\"devices\":[]}}")
                        .getBytes(StandardCharsets.UTF_8);
                assertTrue(payload.length < 126);
                out.write(0x81); out.write(0x80 | payload.length);
                byte[] mask = {1, 2, 3, 4}; out.write(mask);
                for (int n = 0; n < payload.length; n++) out.write(payload[n] ^ mask[n % 4]);
                out.flush();
                JsonObject delivered = owner.frame("message");
                assertEquals(appId, string(delivered, "clientId"));
                assertEquals("devices.snapshot", string(object(delivered, "data"), "ev"));
            }
        }
    }
    private static JsonObject readServerFrame(DataInputStream in) throws Exception {
        assertEquals("Expected a complete text frame", 0x81, in.readUnsignedByte());
        int length = in.readUnsignedByte();
        assertEquals("Server frames must be unmasked", 0, length & 0x80);
        if (length == 126) length = in.readUnsignedShort();
        assertTrue(length < 65536);
        byte[] body = new byte[length]; in.readFully(body);
        JsonObject frame = parse(new String(body, StandardCharsets.UTF_8));
        assertNotNull(frame); return frame;
    }
    @Test public void relayRoutesBothDirectionsAndPreventsCrossControllerSpoofing() throws Exception {
        Peer a = peer(endpoint); String aId = string(a.frame("hello"),"clientId");
        Peer b = peer(endpoint); String bId = string(b.frame("hello"),"clientId");
        Peer appA = peer(endpoint+"?tid="+aId); String appId = string(appA.frame("hello"),"clientId");
        assertEquals(aId,string(appA.frame("controller_attached"),"clientId"));
        assertEquals(appId,string(a.frame("client_attached"),"clientId"));
        JsonObject command = packet("message"); command.addProperty("clientId",appId); command.addProperty("data","probe");
        b.send(command.toString()); assertEquals("client_not_found",string(b.frame("error"),"code"));
        a.send(command.toString()); JsonObject delivered = appA.frame("message");
        assertFalse(delivered.has("clientId")); assertEquals("probe",delivered.get("data").getAsString());
        command.addProperty("clientId",bId); appA.send(command.toString());
        assertEquals(appId,string(a.frame("message"),"clientId"));
        a.send("{\"type\":\"ping\"}"); assertTrue(a.frame("pong").has("ts"));
        a.send("not-json"); a.send("{\"type\":\"ping\"}"); assertNotNull(a.frame("pong"));
        a.closeBlocking(); assertEquals(aId,string(appA.frame("controller_disconnected"),"clientId"));
        until(() -> appA.closeCode == 4000);
    }
    @Test public void unknownControllerRejectedAndClientDisconnectReported() throws Exception {
        Peer invalid = new Peer(endpoint+"?tid=missing");
        peers.add(invalid); invalid.connect();
        assertEquals("controller_not_found",string(invalid.frame("error"),"code"));
        until(() -> invalid.closeCode == 4001);
        Peer owner = peer(endpoint); String id = string(owner.frame("hello"),"clientId");
        Peer client = peer(endpoint+"?targetId="+id); client.frame("controller_attached");
        String attached = string(owner.frame("client_attached"),"clientId");
        client.closeBlocking(); assertEquals(attached,string(owner.frame("client_disconnected"),"clientId"));
    }
    @Test public void feedbackDrivesRelativeStrengthWithoutAssumingRequestedValueWasApplied() throws Exception {
        FakeApp app = app(controller(1000));
        app.enforcedMaxA = 24;
        controller.setStrength(25,35);
        until(() -> app.operations(3).size() == 2);
        until(() -> app.requests.stream().filter(r -> "devices.get".equals(string(r,"m"))).count() >= 3);
        Thread.sleep(100);
        List<JsonObject> first = app.operations(3);
        assertEquals(15,first.get(0).get("v").getAsInt());
        assertEquals(15,first.get(1).get("v").getAsInt());
        controller.setStrength(25,35);
        until(() -> app.operations(3).size() >= 3);
        assertEquals(1,app.operations(3).get(2).get("v").getAsInt());
        assertTrue(errors.toString(),errors.isEmpty());
    }
    @Test public void pulseUsesStringSlotAndDoesNotTimeOutBeforeItsDuration() throws Exception {
        FakeApp app = app(controller(300)); app.holdPulse = true;
        controller.sendWaveform(2,com.byd.dglab.integration.Constants.WAVEFORM_A,1);
        until(() -> app.operations(0).size() == 1);
        JsonObject pulse = app.operations(0).get(0);
        assertEquals("slot-a",string(pulse,"s"));
        assertEquals(1,pulse.get("c").getAsInt());
        assertEquals(10,pulse.getAsJsonArray("v").size());
        Thread.sleep(450); assertTrue(controller.isOutputReady());
        until(() -> !controller.isOutputReady());
        assertTrue(errors.stream().anyMatch(e -> e.contains("rpc_timeout")));
        until(() -> app.operations(7).size() >= 2);
    }
    @Test public void strengthTimeoutHaltsRatherThanRepeatingAnUncertainIncrement() throws Exception {
        FakeApp app = app(controller(400)); app.holdIntensity = true;
        controller.setStrength(40,50);
        until(() -> app.operations(3).size() == 2);
        controller.setStrength(60,70);
        Thread.sleep(100); assertEquals(2,app.operations(3).size());
        until(() -> !controller.isOutputReady());
        controller.setStrength(80,80);
        assertEquals(2,app.operations(3).size());
        until(() -> app.requests.stream().anyMatch(r -> "device.op.clear".equals(string(r,"m"))));
    }
    @Test public void removingSelectedSlotNeverRedirectsOldOutputToAnotherDevice() throws Exception {
        FakeApp app = app(controller(1000));
        JsonObject other = V4DeviceStoreTest.descriptor(); other.addProperty("slotId","slot-b");
        JsonObject patch = new JsonObject(); patch.addProperty("t","ev"); patch.addProperty("ev","devices.patch");
        JsonArray removed = new JsonArray(); removed.add("slot-a"); patch.add("removed",removed);
        JsonArray added = new JsonArray(); added.add(other); patch.add("added",added); app.upload(patch);
        until(() -> !controller.isOutputReady());
        controller.setStrength(50,50);
        Thread.sleep(100); assertTrue(app.operations(3).isEmpty());
        app.closeBlocking(); until(() -> !controller.isPaired());
    }
    @Test public void stoppingClearsTasksAndUsesOnlyAbsoluteZero() throws Exception {
        FakeApp app = app(controller(1000));
        controller.stopOutput();
        until(() -> app.operations(7).size() == 2);
        assertTrue(app.requests.stream().anyMatch(r -> "device.op.clear".equals(string(r,"m"))));
        for (JsonObject op : app.operations(7)) assertEquals(0,op.get("v").getAsInt());
        int before = app.operations(3).size(); Thread.sleep(100); assertEquals(before,app.operations(3).size());
    }
    @Test public void idleControllerExpiresButAnAttachedControllerStaysAlive() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        V4RelayServer shortLived = new V4RelayServer(new InetSocketAddress("127.0.0.1",0), "/", new V4RelayServer.Listener() {
            @Override public void onStarted() { started.countDown(); }
            @Override public void onFailure(Exception e) { started.countDown(); }
        }, 200);
        try {
            shortLived.start(); assertTrue(started.await(5,TimeUnit.SECONDS));
            Peer idle = peer("ws://127.0.0.1:"+shortLived.getPort()+"/");
            idle.frame("hello"); idle.frame("idle_timeout"); until(() -> idle.closeCode == 4002);
            Peer owner = peer("ws://127.0.0.1:"+shortLived.getPort()+"/");
            String id = string(owner.frame("hello"),"clientId");
            Peer attached = peer("ws://127.0.0.1:"+shortLived.getPort()+"/?tid="+id);
            attached.frame("controller_attached");
            Thread.sleep(350); assertTrue(owner.isOpen());
            attached.closeBlocking(); owner.frame("client_disconnected");
            owner.frame("idle_timeout"); until(() -> owner.closeCode == 4002);
        } finally { shortLived.shutdown(); }
    }
    @Test public void bindingAnOccupiedPortReportsFailureWithoutReadyEvent() throws Exception {
        CountDownLatch failure = new CountDownLatch(1);
        CountDownLatch incorrectlyStarted = new CountDownLatch(1);
        V4RelayServer duplicate = new V4RelayServer(new InetSocketAddress("127.0.0.1",server.getPort()), "/", new V4RelayServer.Listener() {
            @Override public void onStarted() { incorrectlyStarted.countDown(); }
            @Override public void onFailure(Exception e) { failure.countDown(); }
        });
        try {
            duplicate.start(); assertTrue(failure.await(5,TimeUnit.SECONDS));
            assertEquals(1,incorrectlyStarted.getCount());
        } finally { duplicate.shutdown(); }
    }
    @Test public void wrongPathIsRejectedBeforeHello() throws Exception {
        Peer wrong = new Peer("ws://127.0.0.1:"+server.getPort()+"/wrong/"); peers.add(wrong);
        assertFalse(wrong.connectBlocking(5,TimeUnit.SECONDS));
        assertTrue(wrong.frames.isEmpty());
    }

    @Test public void completedTaskWithStaleFeedbackNeverRepeatsItsIncrement() throws Exception {
        FakeApp app = app(controller(400)); app.staleIntensityFeedback = true;
        controller.setStrength(40,50);
        until(() -> app.operations(3).size() == 2);
        until(() -> app.requests.stream().filter(r -> "devices.get".equals(string(r,"m"))).count() >= 3);
        controller.setStrength(60,70);
        Thread.sleep(100); assertEquals(2,app.operations(3).size());
        until(() -> !controller.isOutputReady());
        assertTrue(errors.stream().anyMatch(e -> e.contains("intensity_feedback_timeout")));
        assertEquals(2,app.operations(3).size());
    }
    @Test public void zeroRequestCancelsAnUnconfirmedIncreaseImmediately() throws Exception {
        FakeApp app = app(controller(1000)); app.holdIntensity = true;
        controller.setStrength(40,50);
        until(() -> app.operations(3).size() == 2);
        controller.setStrength(0,0);
        until(() -> app.operations(7).size() == 2);
        assertTrue(app.requests.stream().anyMatch(r -> "device.op.clear".equals(string(r,"m"))));
        assertEquals(2,app.operations(3).size());
    }

}
