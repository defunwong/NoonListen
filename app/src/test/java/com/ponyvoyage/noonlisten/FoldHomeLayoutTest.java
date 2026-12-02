package com.ponyvoyage.noonlisten;

import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;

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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

import static com.ponyvoyage.noonlisten.NapSettingsScreenTest.all;
import static com.ponyvoyage.noonlisten.NapSettingsScreenTest.button;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37, qualifiers = "zh-rCN-w475dp-h751dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class FoldHomeLayoutTest {
    private static final String TITLE = "城市漫步与自然观察：一份写给午休时光的声音笔记";
    private static final String CHAPTER = "沿着河岸走过老城街巷，听见春天清晨的风声";
    private Context context;
    private TimeZone originalZone;

    // Robolectric's elapsed clock can advance playback, but application wall time is real.
    // Use a valid fixed offset in this JVM to open the UI at the requested local minute.
    private static void setLocalMinute(int hour, int minute) {
        LocalTime utc = LocalTime.now(ZoneOffset.UTC);
        int offset = Math.floorMod(hour * 60 + minute - utc.getHour() * 60 - utc.getMinute() + 720, 1440) - 720;
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.ofTotalSeconds(offset * 60)));
    }

    @After public void restoreLocalZone() {
        TimeZone.setDefault(originalZone);
    }

    @Before public void prepareLibrary() throws Exception {
        originalZone = TimeZone.getDefault();
        setLocalMinute(12, 35);
        context = RuntimeEnvironment.getApplication();
        ReflectionHelpers.setStaticField(LibraryStore.class, "instance", null);
        shadowOf(context.getSystemService(AlarmManager.class)).setCanScheduleExactAlarms(true);
        shadowOf(context.getSystemService(NotificationManager.class)).setNotificationsEnabled(true);
        Book book = new Book("ef6ff12f-49ac-4df0-8cf1-d65d465869f4", TITLE, Arrays.asList(
                new Chapter("出发之前", "1.mp3", 600000), new Chapter(CHAPTER, "2.mp3", 1800000)));
        List<HistoryEntry> history = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            long start = System.currentTimeMillis() - (i + 1L) * 86400000;
            history.add(new HistoryEntry("sample-" + i, book, start, start + 120000, 0, 120000, 60000));
        }
        NapSettings settings = NapSettings.DEFAULT;
        LibraryStore.State seed = new LibraryStore.State(book, 850000, 700000, settings, history, Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
    }

    @Test public void coverFitsLongBookAndChapterWithPlaybackAndAlarmActions() throws Exception {
        prepareChapter(1);
        ServiceController<PlaybackService> playback = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertOneScreen(root);
            assertFullyVisible(button(root, "普通听书"));
            assertFullyVisible(button(root, "助眠听书"));
            assertFullyVisible(button(root, "睡前听书"));
            assertFullyVisible(findText(root, TITLE));
            assertFullyVisible(findText(root, CHAPTER));
            button(root, "开始午睡听书").performClick();
            playback = dispatchPlayback();
            assertOneScreen(root);
            button(root, "结束本次收听").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFullyVisible(findText(root, "安静休息"));
            assertFullyVisible(button(root, "取消本次闹钟"));
            assertOneScreen(root);
            long alarm = context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime();
            setLocalMinute(13, 0);
            controller.recreate();
            View afterBoundary = controller.get().findViewById(android.R.id.content);
            assertTrue(button(afterBoundary, "普通听书").isSelected());
            assertEquals(alarm, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
        } finally {
            PlaybackService.pause(context);
            if (playback != null) playback.destroy();
        }
    }

    private void prepareChapter(int index) throws Exception {
        LibraryStore library = LibraryStore.get(context);
        Book book = library.snapshot().book;
        Chapter chapter = book.chapters.get(index);
        File audio = library.mediaFile(book, chapter);
        Files.createDirectories(audio.toPath().getParent());
        Files.write(audio.toPath(), new byte[]{0});
        ShadowMediaPlayer.setMediaInfoProvider(data -> new ShadowMediaPlayer.MediaInfo((int) chapter.durationMs, 0));
    }

    @Test public void bedtimePickerUsesTheConfiguredLimitAndHistoryUsesTheConfirmedDuration() throws Exception {
        setLocalMinute(0, 0);
        prepareChapter(0);
        LibraryStore.get(context).setSettings(new NapSettings(780, 3, 80, 35, 40, 10, 3));
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        shadowOf(alarms).setCanScheduleExactAlarms(false);
        ServiceController<PlaybackService> player = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertTrue(button(root, "普通听书").isSelected());
            button(root, "睡前听书").performClick();
            AlertDialog picker = (AlertDialog) ShadowDialog.getLatestDialog();
            View sheet = picker.getWindow().getDecorView();
            findText(sheet, "按时长").performClick();
            EditText minutes = all(sheet, EditText.class).get(0);
            assertEquals("35", minutes.getText().toString());
            minutes.setText("20");
            picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(button(root, "睡前听书").isSelected());
            assertFullyVisible(button(root, "开始睡前听书"));
            assertOneScreen(root);
            assertNull(alarms.getNextAlarmClock());
            button(root, "收听记录").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            button(root, "从这次起点播放").performClick();
            player = dispatchPlayback();
            PlaybackService.Snapshot active = PlaybackService.snapshot(context);
            assertTrue(active.plan.isBedtime() && active.plan.hasDeadline());
            assertEquals(20, active.plan.playMinutes);
            assertEquals(0, active.library.history.get(0).startMs);
            assertEquals(35, active.library.settings.maxPlayMinutes);
            assertNull(alarms.getNextAlarmClock());
        } finally {
            PlaybackService.pause(context);
            if (player != null) player.destroy();
        }
    }

    @Test public void bedtimeDraftRetainsTheCheckedSegmentAndPreciseMinutesOnRecreation() {
        setLocalMinute(22, 30);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            button(root, "睡前听书").performClick();
            View sheet = ShadowDialog.getLatestDialog().getWindow().getDecorView();
            assertTrue(described(sheet, "听完当前集").createAccessibilityNodeInfo().isChecked());
            assertFalse(all(sheet, EditText.class).get(0).isShown());
            described(sheet, "按时长").performClick();
            EditText minutes = all(sheet, EditText.class).get(0);
            minutes.setText("1");
            described(sheet, "减少一分钟").performClick();
            assertEquals("1", minutes.getText().toString());
            described(sheet, "增加一分钟").performClick();
            assertEquals("2", minutes.getText().toString());
            minutes.setText("37");
            controller.recreate();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog restored = (AlertDialog) ShadowDialog.getLatestDialog();
            sheet = restored.getWindow().getDecorView();
            assertTrue(described(sheet, "按时长").createAccessibilityNodeInfo().isChecked());
            minutes = all(sheet, EditText.class).get(0);
            assertEquals("37", minutes.getText().toString());
            minutes.setText("0");
            restored.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            assertTrue(restored.isShowing());
            assertNotNull(minutes.getError());
            restored.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
            root = controller.get().findViewById(android.R.id.content);
            assertTrue(button(root, "普通听书").isSelected());
        }
    }

    @Test public void dismissingTheBedtimePickerLeavesTheCurrentWakeSessionIntact() throws Exception {
        prepareChapter(1);
        ServiceController<PlaybackService> player = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            button(root, "开始午睡听书").performClick();
            player = dispatchPlayback();
            long originalWakeTime = PlaybackService.snapshot(context).plan.alarmAtMs;
            button(root, "睡前听书").performClick();
            AlertDialog picker = (AlertDialog) ShadowDialog.getLatestDialog();
            picker.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(button(root, "助眠听书").isSelected());
            assertEquals(originalWakeTime, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
            button(root, "睡前听书").performClick();
            ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(PlaybackService.snapshot(context).plan.endsAtChapter());
            assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
        } finally {
            PlaybackService.pause(context);
            if (player != null) player.destroy();
        }
    }

    @Test public void cancellingOneOfTwoSessionsAtTheSameTimeShowsTheRemainingAlarm() {
        setLocalMinute(8, 0);
        long alarmAt = NapPlan.nextOccurrence(System.currentTimeMillis(), 8 * 60 + 30, ZoneId.systemDefault());
        WakeAlarm.planForPlayback(context, "earlier", alarmAt);
        WakeAlarm.schedule(context, "earlier", alarmAt);
        WakeAlarm.planForPlayback(context, "current", alarmAt);
        WakeAlarm.schedule(context, "current", alarmAt);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            button(root, "普通听书").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            findText(root, "已取消本次 08:30 的闹钟。另一场收听仍将在 08:30 振动提醒。");
            assertEquals(alarmAt, context.getSystemService(AlarmManager.class).getNextAlarmClock().getTriggerTime());
            assertEquals("cancelled", WakeAlarm.latest(context).state);
            WakeAlarm.cancel(context, "earlier");
            controller.recreate();
            findText(controller.get().findViewById(android.R.id.content), "已取消 08:30 的闹钟");
            assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
        }
    }

    private ServiceController<PlaybackService> dispatchPlayback() {
        Intent start = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
        assertNotNull(start);
        ServiceController<PlaybackService> playback = Robolectric.buildService(PlaybackService.class).create();
        playback.get().onStartCommand(start, 0, 1);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertTrue(PlaybackService.snapshot(context).playing);
        return playback;
    }

    @Test public void anActiveNormalSessionRemainsNormalWhenTheNoonWindowOpens() throws Exception {
        setLocalMinute(11, 20);
        prepareChapter(1);
        ServiceController<PlaybackService> playback = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            shadowOf(context.getSystemService(AlarmManager.class)).setCanScheduleExactAlarms(false);
            button(root, "开始普通听书").performClick();
            playback = dispatchPlayback();
            setLocalMinute(11, 31);
            controller.recreate();
            View afterBoundary = controller.get().findViewById(android.R.id.content);
            assertTrue(button(afterBoundary, "普通听书").isSelected());
            PlaybackService.Snapshot playing = PlaybackService.snapshot(context);
            assertTrue(playing.playing && playing.plan.isNormal());
            assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
        } finally {
            PlaybackService.pause(context);
            if (playback != null) playback.destroy();
        }
    }

    @Test public void outsideTheWindowOnlyAnExplicitSleepChoiceOpensAPickerAndOnlyPlayingSchedulesIt() {
        setLocalMinute(8, 0);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertTrue(button(root, "开始普通听书").isEnabled());
            assertTrue(ShadowDialog.getShownDialogs().stream().noneMatch(Dialog::isShowing));
            assertNull(alarms.getNextAlarmClock());

            button(root, "助眠听书").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog picker = (AlertDialog) ShadowDialog.getLatestDialog();
            assertTrue(described(picker.getWindow().getDecorView(), "数字输入").isShown());
            findText(picker.getWindow().getDecorView(), "这次几点叫醒你？");
            picker.cancel();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(button(root, "开始普通听书").isEnabled());
            assertNull(alarms.getNextAlarmClock());
            assertFalse(PlaybackService.snapshot(context).starting);

            button(root, "助眠听书").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog chosen = (AlertDialog) ShadowDialog.getLatestDialog();
            enterClockTime(chosen.getWindow().getDecorView(), "08", "30");
            long expected = NapPlan.nextOccurrence(System.currentTimeMillis(), 510, ZoneId.systemDefault());
            chosen.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(alarms.getNextAlarmClock());
            assertFalse(PlaybackService.snapshot(context).starting);
            button(root, "开始午睡听书").performClick();
            assertTrue(PlaybackService.snapshot(context).starting);
            assertEquals(expected, alarms.getNextAlarmClock().getTriggerTime());
            assertEquals(780, LibraryStore.get(context).snapshot().settings.wakeMinutes);
            assertEquals(3, LibraryStore.get(context).snapshot().settings.delayMinutes);
        } finally {
            PlaybackService.pause(context);
        }
    }

    @Test public void aSingleManualNormalChoiceDoesNotReplaceTheNextNoonRecommendation() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertTrue(button(root, "开始午睡听书").isEnabled());
            button(root, "普通听书").performClick();
            button(root, "开始普通听书").performClick();
            assertTrue(PlaybackService.snapshot(context).plan.isNormal());
            assertNull(context.getSystemService(AlarmManager.class).getNextAlarmClock());
            PlaybackService.pause(context);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(button(root, "开始午睡听书").isEnabled());
        } finally {
            PlaybackService.pause(context);
        }
    }

    private static View described(View root, String description) {
        for (View view : all(root, View.class)) {
            if (description.equals(view.getContentDescription())) return view;
        }
        throw new AssertionError("Missing control " + description);
    }

    private static void enterClockTime(View sheet, String hours, String minutes) {
        described(sheet, "数字输入").performClick();
        ((EditText) described(sheet, "小时")).setText(hours);
        ((EditText) described(sheet, "分钟")).setText(minutes);
    }

    @Test public void overnightTemporaryChoicePreviewsTomorrowAndHistoryStartsFromTheChosenRecord() throws Exception {
        setLocalMinute(23, 15);
        prepareChapter(0);
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        ServiceController<PlaybackService> playback = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            long now = System.currentTimeMillis();
            long tomorrow = java.time.Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
                    .plusDays(1).atTime(7, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            button(root, "助眠听书").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
            View sheet = dialog.getWindow().getDecorView();
            enterClockTime(sheet, "07", "00");
            findText(sheet, "明天");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            findText(root, "明天 07:00");
            assertNull(alarms.getNextAlarmClock());
            button(root, "收听记录").performClick();
            button(root, "从这次起点播放").performClick();
            playback = dispatchPlayback();
            PlaybackService.Snapshot state = PlaybackService.snapshot(context);
            assertEquals("历史记录从书内 00:00 开始，本书原续听点为 11:40", 0, state.positionMs, 1500);
            assertEquals(0, state.library.history.get(0).startMs);
            assertEquals(tomorrow, state.plan.alarmAtMs);
            assertEquals(tomorrow, alarms.getNextAlarmClock().getTriggerTime());
            assertEquals(780, state.library.settings.wakeMinutes);
        } finally {
            PlaybackService.pause(context);
            if (playback != null) playback.destroy();
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w933dp-h704dp-land-mdpi")
    public void innerScreenBookAndPlanSurfacesFillTheSameRowDownToTheSafeBottom() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertOneScreen(root);
            assertFullyVisible(button(root, "普通听书"));
            assertFullyVisible(button(root, "助眠听书"));
            TextView plan = findText(root, "本次助眠"), book = findText(root, TITLE);
            ViewGroup split = (ViewGroup) plan.getParent();
            while (!all(split, TextView.class).contains(book)) split = (ViewGroup) split.getParent();
            Rect left = windowBounds(outerSurface(plan, split));
            Rect right = windowBounds(outerSurface(book, split));
            Rect viewport = windowBounds(visibleScroll(root));
            assertEquals("equal card widths (allow one rounding pixel)", left.width(), right.width(), 1);
            assertEquals("aligned card tops", left.top, right.top);
            assertEquals("aligned card bottoms", left.bottom, right.bottom);
            assertTrue("inter-column gutter " + left + " " + right, right.left > left.right && right.left - left.right <= 32);
            assertTrue("left margin " + left, left.left >= viewport.left && left.left - viewport.left <= 32);
            assertTrue("right margin " + right, right.right <= viewport.right && viewport.right - right.right <= 32);
            assertTrue("bottom margin " + left + " in " + viewport,
                    left.bottom <= viewport.bottom && viewport.bottom - left.bottom <= 32);
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w360dp-h520dp-port-mdpi")
    public void largeTypeCanReachTheLastActionAndLongHistoryStillScrolls() {
        RuntimeEnvironment.setFontScale(2f);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            ScrollView home = visibleScroll(root);
            assertTrue("overflow at large font scale", home.canScrollVertically(1));
            home.scrollTo(0, home.getChildAt(0).getHeight());
            assertTrue(home.canScrollVertically(-1));
            assertFullyVisible(button(root, "开始午睡听书"));
            home.scrollTo(0, 0);
            button(root, "收听记录").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            ScrollView history = visibleScroll(root);
            assertNotSame(home, history);
            assertTrue("multi-day listening history", history.canScrollVertically(1));
            history.scrollTo(0, history.getChildAt(0).getHeight());
            assertTrue(history.canScrollVertically(-1));
            assertFalse(history.canScrollVertically(1));
        } finally {
            RuntimeEnvironment.setFontScale(1f);
        }
    }

    private static ScrollView visibleScroll(View root) {
        for (ScrollView scroll : all(root, ScrollView.class)) if (scroll.isShown()) return scroll;
        throw new AssertionError("No visible page");
    }

    private static void assertOneScreen(View root) {
        ScrollView home = visibleScroll(root);
        assertFalse("unexpected downward scrolling", home.canScrollVertically(1));
        assertFalse("unexpected upward scrolling", home.canScrollVertically(-1));
        for (Button action : all(home, Button.class)) if (action.isShown()) assertFullyVisible(action);
    }

    private static void assertFullyVisible(View view) {
        Rect visible = new Rect();
        assertTrue("view outside viewport: " + view, view.getLocalVisibleRect(visible));
        assertEquals("clipped view: " + view, new Rect(0, 0, view.getWidth(), view.getHeight()), visible);
    }

    private static TextView findText(View root, String value) {
        for (TextView text : all(root, TextView.class)) {
            if (text.isShown() && value.contentEquals(text.getText())) return text;
        }
        throw new AssertionError("Missing visible text: " + value);
    }

    // Measure the painted cards; an invisible wrapper can fill the viewport while the cards do not.
    private static View outerSurface(View label, ViewGroup split) {
        View surface = null;
        for (View v = label; v != split; v = (View) v.getParent()) {
            if (v.getBackground() != null) surface = v;
        }
        assertNotNull("Missing painted card", surface);
        return surface;
    }

    private static Rect windowBounds(View view) {
        int[] p = new int[2];
        view.getLocationInWindow(p);
        return new Rect(p[0], p[1], p[0] + view.getWidth(), p[1] + view.getHeight());
    }
}
