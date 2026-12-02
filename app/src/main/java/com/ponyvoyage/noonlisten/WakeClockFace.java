package com.ponyvoyage.noonlisten;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import java.util.Locale;

/** A 24-hour dial with independently accessible marks and one-minute touch precision. */
final class WakeClockFace extends ViewGroup {
    interface Listener { void choose(int value, boolean finished); }
    private final NapPalette colors;
    private final Listener listener;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean minutes;
    private int selected;

    WakeClockFace(Context context, NapPalette colors, Listener listener) {
        super(context);
        this.colors = colors;
        this.listener = listener;
        setWillNotDraw(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void display(boolean minuteFace, int value) {
        if (getChildCount() > 0 && minuteFace == minutes && selected == value) return;
        if (getChildCount() == 0 || minuteFace != minutes) {
            minutes = minuteFace;
            removeAllViews();
            int count = minutes ? 12 : 24;
            for (int i = 0; i < count; i++) {
                final int choice = markValue(i);
                Button mark = new Button(getContext());
                mark.setAllCaps(false);
                mark.setPadding(0, 0, 0, 0);
                mark.setMinimumWidth(0);
                mark.setMinimumHeight(0);
                mark.setMinWidth(0);
                mark.setMinHeight(0);
                mark.setStateListAnimator(null);
                mark.setBackground(null);
                mark.setGravity(Gravity.CENTER);
                mark.setIncludeFontPadding(false);
                mark.setTextSize(TypedValue.COMPLEX_UNIT_DIP, i < 12 ? 16 : 13);
                mark.setTypeface(Typeface.DEFAULT, i < 12 ? Typeface.BOLD : Typeface.NORMAL);
                String label = minutes || choice == 0 ? String.format(Locale.ROOT, "%02d", choice) : Integer.toString(choice);
                mark.setText(label);
                mark.setContentDescription(label + (minutes ? " 分" : " 时"));
                mark.setOnClickListener(v -> listener.choose(choice, true));
                addView(mark);
            }
        }
        selected = value;
        for (int i = 0; i < getChildCount(); i++) {
            Button mark = (Button) getChildAt(i);
            boolean chosen = markValue(i) == value;
            mark.setSelected(chosen);
            mark.setTextColor(chosen ? colors.onAccent : i < 12 ? colors.text : colors.muted);
        }
        invalidate();
    }

    private int markValue(int i) {
        if (minutes) return 5 * i;
        if (i == 0) return 12;
        if (i == 12) return 0;
        return i;
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    private float radius() { return Math.min(getWidth(), getHeight()) / 2f - dp(1); }
    private float distance(boolean inner) { return radius() * (inner ? .52f : .765f); }
    private double angle(int tick, int divisions) { return 2 * Math.PI * tick / divisions; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = resolveSize(Math.round(dp(252)), widthSpec);
        int height = resolveSize(width, heightSpec);
        int side = Math.min(width, height);
        setMeasuredDimension(side, side);
        int markSize = Math.min(Math.round(dp(34)), Math.round(side * .15f));
        int markSpec = MeasureSpec.makeMeasureSpec(markSize, MeasureSpec.EXACTLY);
        for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(markSpec, markSpec);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        for (int i = 0; i < getChildCount(); i++) {
            View mark = getChildAt(i);
            float d = distance(i >= 12);
            double a = angle(i % 12, 12);
            int x = Math.round(getWidth()/2f + (float)Math.sin(a) * d - mark.getMeasuredWidth()/2f);
            int y = Math.round(getHeight()/2f - (float)Math.cos(a) * d - mark.getMeasuredHeight()/2f);
            mark.layout(x, y, x + mark.getMeasuredWidth(), y + mark.getMeasuredHeight());
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        float cx = getWidth()/2f, cy = getHeight()/2f, r = radius();
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(colors.raised);
        canvas.drawCircle(cx, cy, r, ink);
        ink.setColor(colors.line);
        ink.setStyle(Paint.Style.STROKE);
        ink.setStrokeWidth(dp(1));
        canvas.drawCircle(cx, cy, r, ink);
        ink.setColor(colors.quietLine);
        for (int i = 0; i < 60; i++) {
            double a = angle(i, 60);
            float x = (float)Math.sin(a), y = (float)-Math.cos(a);
            float rim = r - dp(9), length = dp(i % 5 == 0 ? 3 : 1.5f);
            canvas.drawLine(cx+x*rim, cy+y*rim, cx+x*(rim-length), cy+y*(rim-length), ink);
        }
        boolean inner = !minutes && (selected == 0 || selected > 12);
        double a = angle(minutes ? selected : selected % 12, minutes ? 60 : 12);
        float x = cx + (float)Math.sin(a) * distance(inner);
        float y = cy - (float)Math.cos(a) * distance(inner);
        ink.setColor(colors.accent);
        ink.setStrokeWidth(dp(4));
        canvas.drawLine(cx, cy, x, y, ink);
        ink.setStyle(Paint.Style.FILL);
        canvas.drawCircle(cx, cy, dp(4.5f), ink);
        if (!minutes && !inner) {
            ink.setColor(colors.raised);
            canvas.drawCircle(cx+(float)Math.sin(a)*distance(true), cy-(float)Math.cos(a)*distance(true), dp(9), ink);
            ink.setColor(colors.accent);
        }
        canvas.drawCircle(x, y, Math.min(dp(17), r * .14f), ink);
        if (minutes && selected % 5 != 0) {
            ink.setColor(colors.onAccent);
            canvas.drawCircle(x, y, dp(2.5f), ink);
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) { return true; }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
        if (action == MotionEvent.ACTION_CANCEL) {
            getParent().requestDisallowInterceptTouchEvent(false);
            return true;
        }
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP) return false;
        float x = event.getX() - getWidth()/2f, y = getHeight()/2f - event.getY();
        if (action == MotionEvent.ACTION_UP) getParent().requestDisallowInterceptTouchEvent(false);
        if (Math.hypot(x, y) < radius() * .25f) return true;
        double theta = Math.atan2(x, y);
        int divisions = minutes ? 60 : 12;
        int tick = Math.floorMod((int)Math.round(divisions * theta / (2 * Math.PI)), divisions);
        boolean inner = Math.hypot(x, y) < (distance(true) + distance(false))/2;
        int value = minutes ? tick : markValue(tick + (inner ? 12 : 0));
        if (action == MotionEvent.ACTION_UP) performClick();
        if (value != selected || action == MotionEvent.ACTION_UP) listener.choose(value, action == MotionEvent.ACTION_UP);
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
