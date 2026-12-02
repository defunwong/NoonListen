package com.ponyvoyage.noonlisten;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.Service;
import android.media.AudioManager;
import android.os.Looper;
import android.os.Vibrator;
import java.time.Duration;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.shadows.ShadowVibrator;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Exercises production entry points with simulated Android services and synthetic library data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37)
public class PlaybackEntryTest {
    private Context context;
    private ServiceController<PlaybackService> running;

    @After public void tearDown() throws Exception {
        ShadowMediaPlayer.setCreateListener(null);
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
        prepareMedia(durationMs);
        PlaybackService.start(context);
        dispatchNextStart();
    }

    private void prepareMedia(int durationMs) throws Exception {
        LibraryStore store = LibraryStore.get(context);
        Book book = store.snapshot().book;
        for (Chapter chapter : book.chapters) {
            File audio = store.mediaFile(book, chapter);
            Files.createDirectories(audio.toPath().getParent());
            Files.write(audio.toPath(), new byte[]{0});
        }
        ShadowMediaPlayer.setMediaInfoProvider(data -> new ShadowMediaPlayer.MediaInfo(durationMs, 0));
    }

    private void dispatchNextStart() {
        Intent action = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull("播放入口应启动服务", action);
        if (running == null) createService();
        running.get().onStartCommand(action, 0, 1);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue("started: " + PlaybackService.snapshot(context).error, PlaybackService.snapshot(context).playing);
    }

    private void advanceListening(Duration duration) {
        // Deliver overdue callbacks just once at the new time. The real service and
        // simulated MediaPlayer both use elapsed time for their current positions.
        ShadowSystemClock.advanceBy(duration);
        shadowOf(Looper.getMainLooper()).idle();
    }

    private Book prepareBedtimeBook(int chapter, int minutesIntoChapter) throws Exception {
        List<Chapter> chapters = new ArrayList<>();
        for (int i = 1; i <= 13; i++) {
            chapters.add(new Chapter("第 " + i + " 集", i + ".mp3", 30 * NapPlan.MINUTE));
        }
        Book book = new Book("bc98c643-b74c-4d7d-bde7-796a8228ae12", "夜读", chapters);
        long position = book.positionOf(chapter - 1, minutesIntoChapter * NapPlan.MINUTE);
        LibraryStore.State seed = new LibraryStore.State(book, position, position, NapSettings.DEFAULT,
                Collections.emptyList(), Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
        prepareMedia((int) (30 * NapPlan.MINUTE));
        return book;
    }

    private void assertNoWakeReminder() {
        assertEquals("none", WakeAlarm.latest(context).state);
        assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
        assertFalse(shadowOf(context.getSystemService(Vibrator.class)).isVibrating());
    }

    @Test public void bedtimeChapterEndsAtTheActualBoundaryAndOffersBothResumeChoices() throws Exception {
        shadowOf(context.getSystemService(AlarmManager.class)).setCanScheduleExactAlarms(false);
        Book book = prepareBedtimeBook(12, 22);
        long beginning = book.positionOf(11, 0);
        NapPlan plan = NapPlan.bedtimeChapter(NapSettings.DEFAULT, System.currentTimeMillis());
        AtomicInteger players = new AtomicInteger();
        ShadowMediaPlayer.setCreateListener((player, shadow) -> players.incrementAndGet());
        PlaybackService.start(context, plan);
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(8).plusSeconds(1));
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals("到集末时没有创建下一集的播放器", 1, players.get());
        LibraryStore.State finished = LibraryStore.get(context).snapshot();
        assertEquals(beginning + 30 * NapPlan.MINUTE, finished.positionMs);
        assertEquals(beginning + 26 * NapPlan.MINUTE + 48000, finished.resumeMs);
        assertEquals(12, finished.history.get(0).endChapter);
        assertEquals(30 * NapPlan.MINUTE, finished.history.get(0).endChapterMs);
        running.destroy();
        running = null;
        resetStore();
        LibraryStore.State reopened = LibraryStore.get(context).snapshot();
        assertEquals(book.positionOf(12, 0), reopened.nextChapterStartMs());
        assertEquals(finished.resumeMs, reopened.resumeMs);
        assertNoWakeReminder();

        PlaybackService.startAt(context, NapPlan.bedtimeChapter(NapSettings.DEFAULT,
                System.currentTimeMillis()), reopened.nextChapterStartMs());
        dispatchNextStart();
        assertEquals(book.positionOf(12, 0), PlaybackService.snapshot(context).positionMs, 500);
        advanceListening(Duration.ofMinutes(30).plusSeconds(1));
        LibraryStore.State last = LibraryStore.get(context).snapshot();
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals(book.durationMs, last.positionMs);
        assertEquals(13, last.history.get(0).startChapter);
        assertEquals(2, players.get());
        assertEquals(book.positionOf(12, 10 * NapPlan.MINUTE), last.resumeMs);
        assertEquals(-1, last.nextChapterStartMs());
        assertNoWakeReminder();
    }

