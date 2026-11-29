package com.byd.dglab.integration.v4;

import static com.byd.dglab.integration.SocketProtocolHelper.string;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;

/** Per-app slot cache; slots.patch is a recursive merge, not a replacement. */
public final class V4DeviceStore {
    private final Map<String, JsonObject> slots = new LinkedHashMap<>();
    public void snapshot(JsonArray devices) {
        slots.clear();
        add(devices);
    }
    private void add(JsonArray devices) {
        if (devices == null) return;
        for (JsonElement value : devices) {
            if (!value.isJsonObject()) continue;
            JsonObject device = value.getAsJsonObject();
            String slot = string(device, "slotId");
            if (!slot.isEmpty()) slots.put(slot, device.deepCopy());
        }
    }
    public void devicesPatch(JsonObject event) {
        JsonArray removed = array(event, "removed");
        if (removed != null) for (JsonElement id : removed)
            if (id.isJsonPrimitive() && id.getAsJsonPrimitive().isString()) slots.remove(id.getAsString());
        add(array(event, "added"));
    }
    public void slotsPatch(JsonArray updates) {
        if (updates == null) return;
        for (JsonElement value : updates) {
            if (!value.isJsonObject()) continue;
            JsonObject update = value.getAsJsonObject();
            JsonObject existing = slots.get(string(update, "slotId"));
            if (existing != null) merge(existing, update);
        }
    }
    private static void merge(JsonObject target, JsonObject patch) {
        for (Map.Entry<String, JsonElement> e : patch.entrySet()) {
            if (e.getValue().isJsonObject() && target.has(e.getKey()) && target.get(e.getKey()).isJsonObject())
                merge(target.getAsJsonObject(e.getKey()), e.getValue().getAsJsonObject());
            else target.add(e.getKey(), e.getValue().deepCopy());
        }
    }
    public JsonObject get(String slot) { return slots.get(slot); }
    public String firstUsable() {
        for (Map.Entry<String, JsonObject> e : slots.entrySet()) if (usable(e.getValue())) return e.getKey();
        return null;
    }
    public static boolean usable(JsonObject device) {
        if (device == null || !"COYOTE_030".equals(string(device, "type"))) return false;
        JsonObject state = object(device, "slotState");
        JsonObject props = object(device, "props");
        if (state == null || !state.has("hasDevice") || !state.get("hasDevice").isJsonPrimitive()
                || !state.get("hasDevice").getAsJsonPrimitive().isBoolean() || !state.get("hasDevice").getAsBoolean()) return false;
        String connection = string(props, "connectState");
        return (connection.isEmpty() || "connected".equals(connection))
                && intensity(device, 0) >= 0 && intensity(device, 1) >= 0;
    }
    public static int intensity(JsonObject device, int channel) {
        JsonObject props = object(device, "props");
        return number(props, channel == 0 ? "intensityA" : "intensityB", -1);
    }
    public static int limit(JsonObject device, int channel, int requested) {
        JsonObject state = object(device, "slotState");
        JsonObject c = object(state, channel == 0 ? "channelA" : "channelB");
        if (c != null && c.has("isMuted") && c.get("isMuted").isJsonPrimitive()
                && c.get("isMuted").getAsJsonPrimitive().isBoolean() && c.get("isMuted").getAsBoolean()) return 0;
        return Math.max(0, Math.min(Math.min(200, number(c, "intensityMax", 200)), requested));
    }
    private static int number(JsonObject object, String key, int fallback) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.get(key).getAsJsonPrimitive().isNumber()) return fallback;
        double n = object.get(key).getAsDouble();
        return Double.isFinite(n) && n >= 0 && n <= 200 ? (int) n : fallback;
    }
    public static JsonObject object(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonObject() ? object.getAsJsonObject(key) : null;
    }
    public static JsonArray array(JsonObject object, String key) {
        return object != null && object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : null;
    }
}
