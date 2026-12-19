package com.ponyvoyage.noonlisten;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Phone UI for the local library and the background audio service. */
public final class MainActivity extends Activity {
    private static final int PICK_FOLDER = 41, PICK_FILES = 42, SAVE_HISTORY = 43;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final String APPEARANCE_PREFS = "appearance";
    private static final String PALETTE_KEY = "palette";
    private NapPalette palette = NapPalette.MIST;
    private static final String SHOWING_HISTORY = "history";
    private static final String MAIN_SCROLL_Y = "mainScrollY";
    private static final String HISTORY_SCROLL_Y = "historyScrollY";
    private static final String SETTINGS_DRAFT = "settingsDraft";
    private static final String TEMPORARY_DRAFT = "temporaryDraft";
    private static final String BEDTIME_DRAFT = "bedtimeDraft";
    private enum Mode { NORMAL, NAP, BEDTIME }
    private SettingsForm settingsForm;
    private Mode manualMode;
    private int bedtimeMinutes; // Zero means "听完当前集".
    private BedtimePicker bedtimePicker;
    private Button normalMode, sleepMode, bedtimeMode, nextChapterButton;
    private String nextChapterBookId;
    private long nextChapterStart = -1;
    private AlertDialog temporaryDialog;
    private long selectedTemporaryAt;
    private WakeTimeEditor temporaryEditor;