    @Test public void bedtimeTimerCrossesChaptersAndReplaysFromTheOriginalStart() throws Exception {
        Book book = prepareBedtimeBook(12, 25);
        long start = book.positionOf(11, 25 * NapPlan.MINUTE);
        PlaybackService.start(context, NapPlan.bedtimeDuration(NapSettings.DEFAULT, System.currentTimeMillis(), 20));
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(5));
        assertTrue(PlaybackService.snapshot(context).playing);
        advanceListening(Duration.ofMinutes(15));
        assertFalse(PlaybackService.snapshot(context).playing);
        LibraryStore.State finished = LibraryStore.get(context).snapshot();
        assertEquals(start + 20 * NapPlan.MINUTE, finished.positionMs, 1100);
        assertEquals(start + 10 * NapPlan.MINUTE, finished.resumeMs, 1100);
        HistoryEntry history = finished.history.get(0);
        assertEquals(12, history.startChapter);
        assertEquals(13, history.endChapter);

        PlaybackService.replay(context, history.id, NapPlan.bedtimeDuration(NapSettings.DEFAULT,
                System.currentTimeMillis(), 20));
        dispatchNextStart();
        assertEquals(start, PlaybackService.snapshot(context).positionMs, 500);
        advanceListening(Duration.ofMinutes(5));
        advanceListening(Duration.ofMinutes(2));
        PlaybackService.pause(context);
        LibraryStore.State manual = LibraryStore.get(context).snapshot();
        assertEquals(start + 7 * NapPlan.MINUTE, manual.positionMs, 1100);
        assertEquals(manual.positionMs, manual.resumeMs);
        assertEquals(25, manual.settings.maxPlayMinutes);
        assertNoWakeReminder();
    }

    @Test public void bedtimeInterruptionWaitsForTheChapterButKeepsTheDurationDeadline() throws Exception {
        Book book = prepareBedtimeBook(12, 29);
        PlaybackService.start(context, NapPlan.bedtimeChapter(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        AudioManager.OnAudioFocusChangeListener focus = shadowOf(context.getSystemService(AudioManager.class))
                .getLastAudioFocusRequest().listener;
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        advanceListening(Duration.ofMinutes(2));
        assertTrue(PlaybackService.snapshot(context).interrupted);
        focus.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        advanceListening(Duration.ofMinutes(1).plusSeconds(1));
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals(book.positionOf(12, 0), LibraryStore.get(context).snapshot().positionMs);

        PlaybackService.start(context, NapPlan.bedtimeDuration(NapSettings.DEFAULT, System.currentTimeMillis(), 1));
        dispatchNextStart();
        advanceListening(Duration.ofSeconds(5));
        shadowOf(context.getSystemService(AudioManager.class)).getLastAudioFocusRequest().listener
                .onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        long paused = PlaybackService.snapshot(context).positionMs;
        advanceListening(Duration.ofSeconds(56));
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals(paused, LibraryStore.get(context).snapshot().resumeMs, 100);
        assertNoWakeReminder();
    }

    @Test public void switchingAnActiveWakeSessionToBedtimeCancelsOnlyItsAlarm() throws Exception {
        prepareBedtimeBook(12, 22);
        long now = System.currentTimeMillis(), at = now + 30 * NapPlan.MINUTE;
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, at));
        WakeAlarm.Status own = WakeAlarm.latest(context);
        dispatchNextStart();
        WakeAlarm.plan(context, "separate", at + NapPlan.MINUTE);
        WakeAlarm.schedule(context, "separate", at + NapPlan.MINUTE);
        advanceListening(Duration.ofMinutes(1));
        WakeAlarm.Status cancelled = PlaybackService.switchToBedtime(context,
                NapPlan.bedtimeChapter(NapSettings.DEFAULT, System.currentTimeMillis()));
        assertEquals(own.sessionId, cancelled.sessionId);
        assertTrue(PlaybackService.snapshot(context).plan.endsAtChapter());
        advanceListening(Duration.ofMinutes(7).plusSeconds(1));
        assertFalse(PlaybackService.snapshot(context).playing);
        assertFalse(WakeAlarm.due(context, at));
        assertEquals("cancelled", WakeAlarm.schedule(context, own.sessionId, at).state);
        assertEquals(at + NapPlan.MINUTE, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
        assertFalse(shadowOf(context.getSystemService(Vibrator.class)).isVibrating());
    }

    @Test public void bedtimeConfirmedBeforeServiceStartsUsesTheNewPlan() throws Exception {
        prepareBedtimeBook(12, 29);
        long now = System.currentTimeMillis(), at = now + 30 * NapPlan.MINUTE;
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, at));
        String id = WakeAlarm.latest(context).sessionId;
        assertEquals(id, PlaybackService.switchToBedtime(context,
                NapPlan.bedtimeChapter(NapSettings.DEFAULT, now)).sessionId);
        dispatchNextStart();
        assertTrue(PlaybackService.snapshot(context).plan.endsAtChapter());
        advanceListening(Duration.ofMinutes(1).plusSeconds(1));
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals("cancelled", WakeAlarm.schedule(context, id, at).state);
        assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
    }

    @Test public void idleBedtimeChoiceCancelsTheJustStoppedSessionButKeepsAnIndependentAlarm() throws Exception {
        prepareMedia(5400000);
        long now = System.currentTimeMillis(), at = now + 30 * NapPlan.MINUTE;
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, at));
        String own = WakeAlarm.latest(context).sessionId;
        dispatchNextStart();
        PlaybackService.pause(context);
        NapPlan chapter = NapPlan.bedtimeChapter(NapSettings.DEFAULT, now);
        assertEquals(own, PlaybackService.switchToBedtime(context, chapter).sessionId);
        assertFalse(PlaybackService.snapshot(context).playing);
        assertFalse(WakeAlarm.due(context, at));

        // The actual "只设本次闹钟" entry creates a fresh owner without a listening history.
        WakeAlarm.planForPlayback(context, "alarm-only", at);
        WakeAlarm.schedule(context, "alarm-only", at);
        assertNull(PlaybackService.switchToBedtime(context, chapter));
        PlaybackService.start(context, chapter);
        dispatchNextStart();
        PlaybackService.pause(context);
        assertEquals(at, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
    }

    @Test public void bedtimeTimerAtAnEarlyBookEndPreservesTheExistingBookEndRule() throws Exception {
        Book book = prepareBedtimeBook(13, 29);
        PlaybackService.start(context, NapPlan.bedtimeDuration(NapSettings.DEFAULT, System.currentTimeMillis(), 20));
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(1).plusSeconds(1));
        LibraryStore.State state = LibraryStore.get(context).snapshot();
        assertFalse(PlaybackService.snapshot(context).playing);
        assertEquals(book.durationMs, state.positionMs);
        assertEquals(state.positionMs, state.resumeMs);
        assertNoWakeReminder();
    }

    @Test @Config(sdk = 26)
    public void bedtimeChapterStopsQuietlyAtTheOriginalHeadphoneReconnectLimit() throws Exception {
        prepareBedtimeBook(12, 22);
        PlaybackService.start(context, NapPlan.bedtimeChapter(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        advanceListening(Duration.ofSeconds(15));
        context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(PlaybackService.snapshot(context).waitingForHeadphones);
        long stoppedAt = PlaybackService.snapshot(context).positionMs;
        advanceListening(Duration.ofMinutes(2));
        assertTrue(PlaybackService.snapshot(context).waitingForHeadphones);
        advanceListening(Duration.ofMinutes(1).plusSeconds(1));
        assertFalse(PlaybackService.snapshot(context).playing);
        LibraryStore.State stopped = LibraryStore.get(context).snapshot();
        assertEquals(stoppedAt, stopped.positionMs);
        assertEquals(stoppedAt, stopped.resumeMs);
        assertNoWakeReminder();
    }

    @Test public void temporarySleepSwitchesWithoutStoppingAndOldCallbacksCannotRearmIt() throws Exception {
        prepareMedia(5400000);
        long now = System.currentTimeMillis(), alarm = now + 30 * NapPlan.MINUTE;
        NapPlan sleep = NapPlan.temporary(NapSettings.DEFAULT, now, alarm);
        PlaybackService.start(context, sleep);
        WakeAlarm.Status own = WakeAlarm.latest(context);
        assertEquals(alarm, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(18));
        PlaybackService.Snapshot atSwitch = PlaybackService.snapshot(context);
        assertEquals(48 * NapPlan.MINUTE, atSwitch.positionMs, 1100);
        long otherAlarm = alarm + 10 * NapPlan.MINUTE;
        WakeAlarm.plan(context, "other-session", otherAlarm);
        WakeAlarm.schedule(context, "other-session", otherAlarm);
        WakeAlarm.Status cancelled = PlaybackService.switchToNormal(context);
        assertEquals(own.sessionId, cancelled.sessionId);
        assertEquals("cancelled", cancelled.state);
        PlaybackService.Snapshot continuous = PlaybackService.snapshot(context);
        assertTrue(continuous.playing && continuous.plan.isNormal());
        assertEquals(atSwitch.positionMs, continuous.positionMs, 500);
        assertEquals(0, continuous.remainingMs);

        advanceListening(Duration.ofMinutes(13));
        PlaybackService.Snapshot afterAlarmTime = PlaybackService.snapshot(context);
        assertTrue("听过原本的第 24 分钟和第 30 分钟", afterAlarmTime.playing);
        assertEquals(61 * NapPlan.MINUTE, afterAlarmTime.positionMs, 1100);
        assertEquals("cancelled", WakeAlarm.schedule(context, own.sessionId, alarm).state);
        PlaybackService.pause(context);
        running.destroy();
        running = null;
        resetStore();
        new WakeAlarmRestoreReceiver().onReceive(context, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertFalse(WakeAlarm.due(context, alarm));
        assertTrue(WakeAlarm.due(context, otherAlarm));
        assertEquals(otherAlarm, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
        ServiceController<WakeAlarmService> late = Robolectric.buildService(WakeAlarmService.class).create();
        try {
            Intent stale = new Intent(context, WakeAlarmService.class).setAction(WakeAlarmService.FIRE)
                    .setData(android.net.Uri.parse("noonlisten://alarm/" + alarm));
            late.get().onStartCommand(stale, 0, 1);
            assertFalse(WakeAlarmService.isRinging(alarm));
            assertEquals("cancelled", WakeAlarm.schedule(context, own.sessionId, alarm).state);
        } finally {
            late.destroy();
        }
    }

    @Test public void stoppingSleepKeepsItsAlarmUntilTheExplicitSwitchEvenAfterReopening() throws Exception {
        prepareMedia(5400000);
        long now = System.currentTimeMillis(), alarm = now + 30 * NapPlan.MINUTE;
        WakeAlarm.plan(context, "other-at-same-time", alarm);
        WakeAlarm.schedule(context, "other-at-same-time", alarm);
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, alarm));
        WakeAlarm.Status own = WakeAlarm.latest(context);
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(18));
        PlaybackService.pause(context);
        assertFalse(PlaybackService.snapshot(context).playing);
        assertSameAlarmScheduled(own);
        assertEquals(48 * NapPlan.MINUTE, LibraryStore.get(context).snapshot().resumeMs, 1100);

        try (ActivityController<MainActivity> reopened = Robolectric.buildActivity(MainActivity.class).setup()) {
            assertSameAlarmScheduled(own);
            WakeAlarm.Status cancelled = PlaybackService.switchToNormal(context);
            assertEquals(own.sessionId, cancelled.sessionId);
            assertEquals("cancelled", cancelled.state);
            assertFalse(PlaybackService.snapshot(context).playing || PlaybackService.snapshot(context).starting);
            assertEquals("cancelled", WakeAlarm.schedule(context, own.sessionId, alarm).state);
            assertEquals("scheduled", WakeAlarm.schedule(context, "other-at-same-time", alarm).state);
            assertEquals(alarm, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
        }
    }

    @Test public void switchingDuringAPhoneInterruptionKeepsThePauseAndIgnoresTheOldSleepDeadline() throws Exception {
        prepareMedia(5400000);
        long now = System.currentTimeMillis(), alarm = now + 30 * NapPlan.MINUTE;
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, alarm));
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(18));
        AudioManager.OnAudioFocusChangeListener callback = shadowOf(context.getSystemService(AudioManager.class))
                .getLastAudioFocusRequest().listener;
        callback.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
        long breakpoint = PlaybackService.snapshot(context).positionMs;
        assertEquals("cancelled", PlaybackService.switchToNormal(context).state);
        advanceListening(Duration.ofMinutes(7));
        PlaybackService.Snapshot waiting = PlaybackService.snapshot(context);
        assertTrue(waiting.interrupted && waiting.plan.isNormal());
        assertEquals(breakpoint, waiting.positionMs);
        callback.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        advanceListening(Duration.ofSeconds(5));
        PlaybackService.Snapshot continued = PlaybackService.snapshot(context);
        assertTrue(continued.playing && !continued.interrupted && continued.plan.isNormal());
        assertEquals(breakpoint + 5000, continued.positionMs, 1100);
        assertFalse(WakeAlarm.due(context, alarm));
        assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
    }

    @Test public void normalListeningNeedsNoAlarmPermissionAndOutlastsTheSleepLimit() throws Exception {
        prepareMedia(5400000);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        shadowOf(alarms).setCanScheduleExactAlarms(false);
        PlaybackService.start(context, NapPlan.normal(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(26));
        PlaybackService.Snapshot active = PlaybackService.snapshot(context);
        assertTrue(active.playing && active.plan.isNormal());
        assertEquals(0, active.remainingMs);
        PlaybackService.pause(context);
        LibraryStore.State stopped = LibraryStore.get(context).snapshot();
        assertEquals(56 * NapPlan.MINUTE, stopped.positionMs, 1100);
        assertEquals(stopped.positionMs, stopped.resumeMs);
        assertEquals(1, stopped.history.size());
        assertEquals("none", WakeAlarm.latest(context).state);
        assertNull(alarms.getNextAlarmClock());
    }

    @Test public void endingOnlyTheAudioPreservesTheSystemDeliveryThatStartsVibration() throws Exception {
        prepareMedia(5400000);
        long now = System.currentTimeMillis(), target = now + 30 * NapPlan.MINUTE;
        PlaybackService.start(context, NapPlan.temporary(NapSettings.DEFAULT, now, target));
        dispatchNextStart();
        advanceListening(Duration.ofMinutes(18));
        PlaybackService.pause(context);
        assertFalse(PlaybackService.snapshot(context).playing);
        long resume = LibraryStore.get(context).snapshot().resumeMs;
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        assertEquals(target, alarms.getNextAlarmClock().getTriggerTime());
        Intent dispatch = shadowOf(shadowOf(alarms).peekNextScheduledAlarm().operation).getSavedIntent();
        ShadowVibrator motor = shadowOf(context.getSystemService(Vibrator.class));
        motor.setHasVibrator(true);
        ServiceController<WakeAlarmService> wake = Robolectric.buildService(WakeAlarmService.class).create();
        try {
            wake.get().onStartCommand(dispatch, 0, 1);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(motor.isVibrating());
            assertEquals("ringing", WakeAlarm.latest(context).state);
            assertFalse(PlaybackService.snapshot(context).playing);
            assertEquals(resume, LibraryStore.get(context).snapshot().resumeMs);
        } finally {
            wake.destroy();
        }
    }

    @Test public void bothModesUseTheSavedResumePointAndHistoryUsesItsOriginalStart() throws Exception {
        prepareMedia(5400000);
        LibraryStore store = LibraryStore.get(context);
        Book book = store.snapshot().book;
        long now = System.currentTimeMillis();
        HistoryEntry oldSleep = new HistoryEntry("previous-nap", book, now - 86400000, now - 85200000,
                30 * NapPlan.MINUTE, 50 * NapPlan.MINUTE, 40 * NapPlan.MINUTE);
        store.saveProgress(oldSleep);
        PlaybackService.start(context, NapPlan.normal(NapSettings.DEFAULT, now));
        dispatchNextStart();
        assertEquals(40 * NapPlan.MINUTE, PlaybackService.snapshot(context).positionMs, 1100);
        advanceListening(Duration.ofMinutes(7));
        PlaybackService.pause(context);
        long actual = store.snapshot().resumeMs;
        assertEquals(47 * NapPlan.MINUTE, actual, 1100);
        assertEquals(actual, store.snapshot().positionMs);

        long next = System.currentTimeMillis();
        NapPlan nextNap = NapPlan.temporary(NapSettings.DEFAULT, next, next + 30 * NapPlan.MINUTE);
        PlaybackService.start(context, nextNap);
        dispatchNextStart();
        assertEquals(actual, PlaybackService.snapshot(context).positionMs, 500);
        PlaybackService.pause(context);
        PlaybackService.replay(context, oldSleep.id, NapPlan.normal(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        assertEquals(30 * NapPlan.MINUTE, PlaybackService.snapshot(context).positionMs, 500);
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

    @Test public void normalListeningCrossesChaptersEndsAtBookEndAndCanReplayItsSingleHistoryRecord() throws Exception {
        Book book = new Book("bc98c643-b74c-4d7d-bde7-796a8228ae12", "两章短书", Arrays.asList(
                new Chapter("开篇", "1.mp3", 8000), new Chapter("结尾", "2.mp3", 8000)));
        long start = 2000;
        LibraryStore.State seed = new LibraryStore.State(book, start, start, NapSettings.DEFAULT,
                Collections.emptyList(), Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
        prepareMedia(8000);
        PlaybackService.start(context, NapPlan.normal(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        PlaybackService.Snapshot first = PlaybackService.snapshot(context);
        assertTrue(first.playing && first.positionMs > start && first.positionMs < 8000);
        assertEquals(1, first.library.history.size());
        String id = first.library.history.get(0).id;

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(4));
        PlaybackService.Snapshot second = PlaybackService.snapshot(context);
        assertTrue(second.playing && second.positionMs > 8000 && second.positionMs < book.durationMs);
        assertEquals(1, second.library.history.size());
        assertEquals(id, second.library.history.get(0).id);

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(7));
        PlaybackService.Snapshot finished = PlaybackService.snapshot(context);
        assertFalse(finished.playing || finished.starting);
        assertNull(finished.error);
        assertEquals(1, finished.library.history.size());
        HistoryEntry record = finished.library.history.get(0);
        assertEquals(id, record.id);
        assertEquals(start, record.startMs);
        assertEquals(1, record.startChapter);
        assertEquals(2, record.endChapter);
        assertEquals(8000, record.endChapterMs);
        assertEquals(book.durationMs, record.endMs);
        assertEquals(record.endMs, record.resumeMs);
        assertEquals(book.durationMs, finished.library.positionMs);
        assertEquals(book.durationMs, finished.library.resumeMs);
        assertEquals("none", WakeAlarm.latest(context).state);
        assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());

        PlaybackService.replay(context, id, NapPlan.normal(NapSettings.DEFAULT, System.currentTimeMillis()));
        dispatchNextStart();
        PlaybackService.Snapshot restarted = PlaybackService.snapshot(context);
        assertTrue(restarted.playing && restarted.plan.isNormal());
        assertEquals(start, restarted.positionMs, 500);
        assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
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
