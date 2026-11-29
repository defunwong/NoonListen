package com.ponyvoyage.noonlisten;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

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
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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

    @Before public void prepareLibrary() throws Exception {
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
        // Keep the example playable at any local time on the build computer.
        NapSettings settings = new NapSettings(1439, 120, 80, 25, 40, 10, 3);
        LibraryStore.State seed = new LibraryStore.State(book, 850000, 700000, settings, history, Collections.emptyMap());
        Files.write(new File(context.getFilesDir(), "book.json").toPath(), LibraryStore.encode(seed));
    }

    @Test public void coverFitsLongBookAndChapterWithPlaybackAndAlarmActions() throws Exception {
        LibraryStore library = LibraryStore.get(context);
        Book book = library.snapshot().book;
        Chapter chapter = book.chapters.get(1);
        File audio = library.mediaFile(book, chapter);
        Files.createDirectories(audio.toPath().getParent());
        Files.write(audio.toPath(), new byte[]{0});
        ShadowMediaPlayer.setMediaInfoProvider(data -> new ShadowMediaPlayer.MediaInfo((int) chapter.durationMs, 0));
        ServiceController<PlaybackService> playback = null;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            View root = controller.get().findViewById(android.R.id.content);
            assertOneScreen(root);
            assertFullyVisible(findText(root, TITLE));
            assertFullyVisible(findText(root, CHAPTER));
            Button play = button(root, "开始午睡听书");
            play.performClick();
            Intent start = shadowOf(RuntimeEnvironment.getApplication()).getNextStartedService();
            playback = Robolectric.buildService(PlaybackService.class).create();
            playback.get().onStartCommand(start, 0, 1);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
            assertTrue(PlaybackService.snapshot(context).playing);
            assertOneScreen(root);
            button(root, "结束本次收听").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFullyVisible(findText(root, "安静休息"));
            assertFullyVisible(button(root, "取消本次闹钟"));
            assertOneScreen(root);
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
            TextView plan = findText(root, "本次午休"), book = findText(root, TITLE);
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
