package com.ponyvoyage.noonlisten;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.function.BiFunction;

/** A single draft, shared by the clock face and its accessible numeric alternative. */
final class WakeTimeEditor extends LinearLayout {
    private final NapPalette palette;
    private final BiFunction<Long, Long, String> dateLabel;
    private final TextView day, error;
    private final Button hourButton, minuteButton, inputToggle;
    private final EditText hourInput, minuteInput;
    private final WakeClockFace face;
    private boolean minuteFace, numeric, syncing;
    private long target;
    private int hour, minute;
    private String displayedDate;

    WakeTimeEditor(Context context, NapPalette palette, long existing, Bundle draft,
                   BiFunction<Long, Long, String> dateLabel) {
        super(context);
        this.palette = palette;
        this.dateLabel = dateLabel;
        long now = System.currentTimeMillis();
        long initial = existing > now ? existing : now + 30 * NapPlan.MINUTE;
        target = draft == null ? initial - Math.floorMod(initial, NapPlan.MINUTE) : draft.getLong("alarmAt");
        ZonedDateTime local = Instant.ofEpochMilli(target).atZone(ZoneId.systemDefault());
        hour = local.getHour();
        minute = local.getMinute();
        minuteFace = draft != null && draft.getBoolean("minuteFace");
        numeric = draft != null && draft.getBoolean("numeric");

        boolean wide = getResources().getConfiguration().screenWidthDp >= 668;
        boolean large = getResources().getConfiguration().fontScale > 1.4f;
        boolean split = wide && !large;
        setOrientation(VERTICAL);
        setFocusableInTouchMode(true);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(split ? HORIZONTAL : VERTICAL);
        body.setGravity(Gravity.CENTER);
        addView(body, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        LinearLayout summary = new LinearLayout(context);
        summary.setOrientation(VERTICAL);
        summary.setGravity(split ? Gravity.START | Gravity.CENTER_VERTICAL : Gravity.CENTER);
        body.addView(summary, split ? new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1)
                : new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        LinearLayout time = new LinearLayout(context);
        time.setGravity(Gravity.CENTER);
        day = text("", 16, true);
        day.setTextColor(palette.muted);
        day.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (split || large) summary.addView(day);
        else {
            day.setPadding(0, 0, dp(8), 0);
            time.addView(day);
        }
        summary.addView(time);
        int size = split ? 36 : large ? 24 : 30;
        hourButton = timePart("选择小时", size, false);
        minuteButton = timePart("选择分钟", size, true);
        hourInput = input("小时", size, EditorInfo.IME_ACTION_NEXT);
        minuteInput = input("分钟", size, EditorInfo.IME_ACTION_DONE);
        time.addView(hourButton);
        time.addView(hourInput);
        TextView colon = text(":", size, true);
        colon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        colon.setTextColor(palette.muted);
        time.addView(colon);
        time.addView(minuteButton);
        time.addView(minuteInput);
        inputToggle = new Button(context);
        inputToggle.setMinHeight(dp(48));
        inputToggle.setMinimumHeight(dp(48));
        inputToggle.setMinWidth(dp(48));
        inputToggle.setMinimumWidth(dp(48));
        inputToggle.setPadding(dp(4), 0, dp(4), 0);
        inputToggle.setTextColor(palette.accent);
        inputToggle.setTextSize(14);
        inputToggle.setStateListAnimator(null);
        inputToggle.setBackground(highlight(false));
        if (split || large) summary.addView(inputToggle);
        else time.addView(inputToggle);

        face = new WakeClockFace(context, palette, (value, finished) -> {
            if (minuteFace) minute = value;
            else hour = value;
            updateTarget();
            if (!minuteFace && finished) minuteFace = true;
            render();
        });
        int diameter = dp(split ? 228 : 252);
        LayoutParams dialSize = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dialSize.width = Math.min(diameter, dp(getResources().getConfiguration().screenWidthDp - 80));
        dialSize.height = dialSize.width;
        if (!split) dialSize.topMargin = dp(14);
        body.addView(face, dialSize);
        error = text("", 14, false);
        error.setTextColor(palette.accent);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setVisibility(GONE);
        addView(error);
        inputToggle.setOnClickListener(v -> toggleInput());
        setRaw(draft == null ? two(hour) : draft.getString("hourText", two(hour)),
                draft == null ? two(minute) : draft.getString("minuteText", two(minute)));
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (syncing || !numeric || !readInput(false)) return;
                updateTarget();
            }
            @Override public void afterTextChanged(Editable value) {}
        };
        hourInput.addTextChangedListener(watcher);
        minuteInput.addTextChangedListener(watcher);
        showDate(now);
        render();
        if (draft != null && numeric) {
            int editing = draft.getInt("editing");
            if (editing != 0) {
                EditText field = editing == 1 ? hourInput : minuteInput;
                field.requestFocus();
                field.setSelection(Math.max(0, Math.min(draft.getInt("cursor"), field.length())));
            }
        }
    }

    private Button timePart(String name, int size, boolean selectMinute) {
        Button key = new Button(getContext());
        key.setContentDescription(name);
        key.setTextSize(size);
        key.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        key.setTextColor(palette.text);
        key.setGravity(Gravity.CENTER);
        key.setMinWidth(dp(47));
        key.setMinimumWidth(dp(47));
        key.setMinHeight(dp(48));
        key.setMinimumHeight(dp(48));
        key.setPadding(dp(5), 0, dp(5), 0);
        key.setStateListAnimator(null);
        key.setOnClickListener(v -> { minuteFace = selectMinute; render(); });
        return key;
    }

    private EditText input(String name, int size, int ime) {
        EditText field = new EditText(getContext());
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setImeOptions(ime);
        field.setSelectAllOnFocus(true);
        field.setMinHeight(dp(48));
        field.setEms(2);
        field.setPadding(dp(5), 0, dp(5), 0);
        field.setGravity(Gravity.CENTER);
        field.setHint(name);
        field.setContentDescription(name);
        field.setTextColor(palette.text);
        field.setTextSize(size);
        field.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        field.setBackground(ListeningDialog.shape(palette.raised, dp(8), palette.line));
        return field;
    }

    private TextView text(String value, int size, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(value);
        t.setTextColor(palette.text);
        t.setTextSize(size);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private Drawable highlight(boolean on) {
        return new RippleDrawable(ColorStateList.valueOf(0x20496674),
                ListeningDialog.shape(on ? palette.raised : Color.TRANSPARENT, dp(9), on ? palette.line : 0), null);
    }
    private static String two(int n) { return String.format(Locale.ROOT, "%02d", n); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private void render() {
        hourButton.setText(two(hour));
        minuteButton.setText(two(minute));
        hourButton.setSelected(!minuteFace);
        minuteButton.setSelected(minuteFace);
        hourButton.setBackground(highlight(!minuteFace));
        minuteButton.setBackground(highlight(minuteFace));
        hourButton.setVisibility(numeric ? GONE : VISIBLE);
        minuteButton.setVisibility(numeric ? GONE : VISIBLE);
        hourInput.setVisibility(numeric ? VISIBLE : GONE);
        minuteInput.setVisibility(numeric ? VISIBLE : GONE);
        face.setVisibility(numeric ? GONE : VISIBLE);
        if (numeric) inputToggle.setText("表盘");
        else {
            Drawable keyboard = getContext().getDrawable(R.drawable.ic_clock_keyboard).mutate();
            keyboard.setTint(palette.muted);
            keyboard.setBounds(0, 0, dp(23), dp(23));
            SpannableString icon = new SpannableString("\uFFFC");
            icon.setSpan(new ImageSpan(keyboard), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            inputToggle.setText(icon);
            face.display(minuteFace, minuteFace ? minute : hour);
        }
        inputToggle.setContentDescription(numeric ? "使用表盘" : "数字输入");
    }

    private void toggleInput() {
        if (numeric && !readInput(true)) return;
        numeric = !numeric;
        if (numeric) setRaw(two(hour), two(minute));
        InputMethodManager ime = getContext().getSystemService(InputMethodManager.class);
        if (!numeric && ime != null) ime.hideSoftInputFromWindow(getWindowToken(), 0);
        render();
        if (numeric) {
            hourInput.requestFocus();
            if (ime != null) ime.showSoftInput(hourInput, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void setRaw(String h, String m) {
        syncing = true;
        hourInput.setText(h);
        minuteInput.setText(m);
        syncing = false;
    }

    private int read(EditText input, int max, boolean report) {
        try {
            String raw = input.getText().toString();
            int n = Integer.parseInt(raw);
            if (raw.length() <= 2 && n >= 0 && n <= max) return n;
        } catch (NumberFormatException ignored) { /* Partial edits remain in the draft. */ }
        if (report) {
            input.requestFocus();
            input.setError("请输入 0 到 " + max);
        }
        return -1;
    }

    private boolean readInput(boolean report) {
        int h = read(hourInput, 23, report);
        if (h < 0) return false;
        int m = read(minuteInput, 59, report);
        if (m < 0) return false;
        hour = h;
        minute = m;
        return true;
    }

    private void updateTarget() {
        long now = System.currentTimeMillis();
        target = NapPlan.nextOccurrence(now, hour * 60 + minute, ZoneId.systemDefault());
        error.setVisibility(GONE);
        showDate(now);
    }

    private void showDate(long now) {
        displayedDate = dateLabel.apply(target, now);
        int separator = displayedDate.lastIndexOf(' ');
        day.setText(separator < 0 ? displayedDate : displayedDate.substring(0, separator));
        day.setContentDescription(displayedDate);
    }

    long confirm() {
        if (numeric && !readInput(true)) return 0;
        long now = System.currentTimeMillis();
        if (target <= now) {
            error.setText("这个时间已过，请重新选择叫醒时间。");
            error.setVisibility(VISIBLE);
            return 0;
        }
        if (!dateLabel.apply(target, now).equals(displayedDate)) {
            showDate(now);
            return 0;
        }
        return target;
    }

    Bundle saveDraft() {
        Bundle draft = new Bundle();
        draft.putLong("alarmAt", target);
        draft.putBoolean("minuteFace", minuteFace);
        draft.putBoolean("numeric", numeric);
        draft.putString("hourText", hourInput.getText().toString());
        draft.putString("minuteText", minuteInput.getText().toString());
        EditText focused = hourInput.hasFocus() ? hourInput : minuteInput.hasFocus() ? minuteInput : null;
        if (focused != null) {
            draft.putInt("editing", focused == hourInput ? 1 : 2);
            draft.putInt("cursor", focused.getSelectionEnd());
        }
        return draft;
    }
}
