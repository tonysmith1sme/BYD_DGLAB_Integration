package com.byd.dglab.integration;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.SystemClock;
import androidx.core.app.ActivityCompat;
import com.byd.dglab.integration.bydspeed.BydSpeedReader;
import java.util.Locale;

/** Coordinates GPS and the authorized local ADB reader migrated from byd-speed. */
public class SpeedDataService implements LocationListener {
    private final Context context;
    private final SpeedChangeListener listener;
    private final SharedPreferences preferences;
    private final BydSpeedReader bydReader;
    private LocationManager locationManager;
    private boolean running, isGpsEnabled, isBydApiAvailable, speedFromBYD;
    private int currentDataSourceMode;
    private double currentSpeedKmh;
    private long lastUpdateTime, lastGpsTime;
    private double lastGpsSpeed;
    private String bydStatus = "未连接";

    public SpeedDataService(Context context, SpeedChangeListener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        preferences = context.getSharedPreferences(context.getPackageName() + ".preferences", Context.MODE_PRIVATE);
        currentDataSourceMode = preferences.getInt(Constants.PREF_DATA_SOURCE_MODE, Constants.DEFAULT_DATA_SOURCE_MODE);
        if (currentDataSourceMode < Constants.DATA_SOURCE_GPS_ONLY || currentDataSourceMode > Constants.DATA_SOURCE_BYD_ONLY)
            currentDataSourceMode = Constants.DEFAULT_DATA_SOURCE_MODE;
        bydReader = new BydSpeedReader(context, new BydSpeedReader.Listener() {
            @Override public void onSpeed(double kmh) {
                if (!running || currentDataSourceMode == Constants.DATA_SOURCE_GPS_ONLY) return;
                boolean recovered = !isBydApiAvailable;
                isBydApiAvailable = true;
                bydStatus = "正在读取";
                handleSpeedUpdate(kmh, true);
                if (recovered) notifyStatus("BYD 本机 ADB 已取得车速");
            }
            @Override public void onStatus(String message) {
                if (!running) return;
                bydStatus = message;
                notifyStatus(message);
            }
            @Override public void onUnavailable(String message) {
                if (!running) return;
                isBydApiAvailable = false;
                bydStatus = message;
                if (currentDataSourceMode == Constants.DATA_SOURCE_BYD_AUTO && lastGpsTime != 0
                        && SystemClock.elapsedRealtime() - lastGpsTime <= BydSpeedReader.STALE_MS) {
                    handleSpeedUpdate(lastGpsSpeed, false);
                } else {
                    invalidateSpeed(message);
                }
                notifyStatus(message);
            }
        });
    }

    public void resume() {
        if (running) return;
        running = true;
        isBydApiAvailable = false;
        if (currentDataSourceMode != Constants.DATA_SOURCE_BYD_ONLY) initializeGPS();
        if (currentDataSourceMode != Constants.DATA_SOURCE_GPS_ONLY) bydReader.start();
    }

    public void pause() {
        if (!running) return;
        running = false;
        bydReader.stop();
        isBydApiAvailable = false;
        bydStatus = "已停止";
        if (locationManager != null) {
            try { locationManager.removeUpdates(this); } catch (SecurityException ignored) { }
        }
        isGpsEnabled = false;
        lastGpsTime = 0;
        invalidateSpeed("车速读取已停止");
    }

