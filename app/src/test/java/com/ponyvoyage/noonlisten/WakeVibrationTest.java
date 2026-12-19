package com.ponyvoyage.noonlisten;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.AudioDeviceInfoBuilder;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowSystemVibrator;
import org.robolectric.shadows.ShadowVibrator;

import java.time.Duration;
import java.time.LocalTime;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37)
public class WakeVibrationTest {
    private Context context;
    private AlarmManager alarms;
    private ShadowVibrator motor;
    private ServiceController<WakeAlarmService> controller;
    private int mediaPlayersCreated;
    private long target;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        alarms = context.getSystemService(AlarmManager.class);
        shadowOf(alarms).setCanScheduleExactAlarms(true);
        motor = shadowOf(context.getSystemService(Vibrator.class));
        motor.setHasVibrator(true);
        ShadowMediaPlayer.setCreateListener((player, shadow) -> mediaPlayersCreated++);
        target = System.currentTimeMillis();
    }

    @After public void tearDown() {
        if (controller != null) controller.destroy();
        ShadowMediaPlayer.setCreateListener(null);
    }

    private Intent scheduleAndGetDelivery() {
        WakeAlarm.planForPlayback(context, "current", target);
        assertEquals("scheduled", WakeAlarm.schedule(context, "current", target).state);
        assertEquals(target, alarms.getNextAlarmClock().getTriggerTime());
        return scheduledDelivery();
    }

    private Intent scheduledDelivery() {
        return shadowOf(shadowOf(alarms).peekNextScheduledAlarm().operation).getSavedIntent();
    }

    private WakeAlarmService deliver(Intent intent) {
        controller = Robolectric.buildService(WakeAlarmService.class).create();
        WakeAlarmService service = controller.get();
        service.onStartCommand(intent, 0, 1);
        shadowOf(Looper.getMainLooper()).idle();
        return service;
    }

    private void assertNoAudio() {
        assertEquals("起床提醒不应创建音频播放器", 0, mediaPlayersCreated);
        assertNull("振动不应抢占正在播放的音频焦点",
                shadowOf(context.getSystemService(AudioManager.class)).getLastAudioFocusRequest());
    }

    private void assertActive() {
        assertTrue(motor.isVibrating());
        assertEquals(0, motor.getRepeat());
        assertTrue(motor.getPattern().length > 1);
        assertTrue(WakeAlarmService.isRinging(target));
        assertEquals("ringing", WakeAlarm.latest(context).state);
        assertNoAudio();
    }

    @Test public void closingTheAlarmOnlyStopsTheActiveReminder() {
        Intent current = scheduleAndGetDelivery();
        // The test delivers the intent itself, so remove the dispatched entry from the shadow queue.
        alarms.cancel(shadowOf(alarms).peekNextScheduledAlarm().operation);
        long later = target + 600_000;
        WakeAlarm.planForPlayback(context, "later", later);
        assertEquals("scheduled", WakeAlarm.schedule(context, "later", later).state);
        WakeAlarmService service = deliver(current);
        assertActive();
        Notification notice = shadowOf(service).getLastForegroundNotification();
        assertNotNull(notice.fullScreenIntent);
        assertEquals(WakeStopActivity.class.getName(),
                shadowOf(notice.fullScreenIntent).getSavedIntent().getComponent().getClassName());
        assertFalse(WakeAlarmService.stopCurrent(later));
        assertTrue(motor.isVibrating());

        try (ActivityController<WakeStopActivity> screen = Robolectric.buildActivity(
                WakeStopActivity.class, WakeStopActivity.intent(context, target)).setup()) {
            NapSettingsScreenTest.button(screen.get().getWindow().getDecorView(), "停止振动").performClick();
            assertTrue(screen.get().isFinishing());
        }
        assertFalse(motor.isVibrating());
        assertEquals(later, alarms.getNextAlarmClock().getTriggerTime());
        assertTrue(WakeAlarmService.takeStopFeedback());
        assertFalse(WakeAlarmService.takeStopFeedback());
        service.onStartCommand(current, 0, 2);
        assertFalse(motor.isVibrating());
        assertNoAudio();
    }

    @Test public void staleAlarmScreenClosesWithoutDisplayingAStopAction() {
        try (ActivityController<WakeStopActivity> screen = Robolectric.buildActivity(
                WakeStopActivity.class, WakeStopActivity.intent(context, target)).setup()) {
            assertTrue(screen.get().isFinishing());
        }
    }

    @Test public void upgradedAudibleChannelCannotSoundAndLockScreenStopCancelsTheMotor() {
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        NotificationChannel legacy = new NotificationChannel("wake_alarm", "起床闹钟", NotificationManager.IMPORTANCE_HIGH);
        legacy.setSound(Settings.System.DEFAULT_ALARM_ALERT_URI,
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        legacy.enableVibration(true);
        notices.createNotificationChannel(legacy);
        AudioManager audio = context.getSystemService(AudioManager.class);
        shadowOf(audio).addOutputDevice(AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build(), false);
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0);

        WakeAlarmService service = deliver(scheduleAndGetDelivery());
        assertActive();
        VibrationAttributes usage = (VibrationAttributes) motor.getVibrationAttributesFromLastVibration();
        assertEquals(VibrationAttributes.USAGE_ALARM, usage.getUsage());
        Notification notice = shadowOf(service).getLastForegroundNotification();
        assertNotEquals("wake_alarm", notice.getChannelId());
        NotificationChannel channel = notices.getNotificationChannel(notice.getChannelId());
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
        assertNull(channel.getSound());
        assertFalse(channel.shouldVibrate());
        assertNull(notice.sound);
        assertNull(notice.vibrate);
        assertEquals(0, notice.defaults & (Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE));
        assertNull(notice.getGroup());
        assertEquals(0, notice.flags & Notification.FLAG_GROUP_SUMMARY);
        assertNotNull(notice.fullScreenIntent);
        assertNotEquals(0, notice.flags & Notification.FLAG_LOCAL_ONLY);
        assertEquals(Notification.VISIBILITY_PUBLIC, notice.visibility);
        assertEquals("停止振动", notice.actions[0].title.toString());

        service.onStartCommand(shadowOf(notice.actions[0].actionIntent).getSavedIntent(), 0, 2);
        assertTrue(motor.isCancelled());
        assertFalse(motor.isVibrating());
        assertFalse(WakeAlarmService.isRinging(target));
        assertEquals("fired", WakeAlarm.latest(context).state);
        assertNoAudio();
    }

    @Test public void customizedChannelKeepsSilentStopActionWithoutFullScreenPresentation() {
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        NotificationChannel customized = new NotificationChannel(WakeAlarmService.CHANNEL, "起床振动提醒",
                NotificationManager.IMPORTANCE_HIGH);
        customized.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, null);
        customized.enableVibration(true);
        notices.createNotificationChannel(customized);

        WakeAlarmService service = deliver(scheduleAndGetDelivery());
        Notification notice = shadowOf(service).getLastForegroundNotification();
        assertNull(notice.fullScreenIntent);
        assertNotNull(notice.getGroup());
        assertEquals(Notification.GROUP_ALERT_SUMMARY, notice.getGroupAlertBehavior());
        assertEquals("停止振动", notice.actions[0].title.toString());
        assertActive();
    }

    @Test public void alarmOnlyHomeActionSchedulesTheSameSilentVibrationWithoutStartingAudio() {
        int minute = LocalTime.now().toSecondOfDay() / 60;
        int wake = (minute + 4) % 1440;
        LibraryStore.get(context).setSettings(new NapSettings(wake, 0, 1, 25, 40, 10, 3,
                true, (minute + 1430) % 1440));
        try (ActivityController<MainActivity> home = Robolectric.buildActivity(MainActivity.class).setup()) {
            android.widget.Button alarmOnly = NapSettingsScreenTest.button(home.get().getWindow().getDecorView(), "只设本次闹钟");
            assertTrue(alarmOnly.isShown());
            alarmOnly.performClick();
            target = alarms.getNextAlarmClock().getTriggerTime();
            assertFalse(PlaybackService.snapshot(context).starting);
            deliver(scheduledDelivery());
            assertActive();
        }
    }

    @Test public void upgradingAUserBlockedChannelKeepsTheWakeNotificationBlocked() {
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        shadowOf(notices).setNotificationsEnabled(true);
        notices.createNotificationChannel(new NotificationChannel("wake_alarm", "起床闹钟", NotificationManager.IMPORTANCE_NONE));
        WakeAlarmService service = deliver(scheduleAndGetDelivery());
        Notification notice = shadowOf(service).getLastForegroundNotification();
        assertEquals(NotificationManager.IMPORTANCE_NONE, notices.getNotificationChannel(notice.getChannelId()).getImportance());
        assertFalse(WakeAlarm.canNotify(context));
        assertNoAudio();
    }

    @Test public void homeStopButtonStopsTheRunningVibrationService() {
        deliver(scheduleAndGetDelivery());
        assertActive();
        try (ActivityController<MainActivity> home = Robolectric.buildActivity(MainActivity.class).setup()) {
            NapSettingsScreenTest.button(home.get().getWindow().getDecorView(), "停止振动").performClick();
            Intent stopped = shadowOf(RuntimeEnvironment.getApplication()).getNextStoppedService();
            assertNotNull("首页应请求系统停止当前振动服务", stopped);
            assertEquals(WakeAlarmService.class.getName(), stopped.getComponent().getClassName());
            // ServiceController does not deliver onDestroy in response to Context.stopService.
            controller.destroy();
            controller = null;
            assertTrue(motor.isCancelled());
            assertFalse(motor.isVibrating());
            assertFalse(WakeAlarmService.isRinging(target));
            assertEquals("fired", WakeAlarm.latest(context).state);
            assertNoAudio();
        }
    }

    @Test @Config(sdk = 26)
    public void android8RepeatsWithAlarmUsageAndStopsAtTheFiveMinuteLimit() {
        Intent delivery = scheduleAndGetDelivery();
        WakeAlarmService service = deliver(delivery);
        assertActive();
        assertEquals(AudioAttributes.USAGE_ALARM, motor.getAudioAttributesFromLastVibration().getUsage());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5).minusSeconds(1));
        assertTrue(motor.isVibrating());
        service.onStartCommand(delivery, 0, 2);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertTrue(shadowOf(service).isStoppedBySelf());
        assertTrue(motor.isCancelled());
        assertFalse(motor.isVibrating());
        assertEquals("fired", WakeAlarm.latest(context).state);
        assertNoAudio();
    }

    @Test public void unavailableHardwareFailsSilentlyWithoutReportingAWakeUp() {
        motor.setHasVibrator(false);
        WakeAlarmService service = deliver(scheduleAndGetDelivery());
        assertTrue(shadowOf(service).isStoppedBySelf());
        assertFalse(motor.isVibrating());
        assertFalse(WakeAlarmService.isRinging(target));
        assertEquals("failed", WakeAlarm.latest(context).state);
        assertNoAudio();
    }

    @Implements(className = "android.os.SystemVibrator", isInAndroidSdk = false, minSdk = 33)
    public static class DeniedVibration extends ShadowSystemVibrator {
        static boolean requested;
        @Implementation protected void vibrate(int uid, String packageName, VibrationEffect effect,
                                                String reason, VibrationAttributes attributes) {
            requested = true;
            throw new SecurityException("simulated vibration refusal");
        }
    }

    @Test @Config(shadows = DeniedVibration.class)
    public void systemRefusalNeverFallsBackToSound() {
        DeniedVibration.requested = false;
        WakeAlarmService service = deliver(scheduleAndGetDelivery());
        assertTrue(DeniedVibration.requested);
        assertTrue(shadowOf(service).isStoppedBySelf());
        assertFalse(motor.isVibrating());
        assertEquals("failed", WakeAlarm.latest(context).state);
        assertNoAudio();
    }

    @Test public void cancellingBeforeDeliverySurvivesBootAndStaleDispatchDoesNotVibrate() {
        Intent stale = scheduleAndGetDelivery();
        assertEquals("cancelled", PlaybackService.switchToNormal(context).state);
        new WakeAlarmRestoreReceiver().onReceive(context, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull(alarms.getNextAlarmClock());
        deliver(stale);
        assertFalse(motor.isVibrating());
        assertFalse(WakeAlarmService.isRinging(target));
        assertEquals("cancelled", WakeAlarm.latest(context).state);
        assertNoAudio();
    }
}
