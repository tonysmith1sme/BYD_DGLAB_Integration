package com.byd.dglab.integration;

import android.os.Handler;
import android.os.Looper;
import com.byd.dglab.integration.v4.V4Controller;
import com.byd.dglab.integration.v4.V4RelayServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Owns the local V4 relay and the application's loopback controller. */
public final class WebSocketService {
    private final ControlCommandListener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final String serverUrl;
    private static final ExecutorService SHUTDOWN_WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "dglab-v4-stop"); thread.setDaemon(true); return thread;
    });
    private V4RelayServer server;
    private V4Controller controller;
    private boolean starting;
    private boolean connected;
    private String qrContent;
    private int generation;

    public WebSocketService(ControlCommandListener listener) { this(listener, Constants.SOCKET_SERVER_URL); }
    public WebSocketService(ControlCommandListener listener, String serverUrl) {
        this.listener = listener; this.serverUrl = serverUrl;
    }
    public synchronized void connect() {
        if (connected || starting) return;
        int token = ++generation;
        starting = true;
        try {
            URI uri = URI.create(serverUrl);
            if (!"ws".equals(uri.getScheme()) || uri.getHost() == null || uri.getPort() < 1
                    || uri.getPort() > 65535 || uri.getRawQuery() != null || uri.getFragment() != null
                    || uri.getUserInfo() != null)
                throw new IllegalArgumentException("本地服务地址需要 ws://主机:端口，可包含路径");
            String path = uri.getPath().isEmpty() ? "/" : uri.getPath();
            String advertised = advertisedEndpoint(uri, path);
            server = new V4RelayServer(new InetSocketAddress(uri.getPort()), path, new V4RelayServer.Listener() {
                @Override public void onStarted() {
                    handler.post(() -> openController(token, uri.getPort(), path, advertised));
                }
                @Override public void onFailure(Exception error) {
                    handler.post(() -> fail(token, error.getMessage()));
                }
                @Override public void onDiagnostic(String message) {
                    handler.post(() -> {
                        synchronized (WebSocketService.this) {
                            if (generation == token) emit("diagnostic", message);
                        }
                    });
                }
            });
            V4RelayServer toStart = server;
            SHUTDOWN_WORKER.execute(toStart::start);
            handler.postDelayed(() -> {
                synchronized (WebSocketService.this) {
                    if (generation == token && starting) fail(token, "V4 服务启动超时");
                }
            }, Constants.CONNECTION_TIMEOUT_MS);
        } catch (Exception error) { fail(token, error.getMessage()); }
    }
    private synchronized void openController(int token, int port, String path, String advertised) {
        if (generation != token || !starting) return;
        controller = new V4Controller(URI.create("ws://127.0.0.1:" + port + path), new V4Controller.Listener() {
            @Override public void onEvent(String type, String data) {
                handler.post(() -> {
                    synchronized (WebSocketService.this) {
                        if (generation != token) return;
                        if ("ready".equals(type)) {
                            qrContent = new SocketProtocolHelper().generateQrCodeContent(advertised, data);
                            connected = true; starting = false;
                            emit("connection", "opened"); emit("qrCode", qrContent);
                        } else if ("closed".equals(type)) {
                            disconnect();
                        } else emit(type, data);
                    }
                });
            }
            @Override public void onError(String message) {
                handler.post(() -> {
                    synchronized (WebSocketService.this) {
                        if (generation == token && listener != null) listener.onError("protocol", message);
                    }
                });
            }
            @Override public void onSent(String method, String data) {
                handler.post(() -> {
                    synchronized (WebSocketService.this) {
                        if (generation == token && listener != null) listener.onCommandSent(method, data);
                    }
                });
            }
        });
        controller.connect();
    }
    private synchronized void fail(int token, String message) {
        if (generation != token) return;
        disconnect();
        if (listener != null) listener.onError("connection", message == null ? "V4 服务启动失败" : message);
    }
    public synchronized void disconnect() {
        ++generation;
        V4Controller oldController = controller; controller = null;
        V4RelayServer oldServer = server; server = null;
        connected = false; starting = false; qrContent = null;
        if (oldController != null) oldController.shutdown();
        if (oldServer != null) SHUTDOWN_WORKER.execute(() -> {
            try {
                if (oldController != null) oldController.closeBlocking();
                oldServer.shutdown();
            }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        emit("connection", "closed");
    }
    private void emit(String type, String data) {
        int token = generation;
        if (listener != null) handler.post(() -> {
            synchronized (WebSocketService.this) {
                if (generation == token) listener.onResponseReceived(type, data);
            }
        });
    }
    public synchronized boolean isConnected() { return connected; }
    public synchronized boolean isPaired() { return controller != null && controller.isPaired(); }
    public synchronized boolean isOutputReady() { return controller != null && controller.isOutputReady(); }
    public synchronized String getQrCodeContent() { return qrContent; }
    public synchronized void sendStrengthCommand(int a, int b) {
        if (controller != null) controller.setStrength(a, b);
    }
    public synchronized void sendWaveformCommand(int channel, String frames) {
        sendWaveformCommand(channel, frames, Constants.WAVEFORM_DURATION_DEFAULT_SECONDS);
    }
    public synchronized void sendWaveformCommand(int channel, String frames, int seconds) {
        if (controller == null) return;
        try {
            controller.sendWaveform(channel, frames, Math.max(Constants.WAVEFORM_DURATION_MIN_SECONDS,
                    Math.min(Constants.WAVEFORM_DURATION_MAX_SECONDS, seconds)));
        } catch (IllegalArgumentException error) {
            if (listener != null) listener.onError("protocol", error.getMessage());
        }
    }
    public synchronized void stopOutput() { if (controller != null) controller.stopOutput(); }
    private String advertisedEndpoint(URI uri, String path) {
        String host = uri.getHost();
        if (Constants.SOCKET_SERVER_BIND_HOST.equals(host) || "127.0.0.1".equals(host)
                || "localhost".equalsIgnoreCase(host)) host = localIpv4();
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) host = "[" + host + "]";
        return "ws://" + host + ":" + uri.getPort() + ("/".equals(path) ? "" : path);
    }
    private String localIpv4() {
        try {
            String candidate = null;
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback() || network.isVirtual()) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    String host = address.getHostAddress();
                    if (address.isLoopbackAddress() || address.isLinkLocalAddress() || host.indexOf(':') >= 0) continue;
                    if (address.isSiteLocalAddress()) return host;
                    if (candidate == null) candidate = host;
                }
            }
            if (candidate != null) return candidate;
        } catch (Exception error) { throw new IllegalStateException("无法获取局域网地址", error); }
        throw new IllegalStateException("未找到可用的局域网 IPv4 地址");
    }
}
