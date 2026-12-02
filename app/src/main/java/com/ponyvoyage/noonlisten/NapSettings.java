package com.ponyvoyage.noonlisten;

import java.time.Instant;
import java.time.ZoneId;

/** Settings frozen into a plan when the user taps play. Wake time is local minutes since midnight. */
final class NapSettings {
    static final int DEFAULT_REGULAR_START = 11 * 60 + 30;
    static final NapSettings DEFAULT = new NapSettings(13 * 60, 3, 80, 25, 40, 10, 3);
    final int wakeMinutes, delayMinutes, playPercent, maxPlayMinutes;
    final int replayPercent, awakeMinutes, reconnectMinutes;
    final boolean regularWindowEnabled;
    final int regularStartMinutes;

    NapSettings(int wakeMinutes, int delayMinutes, int playPercent, int maxPlayMinutes,
                int replayPercent, int awakeMinutes, int reconnectMinutes) {
        this(wakeMinutes, delayMinutes, playPercent, maxPlayMinutes, replayPercent, awakeMinutes,
                reconnectMinutes, true, DEFAULT_REGULAR_START);
    }

    NapSettings(int wakeMinutes, int delayMinutes, int playPercent, int maxPlayMinutes,
                int replayPercent, int awakeMinutes, int reconnectMinutes,
                boolean regularWindowEnabled, int regularStartMinutes) {
        this.wakeMinutes = inRange(wakeMinutes, 0, 1439);
        this.delayMinutes = inRange(delayMinutes, 0, 120);
        this.playPercent = inRange(playPercent, 1, 100);
        this.maxPlayMinutes = inRange(maxPlayMinutes, 1, 180);
        this.replayPercent = inRange(replayPercent, 0, 100);
        this.awakeMinutes = inRange(awakeMinutes, 0, 120);
        this.reconnectMinutes = inRange(reconnectMinutes, 1, 60);
        this.regularWindowEnabled = regularWindowEnabled;
        this.regularStartMinutes = inRange(regularStartMinutes, 0, 1439);
    }

    boolean inRegularWindow(long now, ZoneId zone) {
        int minute = Instant.ofEpochMilli(now).atZone(zone).toLocalTime().toSecondOfDay() / 60;
        if (!regularWindowEnabled || regularStartMinutes == wakeMinutes) return false;
        if (regularStartMinutes < wakeMinutes) return minute >= regularStartMinutes && minute < wakeMinutes;
        return minute >= regularStartMinutes || minute < wakeMinutes;
    }

    private static int inRange(int value, int min, int max) {
        if (value < min || value > max) throw new IllegalArgumentException("设置超出允许范围。");
        return value;
    }
}
