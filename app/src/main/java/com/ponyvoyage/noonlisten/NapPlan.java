package com.ponyvoyage.noonlisten;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

final class NapPlan {
    static final long MINUTE = 60_000L;
    final NapSettings settings;
    final long startAtMs, alarmAtMs, stopAtMs;
    final int playMinutes;

    NapPlan(NapSettings settings, long now, ZoneId zone) {
        this.settings = settings;
        startAtMs = now;
        ZonedDateTime date = Instant.ofEpochMilli(now).atZone(zone);
        alarmAtMs = date.toLocalDate().atTime(LocalTime.ofSecondOfDay(settings.wakeMinutes * 60L))
                .atZone(zone).plusMinutes(settings.delayMinutes).toInstant().toEpochMilli();
        long remaining = Math.max(0, alarmAtMs - now);
        playMinutes = (int) Math.min(settings.maxPlayMinutes,
                remaining * settings.playPercent / (100 * MINUTE));
        stopAtMs = now + playMinutes * MINUTE;
    }

    long nextPosition(long startMs, long stopMs, boolean reachedDeadlineWhilePlaying) {
        if (!reachedDeadlineWhilePlaying) return stopMs;
        long heardMs = Math.max(0, stopMs - startMs);
        long forwardMs = Math.min(heardMs / 100 * (100 - settings.replayPercent)
                + heardMs % 100 * (100 - settings.replayPercent) / 100, settings.awakeMinutes * MINUTE);
        return startMs + forwardMs / 1000 * 1000;
    }
}
