package com.byd.dglab.integration.bydspeed;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Owns one authorized, read-only localhost ADB speed session. Call from the main thread. */
public final class BydSpeedReader {
    public interface Listener {
        void onSpeed(double kmh);
        void onStatus(String message);
        void onUnavailable(String message);
    }

    public static final long STALE_MS = 3000;
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile AdbClient client;
    private volatile int generation;
    private boolean running, destroyed, hasSample;
    private long lastSample;
    private String lastError = "";
    private Runnable staleCheck;

    public BydSpeedReader(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("byd_speed_reader", Context.MODE_PRIVATE);
    }

    public static String config(Context context) {
        return preferences(context).getString("config", ReadConfig.defaults());
    }

    public static int port(Context context) {
        return preferences(context).getInt("port", 5555);
    }

    public static void saveConfig(Context context, int port, String config) throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("端口范围为 1–65535");
        new ReadConfig(config);
        if (config.getBytes(StandardCharsets.UTF_8).length > 2200)
            throw new IllegalArgumentException("配置内容过长");
        preferences(context).edit().putInt("port", port).putString("config", config).apply();
    }

    public void start() {
        if (running || destroyed) return;
        if (Build.VERSION.SDK_INT < 26) {
            listener.onUnavailable("BYD ADB 取速需要 Android 8.0 或以上系统");
            return;
        }
        String raw = config(context);
        final int localPort = port(context);
        try {
            new ReadConfig(raw);
            if (localPort < 1 || localPort > 65535) throw new IllegalArgumentException("ADB 端口无效");
        } catch (Exception e) {
            listener.onUnavailable("BYD 读取设置无效：" + e.getMessage());
            return;
        }
        running = true;
        hasSample = false;
        lastSample = 0;
        lastError = "";
        final int session = ++generation;
        listener.onStatus("正在连接车机本机 ADB 127.0.0.1:" + localPort);
        staleCheck = new Runnable() {
            @Override public void run() {
                if (session != generation || !running) return;
                if (lastSample != 0 && SystemClock.elapsedRealtime() - lastSample > STALE_MS) {
                    lastSample = 0;
                    lastError = "BYD 车速数据已过期";
                    listener.onUnavailable(lastError);
                }
                main.postDelayed(this, 500);
            }
        };
        main.postDelayed(staleCheck, 500);
        worker.execute(() -> read(session, localPort, raw));
    }

    @androidx.annotation.RequiresApi(26)
    private void read(int session, int port, String raw) {
        AdbClient transport = null;
        String finish = "BYD 读取进程已结束，请重新连接";
        try {
            KeyPair key = loadKey(context);
            if (session != generation) return;
            transport = new AdbClient(key);
            client = transport;
            if (session != generation) return;
            transport.connect("127.0.0.1", port,
                    message -> post(session, () -> listener.onStatus(message)));
            String encoded = Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
            String command = "CLASSPATH=" + quote(context.getApplicationInfo().sourceDir)
                    + " app_process /system/bin --nice-name=byd_dglab_speed "
                    + SpeedProbe.class.getName() + " " + quote(encoded);
            post(session, () -> listener.onStatus("正在识别 BYD 车速读取接口"));
            transport.shell(command, line -> post(session, () -> handleLine(line)));
        } catch (Exception e) {
            finish = "BYD 连接或读取失败：" + e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (transport != null) transport.close();
            String result = finish;
            post(session, () -> {
                running = false;
                client = null;
                lastSample = 0;
                if (staleCheck != null) main.removeCallbacks(staleCheck);
                listener.onUnavailable(lastError.isEmpty()
                        ? result + (hasSample ? "" : "，未获取到车速") : lastError);
            });
        }
    }

    private void handleLine(String line) {
        if (!line.startsWith("BYDSPEED ")) {
            if (!line.isEmpty()) listener.onStatus(line);
            return;
        }
        try {
            JSONObject event = new JSONObject(line.substring(9));
            String type = event.optString("type");
            if ("speed".equals(type)) {
                double speed = SpeedCodec.validate(event.getDouble("kmh"));
                lastSample = SystemClock.elapsedRealtime();
                hasSample = true;
                lastError = "";
                listener.onSpeed(speed);
            } else if ("error".equals(type)) {
                lastSample = 0;
                String error = "BYD 读取失败：" + event.optString("message");
                if (!error.equals(lastError)) listener.onUnavailable(error);
                lastError = error;
            } else if ("log".equals(type)) {
                listener.onStatus(event.optString("message"));
            }
        } catch (Exception e) {
            lastSample = 0;
            listener.onUnavailable("BYD 输出解析失败：" + e.getMessage());
        }
    }

    public void stop() {
        ++generation;
        running = false;
        lastSample = 0;
        if (staleCheck != null) main.removeCallbacks(staleCheck);
        AdbClient previous = client;
        client = null;
        if (previous != null && Build.VERSION.SDK_INT >= 26) previous.close();
    }

    public void close() {
        stop();
        destroyed = true;
        worker.shutdownNow();
    }

    private void post(int session, Runnable action) {
        main.post(() -> { if (!destroyed && session == generation) action.run(); });
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static synchronized KeyPair loadKey(Context context) throws Exception {
        // Authorization material must never be restored to a different device via backup.
        File file = new File(context.getNoBackupFilesDir(), "byd-adb-rsa.bin");
        if (file.exists()) {
            try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
                byte[] privateKey = readKeyPart(input), publicKey = readKeyPart(input);
                KeyFactory factory = KeyFactory.getInstance("RSA");
                return new KeyPair(factory.generatePublic(new X509EncodedKeySpec(publicKey)),
                        factory.generatePrivate(new PKCS8EncodedKeySpec(privateKey)));
            }
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        File temp = new File(context.getNoBackupFilesDir(), "byd-adb-rsa.tmp");
        try (DataOutputStream output = new DataOutputStream(new FileOutputStream(temp))) {
            byte[] privateKey = pair.getPrivate().getEncoded(), publicKey = pair.getPublic().getEncoded();
            output.writeInt(privateKey.length); output.write(privateKey);
            output.writeInt(publicKey.length); output.write(publicKey);
        }
        if (!temp.renameTo(file)) throw new IOException("保存 ADB 密钥失败");
        return pair;
    }

    private static byte[] readKeyPart(DataInputStream input) throws IOException {
        int length = input.readInt();
        if (length < 1 || length > 8192) throw new IOException("ADB 密钥文件损坏");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return bytes;
    }
}
