package com.schoolhub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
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

public class AlertJobService extends JobService {
    public static final String CHANNEL_ID = "sf_alerts";
    private static final int JOB_ID = 4401;

    public static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "SchoolField Alerts", NotificationManager.IMPORTANCE_HIGH);
                ch.enableVibration(true);
                nm.createNotificationChannel(ch);
            }
        }
    }

    public static void schedule(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        try {
            JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, AlertJobService.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L)
                .setPersisted(true)
                .build();
            js.schedule(info);
        } catch (Exception e) {
            try {
                JobInfo info = new JobInfo.Builder(JOB_ID, new ComponentName(ctx, AlertJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(15 * 60 * 1000L)
                    .build();
                js.schedule(info);
            } catch (Exception ignored) {}
        }
    }

    public static void showSystemNotification(Context ctx, String title, String body, String openUrl, int notifId) {
        ensureChannel(ctx);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        Intent i = new Intent(ctx, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (openUrl != null && !openUrl.isEmpty()) i.putExtra("open_url", openUrl);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(ctx, notifId, i, flags);

        Notification.Builder nb = (Build.VERSION.SDK_INT >= 26)
            ? new Notification.Builder(ctx, CHANNEL_ID)
            : new Notification.Builder(ctx);

        nb.setSmallIcon(R.mipmap.ic_launcher)
          .setContentTitle(title)
          .setContentText(body)
          .setStyle(new Notification.BigTextStyle().bigText(body))
          .setAutoCancel(true)
          .setContentIntent(pi);

        if (Build.VERSION.SDK_INT < 26) nb.setDefaults(Notification.DEFAULT_ALL);
        nm.notify(notifId, nb.build());
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            try {
                SharedPreferences sp = getSharedPreferences("sf_push", MODE_PRIVATE);
                String baseUrl = sp.getString("base_url", "");
                String role = sp.getString("role", "");
                String slug = sp.getString("school_slug", "default");
                String userKey = sp.getString("user_key", "");
                if (baseUrl.isEmpty() || role.isEmpty()) return;

                String urlStr = baseUrl + "/api/saas/apk-pending-alerts?school="
                    + URLEncoder.encode(slug, "UTF-8")
                    + "&role=" + URLEncoder.encode(role, "UTF-8")
                    + "&user_key=" + URLEncoder.encode(userKey, "UTF-8");

                HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                if (conn.getResponseCode() != 200) return;

                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();

                JSONObject json = new JSONObject(sb.toString());
                JSONArray arr = json.optJSONArray("alerts");
                if (arr == null || arr.length() == 0) return;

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
                    showSystemNotification(this, title, body, fullUrl, id.hashCode());
                }

                if (changed) {
                    while (seen.size() > 60) {
                        String first = seen.iterator().next();
                        seen.remove(first);
                    }
                    sp.edit().putString("seen_ids", String.join(",", seen)).apply();
                }
            } catch (Exception ignored) {
            } finally {
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
