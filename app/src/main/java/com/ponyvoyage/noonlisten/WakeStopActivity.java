package com.ponyvoyage.noonlisten;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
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
        boolean wide = getResources().getConfiguration().screenWidthDp >= 668;
        int ink = 0xff243944;
        int secondary = 0xff4b6067;
        int horizontalMargin = dp(20);
        LinearLayout page = column();
        page.setGravity(Gravity.CENTER_HORIZONTAL);
        page.setBackground(new MorningLight(getDrawable(R.drawable.noon_folio_mist), wide));
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                view.setPadding(safe.left + horizontalMargin, safe.top, safe.right + horizontalMargin,
                        safe.bottom + dp(wide ? 54 : 52));
            } else {
                view.setPadding(horizontalMargin, 0, horizontalMargin, dp(wide ? 54 : 52));
            }
            return insets;
        });
        addSpace(page, wide ? 1 : 1.25f);
        LinearLayout center = column();
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_settings_clock);
        icon.setColorFilter(0xff345462);
        icon.setPadding(dp(12), dp(12), dp(12), dp(12));
        icon.setBackground(surface(0xffe0ebeb, 26));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        center.addView(icon, dp(48), dp(48));
        String time = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
                .format(Instant.ofEpochMilli(alarmAt).atZone(ZoneId.systemDefault()));
        TextView clock = text(time, 76, ink);
        clock.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        add(center, clock, 5);
        add(center, text("到起床时间了", 22, secondary), 12);
        page.addView(center, MATCH, WRAP);
        addSpace(page, wide ? 1.5f : 1.75f);

        Button stop = new Button(this);
        String stopLabel = "停止振动";
        android.text.SpannableString caption = new android.text.SpannableString("■   " + stopLabel);
        caption.setSpan(new android.text.style.RelativeSizeSpan(.58f), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        stop.setText(caption);
        stop.setContentDescription(stopLabel);
        stop.setTextSize(21);
        stop.setTextColor(0xfff7faf8);
        stop.setAllCaps(false);
        stop.setMinHeight(dp(getResources().getConfiguration().screenHeightDp >= 500 ? 102 : 64));
        stop.setPadding(dp(16), dp(8), dp(16), dp(8));
        stop.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                surface(0xff315260, 23), null));
        stop.setStateListAnimator(null);
        int screenWidth = getResources().getConfiguration().screenWidthDp;
        page.addView(stop, wide ? dp(Math.round(screenWidth * .685f)) : MATCH, WRAP);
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
            getWindow().setStatusBarColor(0xffe5eeee);
            getWindow().setNavigationBarColor(0xffe8efeb);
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

    private static final class MorningLight extends Drawable {
        private final Drawable folio;
        private final boolean wide;
        private final Paint paper = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fade = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Shader horizontalFade, verticalFade;
        private final Rect art = new Rect();

        MorningLight(Drawable folio, boolean wide) {
            this.folio = folio;
            this.wide = wide;
            fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        @Override protected void onBoundsChange(Rect bounds) {
            int width = bounds.width(), height = bounds.height();
            if (width == 0 || height == 0) return;
            paper.setShader(new LinearGradient(0, bounds.top, 0, bounds.bottom,
                    new int[]{0xffe5eeee, 0xfff5f4eb, 0xffe8efeb},
                    new float[]{0, .60f, 1}, Shader.TileMode.CLAMP));
            int left = bounds.left + Math.round(width * (wide ? .43f : .20f));
            int top = bounds.top + Math.round(height * .04f);
            int bottom = bounds.top + Math.round(height * (wide ? .60f : .57f));
            art.set(left, top, bounds.right, bottom);
            int artWidth = art.width(), artHeight = art.height();
            int cropWidth = Math.max(artWidth, Math.round((float) artHeight * folio.getIntrinsicWidth()
                    / folio.getIntrinsicHeight()));
            int cropHeight = Math.max(artHeight, Math.round((float) artWidth * folio.getIntrinsicHeight()
                    / folio.getIntrinsicWidth()));
            folio.setBounds(art.right - cropWidth, art.top, art.right, art.top + cropHeight);
            horizontalFade = new LinearGradient(left, 0, left + artWidth * .66f, 0,
                    0x00ffffff, 0xd8ffffff, Shader.TileMode.CLAMP);
            verticalFade = new LinearGradient(0, top, 0, bottom,
                    new int[]{0x00ffffff, 0xf4ffffff, 0xf4ffffff, 0x00ffffff},
                    new float[]{0, .26f, .59f, 1}, Shader.TileMode.CLAMP);
        }

        @Override public void draw(Canvas canvas) {
            canvas.drawRect(getBounds(), paper);
            if (art.isEmpty()) return;
            int layer = canvas.saveLayer(art.left, art.top, art.right, art.bottom, null);
            canvas.clipRect(art);
            folio.draw(canvas);
            fade.setShader(horizontalFade);
            canvas.drawRect(art, fade);
            fade.setShader(verticalFade);
            canvas.drawRect(art, fade);
            canvas.restoreToCount(layer);
        }

        @Override public void setAlpha(int alpha) { paper.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter filter) { paper.setColorFilter(filter); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
