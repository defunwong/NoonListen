package com.ponyvoyage.noonlisten;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.AudioFocusRequest;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.FileInputStream;
import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** One user-started listening session, independent of the activity lifecycle. */
public final class PlaybackService extends Service {
    private static final String TAG = "NoonListenPlayback";
    private static final String CHANNEL = "audiobook_playback";
    private static final String ACTION_START = "com.ponyvoyage.noonlisten.START_PLAYBACK";
    private static final String ACTION_PAUSE = "com.ponyvoyage.noonlisten.PAUSE_PLAYBACK";
    private static final String EXTRA_REQUEST_ID = "request_id";
    private static final int NOTIFICATION_ID = 27;
    private static final long PROGRESS_INTERVAL_MS = 500;
    private static final long SAVE_INTERVAL_MS = 3_000;
    private static final long PREPARE_TIMEOUT_MS = 12_000;

    private static final AudioAttributes ATTRIBUTES = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    // Activity, service callbacks and media commands all use the process's main thread.
    private static final Set<Runnable> listeners = new LinkedHashSet<>();
    private static PlaybackService active;
    private static StartRequest pending;
    private static String lastError;

    private static final class StartRequest {
        final String id = UUID.randomUUID().toString();
        final String bookId;
        final String historyId;
        final long startMs;
        final boolean fromNextChapter;

        NapPlan plan;
        long deadline;

        StartRequest(String bookId, String historyId, long startMs, boolean fromNextChapter, NapPlan plan) {
            this.plan = plan;
            deadline = deadlineFor(plan);
            this.startMs = startMs;
            this.fromNextChapter = fromNextChapter;
            this.bookId = bookId;
            this.historyId = historyId;
        }
    }

    private static long deadlineFor(NapPlan plan) {
        return plan.hasDeadline()
                ? SystemClock.elapsedRealtime() + Math.max(0, plan.stopAtMs - System.currentTimeMillis())
                : InterruptionGate.NO_DEADLINE;
    }

    static final class Snapshot {
        final LibraryStore.State library;
        final boolean playing, starting, interrupted, waitingForHeadphones;
        final long positionMs, remainingMs;
        final String error;
        final NapPlan plan;

        Snapshot(LibraryStore.State library, boolean playing, boolean starting, boolean interrupted,
                 boolean waitingForHeadphones, long positionMs, long remainingMs, String error, NapPlan plan) {
            this.plan = plan;
            this.library = library;
            this.playing = playing;
            this.starting = starting;
            this.interrupted = interrupted;
            this.waitingForHeadphones = waitingForHeadphones;
            this.positionMs = positionMs;
            this.remainingMs = remainingMs;
            this.error = error;
        }
    }

    static Snapshot snapshot(Context context) {
        LibraryStore.State library = LibraryStore.get(context).snapshot();
        PlaybackService service = active;
        if (service != null && service.sessionId != null && service.book != null && library.book != null
                && library.book.id.equals(service.book.id)) {
            boolean playing = service.started;
            return new Snapshot(library, playing, !playing, service.gate.interrupted(),
                    service.gate.waitingForHeadphones(), service.positionMs,
                    service.plan.hasDeadline() ? Math.max(0, service.deadline - SystemClock.elapsedRealtime()) : 0,
                    lastError, service.plan);
        }
        long position = pending == null ? library.positionMs : pending.startMs;
        long remaining = pending != null && pending.plan.hasDeadline()
                ? Math.max(0, pending.deadline - SystemClock.elapsedRealtime()) : 0;
        return new Snapshot(library, false, pending != null, false, false, position, remaining, lastError,
                pending == null ? new NapPlan(library.settings, System.currentTimeMillis(), ZoneId.systemDefault()) : pending.plan);
    }

    static void addListener(Context context, Runnable listener) {
        listeners.add(listener);
    }

    static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    static void start(Context context) {
        requestStart(context, null, null, null, null);
    }

    static void start(Context context, NapPlan plan) {
        requestStart(context, null, null, null, plan);
    }

    static void startAt(Context context, NapPlan plan, long startMs) {
        Book current = LibraryStore.get(context).snapshot().book;
        if (current != null) startAt(context, current.id, plan, startMs);
    }

    static void startAt(Context context, String bookId, NapPlan plan, long startMs) {
        requestStart(context, null, bookId, startMs, plan);
    }

    static void replay(Context context, HistoryEntry record) {
        if (record != null) requestStart(context, record.id, null, null, null);
    }

    static void replay(Context context, String historyId, NapPlan plan) {
        if (historyId != null) requestStart(context, historyId, null, null, plan);
    }

    /** Explicit user action. A recommendation or a clock tick must never enter here. */
    static WakeAlarm.Status switchToNormal(Context context) {
        return switchPlayback(context, null);
    }

