package com.ponyvoyage.noonlisten;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Book {
    final String id, title;
    final long durationMs;
    final List<Chapter> chapters;
    private final long[] starts;

    Book(String id, String title, List<Chapter> chapters) {
        if (chapters.isEmpty()) throw new IllegalArgumentException("Empty book");
        this.id = id;
        this.title = title;
        this.chapters = Collections.unmodifiableList(new ArrayList<>(chapters));
        starts = new long[chapters.size()];
        long total = 0;
        for (int i = 0; i < starts.length; i++) {
            starts[i] = total;
            total = Math.addExact(total, chapters.get(i).durationMs);
        }
        durationMs = total;
    }

    Location locate(long ms) {
        long position = Math.max(0, Math.min(ms, durationMs));
        int low = 0, high = starts.length - 1;
        while (low < high) {
            int mid = low + (high - low + 1) / 2;
            if (starts[mid] <= position) low = mid;
            else high = mid - 1;
        }
        return new Location(low, position - starts[low]);
    }

    long positionOf(int index, long offsetMs) {
        return starts[index] + Math.max(0, Math.min(offsetMs, chapters.get(index).durationMs));
    }
}

final class Chapter {
    final String title, filename;
    final long durationMs;

    Chapter(String title, String filename, long durationMs) {
        if (durationMs <= 0) throw new IllegalArgumentException("Invalid duration");
        this.title = title;
        this.filename = filename;
        this.durationMs = durationMs;
    }
}

final class Location {
    final int index;
    final long offsetMs;

    Location(int index, long offsetMs) {
        this.index = index;
        this.offsetMs = offsetMs;
    }
}

final class HistoryEntry {
    final String bookId, id, startTitle, endTitle;
    final long startedAtMs, endedAtMs, startMs, endMs, resumeMs, startChapterMs, endChapterMs;
    final int startChapter, endChapter;

    HistoryEntry(String id, Book book, long startedAtMs, long endedAtMs, long startMs, long endMs, long resumeMs) {
        this(id, book, startedAtMs, endedAtMs, startMs, endMs, resumeMs, false);
    }

    HistoryEntry(String id, Book book, long startedAtMs, long endedAtMs, long startMs,
                 long endMs, long resumeMs, boolean completedChapter) {
        this(id, book, startedAtMs, endedAtMs, book.locate(startMs),
                completedChapter ? chapterEnd(book, endMs) : book.locate(endMs), resumeMs);
    }

    private static Location chapterEnd(Book book, long endMs) {
        // At a shared boundary, record the end of the chapter that actually played.
        int index = book.locate(endMs - 1).index;
        return new Location(index, endMs - book.positionOf(index, 0));
    }

    private HistoryEntry(String id, Book book, long startedAtMs, long endedAtMs,
                         Location start, Location end, long resumeMs) {
        this(book.id, id, startedAtMs, endedAtMs,
                book.positionOf(start.index, start.offsetMs), book.positionOf(end.index, end.offsetMs), resumeMs,
                start.index + 1, end.index + 1, book.chapters.get(start.index).title,
                book.chapters.get(end.index).title, start.offsetMs, end.offsetMs);
    }

    HistoryEntry(String bookId, String id, long startedAtMs, long endedAtMs, long startMs,
                 long endMs, long resumeMs, int startChapter, int endChapter, String startTitle,
                 String endTitle, long startChapterMs, long endChapterMs) {
        this.bookId = bookId;
        this.id = id;
        this.startedAtMs = startedAtMs;
        this.endedAtMs = Math.max(startedAtMs, endedAtMs);
        this.startMs = startMs;
        this.endMs = endMs;
        this.resumeMs = resumeMs;
        this.startChapter = startChapter;
        this.endChapter = endChapter;
        this.startTitle = startTitle;
        this.endTitle = endTitle;
        this.startChapterMs = startChapterMs;
        this.endChapterMs = endChapterMs;
    }
}
