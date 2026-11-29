package com.ponyvoyage.noonlisten;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.io.IOException;

/** AlarmClockInfo invokes this service even with the screen off. Audio uses the user's alarm volume. */
public final class WakeAlarmService extends Service {
    static final String FIRE = "com.ponyvoyage.noonlisten.ALARM_FIRE";
    private static final String STOP = "com.ponyvoyage.noonlisten.ALARM_STOP";
    static final String CHANNEL = "wake_alarm";
    private static final int NOTIFICATION_ID = 805;
    private static final long MAX_RING_MS = 5 * 60_000L;
    private static volatile long activeAt;
    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private AudioFocusRequest focus;
    private long dispatchedAt;
    private final Runnable preparationTimeout = () -> {
        if (dispatchedAt != 0 && activeAt == 0) fail(dispatchedAt, "闹铃音频准备超时");
    };

    static boolean isRinging(long at) { return at > 0 && activeAt == at; }
    static long ringingAt() { return activeAt; }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        NotificationChannel channel = new NotificationChannel(CHANNEL, "起床闹钟", NotificationManager.IMPORTANCE_HIGH);
        // Only the audio player sounds. Avoid a second ringtone from the notification channel.
        channel.setSound(null, null);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        long at = 0;
        if (intent != null && intent.getData() != null) {
            try { at = Long.parseLong(intent.getData().getLastPathSegment()); }
            catch (NumberFormatException ignored) {}
        }
        if (intent != null && STOP.equals(intent.getAction())) {
            if (dispatchedAt == 0 || at == dispatchedAt) {
                if (activeAt == 0) WakeAlarm.transition(this, at, "scheduled", "cancelled", null);
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (dispatchedAt != 0 && (dispatchedAt == at || !WakeAlarm.due(this, at))) return START_NOT_STICKY;
        final long target = at;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, notification(at), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIFICATION_ID, notification(at));
            }
            if (!WakeAlarm.due(this, at)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            finishTone();
            dispatchedAt = at;
            // A focus request with the same alarm attributes also lets Android 17 apply the
            // user's exact-alarm grant to background audio before it creates the track.
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(ATTRIBUTES)
                    .setOnAudioFocusChangeListener(change -> {
                        if (target == dispatchedAt && (change == AudioManager.AUDIOFOCUS_LOSS
                                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)) {
                            if (activeAt == 0) fail(target, "系统中断了闹钟音频");
                            else stopSelf();
                        }
                    }, handler).build();
            if (getSystemService(AudioManager.class).requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                fail(target, "系统未允许闹钟取得音频焦点");
                return START_NOT_STICKY;
            }
            player = new MediaPlayer();
            player.setAudioAttributes(ATTRIBUTES);
            player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            player.setLooping(true);
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp == player) fail(target, "系统播放闹铃失败");
                return true;
            });
            player.setOnPreparedListener(mp -> {
                if (mp != player) return;
                if (!WakeAlarm.due(this, target)) {
                    stopSelf();
                    return;
                }
                try {
                    mp.start();
                    if (!mp.isPlaying()) {
                        fail(target, "系统未能启动闹铃播放");
                        return;
                    }
                    activeAt = target;
                    WakeAlarm.transition(this, target, "scheduled", "ringing", null);
                    handler.removeCallbacks(preparationTimeout);
                    handler.postDelayed(this::stopSelf, MAX_RING_MS);
                    Log.i("NoonWakeAlarm", "Alarm audio started, target=" + target);
                } catch (RuntimeException ex) {
                    fail(target, "闹钟已触发，启动铃声失败：" + ex.getClass().getSimpleName());
                }
            });
            // The local tone is available while the screen is locked and doesn't depend on a
            // separate ringtone provider being ready. Decode off the service's main thread.
            try (AssetFileDescriptor file = getResources().openRawResourceFd(R.raw.wake_chime)) {
                player.setDataSource(file.getFileDescriptor(), file.getStartOffset(), file.getLength());
            }
            player.prepareAsync();
            handler.postDelayed(preparationTimeout, 15_000L);
        } catch (RuntimeException | IOException ex) {
            fail(target, "闹钟已触发，播放铃声失败：" + ex.getClass().getSimpleName());
            Log.w("NoonWakeAlarm", "Unable to ring", ex);
        }
        return START_NOT_STICKY;
    }

    private void fail(long target, String reason) {
        WakeAlarm.transition(this, target, "scheduled", "failed", reason);
        WakeAlarm.transition(this, target, "ringing", "failed", reason);
        stopSelf();
    }

    private Notification notification(long at) {
        Intent stop = new Intent(this, WakeAlarmService.class).setAction(STOP)
                .setData(Uri.parse("noonlisten://alarm/" + at));
        PendingIntent dismiss = PendingIntent.getService(this, 0, stop, PendingIntent.FLAG_IMMUTABLE);
        Intent show = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent launch = PendingIntent.getActivity(this, 0, show, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_alarm_notification)
                .setContentTitle("午休结束，该起床了").setContentText("点“关闭闹铃”停止响铃")
                .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true).setOngoing(true).setContentIntent(launch)
                .addAction(new Notification.Action.Builder(null, "关闭闹铃", dismiss).build()).build();
    }

    private void finishTone() {
        handler.removeCallbacksAndMessages(null);
        if (player != null) {
            player.release();
            player = null;
        }
        dispatchedAt = 0;
        if (focus != null) {
            getSystemService(AudioManager.class).abandonAudioFocusRequest(focus);
            focus = null;
        }
        if (activeAt != 0) {
            WakeAlarm.transition(this, activeAt, "ringing", "fired", null);
            activeAt = 0;
        }
    }

    @Override public void onDestroy() {
        finishTone();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
