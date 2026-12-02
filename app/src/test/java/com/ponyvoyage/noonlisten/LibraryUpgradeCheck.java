package com.ponyvoyage.noonlisten;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

/** Run with the Android org.json implementation (Android platform or Robolectric android-all). */
public final class LibraryUpgradeCheck {
    public static void main(String[] args) throws Exception {
        String id = "c5ed200b-5b84-49d6-b810-d19d41f06a38";
        String oldJson = "{\"schemaVersion\":1,\"positionMs\":3000000,\"listenMinutes\":20,\"rewindMinutes\":10,"
                + "\"book\":{\"id\":\"" + id + "\",\"title\":\"旧书\",\"chapters\":["
                + "{\"title\":\"第一章\",\"filename\":\"1.mp3\",\"durationMs\":1920000},"
                + "{\"title\":\"第二章\",\"filename\":\"2.mp3\",\"durationMs\":1200000}]},"
                + "\"history\":[{\"id\":\"old-session\",\"bookId\":\"" + id + "\",\"startedAtMs\":10,\"endedAtMs\":20,"
                + "\"startMs\":1800000,\"endMs\":3000000,\"startChapter\":1,\"endChapter\":2,"
                + "\"startTitle\":\"第一章\",\"endTitle\":\"第二章\",\"startChapterMs\":1800000,\"endChapterMs\":1080000}]}";
        LibraryStore.State old = LibraryStore.decode(new JSONObject(oldJson));
        require(old.positionMs == 3000000 && old.resumeMs == 2400000, "migrated progress");
        require(old.settings.maxPlayMinutes == 25 && old.settings.replayPercent == 40, "new defaults");
        require(old.settings.regularWindowEnabled && old.settings.regularStartMinutes == 690,
                "legacy file gets default 11:30 regular window");
        HistoryEntry entry = old.history.get(0);
        require(entry.startMs == 1800000 && entry.endChapter == 2 && entry.resumeMs == -1 && old.canReplay(entry), "old replay");
        LibraryStore.State reloaded = LibraryStore.decode(new JSONObject(new String(LibraryStore.encode(old), StandardCharsets.UTF_8)));
        require(reloaded.positionMs == old.positionMs && reloaded.resumeMs == old.resumeMs, "no repeated rewind");
        require(reloaded.history.get(0).startMs == entry.startMs, "original start retained");
        Book other = new Book("bc98c643-b74c-4d7d-bde7-796a8228ae12", "另一本", old.book.chapters);
        Map<String, Book> archived = new LinkedHashMap<>();
        archived.put(old.book.id, old.book);
        NapSettings settings = new NapSettings(780, 3, 50, 15, 40, 10, 1, false, 735);
        LibraryStore.State archivedState = new LibraryStore.State(other, 12000, 12000, settings, old.history, archived);
        LibraryStore.State result = LibraryStore.decode(new JSONObject(new String(LibraryStore.encode(archivedState), StandardCharsets.UTF_8)));
        require(result.canReplay(entry) && result.findBook(entry.bookId).id.equals(old.book.id), "archive restored");
        require(result.findBook(entry.bookId).locate(entry.startMs).offsetMs == entry.startChapterMs, "replay chapter");
        require(result.settings.playPercent == 50 && result.settings.maxPlayMinutes == 15 && result.settings.reconnectMinutes == 1,
                "settings persisted");
        require(!result.settings.regularWindowEnabled && result.settings.regularStartMinutes == 735,
                "disabled window and custom start survive round trip");
        JSONObject previousRelease = new JSONObject(new String(LibraryStore.encode(archivedState), StandardCharsets.UTF_8));
        previousRelease.put("schemaVersion", 2);
        JSONObject previousSettings = new JSONObject()
                .put("wakeMinutes", 780).put("delayMinutes", 3).put("playPercent", 50)
                .put("maxPlayMinutes", 15).put("replayPercent", 40).put("awakeMinutes", 10)
                .put("reconnectMinutes", 1);
        previousRelease.put("napSettings", previousSettings);
        LibraryStore.State upgrade = LibraryStore.decode(previousRelease);
        require(upgrade.positionMs == 12000 && upgrade.resumeMs == 12000 && upgrade.canReplay(upgrade.history.get(0)),
                "1.2.1 actual, suggested position and archived history survive upgrade");
        require(upgrade.settings.playPercent == 50 && upgrade.settings.maxPlayMinutes == 15
                && upgrade.settings.reconnectMinutes == 1 && upgrade.settings.regularWindowEnabled
                && upgrade.settings.regularStartMinutes == 690, "keep existing settings while adding the default window");
        System.out.println("PASS legacy JSON migration, round-trip settings, book progress and archived cross-book replay");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
