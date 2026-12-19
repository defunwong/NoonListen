package com.ponyvoyage.noonlisten;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Shows only the active reminder, including over the keyguard when Android allows it. */
public final class WakeStopActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private long alarmAt;
    private final Runnable checkReminder = new Runnable() {
        @Override public void run() {
            if (!WakeAlarmService.isRinging(alarmAt)) finish();
            else getWindow().getDecorView().postDelayed(this, 500);
        }
    };

    static Intent intent(Context context, long at) {
        return new Intent(context, WakeStopActivity.class)
                .setData(Uri.parse("noonlisten://wake-screen/" + at))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        showReminder(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showReminder(intent);
    }

    private void showReminder(Intent intent) {
        Uri data = intent.getData();
        alarmAt = 0;
        if (data != null) {
            try { alarmAt = Long.parseLong(data.getLastPathSegment()); }
            catch (NumberFormatException ignored) { }
        }
        if (!WakeAlarmService.isRinging(alarmAt)) {
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        NapPalette palette = "burgundy".equals(getSharedPreferences("appearance", MODE_PRIVATE)
                .getString("palette", "light")) ? NapPalette.BURGUNDY : NapPalette.MIST;
        boolean wide = getResources().getConfiguration().screenWidthDp >= 668;
        LinearLayout page = column();
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setBackgroundColor(palette.background);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(safe.left + dp(24), safe.top, safe.right + dp(24), safe.bottom + dp(38));
            } else {
                view.setPadding(dp(24), 0, dp(24), dp(38));
            }
            return insets;
        });
        addSpace(page, wide ? 1 : 1.1f);
        LinearLayout center = column();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_settings_clock);
        icon.setColorFilter(palette.accent);
        icon.setPadding(dp(15), dp(15), dp(15), dp(15));
        icon.setBackground(surface(palette.raised, 28));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        center.addView(icon, dp(56), dp(56));
        String time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
                .format(Instant.ofEpochMilli(alarmAt).atZone(ZoneId.systemDefault()));
        TextView clock = text(time, 65, palette.text);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        add(center, clock, 14);
        add(center, text("到起床时间了", 21, palette.muted), 12);
        page.addView(center, MATCH, WRAP);
        addSpace(page, wide ? .85f : 1.2f);

        Button stop = new Button(this);
        stop.setText("停止振动");
        stop.setTextSize(21);
        stop.setTextColor(palette.onAccent);
        stop.setAllCaps(false);
        stop.setMinHeight(dp(64));
        stop.setPadding(dp(16), dp(8), dp(16), dp(8));
        stop.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                surface(palette.accent, 15), null));
        stop.setStateListAnimator(null);
        page.addView(stop, wide ? dp(390) : MATCH, WRAP);
        stop.setOnClickListener(v -> {
            if (WakeAlarmService.stopCurrent(alarmAt)) {
                startActivity(new Intent(this, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
            finish();
        });
        setContentView(page);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            int light = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(light, light);
        } else {
            getWindow().setStatusBarColor(palette.background);
            getWindow().setNavigationBarColor(palette.background);
        }
        page.requestApplyInsets();
    }

    @Override protected void onStart() {
        super.onStart();
        if (!isFinishing()) checkReminder.run();
    }

    @Override protected void onStop() {
        getWindow().getDecorView().removeCallbacks(checkReminder);
        super.onStop();
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void addSpace(LinearLayout column, float weight) {
        column.addView(new View(this), new LinearLayout.LayoutParams(MATCH, 0, weight));
    }

    private void add(LinearLayout column, View child, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
        params.topMargin = dp(margin);
        column.addView(child, params);
    }

    private TextView text(String value, int size, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        return label;
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