    static WakeAlarm.Status switchToBedtime(Context context, NapPlan bedtime) {
        if (!bedtime.isBedtime()) throw new IllegalArgumentException("需要睡前停播选择");
        return switchPlayback(context, bedtime);
    }

    private static WakeAlarm.Status switchPlayback(Context context, NapPlan bedtime) {
        PlaybackService service = active;
        boolean running = service != null && service.sessionId != null;
        if (!running && pending == null) {
            WakeAlarm.Status cancelled = null;
            if (bedtime == null) {
                cancelled = WakeAlarm.cancelPlaybackAlarm(context, null);
            } else {
                LibraryStore.State state = LibraryStore.get(context).snapshot();
                if (state.book != null) {
                    for (HistoryEntry entry : state.history) {
                        if (state.book.id.equals(entry.bookId)) {
                            cancelled = WakeAlarm.cancelWaitingListeningAlarm(context, entry.id);
                            break;
                        }
                    }
                }
            }
            if (cancelled != null) publish();
            return cancelled;
        }

        NapPlan previous = running ? service.plan : pending.plan;
        if (bedtime == null && previous.isNormal()) return null;
        String sessionId = running ? service.sessionId : pending.id;
        WakeAlarm.Status cancelled = previous.hasWakeAlarm() ? WakeAlarm.cancelPlaybackAlarm(context, sessionId) : null;
        NapPlan next = bedtime == null ? NapPlan.normal(previous.settings, previous.startAtMs) : bedtime;
        long now = SystemClock.elapsedRealtime();
        if (running) {
            if (service.gate.status(now) == InterruptionGate.Status.STOP) {
                service.stopAtDeadline();
            } else {
                service.plan = next;
                service.deadline = deadlineFor(next);
                service.gate.setPlaybackDeadline(service.deadline);
                // The player, chapter, route and any independent call/reconnect hold remain active.
                service.applyInterruption();
            }
        } else {
            if (now >= pending.deadline) {
                pending = null;
            } else {
                pending.plan = next;
                pending.deadline = deadlineFor(next);
            }
            publish();
        }
        return cancelled;
    }

    static void pause(Context context) {
        if (active != null && active.sessionId != null) {
            active.finish(active.currentPosition(), null, true);
        } else if (pending != null) {
            if (pending.plan.hasWakeAlarm()) WakeAlarm.schedule(context, pending.id, pending.plan.alarmAtMs);
            pending = null;
            publish();
        }
    }

    static void settingsChanged(Context context) {
        publish();
    }

    static void importedBookChanged(Context context) {
        if (active != null && active.sessionId != null) {
            Book imported = LibraryStore.get(context).snapshot().book;
            if (imported == null || active.book == null || !imported.id.equals(active.book.id)) {
                active.finish(active.currentPosition(), null, true);
            }
        }
        if (pending != null) {
            Book imported = LibraryStore.get(context).snapshot().book;
            if (imported == null || !imported.id.equals(pending.bookId)) pause(context);
        }
        lastError = null;
        publish();
    }

    private static void requestStart(Context context, String historyId, String expectedBookId,
                                     Long explicitStartMs, NapPlan requestedPlan) {
        if (pending != null || (active != null && active.sessionId != null)) return;
        LibraryStore.State library = LibraryStore.get(context).snapshot();
        if (library.book == null) return;
        HistoryEntry record = null;
        if (historyId != null) {
            for (HistoryEntry item : library.history) {
                if (historyId.equals(item.id)) {
                    record = item;
                    break;
                }
            }
            if (record == null || !library.canReplay(record)) {
                lastError = "这条记录对应的音频已不可用。";
                publish();
                return;
            }
        }
        long now = System.currentTimeMillis();
        NapPlan plan = requestedPlan == null ? new NapPlan(library.settings, now, ZoneId.systemDefault()) : requestedPlan;
        if (plan.hasDeadline() && (plan.playMinutes == 0 || plan.stopAtMs <= now)) {
            lastError = !plan.hasWakeAlarm() ? "所选睡前停播时间已过，请重新开始。"
                    : plan.alarmAtMs <= now ? "起床提醒时间已过，请选择新的时间。"
                    : "可播放时间不足一分钟，可单独设置本次闹钟。";
            publish();
            return;
        }
        long startMs = record == null ? library.resumeMs : record.startMs;
        if (explicitStartMs != null) {
            if (!library.book.id.equals(expectedBookId) || explicitStartMs < 0
                    || explicitStartMs != library.nextChapterStartMs()) {
                lastError = "这本书当前没有可从头播放的下一集。";
                publish();
                return;
            }
            startMs = explicitStartMs;
        }
        if (record == null && startMs >= library.book.durationMs) {
            lastError = "已听至书末，可从收听记录选择起点重听。";
            publish();
            return;
        }

        lastError = null;
        pending = new StartRequest(record == null ? library.book.id : record.bookId, historyId, startMs,
                explicitStartMs != null, plan);
        if (!plan.hasWakeAlarm()) {
            WakeAlarm.playbackWithoutAlarmStarted(context);
        } else {
            WakeAlarm.planForPlayback(context, pending.id, plan.alarmAtMs);
            // System delivery survives ordinary process reclamation; finishing reuses the same alarm.
            if (WakeAlarm.hasPermission(context)) WakeAlarm.schedule(context, pending.id, plan.alarmAtMs);
        }
        Intent intent = new Intent(context, PlaybackService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_REQUEST_ID, pending.id);
        try {
            // This is called by an explicit play tap while the activity is visible.
            // On Android 17 that also gives the service while-in-use capability.
            context.startForegroundService(intent);
        } catch (RuntimeException error) {
            if (plan.hasWakeAlarm()) WakeAlarm.schedule(context, pending.id, plan.alarmAtMs);
            pending = null;
            lastError = "无法开始后台播放，请打开应用后重试。";
            Log.w(TAG, "Foreground playback could not be started", error);
        }
        publish();
    }

