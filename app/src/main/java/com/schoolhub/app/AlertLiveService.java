package com.schoolhub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.text.TextUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

public class AlertLiveService extends Service {
    private static final String BG_CHANNEL = "sf_bg_sync";
    private static final int FG_ID = 4499;
    private volatile boolean running = false;
    private Thread worker;

    public static void start(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("sf_push", MODE_PRIVATE);
            if (sp.getString("role", "").isEmpty()) return;
            Intent i = new Intent(ctx, AlertLiveService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {}
    }

    private Notification buildSilentFgNotif() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(BG_CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(BG_CHANNEL, "Background Alert Sync", NotificationManager.IMPORTANCE_MIN);
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
        Notification.Builder nb = (Build.VERSION.SDK_INT >= 26)
            ? new Notification.Builder(this, BG_CHANNEL)
            : new Notification.Builder(this);
        nb.setSmallIcon(R.mipmap.ic_launcher)
          .setContentTitle("SchoolField Alerts Active")
          .setContentText("Receiving instant portal & chat updates")
          .setOngoing(true)
          .setContentIntent(pi);
        if (Build.VERSION.SDK_INT < 26) nb.setPriority(Notification.PRIORITY_MIN);
        return nb.build();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            Notification n = buildSilentFgNotif();
            if (Build.VERSION.SDK_INT >= 34) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(FG_ID, n);
        } catch (Exception e) {
            try { startForeground(FG_ID, buildSilentFgNotif()); } catch (Exception ignored) {}
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!running) {
            running = true;
            worker = new Thread(this::pollLoop);
            worker.start();
        }
        return START_STICKY;
    }

    private void pollLoop() {
        while (running) {
            try {
                SharedPreferences sp = getSharedPreferences("sf_push", MODE_PRIVATE);
                String baseUrl = sp.getString("base_url", "");
                String role = sp.getString("role", "");
                String slug = sp.getString("school_slug", "default");
                String userKey = sp.getString("user_key", "");
                if (baseUrl.isEmpty() || role.isEmpty()) {
                    running = false;
                    stopSelf();
                    break;
                }
                String urlStr = baseUrl + "/api/saas/apk-pending-alerts?school="
                    + URLEncoder.encode(slug, "UTF-8")
                    + "&role=" + URLEncoder.encode(role, "UTF-8")
                    + "&user_key=" + URLEncoder.encode(userKey, "UTF-8");

                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                if (conn.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    JSONArray arr = new JSONObject(sb.toString()).optJSONArray("alerts");
                    if (arr != null && arr.length() > 0) {
                        Set<String> seen = new LinkedHashSet<>(Arrays.asList(sp.getString("seen_ids", "").split(",")));
                        seen.remove("");
                        boolean changed = false;
                        for (int k = 0; k < arr.length(); k++) {
                            JSONObject item = arr.optJSONObject(k);
                            if (item == null) continue;
                            String id = item.optString("id", "");
                            if (id.isEmpty() || seen.contains(id)) continue;
                            seen.add(id);
                            changed = true;
                            String title = item.optString("title", "SchoolField");
                            String body = item.optString("body", "New alert received");
                            String relUrl = item.optString("url", "/");
                            String fullUrl = relUrl.startsWith("http") ? relUrl : (baseUrl + relUrl);
                            AlertJobService.showSystemNotification(this, title, body, fullUrl, id.hashCode());
                        }
                        if (changed) {
                            while (seen.size() > 60) seen.remove(seen.iterator().next());
                            sp.edit().putString("seen_ids", TextUtils.join(",", seen)).apply();
                        }
                    }
                }
                conn.disconnect();
            } catch (Exception ignored) {}
            try { Thread.sleep(12000L); } catch (InterruptedException e) { break; }
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
