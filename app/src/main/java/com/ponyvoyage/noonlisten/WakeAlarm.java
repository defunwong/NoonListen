package com.ponyvoyage.noonlisten;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A session owns its alarm until it is cancelled. Sessions with the same target share one OS alarm. */
final class WakeAlarm {
    private WakeAlarm() {}
    private static final String PLAYBACK_OWNER = "currentPlaybackAlarm";
    private static boolean checkedAfterProcessStart;
    private static final Set<String> livePlans = new HashSet<>();

    static final class Status {
        final String sessionId, state, message;
        final long alarmAtMillis;

        Status(String id, String state, long at, String message) {
            this.sessionId = id;
            this.state = state;
            this.alarmAtMillis = at;
            this.message = message;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("wake_alarms", Context.MODE_PRIVATE);
    }

    static boolean hasPermission(Context c) {
        return Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    static void requestPermission(Activity a) {
        if (Build.VERSION.SDK_INT < 31 || hasPermission(a)) return;
        try {
            a.startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:" + a.getPackageName())));
        } catch (ActivityNotFoundException e) {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName())));
        }
    }

    static boolean canNotify(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel channel = WakeAlarmService.notificationChannel(nm);
        return nm.areNotificationsEnabled() && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    static void requestNotifications(Activity a) {
        if (Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && (!prefs(a).getBoolean("askedNotifications", false)
                || a.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            prefs(a).edit().putBoolean("askedNotifications", true).apply();
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 641);
        } else if (!canNotify(a)) {
            boolean channelBlocked = a.getSystemService(NotificationManager.class).areNotificationsEnabled();
            Intent settings = new Intent(channelBlocked ? Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                    : Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            settings.putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName());
            if (channelBlocked) {
                NotificationChannel channel = WakeAlarmService.notificationChannel(a.getSystemService(NotificationManager.class));
                settings.putExtra(Settings.EXTRA_CHANNEL_ID, channel.getId());
            }
            a.startActivity(settings);
        }
    }

    static synchronized Status plan(Context c, String id, long at) {
        return createPlan(c, id, at, false);
    }

    static synchronized Status planForPlayback(Context c, String id, long at) {
        return createPlan(c, id, at, true);
    }

    private static Status createPlan(Context c, String id, long at, boolean forPlayback) {
        SharedPreferences p = prefs(c);
        if (!p.contains("at:" + id)) {
            // Old callbacks cannot resurrect an unregistered session. Keep recent records across process death.
            SharedPreferences.Editor e = p.edit();
            long weekAgo = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
            for (Map.Entry<String, ?> entry : p.getAll().entrySet()) {
                if (entry.getKey().startsWith("at:") && (long) entry.getValue() < weekAgo) {
                    String old = entry.getKey().substring(3);
                    e.remove(entry.getKey()).remove("state:" + old).remove("error:" + old);
                }
            }
            if (forPlayback) e.putString(PLAYBACK_OWNER, id);
            else if (!p.contains(PLAYBACK_OWNER)) {
                // A pre-upgrade alarm belongs to the old sleep-only workflow. Independently
                // created alarms must not replace the ownership of a listening session.
                e.putString(PLAYBACK_OWNER, p.getString("latest", ""));
            }
            e.putString("latest", id).putLong("at:" + id, at).putString("state:" + id, "planned").commit();
            livePlans.add(id);
        }
        return read(c, id);
    }

    static synchronized void playbackWithoutAlarmStarted(Context c) {
        // A new session without a wake-up time leaves previously scheduled alarms intact.
        SharedPreferences p = prefs(c);
        if (!p.getString(PLAYBACK_OWNER, p.getString("latest", "")).isEmpty()) {
            p.edit().putString(PLAYBACK_OWNER, "").commit();
        }
    }

    static synchronized Status cancelWaitingListeningAlarm(Context c, String historyId) {
        SharedPreferences p = prefs(c);
        String owner = p.getString(PLAYBACK_OWNER, p.getString("latest", ""));
        return historyId.equals(owner) ? cancelPlaybackAlarm(c, historyId) : null;
    }

    static synchronized Status cancelPlaybackAlarm(Context c, String sessionId) {
        SharedPreferences p = prefs(c);
        String owner = sessionId != null ? sessionId : p.getString(PLAYBACK_OWNER, p.getString("latest", ""));
        Status current = read(c, owner);
        switch (current.state) {
            case "planned":
            case "scheduled":
            case "ringing":
                return cancel(c, owner);
            case "failed":
                return current.alarmAtMillis > System.currentTimeMillis() ? cancel(c, owner) : null;
            default:
                return null;
        }
    }

    static synchronized Status latest(Context c) {
        if (!checkedAfterProcessStart) {
            checkedAfterProcessStart = true;
            // A force-stop or a permission change may have removed pending intents. Re-register
            // future alarms on the next launch; their stable identities make this idempotent.
            restore(c);
        }
        String id = prefs(c).getString("latest", "");
        Status s = read(c, id);
        long ringingAt = WakeAlarmService.ringingAt();
        if (ringingAt != 0 && !("ringing".equals(s.state) && s.alarmAtMillis == ringingAt)) {
            List<String> ringingIds = matching(c, ringingAt, "ringing");
            if (!ringingIds.isEmpty()) return read(c, ringingIds.get(0));
        }
        // Android cancels all exact alarms when special access is revoked and kills the app process.
        if ("scheduled".equals(s.state) && !hasPermission(c)) {
            fail(c, id, "精确闹钟权限已关闭，系统已撤销本次闹钟");
        } else if ("scheduled".equals(s.state) && System.currentTimeMillis() - s.alarmAtMillis > 60_000L) {
            fail(c, id, "已过提醒时间，未收到系统振动提醒回执");
        } else if ("ringing".equals(s.state) && !WakeAlarmService.isRinging(s.alarmAtMillis)) {
            fail(c, id, "振动提醒已中断");
        }
        return read(c, id);
    }

    private static Status read(Context c, String id) {
        SharedPreferences p = prefs(c);
        String state = p.getString("state:" + id, "none");
        String message;
        switch (state) {
            case "planned": message = hasPermission(c) ? "计划中，正在安排本次闹钟"
                    : "计划中，等待闹钟和提醒权限"; break;
            case "scheduled": message = "系统已设置闹钟"; break;
            case "ringing": message = "振动提醒中"; break;
            case "fired": message = "本次振动提醒已结束"; break;
            case "cancelled": message = "本次闹钟已取消"; break;
            case "failed": message = p.getString("error:" + id, "设置闹钟失败"); break;
            default: message = "暂无本次闹钟";
        }
        return new Status(id, state, p.getLong("at:" + id, 0), message);
    }

    private static PendingIntent ringIntent(Context c, long at) {
        Intent intent = new Intent(c, WakeAlarmService.class).setAction(WakeAlarmService.FIRE)
                .setData(Uri.parse("noonlisten://alarm/" + at));
        return PendingIntent.getForegroundService(c, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private static void arm(Context c, long at) {
        Intent show = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent showApp = PendingIntent.getActivity(c, 0, show, PendingIntent.FLAG_IMMUTABLE);
        c.getSystemService(AlarmManager.class).setAlarmClock(new AlarmManager.AlarmClockInfo(at, showApp),
                ringIntent(c, at));
    }

    static synchronized Status schedule(Context c, String id, long at) {
        Status s = read(c, id);
        if (at != s.alarmAtMillis || (!"planned".equals(s.state) && !"failed".equals(s.state))) {
            return s;
        }
        livePlans.remove(id);
        // With a 100% listening share the stop and alarm can coincide. Allow the stop callback to
        // submit that exact (just elapsed) instant: AlarmManager dispatches past triggers immediately.
        if (System.currentTimeMillis() - at > 60_000L) {
            fail(c, id, "已过本次振动提醒时间，请选择新的时间");
        } else if (!hasPermission(c)) {
            fail(c, id, "未获闹钟和提醒权限，本次闹钟设置失败");
        } else {
            try {
                arm(c, at);
                prefs(c).edit().putString("state:" + id, "scheduled").remove("error:" + id).commit();
            } catch (RuntimeException e) {
                fail(c, id, "系统设置闹钟失败：" + e.getClass().getSimpleName());
            }
        }
        return read(c, id);
    }

    static synchronized Status cancel(Context c, String id) {
        Status s = read(c, id);
        if ("none".equals(s.state) || "cancelled".equals(s.state) || "fired".equals(s.state)) {
            return s;
        }
        livePlans.remove(id);
        prefs(c).edit().putString("state:" + id, "cancelled").commit();
        if (matching(c, s.alarmAtMillis, "scheduled").isEmpty()) {
            PendingIntent op = ringIntent(c, s.alarmAtMillis);
            c.getSystemService(AlarmManager.class).cancel(op);
            op.cancel();
        }
        if (WakeAlarmService.isRinging(s.alarmAtMillis) && matching(c, s.alarmAtMillis, "ringing").isEmpty()) {
            stopRinging(c);
        }
        return read(c, id);
    }

    static void stopRinging(Context c) {
        c.stopService(new Intent(c, WakeAlarmService.class));
    }

    private static List<String> matching(Context c, long at, String state) {
        SharedPreferences p = prefs(c);
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, ?> entry : p.getAll().entrySet()) {
            String key = entry.getKey();
            if (key.startsWith("at:") && (long) entry.getValue() == at) {
                String id = key.substring(3);
                if (state.equals(p.getString("state:" + id, ""))) result.add(id);
            }
        }
        return result;
    }

    static synchronized boolean due(Context c, long at) {
        return !matching(c, at, "scheduled").isEmpty();
    }

    static synchronized void transition(Context c, long at, String from, String to, String error) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String id : matching(c, at, from)) {
            e.putString("state:" + id, to);
            if (error != null) e.putString("error:" + id, error);
        }
        e.commit();
    }

    private static void fail(Context c, String id, String reason) {
        prefs(c).edit().putString("state:" + id, "failed").putString("error:" + id, reason).commit();
    }

    static synchronized void restore(Context c) {
        SharedPreferences p = prefs(c);
        for (Map.Entry<String, ?> entry : p.getAll().entrySet()) {
            if (!entry.getKey().startsWith("state:")) continue;
            String id = entry.getKey().substring(6);
            long at = p.getLong("at:" + id, 0);
            if ("planned".equals(entry.getValue())) {
                // An interrupted process can die between recording the plan and scheduling it.
                // A still-live plan may also have just received permission in system Settings.
                if (!livePlans.contains(id) || hasPermission(c)) schedule(c, id, at);
                continue;
            }
            if (!"scheduled".equals(entry.getValue())) continue;
            if (!hasPermission(c)) {
                fail(c, id, "缺少精确闹钟权限，无法恢复本次闹钟");
                continue;
            }
            // During dispatch the receiver/service can be queued on the same main thread.
            // Do not overwrite that pending outcome simply because the target instant has arrived.
            if (at <= System.currentTimeMillis()) continue;
            try {
                arm(c, at);
            } catch (RuntimeException ex) {
                fail(c, id, "系统未能恢复本次闹钟：" + ex.getClass().getSimpleName());
            }
        }
    }
}
