package com.ponyvoyage.noonlisten;

/** Uses the monotonic clock; audio focus and the headphone route are independent blockers. */
final class InterruptionGate {
    final long stopAt, reconnectWindow;
    boolean focusLost;
    private long reconnectBy = Long.MAX_VALUE;

    InterruptionGate(long stopAt, int reconnectMinutes) {
        this.stopAt = stopAt;
        reconnectWindow = reconnectMinutes * NapPlan.MINUTE;
    }

    enum Status { READY, WAITING, STOP }

    void headphoneLost(long now) {
        if (!waitingForHeadphones()) reconnectBy = now + reconnectWindow;
    }

    void headphoneReturned(long now) {
        if (now < reconnectBy) reconnectBy = Long.MAX_VALUE;
    }

    boolean waitingForHeadphones() { return reconnectBy != Long.MAX_VALUE; }
    boolean interrupted() { return focusLost || waitingForHeadphones(); }
    long nextDeadline() { return Math.min(stopAt, reconnectBy); }

    Status status(long now) {
        if (now >= nextDeadline()) return Status.STOP;
        return interrupted() ? Status.WAITING : Status.READY;
    }
}
