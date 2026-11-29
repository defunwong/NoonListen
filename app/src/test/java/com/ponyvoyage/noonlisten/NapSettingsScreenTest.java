package com.ponyvoyage.noonlisten;

import android.app.AlertDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.TimePicker;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAccessibilityManager;
import org.robolectric.shadows.ShadowDialog;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 37)
public class NapSettingsScreenTest {
    @Before public void useThisTestsLibraryDirectory() {
        // Robolectric can reuse the app classloader across tests with separate files directories.
        org.robolectric.util.ReflectionHelpers.setStaticField(LibraryStore.class, "instance", null);
    }

    @Test public void savesAllSevenPlaybackSettingsFromTheHomeScreen() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            Button open = button(activity.getWindow().getDecorView(), "午睡设置");
            open.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog settings = (AlertDialog) ShadowDialog.getLatestDialog();
            View content = settings.getWindow().getDecorView();
            chooseWakeTime(activity, content, 13, 10);

            List<EditText> fields = all(content, EditText.class);
            int[] values = {5, 50, 15, 60, 8, 1};
            assertEquals(values.length, fields.size());
            for (int i = 0; i < values.length; i++) fields.get(i).setText(Integer.toString(values[i]));
            settings.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();

            Context app = activity.getApplicationContext();
            byte[] bytes = Files.readAllBytes(new java.io.File(app.getFilesDir(), "book.json").toPath());
            NapSettings saved = LibraryStore.decode(new JSONObject(new String(bytes, StandardCharsets.UTF_8))).settings;
            assertEquals(790, saved.wakeMinutes);
            assertArrayEquals(values, new int[]{saved.delayMinutes, saved.playPercent, saved.maxPlayMinutes,
                    saved.replayPercent, saved.awakeMinutes, saved.reconnectMinutes});
            open.performClick();
            AlertDialog reopened = (AlertDialog) ShadowDialog.getLatestDialog();
            View form = reopened.getWindow().getDecorView();
            assertNotNull(button(form, "起床时间  13:10"));
            List<EditText> displayed = all(form, EditText.class);
            for (int i = 0; i < values.length; i++) {
                assertEquals(Integer.toString(values[i]), displayed.get(i).getText().toString());
            }
            reopened.dismiss();
        }
    }

    private static final String[][] FIELD_HELP = {
            {"起床时间", "选你平时打算起床的时间。App 会加上「闹钟延迟」，算出实际响铃时间。"},
            {"闹钟延迟", "选闹钟比起床时间晚响多久。例如，起床时间设为 13:00，延迟 3 分钟，闹钟就在 13:03 响。"},
            {"播放占剩余时间", "从点播放到闹钟响，这段时间你想用多少来听书？例如还剩 25 分钟，设为 80% 就听 20 分钟，留 5 分钟安静休息。播放时长还受「单次最长播放」限制。"},
            {"单次最长播放", "选这一次最多听多久。比如设为 25 分钟，即使离响铃还有 40 分钟，也最多听 25 分钟，至少留 15 分钟安静休息。"},
            {"至少回听本次的比例", "正常听到自动停播后，下次至少重听末尾这么多。比如设为 40%，这次听了 8 分钟，下次至少回听最后 3 分 12 秒。"},
            {"预计清醒时间上限", "估一估，你点播放后通常还能清醒听多久。比如设为 10 分钟，这次正常听完 25 分钟，下次最晚从这次开始后的第 10 分钟接着听。"},
            {"耳机自动续播的重连时限", "耳机断开时会暂停。选 1 或 3 分钟，在这段时间内连回耳机，还没到停播时间就会接着听。若正在通话，会等到挂断后再继续，最晚到原定停播时间。"},
            {"配色", "选你喜欢的界面颜色。默认使用浅色雾蓝灰，也可以换成深酒红。选好后立即生效，下次打开会记住你的选择。"}
    };

    @Test @Config(qualifiers = "w320dp-h460dp-port-mdpi")
    public void allEightHelpButtonsShowTheApprovedTextAndReturnToTheSameField() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            AlertDialog settings = openSettings(activity);
            View form = settings.getWindow().getDecorView();
            List<EditText> inputs = all(form, EditText.class);
            chooseWakeTime(activity, form, 14, 23);
            boolean lightWasSelected = ((RadioButton) button(form, "浅色雾蓝灰")).isChecked();
            String[] draft = {"9", "57", "19", "43", "6", "1"};
            assertEquals(draft.length, inputs.size());
            for (int i = 0; i < draft.length; i++) inputs.get(i).setText(draft[i]);
            boolean checkedAfterScrolling = false;
            for (String[] item : FIELD_HELP) {
                String name = item[0];
                String spoken = "查看" + name + "说明";
                Button help = button(form, spoken);
                AccessibilityNodeInfo node = help.createAccessibilityNodeInfo();
                assertEquals(spoken, node.getContentDescription().toString());
                assertTrue(spoken, node.isClickable() && node.isEnabled());

                ScrollView scroll = enclosingScrollView(help);
                Rect bounds = new Rect();
                help.getDrawingRect(bounds);
                help.requestRectangleOnScreen(bounds, true);
                int before = scroll.getScrollY();
                checkedAfterScrolling |= before > 0;
                assertTrue(spoken, help.performClick());
                shadowOf(Looper.getMainLooper()).idle();
                AlertDialog explanation = (AlertDialog) ShadowDialog.getLatestDialog();
                assertTrue(explanation.isShowing());
                assertNotSame(settings, explanation);
                View sheet = explanation.getWindow().getDecorView();
                assertTrue(name, hasVisibleText(sheet, name));
                for (String[] other : FIELD_HELP) {
                    assertEquals(other[0], name.equals(other[0]), hasVisibleText(sheet, other[1]));
                }
                button(sheet, "关闭").performClick();
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(explanation.isShowing());
                assertTrue(settings.isShowing());
                assertEquals(name, before, scroll.getScrollY());
                assertNotNull(button(form, "起床时间  14:23"));
                assertEquals(lightWasSelected, ((RadioButton) button(form, "浅色雾蓝灰")).isChecked());
                for (int i = 0; i < draft.length; i++) {
                    assertEquals(name, draft[i], inputs.get(i).getText().toString());
                }
            }
            assertTrue("至少在一项说明中检查非零滚动位置", checkedAfterScrolling);
            settings.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        }
    }

    @Test @Config(qualifiers = "w320dp-h460dp-port-mdpi")
    public void screenReaderReturnsToTheCurrentHelpButtonAfterSuccessiveExplanations() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            ShadowAccessibilityManager accessibility = shadowOf(activity.getSystemService(AccessibilityManager.class));
            accessibility.setEnabled(true);
            accessibility.setTouchExplorationEnabled(true);
            AlertDialog settings = openSettings(activity);
            View form = settings.getWindow().getDecorView();
            Button firstHelp = button(form, "查看起床时间说明");
            View fields = enclosingScrollView(firstHelp).getChildAt(0);
            assertFalse("整张设置表不能吞掉字段焦点", fields.isImportantForAccessibility());
            assertNotEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, fields.getImportantForAccessibility());
            for (int current : new int[]{2, 3}) {
                Button trigger = button(form, "查看" + FIELD_HELP[current][0] + "说明");
                assertTrue(trigger.isImportantForAccessibility());
                assertTrue(trigger.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                shadowOf(Looper.getMainLooper()).idle();
                AlertDialog note = (AlertDialog) ShadowDialog.getLatestDialog();
                View sheet = note.getWindow().getDecorView();
                assertTrue(hasVisibleText(sheet, FIELD_HELP[current][1]));
                assertTrue(button(sheet, "关闭").performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null));
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(note.isShowing());
                assertTrue(settings.isShowing());
                for (String[] item : FIELD_HELP) {
                    Button help = button(form, "查看" + item[0] + "说明");
                    assertEquals(item[0], help == trigger,
                            help.createAccessibilityNodeInfo().hasRequestInitialAccessibilityFocus());
                }
            }
            settings.dismiss();
        }
    }

    @Test @Config(qualifiers = "w320dp-h460dp-port-mdpi")
    public void recreationKeepsTheOpenHelpAndUnsavedSettingsDraft() throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            LibraryStore.get(activity).setSettings(NapSettings.DEFAULT);
            Path bookFile = new java.io.File(activity.getFilesDir(), "book.json").toPath();
            byte[] saved = Files.readAllBytes(bookFile);
            AlertDialog settings = openSettings(activity);
            View form = settings.getWindow().getDecorView();
            chooseWakeTime(activity, form, 14, 23);
            String[] draft = {"09", "", "19", "43", "6", "1"};
            List<EditText> inputs = all(form, EditText.class);
            assertEquals(draft.length, inputs.size());
            for (int i = 0; i < draft.length; i++) inputs.get(i).setText(draft[i]);

            String[] item = FIELD_HELP[6];
            Button help = button(form, "查看" + item[0] + "说明");
            Rect bounds = new Rect();
            help.getDrawingRect(bounds);
            help.requestRectangleOnScreen(bounds, true);
            int y = enclosingScrollView(help).getScrollY();
            assertTrue(y > 0);
            help.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            Dialog oldHelp = ShadowDialog.getLatestDialog();
            controller.recreate();
            shadowOf(Looper.getMainLooper()).idle();

            assertNotSame(activity, controller.get());
            AlertDialog restoredHelp = (AlertDialog) ShadowDialog.getLatestDialog();
            assertNotSame(oldHelp, restoredHelp);
            assertTrue(restoredHelp.isShowing());
            View sheet = restoredHelp.getWindow().getDecorView();
            assertTrue(hasVisibleText(sheet, item[0]));
            assertTrue(hasVisibleText(sheet, item[1]));
            button(sheet, "关闭").performClick();
            shadowOf(Looper.getMainLooper()).idle();

            AlertDialog restored = null;
            for (Dialog candidate : ShadowDialog.getShownDialogs()) {
                if (candidate != settings && candidate instanceof AlertDialog && candidate.isShowing()
                        && hasVisibleText(candidate.getWindow().getDecorView(), "午睡设置")) {
                    restored = (AlertDialog) candidate;
                }
            }
            assertNotNull("关闭说明应返回重建后的设置页", restored);
            View restoredForm = restored.getWindow().getDecorView();
            assertNotNull(button(restoredForm, "起床时间  14:23"));
            List<EditText> restoredInputs = all(restoredForm, EditText.class);
            assertEquals(draft.length, restoredInputs.size());
            for (int i = 0; i < draft.length; i++) {
                assertEquals(draft[i], restoredInputs.get(i).getText().toString());
            }
            assertEquals(y, enclosingScrollView(button(restoredForm, "查看" + item[0] + "说明")).getScrollY());
            assertArrayEquals(saved, Files.readAllBytes(bookFile));
            restored.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        }
    }

    @Test public void changesPaletteImmediatelyAndKeepsTheChoiceAcrossActivityLaunches() {
        int lightTitleColor;
        int burgundyTitleColor;
        String originalDelay;
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            lightTitleColor = titleColor(activity);
            AlertDialog settings = openSettings(activity);
            View form = settings.getWindow().getDecorView();
            RadioButton light = (RadioButton) button(form, "浅色雾蓝灰");
            RadioButton burgundy = (RadioButton) button(form, "深酒红");
            assertTrue(light.isChecked());
            assertFalse(burgundy.isChecked());
            EditText delay = all(form, EditText.class).get(0);
            originalDelay = delay.getText().toString();
            String draftDelay = "17".equals(originalDelay) ? "18" : "17";
            delay.setText(draftDelay);

            burgundy.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(settings.isShowing());
            assertTrue(burgundy.isChecked());
            assertFalse(light.isChecked());
            assertEquals("burgundy", activity.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                    .getString("palette", null));
            assertEquals(draftDelay, delay.getText().toString());
            burgundyTitleColor = titleColor(activity);
            assertNotEquals(lightTitleColor, burgundyTitleColor);
            settings.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
        }

        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity restarted = controller.get();
            assertEquals(burgundyTitleColor, titleColor(restarted));
            AlertDialog settings = openSettings(restarted);
            View form = settings.getWindow().getDecorView();
            assertTrue(((RadioButton) button(form, "深酒红")).isChecked());
            assertEquals(originalDelay, all(form, EditText.class).get(0).getText().toString());
            button(form, "浅色雾蓝灰").performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(lightTitleColor, titleColor(restarted));
            assertEquals("light", restarted.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                    .getString("palette", null));
            assertTrue(((RadioButton) button(form, "浅色雾蓝灰")).isChecked());
            settings.dismiss();
        }
    }

    private static int titleColor(MainActivity activity) {
        for (TextView text : all(activity.getWindow().getDecorView(), TextView.class)) {
            if ("午睡听书".contentEquals(text.getText()) && text.isShown()) return text.getCurrentTextColor();
        }
        throw new AssertionError("未找到首页标题");
    }

    @Test public void keepsAnExistingReconnectLimitAndRequiresOneOrThreeForNewValues() {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            LibraryStore store = LibraryStore.get(activity);
            NapSettings initial = store.snapshot().settings;
            store.setSettings(new NapSettings(initial.wakeMinutes, 3, 80, 25, 40, 10, 7));

            AlertDialog original = openSettings(activity);
            List<EditText> inputs = all(original.getWindow().getDecorView(), EditText.class);
            assertEquals("7", inputs.get(5).getText().toString());
            inputs.get(0).setText("5");
            original.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(original.isShowing());
            assertEquals(5, store.snapshot().settings.delayMinutes);
            assertEquals(7, store.snapshot().settings.reconnectMinutes);

            AlertDialog changed = openSettings(activity);
            EditText reconnect = all(changed.getWindow().getDecorView(), EditText.class).get(5);
            reconnect.setText("2");
            changed.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(changed.isShowing());
            assertNotNull(reconnect.getError());
            assertEquals(7, store.snapshot().settings.reconnectMinutes);
            reconnect.setText("3");
            changed.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(changed.isShowing());
            assertEquals(3, store.snapshot().settings.reconnectMinutes);
        }
    }

    private static void chooseWakeTime(MainActivity activity, View form, int hour, int minute) {
        int current = LibraryStore.get(activity).snapshot().settings.wakeMinutes;
        button(form, String.format(java.util.Locale.ROOT, "起床时间  %02d:%02d", current / 60, current % 60)).performClick();
        TimePickerDialog picker = (TimePickerDialog) ShadowDialog.getLatestDialog();
        TimePicker time = all(picker.getWindow().getDecorView(), TimePicker.class).get(0);
        time.setHour(hour);
        time.setMinute(minute);
        picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        shadowOf(Looper.getMainLooper()).idle();
    }

    static AlertDialog openSettings(MainActivity activity) {
        button(activity.getWindow().getDecorView(), "午睡设置").performClick();
        shadowOf(Looper.getMainLooper()).idle();
        return (AlertDialog) ShadowDialog.getLatestDialog();
    }

    private static ScrollView enclosingScrollView(View view) {
        for (ViewParent parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView) return (ScrollView) parent;
        }
        throw new AssertionError("设置项缺少可滚动的容器");
    }

    private static boolean hasVisibleText(View root, String expected) {
        for (TextView text : all(root, TextView.class)) {
            if (text.isShown() && expected.contentEquals(text.getText())) return true;
        }
        return false;
    }

    static Button button(View root, String title) {
        for (Button b : all(root, Button.class)) {
            if (title.contentEquals(b.getText()) || title.equals(b.getContentDescription())) return b;
        }
        throw new AssertionError("Missing button " + title);
    }

    private static <T extends View> List<T> all(View root, Class<T> type) {
        List<T> found = new ArrayList<>();
        if (type.isInstance(root)) found.add(type.cast(root));
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) found.addAll(all(group.getChildAt(i), type));
        }
        return found;
    }
}