    public void initializeGPS() {
        if (!running || currentDataSourceMode == Constants.DATA_SOURCE_BYD_ONLY) return;
        try {
            locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (locationManager == null) { listener.onSpeedError("GPS 服务不可用"); return; }
            if (ActivityCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                listener.onSpeedError("GPS 权限未授予，无法获取定位速度");
                return;
            }
            locationManager.removeUpdates(this);
            isGpsEnabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER);
            // Register even while the provider is disabled so enabling GPS later can recover.
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER,
                    Constants.UPDATE_INTERVAL_MS, 1, this);
            if (!isGpsEnabled) listener.onSpeedError("GPS 未开启，请在系统设置中启用定位服务");
        } catch (Exception e) {
            listener.onSpeedError("GPS 初始化失败：" + e.getMessage());
        }
    }

    private void handleSpeedUpdate(double speedKmh, boolean fromByd) {
        if (!running || !Double.isFinite(speedKmh) || speedKmh < 0 || speedKmh > 350) return;
        if (fromByd && currentDataSourceMode == Constants.DATA_SOURCE_GPS_ONLY) return;
        if (!fromByd && (currentDataSourceMode == Constants.DATA_SOURCE_BYD_ONLY
                || (currentDataSourceMode == Constants.DATA_SOURCE_BYD_AUTO && isBydApiAvailable))) return;
        currentSpeedKmh = Math.min(speedKmh, Constants.SPEED_MAX);
        speedFromBYD = fromByd;
        lastUpdateTime = SystemClock.elapsedRealtime();
        listener.onSpeedChanged((float) currentSpeedKmh);
    }

    private void invalidateSpeed(String reason) {
        currentSpeedKmh = 0;
        lastUpdateTime = 0;
        speedFromBYD = false;
        listener.onSpeedUnavailable(reason);
    }

    private void notifyStatus(String message) {
        listener.onSpeedStatusChanged(message);
    }

    @Override public void onLocationChanged(Location location) {
        if (!running) return;
        if (!location.hasSpeed()) { listener.onSpeedError("等待 GPS 速度数据"); return; }
        double kmh = location.getSpeed() * 3.6;
        if (!Double.isFinite(kmh) || kmh < 0 || kmh > 350) return;
        lastGpsSpeed = kmh;
        lastGpsTime = SystemClock.elapsedRealtime();
        handleSpeedUpdate(kmh, false);
    }
    @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    @Override public void onProviderEnabled(String provider) { isGpsEnabled = true; }
    @Override public void onProviderDisabled(String provider) {
        isGpsEnabled = false;
        lastGpsTime = 0;
        if (!isBydApiAvailable) invalidateSpeed("GPS 已关闭");
    }

    public void setDataSourceMode(int mode) {
        if (mode < Constants.DATA_SOURCE_GPS_ONLY || mode > Constants.DATA_SOURCE_BYD_ONLY)
            throw new IllegalArgumentException("未知数据源模式");
        if (mode == currentDataSourceMode) return;
        boolean restart = running;
        pause();
        currentDataSourceMode = mode;
        preferences.edit().putInt(Constants.PREF_DATA_SOURCE_MODE, mode).apply();
        if (restart) resume();
    }

    public int getDataSourceMode() { return currentDataSourceMode; }
    public static String getModeDisplayName(int mode) {
        switch (mode) {
            case Constants.DATA_SOURCE_GPS_ONLY: return "仅 GPS";
            case Constants.DATA_SOURCE_BYD_AUTO: return "BYD 本机 ADB（GPS 备用）";
            case Constants.DATA_SOURCE_BYD_ONLY: return "仅 BYD 本机 ADB";
            default: return "未知";
        }
    }
    public String getStatusText() {
        if (currentDataSourceMode == Constants.DATA_SOURCE_GPS_ONLY) return "当前数据源：GPS";
        return String.format(Locale.getDefault(), "%s：%s%s", getModeDisplayName(currentDataSourceMode),
                bydStatus, currentDataSourceMode == Constants.DATA_SOURCE_BYD_AUTO && !isBydApiAvailable
                        ? "；当前使用 GPS 备用" : "");
    }
    public double getCurrentSpeed() { return currentSpeedKmh; }
    public boolean isSpeedFromBYD() { return speedFromBYD; }
    public boolean isDataFresh(long maxAgeMs) {
        return lastUpdateTime != 0 && SystemClock.elapsedRealtime() - lastUpdateTime < maxAgeMs;
    }
    public void setManualSpeed(double kmh) { handleSpeedUpdate(kmh, false); }
    public void stop() { pause(); bydReader.close(); }
    public boolean isBydApiAvailable() { return isBydApiAvailable; }
    public boolean isGpsEnabled() { return isGpsEnabled; }
}