    private final Runnable refresh = this::render;
    private LibraryStore store;
    private FrameLayout screen;
    private ScrollView mainScroll, historyScroll;
    private LinearLayout historyRows, libraryCard, emptyCard, listeningCard, settingsCard, busyCard;
    private Button pickFolder, pickFiles, importButton, playButton, exportButton, backupButton;
    private Button alarmOnlyButton, alarmAction, retryAlarm, permissionButton, notificationButton;
    private LinearLayout planPanel, planTimes, alarmButtons, permissionButtons;
    private Button adjustWakeTime;
    private TextView planLabel, planValue, planUnit, stopTime, wakeTime, quietTime, planText, alarmText;
    private ProgressBar phaseBar;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA);
    private final Handler clockHandler = new Handler(Looper.getMainLooper());
    private long shownWakeAt;
    @Override protected void onPostResume() {
        super.onPostResume();
        showWakeScreen();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) showWakeScreen();
    }

    private void showWakeScreen() {
        if (!hasWindowFocus() || isFinishing()) return;
        long at = WakeAlarmService.ringingAt();
        if (at > 0 && at != shownWakeAt) {
            shownWakeAt = at;
            startActivity(WakeStopActivity.intent(this, at));
        } else if (at == 0) {
            shownWakeAt = 0;
            if (WakeAlarmService.takeStopFeedback()) {
                if (showingHistory) showHistory(false);
                showMessage("振动已停止");
            }
        }
    }

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            render();
            showWakeScreen();
            clockHandler.postDelayed(this, 1000);
        }
    };
    private final List<Button> replayButtons = new ArrayList<>();
    private TextView bookTitle, chapterNumber, chapterTitle, currentPosition, totalPosition, nextPosition, countdown;
    private TextView busyDetail;
    private TextView recoveryNotice;
    private ProgressBar progress;
    private boolean showingHistory;
    private String lastError;
    private String renderedHistoryBook;
    private List<HistoryEntry> renderedHistory;
    private boolean renderedReplayEnabled;
    private Object backCallback;

    @Override public void onCreate(Bundle state) {
        boolean burgundy = "burgundy".equals(getSharedPreferences(APPEARANCE_PREFS, MODE_PRIVATE)
                .getString(PALETTE_KEY, "light"));
        applyPalette(burgundy ? NapPalette.BURGUNDY : NapPalette.MIST);
        super.onCreate(state);
        store = LibraryStore.get(this);
        screen = new FrameLayout(this);
        setContentView(screen);
        configureInsets();
        showingHistory = state != null && state.getBoolean(SHOWING_HISTORY);
        if (state != null) {
            String mode = state.getString("manualMode");
            if (mode != null) manualMode = Mode.valueOf(mode);
            else if (state.containsKey("manualSleep")) manualMode = state.getBoolean("manualSleep") ? Mode.NAP : Mode.NORMAL;
            bedtimeMinutes = state.getInt("bedtimeMinutes");
            selectedTemporaryAt = state.getLong("selectedTemporaryAt");
        }
        buildScreens(state == null ? 0 : state.getInt(MAIN_SCROLL_Y),
                state == null ? 0 : state.getInt(HISTORY_SCROLL_Y));
        if (state != null && state.containsKey(SETTINGS_DRAFT)) openSettings(state.getBundle(SETTINGS_DRAFT));
        if (state != null && state.containsKey(TEMPORARY_DRAFT)) {
            Bundle draft = state.getBundle(TEMPORARY_DRAFT);
            openTemporaryPicker(draft.getLong("alarmAt"), draft);
        }
        if (state != null && state.containsKey(BEDTIME_DRAFT)) openBedtimePicker(state.getBundle(BEDTIME_DRAFT));
    }

    String appearance() {
        return palette == NapPalette.BURGUNDY ? "burgundy" : "light";
    }

    void setAppearance(String value) {
        NapPalette next = "burgundy".equals(value) ? NapPalette.BURGUNDY : NapPalette.MIST;
        if (palette == next) return;
        int mainY = mainScroll.getScrollY();
        int historyY = historyScroll.getScrollY();
        applyPalette(next);
        getSharedPreferences(APPEARANCE_PREFS, MODE_PRIVATE).edit()
                .putString(PALETTE_KEY, appearance()).apply();
        buildScreens(mainY, historyY);
    }

    private void applyPalette(NapPalette next) {
        palette = next;
        getTheme().applyStyle(next == NapPalette.BURGUNDY
                ? R.style.NoonBurgundyOverlay : R.style.NoonMistOverlay, true);
    }

    private void buildScreens(int mainY, int historyY) {
        screen.removeAllViews();
        screen.setBackgroundColor(palette.background);
        renderedHistory = null;
        replayButtons.clear();
        mainScroll = makeMain();
        historyScroll = makeHistory();
        screen.addView(mainScroll, new FrameLayout.LayoutParams(MATCH, MATCH));
        screen.addView(historyScroll, new FrameLayout.LayoutParams(MATCH, MATCH));
        showHistory(showingHistory);
        mainScroll.post(() -> mainScroll.scrollTo(0, mainY));
        historyScroll.post(() -> historyScroll.scrollTo(0, historyY));
    }

    @Override protected void onStart() {
        super.onStart();
        PlaybackService.addListener(this, refresh);
        Jobs.listeners.add(refresh);
        clockTick.run();
    }

    @Override protected void onStop() {
        clockHandler.removeCallbacks(clockTick);
        Jobs.listeners.remove(refresh);
        PlaybackService.removeListener(refresh);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (bedtimePicker != null) bedtimePicker.dialog.dismiss();
        if (temporaryDialog != null) temporaryDialog.dismiss();
        if (settingsForm != null) settingsForm.dismiss();
        updatePredictiveBack(false);
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(SHOWING_HISTORY, showingHistory);
        if (manualMode != null) state.putString("manualMode", manualMode.name());
        state.putInt("bedtimeMinutes", bedtimeMinutes);
        if (bedtimePicker != null && bedtimePicker.dialog.isShowing()) {
            state.putBundle(BEDTIME_DRAFT, bedtimePicker.saveDraft());
        }
        state.putLong("selectedTemporaryAt", selectedTemporaryAt);
        if (temporaryDialog != null && temporaryDialog.isShowing()) {
            state.putBundle(TEMPORARY_DRAFT, temporaryEditor.saveDraft());
        }
        state.putInt(MAIN_SCROLL_Y, mainScroll.getScrollY());
        state.putInt(HISTORY_SCROLL_Y, historyScroll.getScrollY());
        if (settingsForm != null && settingsForm.dialog.isShowing()) {
            state.putBundle(SETTINGS_DRAFT, settingsForm.saveDraft());
        }
    }

    // API 33+ uses the separately registered OnBackInvokedCallback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() {
        if (showingHistory) showHistory(false);
        else super.onBackPressed();
    }

    private void configureInsets() {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        screen.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                android.view.WindowInsetsController controller = view.getWindowInsetsController();
                if (controller != null) {
                    int lightBars = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(lightBars, lightBars);
                }
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        screen.requestApplyInsets();
    }

    private ScrollView makeMain() {
        ScrollView scroll = makeScroll();
        // Natural content height decides whether scrolling is necessary, including at large font scales.
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout column = vertical();
        column.setPadding(dp(16), dp(6), dp(16), dp(8));
        scroll.addView(column, new FrameLayout.LayoutParams(MATCH, WRAP));
        LinearLayout header = horizontal();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_noonlisten);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logo, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView title = text("午睡听书", 24, palette.text, true);
        heading(title);
        LinearLayout.LayoutParams titleSpace = new LinearLayout.LayoutParams(0, WRAP, 1f);
        titleSpace.setMarginStart(dp(9));
        header.addView(title, titleSpace);
        Button history = iconButton("收听记录", R.drawable.ic_history);
        history.setOnClickListener(v -> showHistory(true));
        header.addView(history, new LinearLayout.LayoutParams(dp(48), dp(48)));
        Button preferences = iconButton("午睡设置", R.drawable.ic_settings);
        preferences.setOnClickListener(v -> {
            String loadError = store.loadError();
            if (loadError == null) editSettings();
            else showMessage(loadError);
        });
        header.addView(preferences, new LinearLayout.LayoutParams(dp(48), dp(48)));
        add(column, header, 0);
        add(column, divider(), 2, dp(1));
        LinearLayout modes = horizontal();
        modes.setBaselineAligned(false);
        normalMode = button("普通听书", Tone.SECONDARY);
        sleepMode = button("助眠听书", Tone.SECONDARY);
        bedtimeMode = button("睡前听书", Tone.SECONDARY);
        normalMode.setOnClickListener(v -> chooseMode(Mode.NORMAL));
        sleepMode.setOnClickListener(v -> chooseMode(Mode.NAP));
        bedtimeMode.setOnClickListener(v -> openBedtimePicker(null));
        int available = dp(getResources().getConfiguration().screenWidthDp - 32);
        boolean stackModes = available < 3 * (normalMode.getPaint().measureText("普通听书") + dp(16));
        if (stackModes) modes.setOrientation(LinearLayout.VERTICAL);
        for (Button mode : new Button[]{normalMode, sleepMode, bedtimeMode}) {
            mode.setPadding(dp(6), dp(7), dp(6), dp(7));
            if (stackModes) add(modes, mode, modes.getChildCount() == 0 ? 0 : 3);
            else addPlanButton(modes, mode);
        }
        add(column, modes, 4);

        recoveryNotice = text("", 14, palette.text, true);
        add(column, recoveryNotice, 16);
        backupButton = button("导出原记录备份", Tone.SECONDARY);
        backupButton.setOnClickListener(v -> chooseExport());
        add(column, backupButton, 8);

        libraryCard = card();
        libraryCard.setPadding(dp(16), dp(8), dp(16), dp(12));
        emptyCard = vertical();
        emptyCard.setPadding(0, dp(3), 0, 0);
        TextView emptyTitle = text("导入有声书", 25, palette.text, true);
        heading(emptyTitle);
        add(emptyCard, emptyTitle, 0);
        add(emptyCard, text("选择文件夹或多段音频，按文件名顺序连续播放。", 15, palette.muted, false), 7);
        pickFolder = button("选择文件夹", Tone.PRIMARY);
        pickFolder.setContentDescription("选择有声书文件夹");
        pickFolder.setOnClickListener(v -> launchImport(true));
        add(emptyCard, pickFolder, 18);
        pickFiles = button("选择音频文件", Tone.SECONDARY);
        pickFiles.setOnClickListener(v -> launchImport(false));
        add(emptyCard, pickFiles, 8);
        add(libraryCard, emptyCard, 0);

        listeningCard = vertical();
        LinearLayout bookActions = horizontal();
        bookActions.setGravity(Gravity.CENTER_VERTICAL);
        chapterNumber = text("", 14, palette.muted, true);
        bookActions.addView(chapterNumber, new LinearLayout.LayoutParams(0, WRAP, 1f));
        importButton = button("更换", Tone.PLAIN);
        importButton.setContentDescription("更换有声书");
        importButton.setOnClickListener(v -> chooseImport());
        bookActions.addView(importButton, new LinearLayout.LayoutParams(WRAP, WRAP));
        add(listeningCard, bookActions, 0);
        bookTitle = text("", 23, palette.text, true);
        heading(bookTitle);
        add(listeningCard, bookTitle, 1);
        chapterTitle = text("", 15, palette.text, false);
        add(listeningCard, chapterTitle, 4);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(false);
        progress.setMax(10_000);
        progress.setProgressTintList(ColorStateList.valueOf(palette.accent));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(palette.progressTrack));
        progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        add(listeningCard, progress, 8, dp(5));
        LinearLayout times = horizontal();
        currentPosition = text("", 12, palette.muted, false);
        totalPosition = text("", 12, palette.muted, false);
        totalPosition.setGravity(Gravity.END);
        times.addView(currentPosition, new LinearLayout.LayoutParams(0, WRAP, 1f));
        times.addView(totalPosition, new LinearLayout.LayoutParams(0, WRAP, 1f));
        add(listeningCard, times, 5);
        nextPosition = text("", 14, palette.muted, false);
        add(listeningCard, nextPosition, 6);
        countdown = text("", 16, palette.accent, true);
        add(listeningCard, countdown, 6);
        playButton = button("开始午睡听书", Tone.PRIMARY);
        playButton.setTextSize(16);
        playButton.setOnClickListener(v -> togglePlayback());
        add(listeningCard, playButton, 8);
        nextChapterButton = button("从下一集开始", Tone.SECONDARY);
        nextChapterButton.setOnClickListener(v -> beginListening(null, true));
        add(listeningCard, nextChapterButton, 4);
        add(libraryCard, listeningCard, 0);

        busyCard = vertical();
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(palette.accent));
        busyCard.addView(spinner, new LinearLayout.LayoutParams(dp(28), dp(28)));
        busyDetail = text("正在复制并整理音频，请保持应用打开。", 14, palette.muted, false);
        busyDetail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(busyCard, busyDetail, 8);
        add(libraryCard, busyCard, 8);

        settingsCard = vertical();
        settingsCard.setBackground(shape(palette.planSurface, 12));
        settingsCard.setClipToOutline(true);
        planPanel = makePlanCard();
        add(settingsCard, planPanel, 0);
        alarmText = text("", 15, palette.text, true);
        alarmText.setBackground(shape(palette.raised, 8));
        alarmText.setPadding(dp(10), dp(5), dp(10), dp(5));
        alarmText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout notices = vertical();
        notices.setPadding(dp(8), 0, dp(8), 0);
        add(settingsCard, notices, 0);
        add(notices, alarmText, 2);
        alarmButtons = horizontal();
        alarmButtons.setBaselineAligned(false);
        add(notices, alarmButtons, 2);
        alarmAction = button("取消本次闹钟", Tone.SECONDARY);
        alarmAction.setOnClickListener(v -> {
            WakeAlarm.Status alarm = WakeAlarm.latest(this);
            if ("ringing".equals(alarm.state)) WakeAlarm.stopRinging(this);
            else WakeAlarm.cancel(this, alarm.sessionId);
            render();
        });
        addPlanButton(alarmButtons, alarmAction);
        retryAlarm = button("重试设置本次闹钟", Tone.SECONDARY);
        retryAlarm.setOnClickListener(v -> {
            WakeAlarm.Status alarm = WakeAlarm.latest(this);
            if ("failed".equals(alarm.state)) WakeAlarm.schedule(this, alarm.sessionId, alarm.alarmAtMillis);
            render();
        });
        addPlanButton(alarmButtons, retryAlarm);
        alarmOnlyButton = button("只设本次闹钟", Tone.PRIMARY);
        alarmOnlyButton.setOnClickListener(v -> scheduleWithoutPlayback());
        add(notices, alarmOnlyButton, 2);
        adjustWakeTime = button("调整起床时间", Tone.SECONDARY);
        adjustWakeTime.setOnClickListener(v -> {
            if (manualMode == Mode.NAP && selectedTemporaryAt > 0) openTemporaryPicker(selectedTemporaryAt);
            else editSettings();
        });
        add(notices, adjustWakeTime, 2);
        permissionButtons = horizontal();
        permissionButtons.setBaselineAligned(false);
        add(notices, permissionButtons, 2);
        permissionButton = button("允许准时提醒", Tone.SECONDARY);
        permissionButton.setOnClickListener(v -> WakeAlarm.requestPermission(this));
        addPlanButton(permissionButtons, permissionButton);
        notificationButton = button("允许显示闹钟通知", Tone.SECONDARY);
        notificationButton.setOnClickListener(v -> WakeAlarm.requestNotifications(this));
        addPlanButton(permissionButtons, notificationButton);
        LinearLayout.LayoutParams remaining = new LinearLayout.LayoutParams(MATCH, WRAP, 1);
        remaining.topMargin = dp(8);
        column.addView(new ResponsivePair(settingsCard, libraryCard), remaining);
        return scroll;
    }

    private void addPlanButton(LinearLayout row, Button button) {
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, WRAP, 1);
        half.setMargins(dp(2), 0, dp(2), 0);
        row.addView(button, half);
    }

    private Button iconButton(String label, int icon) {
        Button button = button("", Tone.PLAIN);
        button.setPadding(0, 0, 0, 0);
        Drawable glyph = getDrawable(icon).mutate();
        glyph.setTint(palette.muted);
        glyph.setBounds(0, 0, dp(22), dp(22));
        SpannableString caption = new SpannableString("\uFFFC");
        caption.setSpan(new ImageSpan(glyph, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(caption);
        button.setContentDescription(label);
        button.setTooltipText(label);
        return button;
    }

    private Drawable planArtworkShade() {
        boolean wine = palette == NapPalette.BURGUNDY;
        int rgb = palette.planSurface & 0x00FFFFFF;
        int[] shades = {palette.planSurface, (wine ? 0xFC000000 : 0xFA000000) | rgb,
                (wine ? 0xD4000000 : 0xC0000000) | rgb, (wine ? 0x12000000 : 0) | rgb};
        GradientDrawable across = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, shades);
        int[] lower = {(wine ? 0x86000000 : 0xFF000000) | rgb, rgb};
        GradientDrawable bottom = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, lower);
        if (Build.VERSION.SDK_INT >= 29) {
            across.setColors(shades, wine ? new float[]{0, .19f, .38f, .78f} : new float[]{0, .2f, .36f, .73f});
            bottom.setColors(lower, new float[]{0, wine ? .28f : .15f});
        }
        return new android.graphics.drawable.LayerDrawable(new Drawable[]{bottom, across});
    }

    private LinearLayout makePlanCard() {
        LinearLayout panel = vertical();
        boolean narrow = getResources().getConfiguration().screenWidthDp < 668;
        LinearLayout headline = vertical();
        FrameLayout hero = new FrameLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                // Only the text sizes the banner. Artwork and its scrim always fill that result.
                measureChild(headline, widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int height = Math.max(dp(narrow ? 84 : 148), headline.getMeasuredHeight());
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            }
        };
        ImageView art = new ImageView(this);
        art.setImageResource(palette.artwork);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(art, new FrameLayout.LayoutParams(MATCH, MATCH));
        View shade = new View(this);
        shade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        shade.setBackground(planArtworkShade());
        hero.addView(shade, new FrameLayout.LayoutParams(MATCH, MATCH));
        headline.setPadding(dp(16), dp(narrow ? 6 : 15), dp(16), dp(narrow ? 3 : 13));
        planLabel = text("本次助眠", 15, palette.planInk, true);
        heading(planLabel);
        add(headline, planLabel, 0);
        boolean largeType = getResources().getConfiguration().fontScale > 1.3f;
        LinearLayout measure = largeType ? vertical() : horizontal();
        measure.setGravity(Gravity.BOTTOM | Gravity.START);
        planValue = text("", narrow ? 45 : 62, palette.planInk, false);
        planValue.setIncludeFontPadding(false);
        planValue.setTypeface(Typeface.SERIF);
        planValue.setFontFeatureSettings("lnum, tnum");
        measure.addView(planValue, new LinearLayout.LayoutParams(WRAP, WRAP));
        planUnit = text("分钟听书", 14, palette.planInk, true);
        planUnit.setPadding(largeType ? 0 : dp(7), 0, 0, largeType ? 0 : dp(6));
        measure.addView(planUnit, largeType ? new LinearLayout.LayoutParams(MATCH, WRAP)
                : new LinearLayout.LayoutParams(0, WRAP, 1));
        add(headline, measure, narrow ? 2 : 8);
        hero.addView(headline, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.CENTER_VERTICAL));
        add(panel, hero, 0);
        planText = text("", 15, palette.planInk, true);
        planText.setPadding(dp(18), dp(6), dp(18), dp(15));
        add(panel, planText, 0);

        planTimes = vertical();
        planTimes.setPadding(dp(16), dp(narrow ? 4 : 11), dp(16), dp(narrow ? 7 : 15));
        phaseBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        phaseBar.setMax(1000);
        phaseBar.setProgressTintList(ColorStateList.valueOf(palette.listenLine));
        phaseBar.setProgressBackgroundTintList(ColorStateList.valueOf(palette.quietLine));
        phaseBar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        add(planTimes, phaseBar, 0, dp(5));
        LinearLayout stops = horizontal();
        stopTime = text("", 21, palette.planInk, true);
        wakeTime = text("", 21, palette.planInk, true);
        LinearLayout stop = vertical(), wake = vertical();
        add(stop, text("停书", 12, palette.planDetail, false), 0);
        add(stop, stopTime, 2);
        add(wake, text("到点振动", 12, palette.planDetail, false), 0);
        add(wake, wakeTime, 2);
        stops.addView(stop, new LinearLayout.LayoutParams(0, WRAP, 1));
        stops.addView(wake, new LinearLayout.LayoutParams(0, WRAP, 1));
        add(planTimes, stops, narrow ? 3 : 8);
        quietTime = text("", 13, palette.planDetail, false);
        add(planTimes, quietTime, narrow ? 2 : 6);
        add(panel, planTimes, 0);
        return panel;
    }

    /** Measure the natural height of both cards first. In a filled viewport they share its spare height. */
    private final class ResponsivePair extends LinearLayout {
        private final int gap = dp(12);

        ResponsivePair(View plan, View player) {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            setBaselineAligned(false);
            addView(plan, new LayoutParams(MATCH, WRAP));
            LayoutParams below = new LayoutParams(MATCH, WRAP);
            below.topMargin = gap;
            addView(player, below);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            boolean wide = MeasureSpec.getSize(widthSpec) >= dp(636);
            int direction = wide ? HORIZONTAL : VERTICAL;
            if (getOrientation() != direction) {
                setOrientation(direction);
                for (int i = 0; i < getChildCount(); i++) {
                    View child = getChildAt(i);
                    LayoutParams params = (LayoutParams) child.getLayoutParams();
                    params.width = wide ? 0 : MATCH;
                    params.height = wide ? MATCH : WRAP;
                    params.weight = wide ? 1 : 0;
                    params.setMarginStart(wide && i == 1 ? gap : 0);
                    params.topMargin = !wide && i == 1 ? gap : 0;
                    child.setLayoutParams(params);
                }
            }
            super.onMeasure(widthSpec, heightSpec);
        }
    }

    private ScrollView makeHistory() {
        ScrollView scroll = makeScroll();
        LinearLayout column = makeColumn(scroll, 660);
        LinearLayout navigation = horizontal();
        navigation.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("返回", Tone.SECONDARY);
        back.setContentDescription("返回听书");
        back.setOnClickListener(v -> showHistory(false));
        navigation.addView(back, new LinearLayout.LayoutParams(WRAP, WRAP));
        navigation.addView(new android.widget.Space(this), new LinearLayout.LayoutParams(0, 1, 1));
        exportButton = button("导出记录", Tone.SECONDARY);
        exportButton.setOnClickListener(v -> chooseExport());
        navigation.addView(exportButton, new LinearLayout.LayoutParams(WRAP, WRAP));
        add(column, navigation, 0);
        TextView title = text("收听记录", 30, palette.text, true);
        heading(title);
        add(column, title, 20);
        historyRows = vertical();
        add(column, historyRows, 18);
        return scroll;
    }

    private void showHistory(boolean show) {
        showingHistory = show;
        mainScroll.setVisibility(show ? View.GONE : View.VISIBLE);
        historyScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        updatePredictiveBack(show);
        render();
        if (Build.VERSION.SDK_INT >= 28) {
            (show ? historyScroll : mainScroll).setAccessibilityPaneTitle(show ? "收听记录" : "午睡听书");
        }
    }

    private void updatePredictiveBack(boolean intercept) {
        if (Build.VERSION.SDK_INT < 33) return;
        if (intercept && backCallback == null) {
            backCallback = Api33Back.register(this);
        } else if (!intercept && backCallback != null) {
            Api33Back.unregister(this, backCallback);
            backCallback = null;
        }
    }

    @android.annotation.TargetApi(33)
    private static final class Api33Back {
        static Object register(MainActivity activity) {
            android.window.OnBackInvokedCallback callback = () -> activity.showHistory(false);
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return callback;
        }

        static void unregister(MainActivity activity, Object callback) {
            activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                    (android.window.OnBackInvokedCallback) callback);
        }
    }

    private void render() {
        if (mainScroll == null || historyScroll == null) return;
        PlaybackService.Snapshot snap = PlaybackService.snapshot(this);
        LibraryStore.State library = snap.library;
        Book book = library.book;
        boolean hasBook = book != null;
        boolean starting = snap.starting;
        boolean playing = snap.playing;
        boolean idle = !starting && !playing && !Jobs.importing && !Jobs.exporting;
        long now = System.currentTimeMillis();
        Mode mode = selectedMode(snap, now);
        NapPlan plan = playing || starting ? snap.plan : previewPlan(library.settings, now, mode);
        boolean playable = plan == null || !plan.hasWakeAlarm() || plan.playMinutes > 0
                || (selectedTemporaryAt > 0 && selectedTemporaryAt <= now);
        Mode highlighted = mode;
        if (bedtimePicker != null && bedtimePicker.dialog != null && bedtimePicker.dialog.isShowing()) highlighted = Mode.BEDTIME;
        if (temporaryDialog != null && temporaryDialog.isShowing()) highlighted = Mode.NAP;
        updateModeButton(normalMode, highlighted == Mode.NORMAL);
        updateModeButton(sleepMode, highlighted == Mode.NAP);
        updateModeButton(bedtimeMode, highlighted == Mode.BEDTIME);
        String loadError = store.loadError();
        boolean recovery = loadError != null;
        pickFolder.setEnabled(idle && !recovery);
        pickFiles.setEnabled(idle && !recovery);
        importButton.setEnabled(idle && !recovery);
        visibility(recoveryNotice, recovery);
        visibility(backupButton, recovery);
        setText(recoveryNotice, recovery ? loadError : "");
        backupButton.setEnabled(!Jobs.exporting);
        visibility(libraryCard, !recovery || Jobs.importing);
        visibility(emptyCard, !hasBook && !Jobs.importing);
        visibility(listeningCard, hasBook);
        visibility(busyCard, Jobs.importing);
        nextChapterStart = idle && !recovery ? library.nextChapterStartMs() : -1;
        nextChapterBookId = nextChapterStart >= 0 ? book.id : null;
        visibility(nextChapterButton, nextChapterStart >= 0);
        nextChapterButton.setEnabled(playable);
        if (hasBook) {
            long position = Math.max(0, Math.min(snap.positionMs, book.durationMs));
            boolean completed = !starting && !playing && library.resumeMs >= book.durationMs;
            int index = book.locate(playing || starting || completed ? position : library.resumeMs).index;
            Chapter chapter = book.chapters.get(index);
            setText(chapterNumber, completed ? "当前有声书 · 全书听完"
                    : String.format(Locale.CHINA, "当前有声书 · 第 %d / %d 集", index + 1, book.chapters.size()));
            setText(bookTitle, book.title);
            setText(chapterTitle, chapter.title);
            visibility(chapterTitle, !book.title.equals(chapter.title));
            progress.setProgress(book.durationMs > 0L
                    ? (int) Math.round(10_000d * position / book.durationMs) : 0);
            setText(currentPosition, (playing ? "当前位置  " : "上次播到  ") + timestamp(position));
            setText(totalPosition, "全书  " + timestamp(book.durationMs));
            visibility(countdown, snap.interrupted || starting || (playing && mode != Mode.NORMAL));
            if (snap.interrupted) {
                String waiting = snap.waitingForHeadphones ? "等待耳机重连" : "等待系统恢复音频";
                setText(countdown, waiting + (snap.plan.hasDeadline() ? " · 原定 " + clock(snap.plan.stopAtMs) + " 停书"
                        : snap.plan.endsAtChapter() ? " · 听完当前集停书" : ""));
            } else if (playing && snap.plan.endsAtChapter()) {
                long remainder = book.positionOf(index, chapter.durationMs) - position;
                setText(countdown, "本集还剩 " + countdownText(Math.max(0, remainder)));
            } else {
                setText(countdown, starting ? "准备播放…" : countdownText(snap.remainingMs) + " 后停书");
            }
            String actionLabel = playing || starting ? "结束本次收听" : completed ? "已听至书末"
                    : library.resumeMs == 0 ? "从头开始收听" : "从书内 " + timestamp(library.resumeMs) + " 续听";
            setActionLabel(playButton, actionLabel, playing || starting ? R.drawable.ic_stop : R.drawable.ic_play);
            if (!playing && !starting && !completed && (Build.VERSION.SDK_INT >= 30 || mode == Mode.BEDTIME)) {
                playButton.setContentDescription(mode == Mode.BEDTIME ? "开始睡前听书"
                        : mode == Mode.NAP ? "开始午睡听书" : "开始普通听书");
                if (Build.VERSION.SDK_INT >= 30) playButton.setStateDescription(actionLabel);
            } else if (Build.VERSION.SDK_INT < 30) {
                playButton.setContentDescription(actionLabel);
            } else if (Build.VERSION.SDK_INT >= 30) {
                playButton.setStateDescription(null);
            }
            playButton.setEnabled(!Jobs.importing && !Jobs.exporting && (playing || starting
                    || (!completed && playable)));
        }
        NapPlan displayedPlan = idle && highlighted != mode ? previewPlan(library.settings, now, highlighted) : plan;
        renderPlan(snap, displayedPlan, idle, recovery, now);
        if (showingHistory) updateHistory(library, idle && playable, recovery);

        String issue = Jobs.issue != null ? Jobs.issue : snap.error;
        if (!Objects.equals(lastError, issue)) {
            lastError = issue;
            if (issue != null) showMessage(issue);
        }
    }

    private Mode selectedMode(PlaybackService.Snapshot snapshot, long now) {
        if (snapshot.playing || snapshot.starting) {
            return snapshot.plan.isBedtime() ? Mode.BEDTIME : snapshot.plan.isNormal() ? Mode.NORMAL : Mode.NAP;
        }
        if (manualMode != null) return manualMode;
        return snapshot.library.settings.inRegularWindow(now, ZoneId.systemDefault()) ? Mode.NAP : Mode.NORMAL;
    }

    /** A temporary sleep session has no time line until the listener confirms a wake-up time. */
    private NapPlan previewPlan(NapSettings settings, long now, Mode mode) {
        if (mode == Mode.NORMAL) return NapPlan.normal(settings, now);
        if (mode == Mode.BEDTIME) return bedtimePlan(settings, now, bedtimeMinutes);
        if (selectedTemporaryAt > 0) return NapPlan.temporary(settings, now, selectedTemporaryAt);
        ZoneId zone = ZoneId.systemDefault();
        return settings.inRegularWindow(now, zone) ? new NapPlan(settings, now, zone) : null;
    }

    private NapPlan bedtimePlan(NapSettings settings, long now, int minutes) {
        return minutes == 0 ? NapPlan.bedtimeChapter(settings, now) : NapPlan.bedtimeDuration(settings, now, minutes);
    }

    private void updateModeButton(Button button, boolean selected) {
        if (Objects.equals(button.getTag(), selected)) return;
        button.setTag(selected);
        button.setSelected(selected);
        applyTone(button, selected ? Tone.PRIMARY : Tone.SECONDARY);
    }

    private void chooseMode(Mode mode) {
        PlaybackService.Snapshot snap = PlaybackService.snapshot(this);
        boolean active = snap.playing || snap.starting;
        if (active && mode == Mode.NAP && !snap.plan.hasWakeAlarm()) {
            showMessage("先结束当前收听，即可开始助眠听书。");
            return;
        }
        if (!active && mode == Mode.NAP && (selectedTemporaryAt > 0
                || !snap.library.settings.inRegularWindow(System.currentTimeMillis(), ZoneId.systemDefault()))) {
            openTemporaryPicker(selectedTemporaryAt);
            return;
        }
        selectedTemporaryAt = 0;
        manualMode = active ? null : mode;
        bedtimeMinutes = 0;
        if (mode == Mode.NORMAL) {
            WakeAlarm.Status cancelled = PlaybackService.switchToNormal(this);
            if (cancelled != null) showMessage(cancellationText(cancelled));
        }
        render();
    }

    private String cancellationText(WakeAlarm.Status alarm) {
        long now = System.currentTimeMillis();
        String time = datedClock(alarm.alarmAtMillis, now, false);
        if (alarm.alarmAtMillis >= now && WakeAlarm.due(this, alarm.alarmAtMillis)) {
            return "已取消本次 " + time + " 的闹钟。另一场收听仍将在 " + time + " 振动提醒。";
        }
        return "已取消 " + time + " 的闹钟";
    }

    private void renderPlan(PlaybackService.Snapshot snap, NapPlan plan, boolean idle, boolean recovery, long now) {
        WakeAlarm.Status alarm = WakeAlarm.latest(this);
        boolean active = snap.playing || snap.starting;
        boolean normal = plan != null && plan.isNormal();
        boolean bedtime = plan != null && plan.isBedtime();
        boolean timed = plan != null && plan.hasWakeAlarm();
        boolean showWakeSettings = plan == null || timed;
        boolean past = timed && plan.alarmAtMs <= now;
        boolean listeningPlan = timed && (active || (!past && plan.playMinutes > 0));
        boolean quiet = !recovery && timed && !active && "scheduled".equals(alarm.state)
                && alarm.alarmAtMillis == plan.alarmAtMs && !past;
        visibility(settingsCard, !recovery || !"none".equals(alarm.state));
        visibility(planPanel, !recovery);
        visibility(planTimes, listeningPlan && !quiet);
        boolean bedtimeTimer = bedtime && !plan.endsAtChapter();
        visibility(planValue, listeningPlan || quiet || bedtimeTimer);
        visibility(planUnit, listeningPlan || quiet || bedtimeTimer);
        visibility(planText, !listeningPlan || quiet);
        String alarmTime = timed ? datedClock(plan.alarmAtMs, now, selectedTemporaryAt > 0) : "";
        if (bedtime) {
            setText(planLabel, "睡前听书");
            if (plan.endsAtChapter()) {
                String description = "听完当前集后安静停书。";
                Book book = snap.library.book;
                if (!active && book != null && snap.library.resumeMs < book.durationMs) {
                    Location resume = book.locate(snap.library.resumeMs);
                    long left = book.chapters.get(resume.index).durationMs - resume.offsetMs;
                    description += "本集还剩 " + countdownText(left) + "。";
                }
                setText(planText, description);
            } else {
                setText(planValue, Integer.toString(plan.playMinutes));
                setText(planUnit, "分钟听书");
                setText(planText, datedClock(plan.stopAtMs, now, false) + " 安静停书。");
            }
        } else if (normal) {
            setText(planLabel, "普通听书");
            setText(planText, "连续播放，随时停止。");
        } else if (!timed) {
            setText(planLabel, "本次助眠");
            setText(planText, "点播放，选择这次叫醒你的时间。");
        } else if (quiet) {
            setText(planLabel, "安静休息");
            setText(planValue, alarmTime);
            setText(planUnit, "振动提醒");
            setText(planText, "系统已设置闹钟");
        } else {
            setText(planLabel, "本次助眠");
            if (!active && past) {
                setText(planText, "提醒时间已过，请重新选择。");
            } else if (!active && plan.playMinutes == 0) {
                setText(planText, "可播放时间不足 1 分钟，可单独设置 " + alarmTime + " 的振动提醒。");
            } else {
                setText(planValue, Integer.toString(plan.playMinutes));
                setText(planUnit, "分钟听书");
                setText(stopTime, datedClock(plan.stopAtMs, now, false));
                setText(wakeTime, alarmTime);
                long seconds = Math.round(Math.max(0, plan.alarmAtMs - plan.stopAtMs) / 1000d);
                String duration = seconds % 60 == 0 ? (seconds / 60) + " 分钟" : timestamp(seconds * 1000);
                setText(quietTime, "停书后安静 " + duration);
                long available = Math.max(1, plan.alarmAtMs - plan.startAtMs);
                phaseBar.setProgress((int) (1000L * (plan.stopAtMs - plan.startAtMs) / available));
            }
        }
        visibility(nextPosition, quiet && snap.library.book != null && plan.playMinutes > 0);
        if (quiet) setText(nextPosition, "现在重新收听可播 " + plan.playMinutes + " 分钟，" + clock(plan.stopAtMs) + " 停书。");
        boolean ringing = "ringing".equals(alarm.state);
        boolean pending = "scheduled".equals(alarm.state) || "failed".equals(alarm.state) || "planned".equals(alarm.state);
        String alarmInfo = "";
        if (!quiet && alarm.alarmAtMillis > 0 && (pending || ringing || (showWakeSettings && !"none".equals(alarm.state)))) {
            alarmInfo = datedClock(alarm.alarmAtMillis, now, false)
                    + (showWakeSettings ? " 闹钟 · " : " 助眠闹钟 · ") + alarm.message;
        }
        if ("cancelled".equals(alarm.state) && (showWakeSettings || alarm.alarmAtMillis >= now)) {
            alarmInfo = cancellationText(alarm);
        }
        boolean permission = showWakeSettings && WakeAlarm.hasPermission(this);
        if (showWakeSettings && !permission) alarmInfo += (alarmInfo.isEmpty() ? "" : "\n")
                + "需要在系统中允许“闹钟和提醒”，才能到点振动。";
        setText(alarmText, alarmInfo);
        visibility(alarmText, !alarmInfo.isEmpty());
        visibility(alarmAction, ringing || (!active && pending));
        setText(alarmAction, ringing ? "停止振动" : "取消本次闹钟");
        boolean alreadyScheduled = timed && "scheduled".equals(alarm.state) && alarm.alarmAtMillis == plan.alarmAtMs;
        visibility(alarmOnlyButton, !recovery && idle && timed && !past && plan.playMinutes == 0 && !alreadyScheduled);
        boolean temporary = !active && selectedTemporaryAt > 0;
        setText(adjustWakeTime, temporary ? "修改本次叫醒时间" : "调整起床时间");
        visibility(adjustWakeTime, !recovery && !active && (past || temporary));
        visibility(retryAlarm, !active && permission && "failed".equals(alarm.state) && alarm.alarmAtMillis > now);
        visibility(permissionButton, showWakeSettings && !permission);
        visibility(notificationButton, showWakeSettings && !WakeAlarm.canNotify(this));
        visibility(alarmButtons, alarmAction.getVisibility() == View.VISIBLE || retryAlarm.getVisibility() == View.VISIBLE);
        visibility(permissionButtons, permissionButton.getVisibility() == View.VISIBLE || notificationButton.getVisibility() == View.VISIBLE);
    }

    private String clock(long instant) {
        return CLOCK.format(Instant.ofEpochMilli(instant).atZone(ZoneId.systemDefault()));
    }

    private String datedClock(long instant, long now, boolean includeToday) {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        ZonedDateTime target = Instant.ofEpochMilli(instant).atZone(zone);
        String day;
        if (target.toLocalDate().equals(today)) day = includeToday ? "今天 " : "";
        else if (target.toLocalDate().equals(today.plusDays(1))) day = "明天 ";
        else day = target.format(DateTimeFormatter.ofPattern("M月d日 ", Locale.CHINA));
        return day + CLOCK.format(target);
    }

    private static String timeOfDay(int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60);
    }

    private void scheduleWithoutPlayback() {
        PlaybackService.Snapshot snap = PlaybackService.snapshot(this);
        long now = System.currentTimeMillis();
        NapPlan plan = previewPlan(snap.library.settings, now, selectedMode(snap, now));
        if (snap.playing || snap.starting || plan == null || !plan.hasWakeAlarm()
                || plan.playMinutes != 0 || plan.alarmAtMs <= now) { render(); return; }
        String id = UUID.randomUUID().toString();
        WakeAlarm.planForPlayback(this, id, plan.alarmAtMs);
        WakeAlarm.schedule(this, id, plan.alarmAtMs);
        manualMode = null;
        selectedTemporaryAt = 0;
        render();
    }

    private void setActionLabel(Button button, String label, int icon) {
        if (label.equals(button.getTag())) return;
        button.setTag(label);
        int glyphSize = Math.round(button.getTextSize() * 1.15f);
        int gap = dp(6);
        InsetDrawable glyph = new InsetDrawable(getDrawable(icon), 0, 0, gap, 0);
        glyph.setBounds(0, 0, glyphSize + gap, glyphSize);
        SpannableString caption = new SpannableString("\uFFFC" + label);
        int alignment = Build.VERSION.SDK_INT >= 29 ? ImageSpan.ALIGN_CENTER : ImageSpan.ALIGN_BASELINE;
        caption.setSpan(new ImageSpan(glyph, alignment), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(caption);
        button.setContentDescription(label);
    }

    private void updateHistory(LibraryStore.State library, boolean replayEnabled, boolean recovery) {
        exportButton.setEnabled(!Jobs.exporting && !Jobs.importing);
        setText(exportButton, Jobs.exporting ? "正在导出…" : recovery ? "导出原记录备份" : "导出记录");
        exportButton.setContentDescription(recovery ? "导出原记录备份" : "导出收听记录和进度");
        visibility(exportButton, library.book != null || !library.history.isEmpty() || recovery);
        String bookId = library.book == null ? null : library.book.id;
        boolean changed = !Objects.equals(renderedHistory, library.history)
                || !Objects.equals(renderedHistoryBook, bookId);
        if (changed) {
            renderedHistoryBook = bookId;
            renderedHistory = library.history;
            historyRows.removeAllViews();
            replayButtons.clear();
            if (library.history.isEmpty()) {
                LinearLayout card = card();
                TextView title = text("还没有收听记录", 20, palette.text, true);
                heading(title);
                add(card, title, 0);
                add(card, text(recovery ? "原来的收听记录无法读取，你可以先导出原文件。"
                        : "结束收听后，记录会显示在这里。", 15, palette.muted, false), 8);
                add(historyRows, card, 0);
            } else {
                SimpleDateFormat date = new SimpleDateFormat("yyyy年M月d日  EEEE", Locale.CHINA);
                SimpleDateFormat clock = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);
                String previousDay = null;
                for (HistoryEntry entry : library.history) {
                    Date start = new Date(entry.startedAtMs);
                    Date end = new Date(entry.endedAtMs);
                    String day = date.format(start);
                    if (!day.equals(previousDay)) {
                        TextView dayLabel = text(day, 14, palette.muted, true);
                        heading(dayLabel);
                        add(historyRows, dayLabel, previousDay == null ? 0 : 22);
                        previousDay = day;
                    }
                    LinearLayout row = card();
                    String endDay = date.format(end);
                    String endTime = (day.equals(endDay) ? "" : endDay + " ") + clock.format(end);
                    TextView range = text(clock.format(start) + " – " + endTime, 20, palette.text, true);
                    range.setFontFeatureSettings("tnum");
                    range.setContentDescription("开始于" + day + clock.format(start) + "，结束于" + endDay + clock.format(end));
                    heading(range);
                    add(row, range, 0);
                    add(row, divider(), 10, dp(1));
                    addHistoryPosition(row, "起点", entry.startChapter, entry.startTitle, entry.startChapterMs, entry.startMs);
                    addHistoryPosition(row, "播到", entry.endChapter, entry.endTitle, entry.endChapterMs, entry.endMs);
                    if (entry.resumeMs >= 0) {
                        add(row, text("建议续听 · 全书 " + timestamp(entry.resumeMs), 13, palette.muted, false), 6);
                    }
                    if (library.canReplay(entry)) {
                        Button replay = button("从这次起点播放", Tone.SECONDARY);
                        replay.setOnClickListener(v -> {
                            PlaybackService.Snapshot current = PlaybackService.snapshot(this);
                            if (current.playing || current.starting || Jobs.importing || Jobs.exporting
                                    || !current.library.canReplay(entry)) return;
                            beginListening(entry.id, false);
                        });
                        replayButtons.add(replay);
                        add(row, replay, 13);
                    }
                    add(historyRows, row, 10);
                }
            }
        }
        if (changed || renderedReplayEnabled != replayEnabled) {
            renderedReplayEnabled = replayEnabled;
            for (Button replay : replayButtons) replay.setEnabled(replayEnabled);
        }
    }

    private void addHistoryPosition(LinearLayout row, String label, int chapter, String title,
                                    long chapterMs, long overallMs) {
        LinearLayout point = horizontal();
        TextView marker = text(label, 12, palette.accent, true);
        marker.setBackground(shape(palette.raised, 7));
        marker.setPadding(dp(6), dp(3), dp(6), dp(3));
        point.addView(marker, new LinearLayout.LayoutParams(WRAP, WRAP));
        LinearLayout detail = vertical();
        add(detail, text("第 " + chapter + " 集 · " + title, 15, palette.text, true), 0);
        add(detail, text("本集 " + timestamp(chapterMs) + "  ·  全书 " + timestamp(overallMs), 13, palette.muted, false), 3);
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(0, WRAP, 1);
        position.setMarginStart(dp(10));
        point.addView(detail, position);
        add(row, point, 12);
    }

    private void togglePlayback() {
        if (Jobs.importing || Jobs.exporting) return;
        PlaybackService.Snapshot state = PlaybackService.snapshot(this);
        if (state.playing || state.starting) PlaybackService.pause(this);
        else if (state.library.book != null) beginListening(null, false);
    }


    private void beginListening(String historyId, boolean fromNextChapter) {
        PlaybackService.Snapshot snapshot = PlaybackService.snapshot(this);
        if (snapshot.playing || snapshot.starting || snapshot.library.book == null
                || Jobs.importing || Jobs.exporting) return;
        if (fromNextChapter && (!snapshot.library.book.id.equals(nextChapterBookId)
                || nextChapterStart < 0 || nextChapterStart != snapshot.library.nextChapterStartMs())) return;
        long now = System.currentTimeMillis();
        NapPlan plan = previewPlan(snapshot.library.settings, now, selectedMode(snapshot, now));
        if (plan == null || (plan.hasWakeAlarm() && plan.alarmAtMs <= now)) {
            openTemporaryPicker(selectedTemporaryAt);
            return;
        }
        if (plan.hasWakeAlarm() && plan.playMinutes < 1) {
            showMessage("可播放时间不足 1 分钟，请选择稍晚的叫醒时间。");
            render();
            return;
        }
        manualMode = null;
        selectedTemporaryAt = 0;
        bedtimeMinutes = 0;
        if (fromNextChapter) PlaybackService.startAt(this, nextChapterBookId, plan, nextChapterStart);
        else if (historyId == null) PlaybackService.start(this, plan);
        else {
            PlaybackService.replay(this, historyId, plan);
            showHistory(false);
        }
        render();
    }

    private void openBedtimePicker(Bundle draft) {
        if (bedtimePicker != null && bedtimePicker.dialog.isShowing()) return;
        bedtimePicker = new BedtimePicker();
        bedtimePicker.show(draft);
    }

    private final class BedtimePicker {
        private final RadioGroup choices = new RadioGroup(MainActivity.this);
        private final RadioButton chapter = option("听完当前集");
        private final RadioButton duration = option("按时长");
        private final EditText minutes = new EditText(MainActivity.this);
        private AlertDialog dialog;

        private RadioButton option(String title) {
            RadioButton option = new RadioButton(MainActivity.this);
            option.setId(View.generateViewId());
            option.setText(title);
            option.setContentDescription(title);
            option.setButtonDrawable(null);
            option.setGravity(Gravity.CENTER);
            option.setPadding(dp(3), dp(3), dp(3), dp(3));
            option.setTextSize(15);
            option.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            option.setMinHeight(dp(48));
            choices.addView(option, new RadioGroup.LayoutParams(0, WRAP, 1));
            return option;
        }

        private void styleOption(RadioButton option, boolean checked) {
            String title = option.getContentDescription().toString();
            option.setText(checked ? "✓  " + title : title);
            option.setTextColor(checked ? palette.text : palette.muted);
            option.setBackground(new RippleDrawable(ColorStateList.valueOf(0x20496674),
                    shape(checked ? palette.card : Color.TRANSPARENT, 12), null));
            option.setElevation(checked ? dp(2) : 0);
        }

        void show(Bundle draft) {
            PlaybackService.Snapshot snap = PlaybackService.snapshot(MainActivity.this);
            boolean active = snap.playing || snap.starting;
            int selected = active
                    ? (snap.plan.isBedtime() && !snap.plan.endsAtChapter() ? snap.plan.playMinutes : 0)
                    : (manualMode == Mode.BEDTIME ? bedtimeMinutes : 0);
            NapSettings settings = active ? snap.plan.settings : snap.library.settings;
            int suggested = selected > 0 ? selected : settings.maxPlayMinutes;
            LinearLayout content = vertical();
            content.setFocusableInTouchMode(true);
            choices.setOrientation(LinearLayout.HORIZONTAL);
            choices.setBaselineAligned(false);
            choices.setPadding(dp(4), dp(4), dp(4), dp(4));
            choices.setBackground(shape(palette.raised, 15));
            add(content, choices, 0);
            boolean stack = getResources().getConfiguration().fontScale > 1.35f
                    || getResources().getConfiguration().screenWidthDp < 345;
            LinearLayout amount = stack ? vertical() : horizontal();
            amount.setGravity(Gravity.CENTER_VERTICAL);
            minutes.setId(View.generateViewId());
            minutes.setInputType(InputType.TYPE_CLASS_NUMBER);
            minutes.setSingleLine(true);
            minutes.setMinHeight(dp(48));
            minutes.setMinWidth(dp(40));
            minutes.setPadding(dp(2), 0, dp(2), 0);
            minutes.setBackground(null);
            minutes.setGravity(Gravity.CENTER);
            minutes.setTextSize(21);
            minutes.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            minutes.setSelectAllOnFocus(true);
            minutes.setTextColor(palette.text);
            minutes.setHint("播放分钟数");
            minutes.setText(draft == null ? Integer.toString(suggested) : draft.getString("minutes"));
            TextView label = text("播放分钟数", 15, palette.text, true);
            label.setLabelFor(minutes.getId());
            amount.addView(label, stack ? new LinearLayout.LayoutParams(MATCH, WRAP)
                    : new LinearLayout.LayoutParams(0, WRAP, 1));
            LinearLayout stepper = horizontal();
            stepper.setGravity(Gravity.CENTER_VERTICAL);
            stepper.setBackground(ListeningDialog.shape(palette.card, dp(12), palette.line));
            Button minus = step("−", "减少一分钟", -1, suggested);
            Button plus = step("+", "增加一分钟", 1, suggested);
            stepper.addView(minus, dp(48), WRAP);
            stepper.addView(minutes, new LinearLayout.LayoutParams(dp(50), WRAP));
            stepper.addView(text("分钟", 13, palette.muted, false));
            stepper.addView(plus, dp(48), WRAP);
            amount.addView(stepper);
            add(content, amount, 18);
            choices.setOnCheckedChangeListener((group, id) -> {
                boolean timed = id == duration.getId();
                styleOption(chapter, !timed);
                styleOption(duration, timed);
                if (!timed && minutes.hasFocus()) {
                    android.view.inputmethod.InputMethodManager ime = getSystemService(android.view.inputmethod.InputMethodManager.class);
                    if (ime != null) ime.hideSoftInputFromWindow(minutes.getWindowToken(), 0);
                    minutes.clearFocus();
                }
                visibility(amount, timed);
            });
            boolean byDuration = draft == null ? selected > 0 : draft.getBoolean("byDuration");
            choices.check(byDuration ? duration.getId() : chapter.getId());
            boolean wide = getResources().getConfiguration().screenWidthDp >= 668;
            dialog = new ListeningDialog(MainActivity.this, palette, "睡前听书", content, wide ? 406 : 372);
            dialog.setOnDismissListener(ignored -> {
                if (bedtimePicker == this) {
                    bedtimePicker = null;
                    if (!isDestroyed()) render();
                }
            });
            dialog.show();
            render();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> confirm());
            if (draft != null && draft.getBoolean("editing") && byDuration) {
                minutes.requestFocus();
                minutes.setSelection(Math.min(draft.getInt("cursor"), minutes.length()));
            }
        }

        private Button step(String glyph, String name, int delta, int suggested) {
            Button control = button(glyph, Tone.PLAIN);
            control.setContentDescription(name);
            control.setPadding(0, 0, 0, 0);
            control.setTextSize(23);
            control.setOnClickListener(v -> {
                long current;
                try { current = Integer.parseInt(minutes.getText().toString()); }
                catch (NumberFormatException e) { current = suggested; }
                int value = (int) Math.max(1, Math.min(Integer.MAX_VALUE, current + delta));
                minutes.setText(Integer.toString(value));
                minutes.setSelection(minutes.length());
                minutes.setError(null);
            });
            return control;
        }

        private Bundle saveDraft() {
            Bundle draft = new Bundle();
            draft.putBoolean("byDuration", duration.isChecked());
            draft.putString("minutes", minutes.getText().toString());
            draft.putBoolean("editing", minutes.hasFocus());
            draft.putInt("cursor", Math.max(0, minutes.getSelectionEnd()));
            return draft;
        }

        private void confirm() {
            int chosen = 0;
            if (duration.isChecked()) {
                try {
                    chosen = Integer.parseInt(minutes.getText().toString().trim());
                    if (chosen < 1) throw new NumberFormatException();
                } catch (NumberFormatException error) {
                    minutes.requestFocus();
                    minutes.setError("请输入大于 0 的整数分钟数");
                    return;
                }
            }
            PlaybackService.Snapshot current = PlaybackService.snapshot(MainActivity.this);
            boolean active = current.playing || current.starting;
            if (active && current.plan.isBedtime() && current.plan.playMinutes == chosen) {
                dialog.dismiss();
                return;
            }
            NapSettings settings = active ? current.plan.settings : current.library.settings;
            NapPlan plan = bedtimePlan(settings, System.currentTimeMillis(), chosen);
            manualMode = active ? null : Mode.BEDTIME;
            selectedTemporaryAt = 0;
            bedtimeMinutes = active ? 0 : chosen;
            dialog.dismiss();
            WakeAlarm.Status cancelled = PlaybackService.switchToBedtime(MainActivity.this, plan);
            if (cancelled != null) showMessage(cancellationText(cancelled));
            render();
        }
    }

    private void openTemporaryPicker(long existing) {
        openTemporaryPicker(existing, null);
    }

    private void openTemporaryPicker(long existing, Bundle draft) {
        if (temporaryDialog != null && temporaryDialog.isShowing()) return;
        WakeTimeEditor editor = new WakeTimeEditor(this, palette, existing, draft,
                (target, now) -> datedClock(target, now, true));
        boolean wide = getResources().getConfiguration().screenWidthDp >= 668;
        AlertDialog dialog = new ListeningDialog(this, palette, "这次几点叫醒你？", editor, wide ? 554 : 372);
        temporaryDialog = dialog;
        temporaryEditor = editor;
        dialog.setOnDismissListener(ignored -> {
            if (temporaryDialog == dialog) {
                temporaryDialog = null;
                temporaryEditor = null;
                if (!isDestroyed()) render();
            }
        });
        dialog.show();
        render();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            long confirmed = editor.confirm();
            if (confirmed == 0) return;
            manualMode = Mode.NAP;
            bedtimeMinutes = 0;
            selectedTemporaryAt = confirmed;
            dialog.dismiss();
            render();
        });
    }

    private void editSettings() {
        openSettings(null);
    }

    private void openSettings(Bundle draft) {
        if (settingsForm != null && settingsForm.dialog.isShowing()) return;
        settingsForm = new SettingsForm();
        settingsForm.show(draft);
    }

    private final class SettingsForm {
        private final String[] names = getResources().getStringArray(R.array.nap_setting_names);
        private final String[] notes = getResources().getStringArray(R.array.nap_setting_notes);
        private final NapSettings original = store.snapshot().settings;
        private final int[] values = {original.delayMinutes, original.playPercent, original.maxPlayMinutes,
                original.replayPercent, original.awakeMinutes};
        private final int[] minimum = {0, 1, 1, 0, 0};
        private final int[] maximum = {120, 100, 180, 100, 120};
        private final String[] units = {"分钟", "%", "分钟", "%", "分钟"};
        private final EditText[] inputs = new EditText[values.length];
        private final View[] rows = new View[names.length];
        private final List<Runnable> colorUpdates = new ArrayList<>();
        private final LinearLayout fields = vertical();
        private final ScrollView scroll = new ScrollView(MainActivity.this);
        private final android.graphics.drawable.ColorDrawable pageBackground =
                new android.graphics.drawable.ColorDrawable(palette.background);
        private final boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
        private int wake = original.wakeMinutes;
        private int reconnect = original.reconnectMinutes;
        private boolean regularEnabled = original.regularWindowEnabled;
        private int regularStart = original.regularStartMinutes;
        private int pickerField;
        private AlertDialog dialog, note;
        private TimePickerDialog picker;
        private final Button[] helpButtons = new Button[names.length];
        private Bundle noteReturn;
        private int noteIndex = -1;
        private Button lastHelpButton;
        private int returnGeneration;
        private HelpFocusReturn focusReturn;

        void show(Bundle draft) {
            if (draft != null) {
                wake = draft.getInt("wake", wake);
                regularEnabled = draft.getBoolean("regularEnabled", regularEnabled);
                regularStart = draft.getInt("regularStart", regularStart);
                reconnect = draft.getInt("reconnect", reconnect);
            }
            String[] raw = draft == null ? null : draft.getStringArray("rawValues");
            if (raw != null && raw.length == 6 && !draft.containsKey("reconnect")) {
                if ("1".equals(raw[5])) reconnect = 1;
                if ("3".equals(raw[5])) reconnect = 3;
            }

            int margin = dp(wide ? 28 : 16);
            fields.setPadding(margin, dp(wide ? 24 : 4), margin, dp(wide ? 3 : 0));
            fields.setFocusableInTouchMode(true);
            fields.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            scroll.addView(fields);
            TextView title = text("午睡设置", wide ? 31 : 27, palette.text, true);
            if (!wide) title.setIncludeFontPadding(false);
            heading(title);
            String installedVersion = installedVersionName();
            TextView version = text(getString(R.string.settings_version, installedVersion),
                    14, palette.muted, false);
            version.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            version.setFontFeatureSettings("tnum");
            version.setIncludeFontPadding(false);
            version.setPadding(dp(9), dp(4), dp(9), dp(4));
            LinearLayout titleRow = horizontal();
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            int available = dp(getResources().getConfiguration().screenWidthDp) - 2 * margin;
            boolean compact = title.getPaint().measureText(title.getText().toString())
                    + version.getPaint().measureText(version.getText().toString()) + dp(30) > available;
            if (compact) {
                titleRow.setOrientation(LinearLayout.VERTICAL);
                titleRow.addView(title, MATCH, WRAP);
                LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(WRAP, WRAP);
                label.gravity = Gravity.END;
                label.topMargin = dp(4);
                titleRow.addView(version, label);
            } else {
                titleRow.addView(title, new LinearLayout.LayoutParams(0, WRAP, 1f));
                titleRow.addView(version, WRAP, WRAP);
            }
            add(fields, titleRow, 0);
            TextView hint = text("播放设置下次收听生效，配色立即生效。", 14, palette.muted, false);
            if (!wide) hint.setIncludeFontPadding(false);
            add(fields, hint, wide ? 6 : 2);
            colorUpdates.add(() -> {
                title.setTextColor(palette.text);
                hint.setTextColor(palette.muted);
                version.setTextColor(palette.muted);
                version.setBackground(shape(palette.raised, 8));
            });

            LinearLayout groups = wide ? horizontal() : vertical();
            groups.setBaselineAligned(false);
            add(fields, groups, wide ? 18 : 6);
            LinearLayout times = group("时段与提醒", R.drawable.ic_settings_day);
            LinearLayout playback = group("播放与续听", R.drawable.ic_settings_book);
            if (wide) {
                groups.addView(times, new LinearLayout.LayoutParams(0, MATCH, 1));
                LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, MATCH, 1);
                right.setMarginStart(dp(14));
                groups.addView(playback, right);
            } else {
                add(groups, times, 0);
                add(groups, playback, 6);
            }

            Switch regular = new Switch(MainActivity.this);
            regular.setContentDescription(names[8]);
            regular.setMinHeight(dp(48));
            regular.setSwitchMinWidth(dp(44));
            regular.setSplitTrack(false);
            GradientDrawable track = shape(palette.accent, 16);
            track.setSize(dp(48), dp(24));
            regular.setTrackDrawable(track);
            GradientDrawable knob = shape(palette.card, 12);
            knob.setSize(dp(24), dp(24));
            regular.setThumbTintList(null);
            regular.setThumbDrawable(knob);
            regular.setChecked(regularEnabled);
            regular.setOnCheckedChangeListener((view, enabled) -> regularEnabled = enabled);
            colorUpdates.add(() -> {
                ColorStateList trackColors = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{palette.accent, palette.muted});
                regular.setTrackTintList(trackColors);
                knob.setStroke(dp(3), trackColors);
                knob.setColor(palette.card);
            });
            addField(times, 8, regular);
            Button start = timeButton(9, regularStart);
            addField(times, 9, start);
            Button time = timeButton(0, wake);
            addField(times, 0, time);
            for (int i = 0; i < inputs.length; i++) {
                String initial = raw != null && i < raw.length ? raw[i] : Integer.toString(values[i]);
                addField(i == 0 ? times : playback, i + 1, numberControl(i, initial));
            }
            addField(playback, 6, reconnectControl());
            LinearLayout colors = group(null, 0);
            add(fields, colors, wide ? 14 : 6);
            addField(colors, 7, paletteControl());

            dialog = new AlertDialog.Builder(MainActivity.this, R.style.NapSettingsPage)
                    .setView(scroll).setNegativeButton("取消", null)
                    .setPositiveButton("保存设置", null).create();
            dialog.setOnDismissListener(ignored -> {
                cancelHelpReturn();
                if (settingsForm == this) settingsForm = null;
            });
            android.view.Window window = dialog.getWindow();
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            dialog.show();
            window.setLayout(MATCH, MATCH);
            configurePageWindow(window);
            styleFooter();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> save());
            updateColors();
            if (draft != null) {
                restorePosition(draft, null);
                int index = draft.getInt("note", -1);
                if (index >= 0 && index < names.length) {
                    showNote(index, draft, draft.getInt("noteScroll"));
                } else if (draft.containsKey("picker")) {
                    int field = draft.getInt("pickerField");
                    openTimePicker(field == 9 ? start : time, field, draft.getBundle("picker"));
                }
            }
        }

        private void configurePageWindow(android.view.Window window) {
            window.setBackgroundDrawable(pageBackground);
            ViewGroup content = dialog.findViewById(android.R.id.content);
            if (content != null && content.getChildCount() > 0) {
                // The platform alert layout normally wraps a floating dialog. On this page
                // its action bar belongs at the bottom even when both columns are short.
                View panel = content.getChildAt(0);
                ViewGroup.LayoutParams lp = panel.getLayoutParams();
                lp.height = MATCH;
                panel.setLayoutParams(lp);
            }
            View decor = window.getDecorView();
            if (Build.VERSION.SDK_INT >= 30) {
                window.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController controller = window.getInsetsController();
                if (controller != null) {
                    int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(light, light);
                }
                decor.setOnApplyWindowInsetsListener((view, insets) -> {
                    Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                            | WindowInsets.Type.displayCutout());
                    view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                    return WindowInsets.CONSUMED;
                });
            }
            decor.requestApplyInsets();
        }

        private void styleFooter() {
            Button save = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
            int side = dp(wide ? 28 : 16);
            if (save.getParent() instanceof LinearLayout) {
                LinearLayout footer = (LinearLayout)save.getParent();
                footer.setPadding(side, dp(4), side, dp(wide ? 16 : 6));
            }
            for (Button action : new Button[]{cancel, save}) {
                action.setLetterSpacing(0);
                action.setTextSize(15);
                action.setMinWidth(dp(action == save ? 128 : 76));
                action.setMinimumHeight(dp(44));
                action.setMinHeight(dp(44));
                action.setPadding(dp(14), dp(5), dp(14), dp(5));
                if (action.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)action.getLayoutParams();
                    params.height = WRAP;
                    params.setMarginStart(dp(action == save ? 10 : 0));
                    action.setLayoutParams(params);
                }
                colorUpdates.add(() -> applyTone(action, action == save ? Tone.PRIMARY : Tone.SECONDARY));
            }
        }

        private LinearLayout group(String title, int icon) {
            LinearLayout group = vertical();
            group.setPadding(dp(wide ? 16 : 12), 0, dp(wide ? 16 : 12), 0);
            colorUpdates.add(() -> {
                group.setBackground(outline(palette.card, palette.line, 14));
                // A 1 px rule stays subtle on both Fold displays.
                GradientDrawable divider = new GradientDrawable();
                divider.setColor(palette.line);
                divider.setSize(1, 1);
                group.setDividerDrawable(divider);
                group.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
            });
            if (title != null) {
                TextView caption = text(title, 14, palette.accent, true);
                caption.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
                caption.setCompoundDrawablePadding(dp(6));
                caption.setGravity(Gravity.CENTER_VERTICAL);
                caption.setMinHeight(dp(wide ? 42 : 27));
                if (Build.VERSION.SDK_INT >= 28) caption.setAccessibilityHeading(true);
                add(group, caption, 0);
                colorUpdates.add(() -> {
                    caption.setTextColor(palette.accent);
                    caption.setCompoundDrawableTintList(ColorStateList.valueOf(palette.accent));
                });
            }
            return group;
        }

        private GradientDrawable outline(int fill, int stroke, int radius) {
            GradientDrawable surface = shape(fill, radius);
            surface.setStroke(dp(1), stroke);
            return surface;
        }

        private Button timeButton(int field, int minutes) {
            Button time = button(timeOfDay(minutes), Tone.SECONDARY);
            time.setTextSize(15);
            time.setMinHeight(dp(30));
            time.setMinimumHeight(dp(30));
            time.setPadding(dp(9), dp(3), dp(9), dp(3));
            time.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_settings_clock, 0, 0, 0);
            time.setCompoundDrawablePadding(dp(5));
            time.setContentDescription(names[field] + "  " + timeOfDay(minutes));
            time.setOnClickListener(v -> openTimePicker(time, field, null));
            colorUpdates.add(() -> {
                time.setTextColor(palette.accent);
                time.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22496674),
                        outline(palette.background, palette.line, 7), null));
                time.setCompoundDrawableTintList(ColorStateList.valueOf(palette.accent));
            });
            return time;
        }

        private LinearLayout numberControl(int i, String raw) {
            android.widget.SeekBar slider = new android.widget.SeekBar(MainActivity.this);
            slider.setContentDescription(names[i + 1] + "滑杆");
            slider.setMin(minimum[i]);
            slider.setMax(maximum[i]);
            slider.setKeyProgressIncrement(1);
            slider.setSplitTrack(false);
            slider.setPadding(dp(7), 0, dp(7), 0);
            slider.setProgressDrawable(getDrawable(R.drawable.settings_slider_track));
            slider.setProgress(values[i]);

            EditText input = new EditText(MainActivity.this);
            inputs[i] = input;
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            input.setSingleLine(true);
            input.setTextSize(16);
            input.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            input.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            input.setPadding(0, 0, 0, 0);
            input.setBackground(null);
            input.setMinWidth(0);
            input.setMinimumWidth(0);
            input.setSelectAllOnFocus(true);
            input.setContentDescription(names[i + 1] + "精确输入");
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            NumberSync binding = new NumberSync(slider, input);
            input.addTextChangedListener(binding);
            slider.setOnSeekBarChangeListener(binding);
            input.setText(raw);

            TextView unit = text(units[i], 11, palette.muted, true);
            unit.setGravity(Gravity.START);
            LinearLayout box = horizontal();
            box.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            box.setPadding(dp(3), dp(4), dp(3), dp(4));
            int digits = Math.max(dp(32), (int)Math.ceil(input.getPaint().measureText("888")) + dp(3));
            int suffix = Math.max(dp(23), (int)Math.ceil(unit.getPaint().measureText("分钟")));
            box.addView(input, new LinearLayout.LayoutParams(digits, WRAP));
            LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(suffix, WRAP);
            up.setMarginStart(dp(3));
            box.addView(unit, up);
            box.setOnClickListener(v -> {
                input.requestFocus();
                getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            });
            box.setFocusable(false);
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

            LinearLayout value = horizontal();
            value.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            value.setBaselineAligned(false);
            value.addView(slider, new LinearLayout.LayoutParams(dp(wide ? 110 : 124), dp(48)));
            LinearLayout.LayoutParams boxParams = new LinearLayout.LayoutParams(WRAP, WRAP);
            boxParams.setMarginStart(dp(5));
            value.addView(box, boxParams);

            colorUpdates.add(() -> {
                input.setTextColor(palette.accent);
                input.setHighlightColor((palette.accent & 0x00ffffff) | 0x40000000);
                unit.setTextColor(palette.muted);
                box.setBackground(outline(palette.background, input.hasFocus() ? palette.accent : palette.line, 7));
                slider.setProgressTintList(ColorStateList.valueOf(palette.accent));
                slider.setProgressBackgroundTintList(ColorStateList.valueOf(palette.quietLine));
                GradientDrawable thumb = outline(palette.accent, palette.line, 5);
                thumb.setSize(dp(13), dp(19));
                slider.setThumbTintList(null);
                slider.setThumb(thumb);
            });
            input.setOnFocusChangeListener((v, focused) ->
                    box.setBackground(outline(palette.background, focused ? palette.accent : palette.line, 7)));
            return value;
        }

        private final class NumberSync implements android.text.TextWatcher, android.widget.SeekBar.OnSeekBarChangeListener {
            private final android.widget.SeekBar slider;
            private final EditText input;
            private boolean updatingFromText;

            NumberSync(android.widget.SeekBar slider, EditText input) {
                this.slider = slider;
                this.input = input;
            }

            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (text.length() == 0) return;
                try {
                    int n = Integer.parseInt(text.toString());
                    if (n >= slider.getMin() && n <= slider.getMax() && n != slider.getProgress()) {
                        updatingFromText = true;
                        slider.setProgress(n);
                    }
                } catch (NumberFormatException ignored) {
                    // Keep incomplete or out-of-range input editable until Save validates it.
                } finally {
                    updatingFromText = false;
                }
            }

            @Override public void onProgressChanged(android.widget.SeekBar bar, int value, boolean fromUser) {
                if (updatingFromText) return;
                input.setText(Integer.toString(value));
                input.setSelection(input.length());
            }

            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void afterTextChanged(android.text.Editable s) {}
            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {}
        }

        private void openTimePicker(Button time, int field, Bundle saved) {
            cancelHelpReturn();
            markInitialHelpButton(null);
            pickerField = field;
            int initial = field == 9 ? regularStart : wake;
            picker = new TimePickerDialog(MainActivity.this, (view, hour, minute) -> {
                int selected = hour * 60 + minute;
                if (field == 9) regularStart = selected;
                else wake = selected;
                time.setText(timeOfDay(selected));
                time.setContentDescription(names[field] + "  " + timeOfDay(selected));
            }, initial / 60, initial % 60, true);
            picker.setOnDismissListener(ignored -> picker = null);
            if (saved != null) picker.onRestoreInstanceState(saved);
            if (!picker.isShowing()) picker.show();
        }

        private Bundle saveDraft() {
            Bundle draft = noteReturn == null ? capturePosition() : new Bundle(noteReturn);
            draft.putInt("wake", wake);
            draft.putBoolean("regularEnabled", regularEnabled);
            draft.putInt("regularStart", regularStart);
            draft.putInt("reconnect", reconnect);
            draft.putInt("pickerField", pickerField);
            String[] raw = new String[inputs.length];
            for (int i = 0; i < inputs.length; i++) raw[i] = inputs[i].getText().toString();
            draft.putStringArray("rawValues", raw);
            draft.putInt("note", noteIndex);
            ScrollView reader = noteScroller();
            if (reader != null) draft.putInt("noteScroll", reader.getScrollY());
            if (picker != null && picker.isShowing()) draft.putBundle("picker", picker.onSaveInstanceState());
            return draft;
        }

        private Bundle capturePosition() {
            Bundle result = new Bundle();
            int y = scroll.getScrollY();
            result.putInt("scrollY", y);
            // Rows can wrap differently when the fold changes. Keep the top visible
            // row and its offset instead of relying on the old window height.
            for (int i = 0; i < helpButtons.length; i++) {
                View row = rows[i];
                int top = rowTop(row);
                if (top + row.getHeight() > y && top <= y) {
                    result.putInt("row", i);
                    result.putInt("offset", y - top);
                    break;
                }
            }
            View focused = dialog.getCurrentFocus();
            for (int i = 0; i < inputs.length; i++) {
                if (inputs[i] == focused) {
                    result.putInt("editor", i);
                    result.putInt("start", inputs[i].getSelectionStart());
                    result.putInt("end", inputs[i].getSelectionEnd());
                    break;
                }
            }
            return result;
        }

        private int rowTop(View row) {
            android.graphics.Rect bounds = new android.graphics.Rect();
            row.getDrawingRect(bounds);
            fields.offsetDescendantRectToMyCoords(row, bounds);
            return bounds.top;
        }

        private void restorePosition(Bundle position, Button returnButton) {
            if (!dialog.isShowing()) return;
            int generation = returnGeneration;
            int editor = position.getInt("editor", -1);
            if (editor >= 0 && editor < inputs.length) {
                EditText input = inputs[editor];
                input.requestFocus();
                int start = position.getInt("start", -1), end = position.getInt("end", -1);
                if (start >= 0 && end >= 0) {
                    input.setSelection(Math.min(start, input.length()), Math.min(end, input.length()));
                }
            } else if (returnButton != null) {
                returnButton.requestFocusFromTouch();
            }
            afterLayout(scroll, () -> {
                if (!dialog.isShowing() || (returnButton != null && generation != returnGeneration)) return;
                int row = position.getInt("row", -1);
                int y = position.getInt("scrollY");
                if (row >= 0 && row < helpButtons.length) {
                    View anchor = rows[row];
                    y = rowTop(anchor) + Math.min(position.getInt("offset"), anchor.getHeight() - 1);
                }
                scroll.scrollTo(0, y);
                android.view.accessibility.AccessibilityManager manager =
                        getSystemService(android.view.accessibility.AccessibilityManager.class);
                if (returnButton != null && manager != null && manager.isTouchExplorationEnabled()) {
                    focusReturn = new HelpFocusReturn(returnButton);
                    focusReturn.awaitWindow();
                }
            });
        }

        private void cancelHelpReturn() {
            returnGeneration++;
            if (focusReturn != null) focusReturn.cancel();
        }

        private final class HelpFocusReturn implements android.view.ViewTreeObserver.OnWindowFocusChangeListener, Runnable {
            private final Button target;
            private final android.view.ViewTreeObserver observer = scroll.getViewTreeObserver();

            HelpFocusReturn(Button target) { this.target = target; }

            void awaitWindow() {
                observer.addOnWindowFocusChangeListener(this);
                onWindowFocusChanged(scroll.hasWindowFocus());
            }

            @Override public void onWindowFocusChanged(boolean gained) {
                if (focusReturn != this) return;
                scroll.removeCallbacks(this);
                if (gained) scroll.postOnAnimation(this);
            }

            @Override public void run() {
                if (focusReturn != this || !scroll.hasWindowFocus()) return;
                cancel();
                if (dialog.isShowing() && note == null && target.isShown() && !target.isAccessibilityFocused()) {
                    target.performAccessibilityAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
                }
            }

            void cancel() {
                if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(this);
                scroll.removeCallbacks(this);
                focusReturn = null;
            }
        }

        private void markInitialHelpButton(Button target) {
            if (Build.VERSION.SDK_INT < 34 || target == lastHelpButton) return;
            Button old = lastHelpButton;
            lastHelpButton = target;
            // Refresh the two nodes cached by the service without sending a focus event.
            int change = android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            if (old != null) old.sendAccessibilityEvent(change);
            if (target != null) target.sendAccessibilityEvent(change);
        }

        private void afterLayout(View target, Runnable action) {
            if (target.isLaidOut() && !target.isLayoutRequested()) {
                action.run();
            } else {
                target.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                         int oldL, int oldT, int oldR, int oldB) {
                        v.removeOnLayoutChangeListener(this);
                        v.post(action);
                    }
                });
            }
        }

        private void dismiss() {
            cancelHelpReturn();
            if (note != null) {
                note.setOnDismissListener(null);
                note.dismiss();
            }
            if (picker != null) picker.dismiss();
            dialog.dismiss();
        }

        private RadioGroup segmentGroup() {
            RadioGroup group = new RadioGroup(MainActivity.this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int width = getPaddingLeft() + getPaddingRight();
                    for (int i = 0; i < getChildCount(); i++) {
                        View item = getChildAt(i);
                        item.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
                        width += item.getMeasuredWidth();
                    }
                    setOrientation(MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED
                            && width > MeasureSpec.getSize(widthSpec) ? VERTICAL : HORIZONTAL);
                    super.onMeasure(widthSpec, heightSpec);
                }
            };
            group.setPadding(dp(2), dp(2), dp(2), dp(2));
            colorUpdates.add(() -> group.setBackground(shape(palette.raised, 8)));
            return group;
        }

        private RadioButton segment(RadioGroup group, String text, int dot) {
            RadioButton choice = new RadioButton(MainActivity.this);
            choice.setId(View.generateViewId());
            choice.setText(text);
            choice.setTextSize(13);
            choice.setSingleLine();
            choice.setGravity(Gravity.CENTER);
            choice.setButtonDrawable(null);
            choice.setMinHeight(dp(31));
            choice.setMinWidth(0);
            choice.setPadding(dp(7), dp(3), dp(7), dp(3));
            choice.setCompoundDrawablePadding(dp(4));
            group.addView(choice, new RadioGroup.LayoutParams(WRAP, WRAP));
            colorUpdates.add(() -> {
                boolean checked = choice.isChecked();
                choice.setTextColor(checked ? palette.accent : palette.muted);
                choice.setTypeface(Typeface.create(checked ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
                choice.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22496674),
                        checked ? outline(palette.card, palette.line, 6) : shape(Color.TRANSPARENT, 6), null));
                GradientDrawable swatch = dot == 0 ? null : shape(dot, 3);
                if (swatch != null) swatch.setBounds(0, 0, dp(9), dp(9));
                Drawable tick = checked ? getDrawable(R.drawable.ic_settings_tick).mutate() : null;
                if (tick != null) {
                    tick.setTint(palette.accent);
                    tick.setBounds(0, 0, dp(11), dp(11));
                }
                choice.setCompoundDrawablesRelative(swatch, null, tick, null);
            });
            return choice;
        }

        private View reconnectControl() {
            RadioGroup group = segmentGroup();
            RadioButton one = segment(group, "1 分钟", 0);
            RadioButton three = segment(group, "3 分钟", 0);
            if (reconnect == 1 || reconnect == 3) group.check(reconnect == 1 ? one.getId() : three.getId());
            LinearLayout stack = vertical();
            stack.setGravity(Gravity.END);
            TextView legacy = text("原值 " + reconnect + " 分钟", 12, palette.muted, false);
            legacy.setVisibility(reconnect == 1 || reconnect == 3 ? View.GONE : View.VISIBLE);
            stack.addView(legacy, new LinearLayout.LayoutParams(WRAP, WRAP));
            stack.addView(group, new LinearLayout.LayoutParams(WRAP, WRAP));
            colorUpdates.add(() -> legacy.setTextColor(palette.muted));
            group.setOnCheckedChangeListener((g, id) -> {
                reconnect = id == one.getId() ? 1 : 3;
                legacy.setVisibility(View.GONE);
                updateColors();
            });
            return stack;
        }

        private RadioGroup paletteControl() {
            RadioGroup group = segmentGroup();
            RadioButton light = segment(group, "浅色雾蓝灰", NapPalette.MIST.accent);
            RadioButton wine = segment(group, "深酒红", NapPalette.BURGUNDY.accent);
            group.check("burgundy".equals(appearance()) ? wine.getId() : light.getId());
            group.setOnCheckedChangeListener((g, id) -> {
                setAppearance(id == wine.getId() ? "burgundy" : "light");
                updateColors();
            });
            return group;
        }

        private void addField(LinearLayout group, int index, View value) {
            String name = names[index];
            TextView label = text(name, 14, palette.text, true);
            if (value.getId() == View.NO_ID) value.setId(View.generateViewId());
            // Complex controls provide more specific descriptions on their individual children.
            if (value instanceof Button) label.setLabelFor(value.getId());
            Button info = button("ⓘ", Tone.PLAIN);
            info.setTextSize(14);
            info.setIncludeFontPadding(false);
            info.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            info.setPadding(dp(6), 0, 0, 0);
            info.setContentDescription("查看" + name + "说明");
            helpButtons[index] = info;
            if (Build.VERSION.SDK_INT >= 34) {
                info.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override public void onInitializeAccessibilityNodeInfo(View host,
                            android.view.accessibility.AccessibilityNodeInfo node) {
                        super.onInitializeAccessibilityNodeInfo(host, node);
                        if (Build.VERSION.SDK_INT >= 34) node.setRequestInitialAccessibilityFocus(host == lastHelpButton);
                    }
                });
            }
            info.setOnClickListener(v -> showNote(index, capturePosition(), 0));
            LinearLayout heading = horizontal();
            heading.setBaselineAligned(false);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(label, new LinearLayout.LayoutParams(WRAP, WRAP));
            heading.addView(info, new LinearLayout.LayoutParams(dp(48), dp(48)));

            // Keep the aligned value column on Fold. Allow rows to grow vertically on
            // narrower screens and with enlarged text, including when the IME is open.
            LinearLayout row = new LinearLayout(MainActivity.this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    int available = MeasureSpec.getSize(widthSpec);
                    int labelLimit = Math.max(1, available - dp(48));
                    if (label.getMaxWidth() != labelLimit) label.setMaxWidth(labelLimit);
                    value.measure(MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    boolean stacked = Math.ceil(label.getPaint().measureText(name)) + dp(48)
                            + value.getMeasuredWidth() > available;
                    int direction = stacked ? VERTICAL : HORIZONTAL;
                    if (getOrientation() != direction) {
                        setOrientation(direction);
                        heading.setLayoutParams(new LayoutParams(stacked ? MATCH : 0, WRAP, stacked ? 0 : 1));
                        LayoutParams params = new LayoutParams(WRAP, WRAP);
                        params.gravity = stacked ? Gravity.END : Gravity.CENTER_VERTICAL;
                        params.bottomMargin = stacked ? dp(5) : 0;
                        value.setLayoutParams(params);
                    }
                    super.onMeasure(widthSpec, heightSpec);
                }
            };
            rows[index] = row;
            row.setBaselineAligned(false);
            row.setMinimumHeight(dp(wide ? 57 : 48));
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(heading, new LinearLayout.LayoutParams(0, WRAP, 1));
            row.addView(value, new LinearLayout.LayoutParams(WRAP, WRAP));
            add(group, row, 0);
            colorUpdates.add(() -> {
                label.setTextColor(palette.text);
                applyTone(info, Tone.PLAIN);
            });
        }

        private void showNote(int index, Bundle position, int readerY) {
            cancelHelpReturn();
            int generation = returnGeneration;
            markInitialHelpButton(helpButtons[index]);
            noteIndex = index;
            noteReturn = position;
            note = new AlertDialog.Builder(MainActivity.this)
                    .setTitle(names[index]).setMessage(notes[index]).setPositiveButton("关闭", null).create();
            note.setOnDismissListener(ignored -> {
                if (generation != returnGeneration) return;
                noteIndex = -1;
                noteReturn = null;
                note = null;
                scroll.post(() -> {
                    if (generation == returnGeneration) restorePosition(position, helpButtons[index]);
                });
            });
            note.show();
            tintSettingsDialog(note, null);
            TextView body = note.findViewById(android.R.id.message);
            if (body != null) {
                body.setTextSize(17);
                body.setLineSpacing(dp(2), 1f);
            }
            ScrollView reader = noteScroller();
            if (reader != null && readerY > 0) afterLayout(reader, () -> reader.scrollTo(0, readerY));
        }

        private ScrollView noteScroller() {
            if (note == null) return null;
            View child = note.findViewById(android.R.id.message);
            while (child != null) {
                if (child instanceof ScrollView) return (ScrollView) child;
                child = child.getParent() instanceof View ? (View) child.getParent() : null;
            }
            return null;
        }

        private void updateColors() {
            for (Runnable update : colorUpdates) update.run();
            pageBackground.setColor(palette.background);
        }

        private void tintSettingsDialog(AlertDialog window, View customContent) {
            View decor = window.getWindow().getDecorView();
            window.getWindow().setBackgroundDrawable(new InsetDrawable(shape(palette.card, 14), dp(4)));
            tintDialogText(decor, customContent);
        }

        private void tintDialogText(View view, View customContent) {
            if (view == customContent) return;
            if (view instanceof TextView) {
                ((TextView)view).setTextColor(view instanceof Button ? palette.accent : palette.text);
            } else if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup)view;
                for (int i = 0; i < group.getChildCount(); i++) tintDialogText(group.getChildAt(i), customContent);
            }
        }

        private void save() {
            for (int i = 0; i < inputs.length; i++) {
                try {
                    int value = Integer.parseInt(inputs[i].getText().toString().trim());
                    if (value < minimum[i] || value > maximum[i]) {
                        throw new NumberFormatException();
                    }
                    values[i] = value;
                } catch (NumberFormatException error) {
                    inputs[i].requestFocus();
                    inputs[i].setError("请输入 " + minimum[i] + "–" + maximum[i] + " 之间的整数");
                    return;
                }
            }
            try {
                store.setSettings(new NapSettings(wake, values[0], values[1], values[2],
                        values[3], values[4], reconnect, regularEnabled, regularStart));
                PlaybackService.settingsChanged(MainActivity.this);
                dialog.dismiss();
                render();
            } catch (java.io.UncheckedIOException error) {
                showMessage("设置未能保存，请检查手机剩余空间后再试。");
            }
        }
    }

    private void chooseImport() {
        boolean replacing = store.snapshot().book != null;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(replacing ? "更换有声书" : "导入音频")
                .setItems(new String[]{
                        replacing ? "选择文件夹 · 新书从头开始" : "选择音频文件夹",
                        replacing ? "选择音频文件 · 新书从头开始" : "选择音频文件"
                }, (ignored, option) -> {
                    boolean folder = option == 0;
                    if (replacing) {
                        new AlertDialog.Builder(this)
                                .setTitle("更换这本书？")
                                .setMessage("原音频和旧的收听记录会保留；新书的播放进度从头开始。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("继续", (confirmation, button) -> launchImport(folder))
                                .show();
                    } else launchImport(folder);
                })
                .setNegativeButton("取消", null);
        dialog.show();
    }

    private void launchImport(boolean folder) {
        if (Jobs.importing || Jobs.exporting) return;
        PlaybackService.Snapshot state = PlaybackService.snapshot(this);
        if (state.playing || state.starting) return;
        Intent picker = new Intent(folder ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (!folder) {
            picker.addCategory(Intent.CATEGORY_OPENABLE);
            picker.setType("*/*");
            picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/octet-stream"});
            picker.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(picker, folder ? PICK_FOLDER : PICK_FILES);
        } catch (android.content.ActivityNotFoundException absent) {
            showMessage("这个设备没有可用的文件选择器。");
        }
    }

    private void chooseExport() {
        if (Jobs.exporting || Jobs.importing) return;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("application/json");
        picker.putExtra(Intent.EXTRA_TITLE, "午睡听书-收听记录.json");
        picker.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            startActivityForResult(picker, SAVE_HISTORY);
        } catch (android.content.ActivityNotFoundException absent) {
            showMessage("这个设备没有可用的文件选择器。");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == SAVE_HISTORY) {
            Uri destination = data.getData();
            if (destination != null && !Jobs.importing && !Jobs.exporting) {
                Jobs.exportHistory(getApplicationContext(), store, destination);
            }
            return;
        }
        if (requestCode != PICK_FOLDER && requestCode != PICK_FILES) return;
        if (Jobs.importing || Jobs.exporting) return;
        PlaybackService.Snapshot state = PlaybackService.snapshot(this);
        if (state.playing || state.starting) {
            showMessage("请先结束本次收听，再重新选择音频。");
            return;
        }
        if (requestCode == PICK_FOLDER) {
            Uri folder = data.getData();
            if (folder != null) Jobs.importAudio(getApplicationContext(), store, folder, null);
            return;
        }
        LinkedHashSet<Uri> uris = new LinkedHashSet<>();
        if (data.getData() != null) uris.add(data.getData());
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int index = 0; index < clip.getItemCount(); index++) {
                Uri uri = clip.getItemAt(index).getUri();
                if (uri != null) uris.add(uri);
            }
        }
        if (!uris.isEmpty()) Jobs.importAudio(getApplicationContext(), store, null, new ArrayList<>(uris));
    }

    private void showMessage(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    /** Jobs outlive activity recreation; status and subscribers are confined to the main thread. */
    private static final class Jobs {
        private static final Handler main = new Handler(Looper.getMainLooper());
        private static final ExecutorService worker = Executors.newSingleThreadExecutor();
        private static final List<Runnable> listeners = new ArrayList<>();
        private static boolean importing, exporting;
        private static String issue;

        private static void importAudio(android.content.Context context, LibraryStore store,
                                        Uri folder, List<Uri> files) {
            importing = true;
            issue = null;
            publish();
            worker.execute(() -> {
                String failure = null;
                try {
                    if (folder != null) store.importFolder(folder);
                    else store.importFiles(files);
                } catch (java.io.IOException | SecurityException error) {
                    failure = readableError(error, "音频导入失败。请确认文件可读取，或换一个文件夹后再试。");
                }
                String completedError = failure;
                main.post(() -> {
                    importing = false;
                    issue = completedError;
                    if (completedError == null) {
                        PlaybackService.importedBookChanged(context);
                        Toast.makeText(context, "音频已导入", Toast.LENGTH_SHORT).show();
                    }
                    publish();
                });
            });
        }

        private static void exportHistory(android.content.Context context, LibraryStore store, Uri output) {
            exporting = true;
            issue = null;
            publish();
            worker.execute(() -> {
                String failure = null;
                try {
                    store.exportHistory(output);
                } catch (java.io.IOException | SecurityException error) {
                    failure = readableError(error, "未能导出，请选择一个可以写入的文件夹。");
                }
                String completedError = failure;
                main.post(() -> {
                    exporting = false;
                    issue = completedError;
                    if (completedError == null) {
                        Toast.makeText(context, "收听记录和进度已保存", Toast.LENGTH_SHORT).show();
                    }
                    publish();
                });
            });
        }

        private static String readableError(Exception exception, String fallback) {
            String message = exception.getMessage();
            if (message != null) {
                for (int i = 0; i < message.length(); i++) {
                    if (Character.UnicodeScript.of(message.charAt(i)) == Character.UnicodeScript.HAN) return message;
                }
            }
            return fallback;
        }

        private static void publish() {
            for (Runnable listener : new ArrayList<>(listeners)) listener.run();
        }
    }

    private enum Tone { PRIMARY, SECONDARY, PLAIN }

    private Button button(String title, Tone tone) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setLetterSpacing(0);
        button.setTextSize(14);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(13), dp(7), dp(13), dp(7));
        button.setGravity(Gravity.CENTER);
        button.setStateListAnimator(null);
        applyTone(button, tone);
        return button;
    }

    private void applyTone(Button button, Tone tone) {
        boolean primary = tone == Tone.PRIMARY;
        int fill = primary ? palette.accent : tone == Tone.PLAIN ? Color.TRANSPARENT : palette.raised;
        int[][] states = {{-android.R.attr.state_enabled}, {}};
        button.setTextColor(new ColorStateList(states,
                new int[]{palette.muted, primary ? palette.onAccent : palette.accent}));
        GradientDrawable normal = shape(fill, 9);
        GradientDrawable focused = shape(fill, 9);
        focused.setStroke(dp(2), palette.focus);
        android.graphics.drawable.StateListDrawable surface = new android.graphics.drawable.StateListDrawable();
        surface.addState(states[0], shape(tone == Tone.PLAIN ? Color.TRANSPARENT : palette.raised, 9));
        surface.addState(new int[]{android.R.attr.state_focused}, focused);
        surface.addState(states[1], normal);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x28FFFFFF : (0x22000000 | (palette.accent & 0x00FFFFFF))),
                surface, shape(Color.WHITE, 9)));
    }

    private GradientDrawable shape(int color, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    private String installedVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException impossible) {
            return "";
        }
    }

    private TextView text(String value, int size, int color, boolean medium) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return text;
    }

    private void heading(TextView text) {
        text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
    }

    private View divider() {
        View line = new View(this);
        line.setBackgroundColor(palette.line);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return line;
    }

    private ScrollView makeScroll() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        return scroll;
    }

    private LinearLayout makeColumn(ScrollView scroll, int maxWidthDp) {
        LinearLayout column = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = Math.min(MeasureSpec.getSize(widthSpec), dp(maxWidthDp));
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
            }
        };
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(20), dp(16), dp(20), dp(28));
        scroll.addView(column, new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        return column;
    }

    private LinearLayout card() {
        LinearLayout card = vertical();
        GradientDrawable surface = shape(palette.card, 12);
        surface.setStroke(dp(1), palette.line);
        card.setBackground(surface);
        card.setPadding(dp(20), dp(20), dp(20), dp(20));
        return card;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private void add(LinearLayout layout, View view, int topDp) {
        add(layout, view, topDp, WRAP);
    }

    private void add(LinearLayout layout, View view, int topDp, int heightPx) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, heightPx);
        params.topMargin = dp(topDp);
        layout.addView(view, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static void visibility(View view, boolean visible) {
        int desired = visible ? View.VISIBLE : View.GONE;
        if (view.getVisibility() != desired) view.setVisibility(desired);
    }

    private static void setText(TextView view, String text) {
        if (!view.getText().toString().equals(text)) view.setText(text);
    }

    private static String timestamp(long millis) {
        return formatSeconds(Math.max(0, millis) / 1000);
    }

    private static String countdownText(long millis) {
        long nonnegative = Math.max(0, millis);
        return formatSeconds(nonnegative / 1000 + (nonnegative % 1000 == 0 ? 0 : 1));
    }

    private static String formatSeconds(long seconds) {
        long hour = seconds / 3600;
        long minute = seconds / 60 % 60;
        long second = seconds % 60;
        return hour > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", hour, minute, second)
                : String.format(Locale.ROOT, "%d:%02d", minute, second);
    }
}
