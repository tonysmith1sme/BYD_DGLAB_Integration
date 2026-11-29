package com.byd.dglab.integration;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.UUID;

/** DG-LAB V4 JSON RPC and QR encoding. */
public final class SocketProtocolHelper {
    public static JsonObject parse(String text) {
        try {
            JsonElement value = JsonParser.parseString(text);
            return value.isJsonObject() ? value.getAsJsonObject() : null;
        } catch (RuntimeException e) { return null; }
    }

    public static String string(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : "";
    }

    public static JsonObject packet(String type) {
        JsonObject result = new JsonObject();
        result.addProperty("type", type);
        return result;
    }

    public static JsonObject request(String target, String method, JsonObject params) {
        JsonObject rpc = new JsonObject();
        rpc.addProperty("t", "req");
        rpc.addProperty("reqId", UUID.randomUUID().toString());
        rpc.addProperty("m", method);
        if (params != null) rpc.add("data", params);
        JsonObject result = packet("message");
        result.addProperty("clientId", target);
        result.add("data", rpc);
        return result;
    }

    /** Public UI channels are 1/2; V4 device channels are 0/1. */
    public static int channel(int uiChannel) {
        if (uiChannel != 1 && uiChannel != 2) throw new IllegalArgumentException("Invalid channel");
        return uiChannel - 1;
    }

    public static JsonObject intensity(int channel, int type, int value) {
        if (channel < 0 || channel > 1 || (type != 3 && type != 7)
                || (type == 7 && value != 0) || value < -200 || value > 200)
            throw new IllegalArgumentException("Invalid V4 intensity operation");
        JsonObject op = new JsonObject();
        op.addProperty("t", type);
        op.addProperty("c", channel);
        op.addProperty("v", value);
        op.addProperty("d", 0);
        return op;
    }

    public static JsonObject pulse(int channel, String waveform, int seconds) {
        if (channel < 0 || channel > 1 || seconds < 1 || seconds > 30)
            throw new IllegalArgumentException("Invalid pulse channel/duration");
        JsonElement parsed = JsonParser.parseString(waveform);
        if (!parsed.isJsonArray() || parsed.getAsJsonArray().size() == 0)
            throw new IllegalArgumentException("Empty pulse data");
        JsonArray frames = parsed.getAsJsonArray();
        for (JsonElement frame : frames) {
            if (!frame.isJsonPrimitive() || !frame.getAsJsonPrimitive().isString()
                    || !frame.getAsString().matches("[0-9a-fA-F]{16}"))
                throw new IllegalArgumentException("Invalid COYOTE_030 pulse frame");
            String hex = frame.getAsString();
            for (int i = 0; i < 8; i += 2) {
                int frequency = Integer.parseInt(hex.substring(i, i + 2), 16);
                if (frequency < 10 || frequency > 240) throw new IllegalArgumentException("Invalid pulse frequency");
            }
            for (int i = 8; i < 16; i += 2)
                if (Integer.parseInt(hex.substring(i, i + 2), 16) > 100)
                    throw new IllegalArgumentException("Invalid pulse strength");
        }
        // Each eight-byte frame lasts 100 ms on the 3.0 device.
        JsonArray output = new JsonArray();
        for (int i = 0; i < seconds * 10; i++) output.add(frames.get(i % frames.size()).getAsString());
        JsonObject op = new JsonObject();
        op.addProperty("t", 0);
        op.addProperty("c", channel);
        op.add("v", output);
        op.addProperty("d", seconds * 1000);
        return op;
    }

    public static JsonObject operationParams(String slotId, JsonObject operation) {
        JsonObject params = operation.deepCopy();
        params.addProperty("s", slotId);
        params.addProperty("p", 1);
        params.addProperty("im", true);
        return params;
    }

    public String generateQrCodeContent(String endpoint, String controllerId) {
        try {
            URI uri = new URI(endpoint);
            if (!"ws".equals(uri.getScheme()) && !"wss".equals(uri.getScheme()))
                throw new IllegalArgumentException("Invalid WebSocket scheme");
            String query = uri.getRawQuery();
            String target = endpoint + (query == null ? "?" : "&") + "tid="
                    + URLEncoder.encode(controllerId, "UTF-8");
            return Constants.QR_CODE_PREFIX + URLEncoder.encode(target, "UTF-8");
        } catch (Exception e) { throw new IllegalArgumentException("Invalid QR endpoint", e); }
    }

    public String endpointFromQr(String qr) {
        if (qr == null || !qr.startsWith(Constants.QR_CODE_PREFIX)) return null;
        try { return URLDecoder.decode(qr.substring(Constants.QR_CODE_PREFIX.length()), "UTF-8"); }
        catch (Exception e) { return null; }
    }

    public String extractClientIdFromQrContent(String qr) {
        String endpoint = endpointFromQr(qr);
        try {
            if (endpoint == null) return null;
            URI uri = new URI(endpoint);
            if (!"ws".equals(uri.getScheme()) && !"wss".equals(uri.getScheme())) return null;
            for (String pair : uri.getRawQuery().split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2 && "tid".equals(parts[0])) return URLDecoder.decode(parts[1], "UTF-8");
            }
        } catch (Exception ignored) { }
        return null;
    }
}