    private static void publish() {
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tickTask = this::tick;
    private final Runnable deadlineTask = this::stopAtDeadline;
    private final Runnable prepareTimeout = () ->
            finish(currentPosition(), "读取音频超时，请重新导入后重试。", true);
    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (sessionId != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                // Sent before media is rerouted to the speaker.
                headphoneLost();
            }
        }
    };
    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            if (sessionId == null || headphone == null) return;
            for (AudioDeviceInfo device : removed) {
                if (device.getId() == headphone.getId()) {
                    headphoneLost();
                    return;
                }
            }
        }

        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) {
            if (sessionId == null || !gate.waitingForHeadphones()) return;
            for (AudioDeviceInfo device : added) {
                if (device.isSink() && isHeadphone(device)) {
                    headphoneReturned(device);
                    return;
                }
            }
        }
    };

    private LibraryStore store;
    private AudioManager audioManager;
    private NotificationManager notificationManager;
    private MediaSession mediaSession;
    private AudioFocusRequest audioFocus;
    private PowerManager.WakeLock prepareWakeLock, interruptionWakeLock;
    private MediaPlayer player;
    private AudioTrack legacyRouteProbe;
    private boolean noisyRegistered, foreground, chapterPlaying, chapterReady, started;
    private boolean focusSuspended, callActive, checkingRoute, seekingAfterRoute, focusNeedsRequest;
    private long confirmRouteBy;
    private AudioDeviceInfo headphone;
    private AudioManager.OnModeChangedListener modeListener;
    private NapPlan plan;
    private InterruptionGate gate;
    private Book book;
    private String sessionId;
    private long startedAtMs, deadline, startMs, positionMs, lastSavedMs;
    private long chapterStartMs, offsetMs;
    private long focusEpoch;
    private int chapterIndex, lastMetadataIndex = -1;

    private final Runnable retryRoute = () -> {
        if (checkingRoute && sessionId != null && chapterReady && !chapterPlaying && !gate.interrupted()) {
            startPreparedChapter(player);
        }
    };
    private final Runnable routeTimeout = () -> {
        if (checkingRoute && !gate.focusLost) {
            finish(currentPosition(), "未能确认耳机输出，已结束并保留断点。", true);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        active = this;
        store = LibraryStore.get(this);
        audioManager = getSystemService(AudioManager.class);
        notificationManager = getSystemService(NotificationManager.class);
        PowerManager powerManager = getSystemService(PowerManager.class);
        prepareWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NoonListen:prepare");
        prepareWakeLock.setReferenceCounted(false);
        interruptionWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "NoonListen:interruption");
        interruptionWakeLock.setReferenceCounted(false);

        NotificationChannel channel = new NotificationChannel(CHANNEL, "午睡听书播放",
                NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notificationManager.createNotificationChannel(channel);

        mediaSession = new MediaSession(this, TAG);
        mediaSession.setSessionActivity(openAppIntent());
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPause() { pause(PlaybackService.this); }
            @Override public void onStop() { pause(PlaybackService.this); }
            @Override public void onCustomAction(String action, android.os.Bundle extras) {
                if (ACTION_PAUSE.equals(action)) pause(PlaybackService.this);
            }
        }, handler);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PAUSE.equals(action)) {
            String expected = intent.getStringExtra(EXTRA_REQUEST_ID);
            if (expected != null && expected.equals(sessionId)) pause(this);
            if (sessionId == null && pending == null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            if (sessionId == null) stopSelf(startId);
            return START_NOT_STICKY;
        }

        StartRequest request = pending;
        if (request == null || !request.id.equals(intent.getStringExtra(EXTRA_REQUEST_ID))) {
            // A user may cancel while the foreground start is still queued.
            // Fulfill the startForegroundService contract before stopping.
            if (sessionId == null && request == null) {
                try {
                    promote();
                } catch (RuntimeException error) {
                    Log.w(TAG, "Canceled playback could not enter foreground", error);
                }
                finish(0, null, true);
            }
            return START_NOT_STICKY;
        }

        pending = null;
        plan = request.plan;
        deadline = request.deadline;
        sessionId = request.id;
        gate = new InterruptionGate(deadline, plan.settings.reconnectMinutes);
        try {
            // Promote before requesting focus, including on Android 15 and later.
            promote();
            openSession(request);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not open playback session", error);
            finish(currentPosition(), "无法开始播放，请打开应用后重试。", true);
        }
        return START_NOT_STICKY;
    }

    private void promote() {
        if (foreground) return;
        final Notification notification = notification("正在准备音频…");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        foreground = true;
        mediaSession.setActive(true);
    }

    private void openSession(StartRequest request) {
        LibraryStore.State state = store.snapshot();
        if (request.fromNextChapter && (state.book == null || !request.bookId.equals(state.book.id)
                || request.startMs != state.nextChapterStartMs())) {
            finish(0, "书籍或续听位置已改变，请重新选择下一集。", true);
            return;
        }
        Book selected = state.findBook(request.bookId);
        if (selected == null || selected.chapters.isEmpty()) {
            finish(0, "找不到这本书的音频。", true);
            return;
        }
        long start = request.startMs;
        if (request.historyId != null) {
            HistoryEntry target = null;
            for (HistoryEntry item : state.history) {
                if (request.historyId.equals(item.id) && selected.id.equals(item.bookId)) {
                    target = item;
                    break;
                }
            }
            if (target == null || !state.canReplay(target)) {
                finish(0, "找不到这条记录的播放位置。", true);
                return;
            }
        }
        if (start >= selected.durationMs || SystemClock.elapsedRealtime() >= deadline) {
            finish(start, "已到书末或原计划停播时间。", true);
            return;
        }
        if (!requestFocus()) {
            finish(start, "暂时无法取得音频焦点，请结束其他通话或音频后重试。", true);
            return;
        }
        try {
            store.selectReplayBook(selected);
        } catch (IOException error) {
            finish(start, "未能保存这本书的选择，请重试。", true);
            return;
        }
        book = selected;
        startMs = positionMs = lastSavedMs = start;
        startedAtMs = plan.startAtMs;
        lastMetadataIndex = -1;
        Location location = selected.locate(start);
        // Registering audio events can publish immediately, including when replaying a
        // different book in an existing service. Set the chapter before that first update.
        chapterIndex = location.index;
        chapterStartMs = start - location.offsetMs;
        registerAudioEvents();
        if (sessionId == null) return;
        prepareChapter(location.index, location.offsetMs, chapterStartMs);
    }

    private boolean requestFocus() {
        if (audioManager == null) return false;
        long epoch = ++focusEpoch;
        AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(ATTRIBUTES)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (focusEpoch == epoch && sessionId != null) onFocusChange(change);
                }, handler)
                .build();
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return false;
        }
        audioFocus = request;
        return true;
    }

    private void onFocusChange(int change) {
        if (gate.status(SystemClock.elapsedRealtime()) == InterruptionGate.Status.STOP) {
            stopAtDeadline();
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            // Telephony normally requests transient focus. Some routes revoke it
            // entirely. Re-request only after a known call ends, never over the call.
            callActive = isCallMode(audioManager.getMode());
            if (!callActive) {
                finish(currentPosition(), null, true);
                return;
            }
            focusNeedsRequest = focusSuspended = gate.focusLost = true;
            applyInterruption();
            return;
        }
        if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) focusSuspended = true;
        else if (change == AudioManager.AUDIOFOCUS_GAIN) focusSuspended = false;
        else return;
        callActive = isCallMode(audioManager.getMode());
        gate.focusLost = focusSuspended || callActive;
        applyInterruption();
    }

    private void modeChanged(int mode) {
        if (sessionId == null) return;
        if (gate.status(SystemClock.elapsedRealtime()) == InterruptionGate.Status.STOP) {
            stopAtDeadline();
            return;
        }
        callActive = isCallMode(mode);
        if (!callActive && focusNeedsRequest && requestFocus()) {
            focusNeedsRequest = false;
            focusSuspended = false;
        }
        gate.focusLost = focusSuspended || callActive;
        applyInterruption();
    }

    private static boolean isCallMode(int mode) {
        return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
                || mode == AudioManager.MODE_RINGTONE;
    }

    private static boolean isHeadphone(AudioDeviceInfo device) {
        if (device == null) return false;
        switch (device.getType()) {
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:
            case AudioDeviceInfo.TYPE_HEARING_AID:
                return true;
            default:
                return false;
        }
    }

    private void headphoneLost() {
        if (sessionId == null) return;
        long now = SystemClock.elapsedRealtime();
        if (gate.status(now) == InterruptionGate.Status.STOP) {
            stopAtDeadline();
            return;
        }
        gate.headphoneLost(now);
        headphone = null;
        applyInterruption();
    }

    private void headphoneReturned(AudioDeviceInfo device) {
        long now = SystemClock.elapsedRealtime();
        if (gate.status(now) == InterruptionGate.Status.STOP) {
            stopAtDeadline();
            return;
        }
        // When plugged in during a call, the media route cannot be checked until the
        // call releases it. A timely physical reconnection fulfills that deadline.
        confirmRouteBy = gate.focusLost ? InterruptionGate.NO_DEADLINE : gate.headphoneDeadline();
        headphone = device;
        checkingRoute = true;
        gate.headphoneReturned(now);
        applyInterruption();
    }

    private void routeChanged(MediaPlayer source) {
        if (sessionId == null || source != player || !chapterPlaying) return;
        AudioDeviceInfo route = routedDevice(source);
        if (route == null) return;
        if (isHeadphone(route)) {
            headphone = route;
            if (checkingRoute && !seekingAfterRoute) {
                // The muted route check must never move the saved book position. Seek back
                // to the actual breakpoint before unmuting, even if routing took a second.
                seekingAfterRoute = true;
                source.setOnSeekCompleteListener(ready -> {
                    if (ready != player || !chapterPlaying || !checkingRoute || gate.interrupted()) return;
                    seekingAfterRoute = false;
                    if (!isHeadphone(routedDevice(ready))) return;
                    checkingRoute = false;
                    handler.removeCallbacks(routeTimeout);
                    ready.setOnSeekCompleteListener(null);
                    ready.setVolume(1f, 1f);
                });
                source.seekTo(Math.max(0, positionMs - chapterStartMs), MediaPlayer.SEEK_CLOSEST);
            }
        } else if (!checkingRoute && headphone != null && !gate.focusLost) {
            source.setVolume(0f, 0f);
            headphoneLost();
        }
    }

    private void applyInterruption() {
        long now = SystemClock.elapsedRealtime();
        InterruptionGate.Status decision = gate.status(now);
        if (decision == InterruptionGate.Status.STOP) {
            stopAtDeadline();
            return;
        }
        armDeadline(now);
        if (decision == InterruptionGate.Status.WAITING) {
            long until = gate.nextDeadline();
            // A finite reconnect or sleep deadline must fire while locked. An ordinary
            // session waiting only for a phone call does not need an indefinite wake lock.
            if (until != InterruptionGate.NO_DEADLINE) interruptionWakeLock.acquire(until - now + 2_000);
            else releaseInterruptionWakeLock();
            if (chapterPlaying) {
                try {
                    player.pause();
                    if (legacyRouteProbe != null) legacyRouteProbe.pause();
                    positionMs = currentPosition();
                    chapterPlaying = false;
                    if (headphone != null) {
                        checkingRoute = true;
                        if (gate.focusLost) confirmRouteBy = InterruptionGate.NO_DEADLINE;
                    }
                    handler.removeCallbacks(routeTimeout);
                    handler.removeCallbacks(retryRoute);
                    seekingAfterRoute = false;
                    player.setOnSeekCompleteListener(null);
                    checkpoint(false, false);
                } catch (RuntimeException error) {
                    finish(currentPosition(), "音频中断，已保留听到的位置。", true);
                    return;
                }
            }
        } else {
            if (chapterReady && !chapterPlaying && player != null) startPreparedChapter(player);
            releaseInterruptionWakeLock();
        }
        if (book != null) updateMedia(true);
        publish();
    }

    private void registerAudioEvents() {
        if (noisyRegistered) return;
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(noisyReceiver, filter);
        }
        noisyRegistered = true;
        audioManager.registerAudioDeviceCallback(deviceCallback, handler);
        if (Build.VERSION.SDK_INT >= 31) {
            String id = sessionId;
            modeListener = mode -> {
                if (id.equals(sessionId)) modeChanged(mode);
            };
            audioManager.addOnModeChangedListener(getMainExecutor(), modeListener);
        }
        modeChanged(audioManager.getMode());
    }

    private void prepareChapter(int index, long offset, long base) {
        handler.removeCallbacks(prepareTimeout);
        prepareWakeLock.acquire(PREPARE_TIMEOUT_MS + 3_000);
        releasePlayer();
        if (headphone != null) {
            // A fresh MediaPlayer can take the speaker route while the old chapter's
            // headset is disconnecting. Verify the new stream before unmuting it.
            checkingRoute = true;
            seekingAfterRoute = false;
            confirmRouteBy = gate.focusLost ? InterruptionGate.NO_DEADLINE
                    : SystemClock.elapsedRealtime() + gate.reconnectWindow;
        }
        chapterIndex = index;
        chapterStartMs = base;
        offsetMs = offset;
        chapterPlaying = false;

        try {
            MediaPlayer next = new MediaPlayer();
            player = next;
            Chapter chapter = book.chapters.get(index);
            next.setAudioAttributes(ATTRIBUTES);
            next.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            try (FileInputStream audio = new FileInputStream(store.mediaFile(book, chapter))) {
                next.setDataSource(audio.getFD());
            }
            next.setOnErrorListener((source, what, extra) -> {
                if (source == player) {
                    Log.w(TAG, "MediaPlayer error: " + what + "/" + extra);
                    finish(currentPosition(), "无法播放这段音频，已保留听到的位置。", true);
                }
                return true;
            });
            if (Build.VERSION.SDK_INT >= 28) {
                next.addOnRoutingChangedListener(routing -> routeChanged(next), handler);
            } else {
                createLegacyRouteProbe(next);
            }
            next.setOnCompletionListener(this::chapterFinished);
            next.setOnPreparedListener(this::chapterPrepared);
            next.prepareAsync();
            handler.postDelayed(prepareTimeout, PREPARE_TIMEOUT_MS);
            updateMedia(true);
            publish();
        } catch (IOException | RuntimeException error) {
            Log.w(TAG, "Could not prepare chapter", error);
            finish(positionMs, "无法打开音频，请重新导入后重试。", true);
        }
    }

    private void chapterPrepared(MediaPlayer source) {
        if (source != player || sessionId == null) return;
        try {
            if (offsetMs > 0) {
                source.setOnSeekCompleteListener(this::startPreparedChapter);
                // Start after the asynchronous seek so replay never begins at chapter zero.
                source.seekTo(offsetMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                startPreparedChapter(source);
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not seek to chapter position", error);
            finish(currentPosition(), "无法定位到收听位置，请重新导入音频后重试。", true);
        }
    }

    private void startPreparedChapter(MediaPlayer source) {
        if (source != player || sessionId == null) return;
        handler.removeCallbacks(prepareTimeout);
        chapterReady = true;
        if (SystemClock.elapsedRealtime() >= gate.nextDeadline()) {
            stopAtDeadline();
            return;
        }
        if (gate.interrupted()) {
            releasePrepareWakeLock();
            updateMedia(true);
            publish();
            return;
        }
        try {
            source.setOnSeekCompleteListener(null);
            if (checkingRoute && headphone != null) {
                if (Build.VERSION.SDK_INT >= 28) source.setPreferredDevice(headphone);
                else if (legacyRouteProbe == null) {
                    finish(positionMs, "无法确认耳机输出，已保留实际停点。", true);
                    return;
                }
                source.setVolume(0f, 0f);
                handler.removeCallbacks(routeTimeout);
                long now = SystemClock.elapsedRealtime();
                if (confirmRouteBy == InterruptionGate.NO_DEADLINE) confirmRouteBy = now + gate.reconnectWindow;
                handler.postDelayed(routeTimeout, Math.max(0, confirmRouteBy - now));
            } else {
                source.setVolume(1f, 1f);
            }
            if (legacyRouteProbe != null) legacyRouteProbe.play();
            source.start();
            chapterPlaying = true;
            routeChanged(source);
            releasePrepareWakeLock();
            if (!started) {
                started = true;
                handler.postDelayed(tickTask, PROGRESS_INTERVAL_MS);
            }
            updateMedia(true);
            publish();
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not start prepared audio", error);
            finish(currentPosition(), "未能开始播放，请重试。", true);
        }
    }

    private void chapterFinished(MediaPlayer source) {
        if (source != player || sessionId == null || !started || !chapterPlaying) return;
        if (checkingRoute) {
            // The short chapter may end while probing a still-muted route. Keep the
            // actual breakpoint, and retry from there until the existing deadline.
            chapterPlaying = false;
            seekingAfterRoute = false;
            source.setOnSeekCompleteListener(null);
            source.seekTo(Math.max(0, positionMs - chapterStartMs), MediaPlayer.SEEK_CLOSEST);
            handler.postDelayed(retryRoute, PROGRESS_INTERVAL_MS);
            return;
        }
        long boundary = chapterStartMs + book.chapters.get(chapterIndex).durationMs;
        positionMs = boundary;
        if (plan.endsAtChapter()) {
            // This callback is from the actually played chapter, including a history/next-chapter start.
            finish(boundary, null, true, true);
            return;
        }
        if (SystemClock.elapsedRealtime() >= deadline) {
            stopAtDeadline();
            return;
        }
        if (chapterIndex + 1 >= book.chapters.size()) {
            finish(positionMs, null, true);
            return;
        }
        checkpoint(false, false);
        prepareChapter(chapterIndex + 1, 0, boundary);
    }

    private long currentPosition() {
        if (book == null || !chapterPlaying || checkingRoute || player == null) return positionMs;
        try {
            long chapterDuration = book.chapters.get(chapterIndex).durationMs;
            long played = Math.min(chapterDuration, Math.max(0, player.getCurrentPosition()));
            return Math.min(book.durationMs, Math.max(positionMs, chapterStartMs + played));
        } catch (RuntimeException error) {
            return positionMs;
        }
    }

    private void tick() {
        if (!started) return;
        if (SystemClock.elapsedRealtime() >= gate.nextDeadline()) {
            stopAtDeadline();
            return;
        }
        if ((Build.VERSION.SDK_INT < 31 && gate.focusLost) || focusNeedsRequest) {
            modeChanged(audioManager.getMode());
            if (sessionId == null) return;
        }
        if (chapterPlaying) {
            routeChanged(player);
            positionMs = currentPosition();
            checkpoint(false, false);
        }
        publish();
        if (started) handler.postDelayed(tickTask, PROGRESS_INTERVAL_MS);
    }

    private void armDeadline(long now) {
        handler.removeCallbacks(deadlineTask);
        long target = gate.nextDeadline();
        if (target != InterruptionGate.NO_DEADLINE) handler.postDelayed(deadlineTask, Math.max(0, target - now));
    }

    private void stopAtDeadline() {
        if (sessionId == null) return;
        long now = SystemClock.elapsedRealtime();
        if (now < gate.nextDeadline()) {
            // A queued sleep callback may arrive after this session switched to ordinary playback.
            armDeadline(now);
            return;
        }
        finish(currentPosition(), null, true, plan.hasDeadline() && now >= deadline
                && chapterPlaying && !checkingRoute && !gate.interrupted());
    }

    private void checkpoint(boolean force, boolean reachedTarget) {
        if (!started
                || (!force && positionMs - lastSavedMs < SAVE_INTERVAL_MS)) return;
        try {
            store.saveProgress(new HistoryEntry(sessionId, book, startedAtMs,
                    Math.max(startedAtMs, System.currentTimeMillis()), startMs, positionMs,
                    plan.nextPosition(startMs, positionMs, reachedTarget), reachedTarget && plan.endsAtChapter()));
            lastSavedMs = positionMs;
        } catch (IOException | RuntimeException error) {
            if (force) {
                Log.w(TAG, "Could not save playback progress", error);
                lastError = "未能保存收听记录和进度，请检查手机剩余空间。";
            }
        }
    }

    private void finish(long stoppedAt, String error, boolean requestStop) {
        finish(stoppedAt, error, requestStop, false);
    }

    private void finish(long stoppedAt, String error, boolean requestStop, boolean reachedTarget) {
        // Pause/release before writing so the persisted position is the stop point.
        // Keep the CPU awake for the final write after MediaPlayer releases its lock.
        if (started) prepareWakeLock.acquire(5_000);
        if (chapterPlaying && player != null) {
            try {
                player.pause();
                stoppedAt = Math.max(stoppedAt, currentPosition());
            } catch (RuntimeException ignored) {}
        }
        releasePlayer();
        handler.removeCallbacks(tickTask);
        handler.removeCallbacks(retryRoute);
        handler.removeCallbacks(routeTimeout);
        handler.removeCallbacks(deadlineTask);
        handler.removeCallbacks(prepareTimeout);
        if (book != null) positionMs = Math.max(0, Math.min(book.durationMs, stoppedAt));
        if (error != null) lastError = error;
        checkpoint(true, reachedTarget);
        if (sessionId != null && plan.hasWakeAlarm()) WakeAlarm.schedule(this, sessionId, plan.alarmAtMs);
        releasePrepareWakeLock();
        releaseInterruptionWakeLock();

        started = false;
        callActive = false;
        focusNeedsRequest = false;
        seekingAfterRoute = false;
        focusSuspended = false;
        checkingRoute = false;
        headphone = null;
        chapterPlaying = false;
        sessionId = null;
        book = null;
        deadline = 0;
        ++focusEpoch;
        if (audioFocus != null) {
            audioManager.abandonAudioFocusRequest(audioFocus);
            audioFocus = null;
        }
        if (noisyRegistered) {
            unregisterReceiver(noisyReceiver);
            audioManager.unregisterAudioDeviceCallback(deviceCallback);
            if (Build.VERSION.SDK_INT >= 31 && modeListener != null) {
                audioManager.removeOnModeChangedListener(modeListener);
                modeListener = null;
            }
            noisyRegistered = false;
        }
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setState(PlaybackState.STATE_STOPPED, positionMs, 0).build());
        mediaSession.setActive(false);
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
        }
        if (requestStop) stopSelf();
        publish();
    }

    private AudioDeviceInfo routedDevice(MediaPlayer media) {
        if (Build.VERSION.SDK_INT >= 28) return media.getRoutedDevice();
        return legacyRouteProbe != null ? legacyRouteProbe.getRoutedDevice() : null;
    }

    /** Android 8.x only exposes actual playback routing on AudioTrack. Use a silent track
     * with the same media attributes and session, following the same system default route. */
    private void createLegacyRouteProbe(MediaPlayer media) {
        short[] silence = new short[2048];
        try {
            AudioFormat format = new AudioFormat.Builder().setSampleRate(16000)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build();
            legacyRouteProbe = new AudioTrack.Builder().setAudioAttributes(ATTRIBUTES)
                    .setAudioFormat(format).setTransferMode(AudioTrack.MODE_STATIC)
                    .setSessionId(media.getAudioSessionId()).setBufferSizeInBytes(silence.length * 2).build();
            if (legacyRouteProbe.write(silence, 0, silence.length) != silence.length
                    || legacyRouteProbe.setLoopPoints(0, silence.length, -1) != AudioTrack.SUCCESS) {
                throw new IllegalStateException("Could not initialize silent routing track");
            }
            legacyRouteProbe.addOnRoutingChangedListener(routing -> routeChanged(media), handler);
        } catch (RuntimeException error) {
            if (legacyRouteProbe != null) legacyRouteProbe.release();
            legacyRouteProbe = null;
            Log.w(TAG, "Media route unavailable on Android 8; headphone resume requires confirmation", error);
        }
    }

    private void releasePlayer() {
        if (legacyRouteProbe != null) {
            legacyRouteProbe.release();
            legacyRouteProbe = null;
        }
        MediaPlayer old = player;
        player = null;
        chapterPlaying = false;
        chapterReady = false;
        if (old != null) old.release();
    }

    private void releasePrepareWakeLock() {
        if (prepareWakeLock.isHeld()) prepareWakeLock.release();
    }

    private void releaseInterruptionWakeLock() {
        if (interruptionWakeLock.isHeld()) interruptionWakeLock.release();
    }

    private void updateMedia(boolean updateNotification) {
        if (book == null) return;
        Chapter chapter = book.chapters.get(chapterIndex);
        if (lastMetadataIndex != chapterIndex) {
            mediaSession.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, chapter.title)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, book.title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, chapter.durationMs)
                    .build());
            lastMetadataIndex = chapterIndex;
        }
        int state = chapterPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_BUFFERING;
        PlaybackState.Builder controls = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_STOP)
                .setState(state, Math.max(0, positionMs - chapterStartMs), chapterPlaying ? 1 : 0,
                        SystemClock.elapsedRealtime());
        // Android 13+ replaces the primary control with a spinner while waiting.
        if (!chapterPlaying) controls.addCustomAction(ACTION_PAUSE, "结束收听", android.R.drawable.ic_media_pause);
        mediaSession.setPlaybackState(controls.build());
        if (updateNotification && foreground) {
            String detail = chapter.title;
            if (gate.interrupted()) detail = plan.hasDeadline() && started ? "音频暂时中断，计时继续" : "等待音频恢复…";
            notificationManager.notify(NOTIFICATION_ID, notification(detail));
        }
    }

    private PendingIntent openAppIntent() {
        Intent launch = new Intent(this, MainActivity.class).setFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification notification(String chapter) {
        Intent pause = new Intent(this, PlaybackService.class).setAction(ACTION_PAUSE)
                .setData(android.net.Uri.parse("noonlisten://finish/" + sessionId))
                .putExtra(EXTRA_REQUEST_ID, sessionId);
        PendingIntent action = PendingIntent.getService(this, 1, pause,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_noon_notification)
                .setContentTitle("午睡听书")
                .setContentText(chapter)
                .setContentIntent(openAppIntent())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                        "结束收听", action).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0))
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        finish(currentPosition(), null, false);
        mediaSession.release();
        if (active == this) active = null;
        super.onDestroy();
    }
}
