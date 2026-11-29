package com.byd.dglab.integration;

import com.google.gson.JsonObject;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.byd.dglab.integration.SocketProtocolHelper.*;

public class SocketProtocolHelperTest {
    private final SocketProtocolHelper helper = new SocketProtocolHelper();
    @Test public void qrUsesOfficialV4AppLinkAndTidQuery() {
        String qr = helper.generateQrCodeContent("ws://192.168.1.2:9999/v4/", "1234abcd");
        assertEquals("https://dungeon-lab.cn/s/?v=1&action=socket&url=ws%3A%2F%2F192.168.1.2%3A9999%2Fv4%2F%3Ftid%3D1234abcd", qr);
        assertEquals("1234abcd", helper.extractClientIdFromQrContent(qr));
        assertEquals("ws://192.168.1.2:9999/v4/?tid=1234abcd", helper.endpointFromQr(qr));
        assertNull(helper.extractClientIdFromQrContent("unrelated"));
    }
    @Test public void operationsUseNativeChannelsStringSlotsAndRpcEnvelope() {
        JsonObject frame = request("app", "device.op", operationParams("slot-a", intensity(channel(1), 3, 25)));
        assertEquals("message", string(frame, "type"));
        assertEquals("app", string(frame, "clientId"));
        JsonObject rpc = frame.getAsJsonObject("data");
        assertEquals("req", string(rpc, "t"));
        assertEquals("device.op", string(rpc, "m"));
        assertFalse(string(rpc, "reqId").isEmpty());
        JsonObject params = rpc.getAsJsonObject("data");
        assertEquals("slot-a", string(params, "s"));
        assertEquals(0, params.get("c").getAsInt());
        assertEquals(3, params.get("t").getAsInt());
        assertEquals(25, params.get("v").getAsInt());
        assertTrue(params.get("im").getAsBoolean());
        assertFalse(params.has("ops"));
        assertFalse(params.has("slotId"));
    }
    @Test public void durationHasExactFrameCountAndReplacementScope() {
        JsonObject op = operationParams("slot", pulse(1, Constants.WAVEFORM_A, 5));
        assertEquals(50, op.getAsJsonArray("v").size());
        assertEquals(5000, op.get("d").getAsInt());
        assertEquals(0, op.get("t").getAsInt());
        assertEquals(1, op.get("c").getAsInt());
        assertTrue(op.get("im").getAsBoolean());
    }
    @Test public void numericFieldsDoNotDependOnLocale() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("ar", "EG"));
            assertEquals(30, parse(intensity(0, 3, 30).toString()).get("v").getAsInt());
            assertEquals(0, intensity(1, 7, 0).get("v").getAsInt());
        } finally { Locale.setDefault(original); }
    }
    @Test public void rejectsUnsafeOrMalformedOperations() {
        assertThrows(IllegalArgumentException.class, () -> intensity(0, 7, 20));
        assertThrows(IllegalArgumentException.class, () -> channel(0));
        assertThrows(IllegalArgumentException.class, () -> pulse(0, "[]", 1));
        assertThrows(IllegalArgumentException.class, () -> pulse(0, "[\"ABC\"]", 1));
        assertThrows(IllegalArgumentException.class, () -> pulse(0, "[\"0A0A0A0AFFFFFFFF\"]", 1));
        assertNull(parse("[]"));
        assertNull(parse("invalid json"));
    }
}
