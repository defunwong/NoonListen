package com.ponyvoyage.noonlisten;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

final class NapPlan {
    static final long MINUTE = 60_000L;
    final NapSettings settings;
    final long startAtMs, alarmAtMs, stopAtMs;
    final int playMinutes;
    private enum Mode { NORMAL, WAKE_ALARM, BEDTIME_CHAPTER, BEDTIME_DURATION }
    private final Mode mode;

    NapPlan(NapSettings settings, long now, ZoneId zone) {
        this(settings, now, Mode.WAKE_ALARM, regularAlarm(settings, now, zone), 0);
    }

    static NapPlan normal(NapSettings settings, long now) {
        return new NapPlan(settings, now, Mode.NORMAL, 0, 0);
    }

    static NapPlan temporary(NapSettings settings, long now, long actualAlarmAtMs) {
        return new NapPlan(settings, now, Mode.WAKE_ALARM, actualAlarmAtMs, 0);
    }

    static NapPlan bedtimeChapter(NapSettings settings, long now) {
        return new NapPlan(settings, now, Mode.BEDTIME_CHAPTER, 0, 0);
    }

    static NapPlan bedtimeDuration(NapSettings settings, long now, int minutes) {
        if (minutes < 1) throw new IllegalArgumentException("请输入大于零的播放分钟数");
        return new NapPlan(settings, now, Mode.BEDTIME_DURATION, 0, minutes);
    }

    private NapPlan(NapSettings settings, long now, Mode mode, long alarmAtMs, int minutes) {
        this.settings = settings;
        this.mode = mode;
        startAtMs = now;
        this.alarmAtMs = alarmAtMs;
        if (hasWakeAlarm()) {
            long remaining = Math.max(0, alarmAtMs - now);
            playMinutes = (int) Math.min(settings.maxPlayMinutes,
                    remaining * settings.playPercent / (100 * MINUTE));
        } else {
            playMinutes = minutes;
        }
        stopAtMs = hasDeadline() ? now + playMinutes * MINUTE : 0;
    }

    boolean isNormal() { return mode == Mode.NORMAL; }
    boolean hasWakeAlarm() { return mode == Mode.WAKE_ALARM; }
    boolean endsAtChapter() { return mode == Mode.BEDTIME_CHAPTER; }
    boolean isBedtime() { return endsAtChapter() || mode == Mode.BEDTIME_DURATION; }
    boolean hasDeadline() { return hasWakeAlarm() || mode == Mode.BEDTIME_DURATION; }

    private static long regularAlarm(NapSettings settings, long now, ZoneId zone) {
        if (settings.inRegularWindow(now, zone)) {
            return nextOccurrence(now, settings.wakeMinutes, zone) + settings.delayMinutes * MINUTE;
        }
        return Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
                .atTime(LocalTime.ofSecondOfDay(settings.wakeMinutes * 60L)).atZone(zone)
                .plusMinutes(settings.delayMinutes).toInstant().toEpochMilli();
    }

    /** Resolve the chosen local clock time once, including the next day or a repeated DST hour. */
    static long nextOccurrence(long now, int minute, ZoneId zone) {
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        LocalTime time = LocalTime.ofSecondOfDay(minute * 60L);
        ZonedDateTime first = today.atTime(time).atZone(zone);
        if (first.toInstant().toEpochMilli() > now) return first.toInstant().toEpochMilli();
        long later = first.withLaterOffsetAtOverlap().toInstant().toEpochMilli();
        if (later > now) return later;
        return today.plusDays(1).atTime(time).atZone(zone).toInstant().toEpochMilli();
    }

    long nextPosition(long startMs, long stopMs, boolean reachedListeningTarget) {
        if (isNormal() || !reachedListeningTarget) return stopMs;
        long heardMs = Math.max(0, stopMs - startMs);
        long forwardMs = Math.min(heardMs / 100 * (100 - settings.replayPercent)
                + heardMs % 100 * (100 - settings.replayPercent) / 100, settings.awakeMinutes * MINUTE);
        return startMs + forwardMs / 1000 * 1000;
    }
}
