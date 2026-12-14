package com.safeway.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import org.json.JSONObject;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.content.ContextCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

public class SafeWayMessagingService extends FirebaseMessagingService {
    private static final int GUARDIAN_ALERT_NOTIFICATION_ID = 2001;

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        FcmTokenManager.saveDeviceToken(this, token);
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        super.onMessageReceived(message);
        JSONObject state = new JSONObject(message.getData());
        String type = state.optString("eventType", state.optString("type"));
        boolean test = "TEST".equals(type);
        if (!test && !PushAlertClient.saveGuardianStatusToPrefs(SafeWayPrefs.get(this), state)) return;
        int id = switch (type) {
            case "TEST" -> 2002;
            case "AI_DANGER" -> 2003;
            case "ROUTE_DEVIATION" -> 2004;
            case "RETURN_OVERDUE" -> 2005;
            default -> GUARDIAN_ALERT_NOTIFICATION_ID;
        };
        if ("GUARDIAN_UNLINKED".equals(type) || "GUARDIAN_LINKED".equals(type)
                || "RETURN_COMPLETED".equals(type) || "RETURN_STARTED".equals(type)) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) for (int old = 2003; old <= 2005; old++) manager.cancel(old);
        }
        String title = state.optString("notificationTitle", state.optString("title", "SafeWay 보호자 알림"));
        String body = state.optString("notificationBody", state.optString("body", "귀가 상태를 확인해주세요."));
        showGuardianAlert(id, title, body);
    }

    private void showGuardianAlert(int id, String title, String body) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        SafeWayNotificationChannels.ensureGuardianAlertChannel(this);

        Intent intent = new Intent(this, GuardianMonitorActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 1, intent, flags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, SafeWayNotificationChannels.GUARDIAN_ALERTS)
                : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_MESSAGE);

        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.notify(id, builder.build());
        }
    }
}
