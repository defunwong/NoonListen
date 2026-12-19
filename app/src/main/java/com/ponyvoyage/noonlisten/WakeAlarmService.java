package com.ponyvoyage.noonlisten;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;

/** An exact alarm starts a vibration on the handset and presents its silent stop action. */
public final class WakeAlarmService extends Service {
    static final String FIRE = "com.ponyvoyage.noonlisten.ALARM_FIRE";
    private static final String STOP = "com.ponyvoyage.noonlisten.ALARM_STOP";
    static final String CHANNEL = "wake_vibration_screen";
    private static final String PREVIOUS_CHANNEL = "wake_vibration";
    private static final String LEGACY_CHANNEL = "wake_alarm";
    private static final String GROUP = "noonlisten_silent_wake";
    private static final String TAG = "NoonWakeAlarm";
    private static final int NOTIFICATION_ID = 805;
    private static final long MAX_VIBRATION_MS = 5 * 60_000L;
    private static volatile long activeAt;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> stopReminder("timeout");
    private static WakeAlarmService instance;
    private static boolean stoppedByUser;
    private Vibrator vibrator;

    static boolean stopCurrent(long at) {
        if (instance == null || !isRinging(at)) return false;
        stoppedByUser = true;
        instance.stopReminder("user");
        return true;
    }

    static boolean takeStopFeedback() {
        boolean pending = stoppedByUser;
        stoppedByUser = false;
        return pending;
    }
    private PowerManager.WakeLock wakeLock;
    private String channelId;
    private boolean foreground;

    // Keep the existing internal state and names shared by older persisted alarms.
    static boolean isRinging(long at) { return at > 0 && activeAt == at; }
    static long ringingAt() { return activeAt; }

