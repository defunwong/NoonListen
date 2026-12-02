package com.ponyvoyage.noonlisten;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The two listening selectors share a rounded surface and permanently reachable actions. */
final class ListeningDialog extends AlertDialog {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private final Activity host;
    private final NapPalette palette;
    private final String title;
    private final View body;
    private final int maxWidth;
    private Button positive, negative;

    ListeningDialog(Activity host, NapPalette palette, String title, View body, int maxWidth) {
        super(host);
        this.host = host;
        this.palette = palette;
        this.title = title;
        this.body = body;
        this.maxWidth = maxWidth;
        setCanceledOnTouchOutside(true);
        setTitle(title);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        int pad = dp(24);
        LinearLayout surface = new LinearLayout(host);
        surface.setOrientation(LinearLayout.VERTICAL);
        surface.setPadding(pad, pad, pad, pad);
        surface.setFocusableInTouchMode(true);
        surface.setBackground(shape(palette.card, dp(24), palette.line));
        surface.setClipToOutline(true);
        TextView heading = new TextView(host);
        heading.setText(title);
        heading.setTextSize(22);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setTextColor(palette.text);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        surface.addView(heading, MATCH, WRAP);
        ScrollView viewport = new ScrollView(host);
        viewport.setVerticalScrollBarEnabled(false);
        viewport.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        viewport.addView(body);
        LinearLayout.LayoutParams area = new LinearLayout.LayoutParams(MATCH, WRAP, 1);
        area.topMargin = dp(18);
        surface.addView(viewport, area);
        View line = new View(host);
        line.setBackgroundColor(palette.line);
        LinearLayout.LayoutParams rule = new LinearLayout.LayoutParams(MATCH, dp(1));
        rule.topMargin = dp(18);
        surface.addView(line, rule);
        LinearLayout actions = new LinearLayout(host);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(14), 0, 0);
        negative = action("取消", false);
        negative.setId(android.R.id.button2);
        negative.setOnClickListener(v -> cancel());
        actions.addView(negative, WRAP, WRAP);
        positive = action("确定", true);
        positive.setId(android.R.id.button1);
        LinearLayout.LayoutParams confirm = new LinearLayout.LayoutParams(WRAP, WRAP);
        confirm.setMarginStart(dp(8));
        actions.addView(positive, confirm);
        surface.addView(actions, MATCH, WRAP);
        setContentView(surface);
        Window window = getWindow();
        window.setBackgroundDrawable(shape(palette.card, dp(24), 0));
        window.getDecorView().setPadding(0, 0, 0, 0);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        // AlertController initially installs an empty panel; enable the keyboard for our editable body.
        window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
        window.setDimAmount(.34f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        int width = Math.min(dp(maxWidth), dp(host.getResources().getConfiguration().screenWidthDp) - dp(24));
        window.setLayout(width, WRAP);
        window.setElevation(dp(16));
    }

    @Override public Button getButton(int which) {
        if (which == BUTTON_POSITIVE) return positive;
        if (which == BUTTON_NEGATIVE) return negative;
        return super.getButton(which);
    }

    private Button action(String label, boolean primary) {
        Button b = new Button(host);
        b.setText(label);
        b.setTextSize(16);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setAllCaps(false);
        b.setMinWidth(dp(78));
        b.setMinHeight(dp(48));
        b.setPadding(dp(15), dp(5), dp(15), dp(5));
        b.setTextColor(primary ? palette.onAccent : palette.muted);
        b.setStateListAnimator(null);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x25496674),
                shape(primary ? palette.accent : Color.TRANSPARENT, dp(12), 0), null));
        return b;
    }

    static GradientDrawable shape(int color, int radiusPx, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        if (strokeColor != 0) d.setStroke(1, strokeColor);
        return d;
    }

    private int dp(int value) { return Math.round(value * host.getResources().getDisplayMetrics().density); }
}
