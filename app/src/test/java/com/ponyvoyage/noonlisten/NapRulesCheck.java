package com.ponyvoyage.noonlisten;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;

/** Run with the same package's Book, NapSettings, NapPlan and InterruptionGate on JDK 17+. */
public final class NapRulesCheck {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final long MIN = 60_000;
    private static int checks;

    static long at(int hour, int minute, int second) {
        return LocalDate.of(2026, 11, 29).atTime(hour, minute, second).atZone(ZONE).toInstant().toEpochMilli();
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        int[][] cases = {{20,25,12,45}, {30,25,12,55}, {35,22,12,57}, {40,18,12,58}, {50,10,13,0}};
        for (int[] row : cases) {
            NapPlan plan = new NapPlan(NapSettings.DEFAULT, at(12, row[0], 0), ZONE);
            check(plan.playMinutes == row[1], "duration at 12:" + row[0]);
            check(plan.stopAtMs == at(row[2], row[3], 0), "stop at 12:" + row[0]);
            check(plan.alarmAtMs == at(13, 3, 0), "alarm at 12:" + row[0]);
        }
        NapPlan plan = new NapPlan(NapSettings.DEFAULT, at(12, 35, 0), ZONE);
        check(new NapPlan(NapSettings.DEFAULT, at(12, 35, 30), ZONE).playMinutes == 22,
                "fractional usable time before flooring");
        check(new NapPlan(NapSettings.DEFAULT, at(13, 2, 59), ZONE).playMinutes == 0, "alarm only");
        NapPlan past = new NapPlan(NapSettings.DEFAULT, at(13, 3, 1), ZONE);
        check(past.playMinutes == 0 && past.alarmAtMs < past.startAtMs, "past target");
        NapPlan custom = new NapPlan(new NapSettings(780,3,50,15,40,10,1), at(12,35,0), ZONE);
        check(custom.playMinutes == 14 && custom.stopAtMs == at(12,49,0), "saved settings");
        long start = 30 * MIN;
        check(plan.nextPosition(start, 38*MIN, true) == 34*MIN + 48_000, "8 minute resume");
        check(plan.nextPosition(start, 50*MIN, true) == 40*MIN, "20 minute resume");
        check(plan.nextPosition(start, 55*MIN, true) == 40*MIN, "25 minute resume");
        check(plan.nextPosition(start, 37*MIN, false) == 37*MIN, "manual finish");
        InterruptionGate call = new InterruptionGate(22 * MIN, 3);
        call.focusLost = true;
        check(call.status(10*MIN) == InterruptionGate.Status.WAITING, "call pause");
        call.focusLost = false;
        check(call.status(12*MIN) == InterruptionGate.Status.READY, "call end");
        check(call.status(22*MIN) == InterruptionGate.Status.STOP, "original deadline still fixed");
        long actual = start + 10*MIN + (22-12)*MIN;
        check(actual == 50*MIN && plan.nextPosition(start, actual, true) == 40*MIN, "exclude phone call");
        for (int[] row : new int[][]{{3,2,1},{3,4,0},{1,2,0}}) {
            InterruptionGate gate = new InterruptionGate(22*MIN, row[0]);
            gate.headphoneLost(4*MIN);
            gate.headphoneReturned((4+row[1])*MIN);
            check((gate.status((4+row[1])*MIN) == InterruptionGate.Status.READY) == (row[2] == 1),
                    "headphone return at " + row[1] + ", limit " + row[0]);
        }
        InterruptionGate both = new InterruptionGate(22*MIN, 3);
        both.focusLost = true;
        both.headphoneLost(4*MIN);
        both.headphoneLost(5*MIN);
        check(both.nextDeadline() == 7*MIN, "duplicate disconnect doesn't extend window");
        both.headphoneReturned(6*MIN);
        check(both.status(8*MIN) == InterruptionGate.Status.WAITING, "phone still active");
        both.focusLost = false;
        check(both.status(8*MIN) == InterruptionGate.Status.READY, "headphone timely; long call ended");
        both.headphoneLost(19*MIN);
        both.headphoneReturned(22*MIN);
        check(both.status(22*MIN) == InterruptionGate.Status.STOP, "deadline wins over reconnection");
        check(plan.nextPosition(start,48*MIN,false) == 48*MIN, "paused at stop");
        Book book = new Book("demo", "演示", Arrays.asList(
                new Chapter("上", "1.mp3", 32*MIN), new Chapter("下", "2.mp3", 20*MIN)));
        check(plan.nextPosition(start, book.durationMs, false) == book.durationMs, "premature book end");
        HistoryEntry entry = new HistoryEntry("one", book, plan.startAtMs, plan.stopAtMs,
                start, actual, plan.nextPosition(start, actual, true));
        check(entry.startChapter == 1 && entry.startChapterMs == start, "history original start");
        check(entry.endChapter == 2 && entry.endChapterMs == 18*MIN, "cross chapter actual endpoint");
        check(book.locate(entry.resumeMs).index == 1 && book.locate(entry.resumeMs).offsetMs == 8*MIN,
                "cross chapter suggested point");
        System.out.println("PASS " + checks + " nap plan, resume, chapter and interruption assertions");
    }
}
