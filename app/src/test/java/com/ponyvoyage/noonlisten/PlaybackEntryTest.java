package com.ponyvoyage.noonlisten;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.Service;
import android.media.AudioManager;
import android.os.Looper;
import java.time.Duration;
import org.robolectric.shadows.ShadowMediaPlayer;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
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
import org.robolectric.shadows.ShadowService;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Collections;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercises production entry points with simulated Android services and synthetic library data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37)
public class PlaybackEntryTest {
    private Context context;
    private ServiceController<PlaybackService> running;

    @After public void tearDown() throws Exception {
        PlaybackService.pause(context);
        if (running != null) running.destroy();
        resetStore();
    }

    private static void resetStore() throws ReflectiveOperationException {
        // Each test uses a distinct sandbox files directory in a reusable app classloader.
        Field store = LibraryStore.class.getDeclaredField("instance");
        store.setAccessible(true);
        store.set(null, null);
    }

    private ServiceController<PlaybackService> createService() {
        running = Robolectric.buildService(PlaybackService.class).create();
        return running;
    }

    @Before public void setupBook() throws Exception {
        context = RuntimeEnvironment.getApplication();
        resetStore();
        shadowOf(context.getSystemService(AlarmManager.class)).setCanScheduleExactAlarms(true);
        Book book = new Book("bc98c643-b74c-4d7d-bde7-796a8228ae12", "测试",
                Collections.singletonList(new Chapter("一", "1.mp3", 5400000)));
        // Today's 23:59 + 120 minutes is always in the future, regardless of test execution time.
        NapSettings settings = new NapSettings(1439, 120, 80, 25, 40, 10, 3);
        LibraryStore.State seed = new LibraryStore.State(book, 1800000, 1800000, settings,
                Collections.emptyList(), Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
    }

    @Test public void finishWhileStartQueuedAndIgnoreLateStart() {
        PlaybackService.start(context);
        Intent start = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull(start);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        assertEquals("scheduled", planned.state);
        assertTrue(PlaybackService.snapshot(context).starting);
        PlaybackService.pause(context);
        assertSameAlarmScheduled(planned);
        WakeAlarm.cancel(context, planned.sessionId);
        ServiceController<PlaybackService> controller = createService();
        controller.get().onStartCommand(start, 0, 1);
        assertEquals("cancelled", WakeAlarm.latest(context).state);
        assertFalse(PlaybackService.snapshot(context).starting);
    }

    @Test public void osAlarmIsArmedBeforePlaybackAndSurvivesLossOfAppSession() throws Exception {
        PlaybackService.start(context);
        WakeAlarm.Status armed = WakeAlarm.latest(context);
        assertEquals("scheduled", armed.state);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        assertEquals(armed.alarmAtMillis, alarms.getNextAlarmClock().getTriggerTime());

        // Model ordinary process reclamation: discard app objects without delivering
        // finish/onDestroy. Android's AlarmManager and the app's stored record survive.
        Field request = PlaybackService.class.getDeclaredField("pending");
        request.setAccessible(true);
        request.set(null, null);
        resetStore();
        assertFalse(PlaybackService.snapshot(context).starting);
        assertEquals(armed.alarmAtMillis, alarms.getNextAlarmClock().getTriggerTime());
        assertSameAlarmScheduled(armed);
    }

    @Test public void deniedExactAlarmsRemainUnscheduledAndFinishReportsFailure() {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        shadowOf(alarms).setCanScheduleExactAlarms(false);
        PlaybackService.start(context);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        assertEquals("planned", planned.state);
        assertNull(alarms.getNextAlarmClock());
        PlaybackService.pause(context);
        assertEquals("failed", WakeAlarm.latest(context).state);
        assertEquals(planned.sessionId, WakeAlarm.latest(context).sessionId);
    }

    @Test public void scheduleAlarmWhenForegroundLaunchDenied() {
        Context denyLaunch = new ContextWrapper(context) {
            @Override public ComponentName startForegroundService(Intent intent) {
                throw new SecurityException("simulated background restriction");
            }
        };
        PlaybackService.start(denyLaunch);
        assertEquals("scheduled", WakeAlarm.latest(context).state);
        assertNotNull(PlaybackService.snapshot(context).error);
    }

    @Test public void missingChapterClosesRealSessionAndSubmitsOriginalAlarm() {
        PlaybackService.start(context);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        Intent action = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        ServiceController<PlaybackService> controller = createService();
        controller.get().onStartCommand(action, 0, 1);
        assertSameAlarmScheduled(planned);
        assertTrue(PlaybackService.snapshot(context).error.contains("打开音频"));
        assertEquals(1800000, LibraryStore.get(context).snapshot().positionMs);
    }

    @Implements(Service.class)
    public static class DeniedPromotion extends ShadowService {
        @Implementation(minSdk = 29)
        protected void startForeground(int id, Notification notification, int serviceType) {
            throw new SecurityException("simulated promotion refusal");
        }
    }

    @Test @Config(shadows = DeniedPromotion.class)
    public void failedPromotionSubmitsOriginalAlarm() {
        PlaybackService.start(context);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        Intent action = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        ServiceController<PlaybackService> controller = createService();
        controller.get().onStartCommand(action, 0, 1);
        assertSameAlarmScheduled(planned);
        assertTrue(PlaybackService.snapshot(context).error.contains("无法开始播放"));
    }

    private void startWithSimulatedMedia(int durationMs) throws Exception {
        LibraryStore store = LibraryStore.get(context);
        store.setSettings(new NapSettings(1439, 120, 80, 1, 40, 10, 3));
        Book book = store.snapshot().book;
        File audio = store.mediaFile(book, book.chapters.get(0));
        Files.createDirectories(audio.toPath().getParent());
        Files.write(audio.toPath(), new byte[]{0});
        ShadowMediaPlayer.setMediaInfoProvider(data -> new ShadowMediaPlayer.MediaInfo(durationMs, 0));
        PlaybackService.start(context);
        Intent action = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        ServiceController<PlaybackService> controller = createService();
        controller.get().onStartCommand(action, 0, 1);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertTrue("started: " + PlaybackService.snapshot(context).error, PlaybackService.snapshot(context).playing);
    }

    @Test public void phoneInterruptionWithinRealServiceKeepsDeadlineAndChangesSuggestedPoint() throws Exception {
        startWithSimulatedMedia(5400000);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        long deadline = PlaybackService.snapshot(context).plan.stopAtMs;
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10));
        AudioManager.OnAudioFocusChangeListener listener = shadowOf(context.getSystemService(AudioManager.class))
                .getLastAudioFocusRequest().listener;
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        long pausedAt = PlaybackService.snapshot(context).positionMs;
        assertTrue(PlaybackService.snapshot(context).interrupted);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10));
        assertEquals(pausedAt, PlaybackService.snapshot(context).positionMs);
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertFalse(PlaybackService.snapshot(context).interrupted);
        assertEquals(deadline, PlaybackService.snapshot(context).plan.stopAtMs);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(41));
        assertFalse(PlaybackService.snapshot(context).playing);
        LibraryStore.State state = LibraryStore.get(context).snapshot();
        assertEquals(1, state.history.size());
        assertEquals(1800000, state.history.get(0).startMs);
        assertEquals(1850000, state.positionMs, 1500);
        assertEquals(1830000, state.resumeMs, 1500);
        assertSameAlarmScheduled(planned);
    }

    @Test public void changingAppearanceWhilePlayingPreservesTheSessionAndItsSystemAlarm() throws Exception {
        startWithSimulatedMedia(5400000);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));
        PlaybackService.Snapshot before = PlaybackService.snapshot(context);
        WakeAlarm.Status alarm = WakeAlarm.latest(context);
        assertEquals(1, before.library.history.size());
        String historyId = before.library.history.get(0).id;

        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            AlertDialog settings = NapSettingsScreenTest.openSettings(controller.get());
            NapSettingsScreenTest.button(settings.getWindow().getDecorView(), "深酒红").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("burgundy", context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                    .getString("palette", null));
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5));

            PlaybackService.Snapshot after = PlaybackService.snapshot(context);
            assertTrue(after.playing);
            assertFalse(after.interrupted);
            assertEquals(before.plan.startAtMs, after.plan.startAtMs);
            assertEquals(before.plan.stopAtMs, after.plan.stopAtMs);
            assertEquals(before.positionMs + 5000, after.positionMs, 1100);
            assertEquals(1, after.library.history.size());
            assertEquals(historyId, after.library.history.get(0).id);
            assertSameAlarmScheduled(alarm);
            assertEquals(alarm.alarmAtMillis,
                    context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
            settings.dismiss();
        }
    }

    @Test @Config(sdk = 26)
    public void android8PausesOnNoisyOutputAndManualEndCannotBeResumed() throws Exception {
        startWithSimulatedMedia(5400000);
        WakeAlarm.Status alarm = WakeAlarm.latest(context);
        context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(PlaybackService.snapshot(context).interrupted);
        long stoppedAt = PlaybackService.snapshot(context).positionMs;
        AudioManager.OnAudioFocusChangeListener listener = shadowOf(context.getSystemService(AudioManager.class))
                .getLastAudioFocusRequest().listener;
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertTrue(PlaybackService.snapshot(context).interrupted);
        PlaybackService.pause(context);
        listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals(stoppedAt, LibraryStore.get(context).snapshot().resumeMs);
        assertSameAlarmScheduled(alarm);
    }

    @Test public void finalChapterEndsOnceAndRegularPlayStaysAtBookEnd() throws Exception {
        // Keep the real book's declared duration in sync with the synthetic media.
        Book book = new Book("bc98c643-b74c-4d7d-bde7-796a8228ae12", "短书",
                Collections.singletonList(new Chapter("一", "1.mp3", 1810000)));
        LibraryStore.State seed = new LibraryStore.State(book, 1800000, 1800000, NapSettings.DEFAULT,
                Collections.emptyList(), Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
        startWithSimulatedMedia(1810000);
        WakeAlarm.Status planned = WakeAlarm.latest(context);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12));
        LibraryStore.State state = LibraryStore.get(context).snapshot();
        assertEquals(1810000, state.positionMs);
        assertEquals(state.positionMs, state.resumeMs);
        assertEquals(1, state.history.size());
        assertSameAlarmScheduled(planned);
        PlaybackService.start(context);
        assertFalse(PlaybackService.snapshot(context).starting);
        assertTrue(PlaybackService.snapshot(context).error.contains("书末"));
    }

    private void assertSameAlarmScheduled(WakeAlarm.Status original) {
        WakeAlarm.Status finished = WakeAlarm.latest(context);
        assertEquals(original.sessionId, finished.sessionId);
        assertEquals(original.alarmAtMillis, finished.alarmAtMillis);
        assertEquals("scheduled", finished.state);
    }
}