    static NotificationChannel notificationChannel(NotificationManager manager) {
        NotificationChannel current = manager.getNotificationChannel(CHANNEL);
        if (current != null) return current;
        NotificationChannel legacy = manager.getNotificationChannel(PREVIOUS_CHANNEL);
        if (legacy == null) legacy = manager.getNotificationChannel(LEGACY_CHANNEL);
        if (legacy != null && legacy.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            // Keep the actual user-blocked channel until they enable it in Settings.
            return legacy;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL, "起床振动提醒", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(null, null);
        channel.enableVibration(false);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        manager.createNotificationChannel(channel);
        return manager.getNotificationChannel(CHANNEL);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        channelId = notificationChannel(getSystemService(NotificationManager.class)).getId();
        PowerManager power = getSystemService(PowerManager.class);
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NoonListen:WakeVibration");
        wakeLock.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        long at = 0;
        if (intent != null && intent.getData() != null) {
            try { at = Long.parseLong(intent.getData().getLastPathSegment()); }
            catch (NumberFormatException ignored) {}
        }
        if (intent != null && STOP.equals(intent.getAction())) {
            if (!stopCurrent(at) && activeAt == 0) stopSelf(startId);
            return START_NOT_STICKY;
        }
        boolean due = intent != null && FIRE.equals(intent.getAction()) && WakeAlarm.due(this, at);
        if (activeAt != 0 && (activeAt == at || !due)) return START_NOT_STICKY;
        try {
            // A cancelled AlarmManager delivery can already be queued as a foreground-service start.
            if (!due) {
                promote(notification(at, null, false));
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            endVibration("next reminder");
            vibrator = handsetVibrator();
            if (vibrator == null || !vibrator.hasVibrator()) {
                fail(at, "设备没有可用的振动器，本次未能振动");
                return START_NOT_STICKY;
            }
            // Handler timeouts use uptime. Keep the CPU awake through the time limit even
            // when the display is off or the system ignores a request under user policy.
            wakeLock.acquire(MAX_VIBRATION_MS + 5_000L);
            requestVibration(vibrator);
            activeAt = at;
            WakeAlarm.transition(this, at, "scheduled", "ringing", null);
            handler.postDelayed(timeout, MAX_VIBRATION_MS);
            promote(notification(at, null, true));
            Log.i(TAG, "Alarm vibration requested, target=" + at);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not start alarm vibration, target=" + at, error);
            fail(at, "系统未能启动本次振动提醒");
        }
        return START_NOT_STICKY;
    }

    private Vibrator handsetVibrator() {
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager manager = getSystemService(VibratorManager.class);
            return manager == null ? null : manager.getDefaultVibrator();
        }
        return getSystemService(Vibrator.class);
    }

    private void requestVibration(Vibrator target) {
        VibrationEffect pattern = VibrationEffect.createWaveform(new long[]{0, 700, 350, 700, 1250}, 0);
        if (Build.VERSION.SDK_INT >= 33) {
            target.vibrate(pattern, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM));
        } else {
            // API 26–32 carry the vibration usage in AudioAttributes.
            target.vibrate(pattern, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        }
    }

    private void promote(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            // The exact-alarm grant qualifies an app continuing a haptics-only alarm for this type.
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        foreground = true;
    }

    private Notification notification(long at, String failure, boolean present) {
        Intent show = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent launch = PendingIntent.getActivity(this, 0, show, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder notice = new Notification.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_alarm_notification)
                .setContentTitle("到起床时间了")
                .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(true).setOnlyAlertOnce(true).setContentIntent(launch);
        NotificationChannel channel = getSystemService(NotificationManager.class).getNotificationChannel(channelId);
        boolean channelIsSilent = channel != null && channel.getSound() == null && !channel.shouldVibrate();
        if (!channelIsSilent || !present) {
            // A group child stays silent even if the channel was customized to make sound.
            // Android also suppresses full-screen launch for this grouping, so retain the action.
            notice.setGroup(GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY);
        }
        if (Build.VERSION.SDK_INT >= 31) notice.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (failure != null) {
            return notice.setContentText(failure).setAutoCancel(true).setTimeoutAfter(MAX_VIBRATION_MS).build();
        }
        Intent stop = new Intent(this, WakeAlarmService.class).setAction(STOP)
                .setData(Uri.parse("noonlisten://alarm/" + at));
        PendingIntent dismiss = PendingIntent.getService(this, 0, stop, PendingIntent.FLAG_IMMUTABLE);
        if (present) {
            PendingIntent screen = PendingIntent.getActivity(this, 0, WakeStopActivity.intent(this, at),
                    PendingIntent.FLAG_IMMUTABLE);
            notice.setContentIntent(screen);
            if (channelIsSilent) notice.setFullScreenIntent(screen, true).setOnlyAlertOnce(false);
        }
        return notice.setContentText("到点振动，点下方按钮停止").setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止振动", dismiss).build()).build();
    }

    private void fail(long at, String reason) {
        WakeAlarm.transition(this, at, "scheduled", "failed", reason);
        WakeAlarm.transition(this, at, "ringing", "failed", reason);
        endVibration("unavailable");
        // Leave a silent, dismissible visual reminder when the handset cannot vibrate.
        try {
            promote(notification(at, reason, false));
            stopForeground(STOP_FOREGROUND_DETACH);
            foreground = false;
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not retain the silent failure notice", error);
        }
        Log.w(TAG, "Alarm vibration unavailable, target=" + at + ", " + reason);
        stopSelf();
    }

    private void endVibration(String reason) {
        handler.removeCallbacks(timeout);
        if (vibrator != null) {
            try {
                vibrator.cancel();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not cancel the vibrator", error);
            }
            vibrator = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (activeAt != 0) {
            WakeAlarm.transition(this, activeAt, "ringing", "fired", null);
            Log.i(TAG, "Alarm vibration stopped, target=" + activeAt + ", reason=" + reason);
            activeAt = 0;
        }
    }

    private void stopReminder(String reason) {
        endVibration(reason);
        stopSelf();
    }

    @Override public void onDestroy() {
        endVibration("service stopped");
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        if (instance == this) instance = null;
        super.onDestroy();
    }
}
