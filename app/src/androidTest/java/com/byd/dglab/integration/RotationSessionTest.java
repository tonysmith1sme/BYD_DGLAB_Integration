package com.byd.dglab.integration;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.junit.Test;

/** Run on an Android tablet/emulator with rotation enabled. No hardware output is requested. */
public class RotationSessionTest {
    @Test public void rotationKeepsSocketPairingLogsAndUnsavedEdits() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences prefs = context.getSharedPreferences("WebSocketConfig", Context.MODE_PRIVATE);
        Map<String, ?> previous = prefs.getAll();
        int port;
        try (ServerSocket reservation = new ServerSocket(0)) { port = reservation.getLocalPort(); }
        prefs.edit().putBoolean("disclaimer_shown", true)
                .putString("server_url", "ws://127.0.0.1:" + port).commit();
        WebSocketClient phone = null;
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<MainActivity> original = new AtomicReference<>();
            AtomicReference<WebSocketService> service = new AtomicReference<>();
            scenario.onActivity(activity -> {
                original.set(activity);
                try {
                    Field field = MainActivity.class.getDeclaredField("webSocketService");
                    field.setAccessible(true);
                    service.set((WebSocketService) field.get(activity));
                } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                activity.findViewById(R.id.connectButton).performClick();
            });
            waitUntil(() -> service.get().isConnected());
            String qr = service.get().getQrCodeContent();
            String endpoint = URLDecoder.decode(qr.substring(qr.indexOf("&url=") + 5), "UTF-8");
            BlockingQueue<String> frames = new LinkedBlockingQueue<>();
            phone = new WebSocketClient(URI.create(endpoint)) {
                @Override public void onOpen(ServerHandshake handshake) { }
                @Override public void onMessage(String text) { frames.add(text); }
                @Override public void onClose(int code, String reason, boolean remote) { }
                @Override public void onError(Exception error) { }
            };
            assertTrue(phone.connectBlocking(5, TimeUnit.SECONDS));
            waitUntil(() -> service.get().isPaired());
            scenario.onActivity(activity -> {
                activity.onResponseReceived("diagnostic", "rotation-session-marker");
                ((EditText) activity.findViewById(R.id.reportMultiplierEditText)).setText("1.7");
            });
            for (int orientation : new int[]{ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE}) {
                scenario.onActivity(activity -> activity.setRequestedOrientation(orientation));
                int expected = orientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        ? Configuration.ORIENTATION_LANDSCAPE : Configuration.ORIENTATION_PORTRAIT;
                waitUntil(() -> {
                    AtomicReference<Boolean> reached = new AtomicReference<>(false);
                    scenario.onActivity(activity -> reached.set(activity.getResources()
                            .getConfiguration().orientation == expected));
                    return reached.get();
                });
                scenario.onActivity(activity -> {
                    assertSame(original.get(), activity);
                    assertTrue(service.get().isConnected());
                    assertTrue(service.get().isPaired());
                    assertEquals(qr, service.get().getQrCodeContent());
                    assertTrue(((TextView) activity.findViewById(R.id.logTextView))
                            .getText().toString().contains("rotation-session-marker"));
                    assertEquals("1.7", ((EditText) activity.findViewById(R.id.reportMultiplierEditText))
                            .getText().toString());
                    assertFalse(activity.findViewById(R.id.connectButton).isEnabled());
                    assertTrue(activity.findViewById(R.id.disconnectButton).isEnabled());
                });
                frames.clear(); phone.send("{\"type\":\"ping\"}");
                boolean pong = false;
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() < deadline && !pong) {
                    String frame = frames.poll(100, TimeUnit.MILLISECONDS);
                    pong = frame != null && frame.contains("\"type\":\"pong\"");
                }
                assertTrue("Phone must still exchange frames after rotation", pong);
            }
        } finally {
            if (phone != null) phone.closeBlocking();
            SharedPreferences.Editor restore = prefs.edit().clear();
            for (Map.Entry<String, ?> entry : previous.entrySet()) {
                Object v = entry.getValue(); String k = entry.getKey();
                if (v instanceof String) restore.putString(k, (String) v);
                else if (v instanceof Boolean) restore.putBoolean(k, (Boolean) v);
                else if (v instanceof Integer) restore.putInt(k, (Integer) v);
                else if (v instanceof Long) restore.putLong(k, (Long) v);
                else if (v instanceof Float) restore.putFloat(k, (Float) v);
            }
            restore.commit();
        }
    }
    private static void waitUntil(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(50);
        assertTrue("Timed out waiting for session/configuration", condition.getAsBoolean());
    }
}
