package com.example.screenmirror;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.Collections;

public class MirrorService extends Service {
    static final String EXTRA_CODE = "code";
    static final String EXTRA_DATA = "data";
    private static final int PORT = 8080;

    static volatile boolean running;
    static volatile String address = "";
    static volatile String error;

    private WebServer server;
    private RtcSession session;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || running) {
            return START_NOT_STICKY;
        }
        error = null;
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, notification);
        }
        try {
            int code = intent.getIntExtra(EXTRA_CODE, 0);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            session = new RtcSession(this, code, data, this::stopSelf);
            String key = String.format("%06d", new SecureRandom().nextInt(1000000));
            byte[] page = readAsset("viewer.html");
            server = new WebServer(PORT, key, page, session::answer);
            server.start();
            address = buildAddress(key);
            running = true;
        } catch (Exception e) {
            error = "開始できませんでした: " + e.getMessage();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (server != null) {
            server.stop();
            server = null;
        }
        if (session != null) {
            session.close();
            session = null;
        }
        super.onDestroy();
    }

    private Notification buildNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel("mirror", "画面の送信", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
            builder = new Notification.Builder(this, "mirror");
        } else {
            builder = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_slideshow)
                .setContentTitle("画面を送信中")
                .setContentText("タップすると停止できます")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    private byte[] readAsset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            return WebServer.readAll(in);
        }
    }

    private String buildAddress(String key) throws IOException {
        StringBuilder wifi = new StringBuilder();
        StringBuilder other = new StringBuilder();
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback()) {
                continue;
            }
            for (InetAddress ip : Collections.list(network.getInetAddresses())) {
                if (ip instanceof Inet4Address && ip.isSiteLocalAddress()) {
                    String url = "http://" + ip.getHostAddress() + ":" + PORT + "/?k=" + key + "\n";
                    boolean local = network.getName().startsWith("wlan") || network.getName().startsWith("ap");
                    (local ? wifi : other).append(url);
                }
            }
        }
        String result = (wifi.length() > 0 ? wifi : other).toString().trim();
        if (result.isEmpty()) {
            throw new IOException("Wi-Fiに接続されていません");
        }
        return result;
    }
}
