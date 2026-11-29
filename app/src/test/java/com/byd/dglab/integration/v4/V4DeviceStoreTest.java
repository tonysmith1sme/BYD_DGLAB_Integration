package com.byd.dglab.integration.v4;

import com.google.gson.JsonObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.byd.dglab.integration.SocketProtocolHelper.parse;
import static com.byd.dglab.integration.v4.V4DeviceStore.*;

public class V4DeviceStoreTest {
    static JsonObject descriptor() {
        return parse("{\"slotId\":\"slot-a\",\"type\":\"COYOTE_030\",\"props\":{\"intensityA\":10,\"intensityB\":20,\"connectState\":\"connected\"},\"slotState\":{\"hasDevice\":true,\"channelA\":{\"intensityMax\":80,\"isMuted\":false,\"comfortLimit\":{\"absoluteMax\":100}}}}");
    }
    @Test public void partialUpdatesPreserveSiblingPropsAndNestedLimits() {
        V4DeviceStore store = new V4DeviceStore();
        com.google.gson.JsonArray initial = new com.google.gson.JsonArray(); initial.add(descriptor()); store.snapshot(initial);
        store.slotsPatch(com.google.gson.JsonParser.parseString("[{\"slotId\":\"slot-a\",\"props\":{\"intensityA\":30},\"slotState\":{\"channelA\":{\"isMuted\":true}}}]").getAsJsonArray());
        assertEquals(30, intensity(store.get("slot-a"), 0));
        assertEquals(20, intensity(store.get("slot-a"), 1));
        assertEquals(0, limit(store.get("slot-a"), 0, 200));
        JsonObject channel = object(object(store.get("slot-a"), "slotState"), "channelA");
        assertEquals(80, channel.get("intensityMax").getAsInt());
        assertEquals(100, object(channel, "comfortLimit").get("absoluteMax").getAsInt());
    }
    @Test public void removedSlotsAndDisconnectedDevicesAreNotSelected() {
        V4DeviceStore store = new V4DeviceStore();
        store.devicesPatch(parse("{\"added\":[" + descriptor() + "]}"));
        assertEquals("slot-a", store.firstUsable());
        assertEquals(80, limit(store.get("slot-a"), 0, 200));
        store.devicesPatch(parse("{\"removed\":[\"slot-a\"]}"));
        assertNull(store.firstUsable());
        store.slotsPatch(com.google.gson.JsonParser.parseString("[{\"slotId\":\"unknown\",\"props\":{\"intensityA\":40}}]").getAsJsonArray());
        assertNull(store.get("unknown"));
        JsonObject disconnected = descriptor(); object(disconnected,"slotState").addProperty("hasDevice",false);
        assertFalse(usable(disconnected));
        JsonObject unsupported = descriptor(); unsupported.addProperty("type","COYOTE_020");
        assertFalse(usable(unsupported));
    }
}
