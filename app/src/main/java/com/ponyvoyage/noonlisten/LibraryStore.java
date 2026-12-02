package com.ponyvoyage.noonlisten;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class LibraryStore {
    private static final int SCHEMA_VERSION = 2;
    private static final Set<String> AUDIO_EXTENSIONS = new HashSet<>(Arrays.asList(
            "mp3", "m4a", "m4b", "aac", "wav", "aif", "aiff", "flac", "ogg",
            "oga", "opus", "mp4", "amr", "mid", "midi", "webm", "3gp"));
    private static LibraryStore instance;
    private final ContentResolver resolver;
    private final AtomicFile stateFile;
    private final File audioRoot;
    private final AtomicBoolean importing = new AtomicBoolean();
    private State state;
    private String loadError;

    static synchronized LibraryStore get(Context context) {
        if (instance == null) instance = new LibraryStore(context.getApplicationContext());
        return instance;
    }

    static final class State {
        final Book book;
        final long positionMs, resumeMs;
        final NapSettings settings;
        final List<HistoryEntry> history;
        final Map<String, Book> archived;

        State(Book book, long positionMs, long resumeMs, NapSettings settings,
              List<HistoryEntry> history, Map<String, Book> archived) {
            this.book = book;
            this.positionMs = book == null ? 0 : Math.max(0, Math.min(positionMs, book.durationMs));
            this.resumeMs = book == null ? 0 : Math.max(0, Math.min(resumeMs, book.durationMs));
            this.settings = settings;
            this.history = Collections.unmodifiableList(new ArrayList<>(history));
            this.archived = Collections.unmodifiableMap(new LinkedHashMap<>(archived));
        }

        Book findBook(String id) {
            return book != null && book.id.equals(id) ? book : archived.get(id);
        }

        boolean canReplay(HistoryEntry entry) {
            Book source = findBook(entry.bookId);
            return source != null && entry.startMs >= 0 && entry.startMs < source.durationMs;
        }

        long nextChapterStartMs() {
            if (book == null || resumeMs >= positionMs || positionMs >= book.durationMs) return -1;
            Location actual = book.locate(positionMs);
            return actual.offsetMs == 0 && book.locate(resumeMs).index == actual.index - 1
                    ? positionMs : -1;
        }
    }

    private LibraryStore(Context context) {
        resolver = context.getContentResolver();
        stateFile = new AtomicFile(new File(context.getFilesDir(), "book.json"));
        audioRoot = new File(context.getFilesDir(), "audio");
        state = new State(null, 0, 0, NapSettings.DEFAULT, Collections.emptyList(), Collections.emptyMap());
        try {
            state = decode(new JSONObject(new String(stateFile.readFully(), StandardCharsets.UTF_8)));
        } catch (FileNotFoundException e) {
            if (stateFile.getBaseFile().exists()) {
                loadError = "无法读取原来的收听记录。原文件已保留，请先导出备份。";
            }
        } catch (IOException | JSONException | RuntimeException e) {
            loadError = "无法读取原来的收听记录。原文件已保留，请先导出备份。";
        }
    }

    synchronized State snapshot() { return state; }
    synchronized String loadError() { return loadError; }
    File mediaFile(Book book, Chapter chapter) {
        return new File(new File(audioRoot, book.id), chapter.filename);
    }

    synchronized void setSettings(NapSettings settings) {
        try {
            commit(new State(state.book, state.positionMs, state.resumeMs, settings, state.history, state.archived));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void selectBook(Book book, long position, long resume) throws IOException {
        Map<String, Book> archived = new LinkedHashMap<>(state.archived);
        if (state.book != null) archived.put(state.book.id, state.book);
        archived.remove(book.id);
        commit(new State(book, position, resume, state.settings, state.history, archived));
    }

    synchronized void selectReplayBook(Book book) throws IOException {
        if (state.book != null && state.book.id.equals(book.id)) return;
        if (!state.archived.containsKey(book.id)) throw new IOException("这条记录的音频不可用。");
        for (HistoryEntry entry : state.history) {
            if (entry.bookId.equals(book.id)) {
                selectBook(book, entry.endMs, entry.resumeMs >= 0 ? entry.resumeMs : entry.endMs);
                return;
            }
        }
        selectBook(book, 0, 0);
    }

    synchronized void saveProgress(HistoryEntry entry) throws IOException {
        if (state.book == null || !state.book.id.equals(entry.bookId)) return;
        List<HistoryEntry> history = new ArrayList<>(state.history.size() + 1);
        history.add(entry);
        for (HistoryEntry item : state.history) if (!item.id.equals(entry.id)) history.add(item);
        commit(new State(state.book, entry.endMs, entry.resumeMs, state.settings, history, state.archived));
    }

    void exportHistory(Uri uri) throws IOException {
        byte[] bytes;
        synchronized (this) {
            try {
                bytes = stateFile.readFully();
            } catch (FileNotFoundException e) {
                if (loadError != null) throw e;
                bytes = encode(state);
            }
        }
        try (OutputStream stream = resolver.openOutputStream(uri, "wt")) {
            if (stream == null) throw new IOException("无法打开导出位置。");
            stream.write(bytes);
        }
    }

    private void commit(State next) throws IOException {
        if (loadError != null) throw new IOException(loadError);
        byte[] bytes = encode(next);
        FileOutputStream stream = stateFile.startWrite();
        try {
            stream.write(bytes);
            stream.getFD().sync();
        } catch (IOException | RuntimeException e) {
            stateFile.failWrite(stream);
            throw e;
        }
        stateFile.finishWrite(stream);
        state = next;
    }

    static byte[] encode(State state) throws IOException {
        try {
            JSONObject json = new JSONObject()
                    .put("schemaVersion", SCHEMA_VERSION)
                    .put("positionMs", state.positionMs)
                    .put("resumeMs", state.resumeMs)
                    .put("napSettings", encodeSettings(state.settings));
            if (state.book != null) json.put("book", encodeBook(state.book));
            JSONArray archived = new JSONArray();
            for (Book item : state.archived.values()) archived.put(encodeBook(item));
            json.put("archivedBooks", archived);
            JSONArray history = new JSONArray();
            for (HistoryEntry item : state.history) {
                history.put(new JSONObject().put("id", item.id).put("bookId", item.bookId)
                        .put("startedAtMs", item.startedAtMs).put("endedAtMs", item.endedAtMs)
                        .put("startMs", item.startMs).put("endMs", item.endMs).put("resumeMs", item.resumeMs)
                        .put("startTitle", item.startTitle).put("endTitle", item.endTitle)
                        .put("startChapter", item.startChapter).put("endChapter", item.endChapter)
                        .put("startChapterMs", item.startChapterMs).put("endChapterMs", item.endChapterMs));
            }
            return json.put("history", history).toString(2).getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            throw new IOException("无法保存收听记录。", e);
        }
    }

    private static JSONObject encodeSettings(NapSettings settings) throws JSONException {
        return new JSONObject().put("wakeMinutes", settings.wakeMinutes).put("delayMinutes", settings.delayMinutes)
                .put("playPercent", settings.playPercent).put("maxPlayMinutes", settings.maxPlayMinutes)
                .put("replayPercent", settings.replayPercent).put("awakeMinutes", settings.awakeMinutes)
                .put("reconnectMinutes", settings.reconnectMinutes)
                .put("regularWindowEnabled", settings.regularWindowEnabled)
                .put("regularStartMinutes", settings.regularStartMinutes);
    }

    private static JSONObject encodeBook(Book book) throws JSONException {
        JSONArray chapters = new JSONArray();
        for (Chapter chapter : book.chapters) {
            chapters.put(new JSONObject().put("title", chapter.title).put("filename", chapter.filename)
                    .put("durationMs", chapter.durationMs));
        }
        return new JSONObject().put("id", book.id).put("title", book.title).put("chapters", chapters);
    }

    private static Book decodeBook(JSONObject selection) throws JSONException {
        List<Chapter> chapters = new ArrayList<>();
        JSONArray items = selection.getJSONArray("chapters");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String filename = item.getString("filename");
            if (!filename.matches("[0-9]+\\.[a-z0-9]+")) throw new JSONException("Invalid chapter path");
            chapters.add(new Chapter(item.getString("title"), filename, item.getLong("durationMs")));
        }
        return new Book(UUID.fromString(selection.getString("id")).toString(), selection.getString("title"), chapters);
    }

    static State decode(JSONObject json) throws JSONException {
        int version = json.getInt("schemaVersion");
        if (version < 1 || version > SCHEMA_VERSION) throw new JSONException("Unsupported format");
        Book book = json.has("book") ? decodeBook(json.getJSONObject("book")) : null;
        Map<String, Book> archived = new LinkedHashMap<>();
        JSONArray archive = json.optJSONArray("archivedBooks");
        if (archive != null) {
            for (int i = 0; i < archive.length(); i++) {
                Book saved = decodeBook(archive.getJSONObject(i));
                archived.put(saved.id, saved);
            }
        }
        List<HistoryEntry> history = new ArrayList<>();
        JSONArray items = json.getJSONArray("history");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            history.add(new HistoryEntry(item.getString("bookId"), item.getString("id"),
                    item.getLong("startedAtMs"), item.getLong("endedAtMs"),
                    item.getLong("startMs"), item.getLong("endMs"), item.optLong("resumeMs", -1),
                    item.getInt("startChapter"), item.getInt("endChapter"),
                    item.getString("startTitle"), item.getString("endTitle"),
                    item.getLong("startChapterMs"), item.getLong("endChapterMs")));
        }
        NapSettings settings = NapSettings.DEFAULT;
        JSONObject fields = json.optJSONObject("napSettings");
        if (fields != null) {
            settings = new NapSettings(fields.getInt("wakeMinutes"), fields.getInt("delayMinutes"),
                    fields.getInt("playPercent"), fields.getInt("maxPlayMinutes"), fields.getInt("replayPercent"),
                    fields.getInt("awakeMinutes"), fields.getInt("reconnectMinutes"),
                    fields.has("regularWindowEnabled") ? fields.getBoolean("regularWindowEnabled") : true,
                    fields.has("regularStartMinutes") ? fields.getInt("regularStartMinutes") : NapSettings.DEFAULT_REGULAR_START);
        }
        long actual = json.optLong("positionMs");
        long resume = json.optLong("resumeMs", actual);
        if (version == 1 && book != null && actual < book.durationMs) {
            int oldRewind = Math.min(60, Math.max(0, json.optInt("rewindMinutes", 10)));
            resume = Math.max(0, actual - oldRewind * NapPlan.MINUTE);
        }
        return new State(book, actual, resume, settings, history, archived);
    }

    private static final class Candidate {
        final Uri uri;
        final String name, order;
        Candidate(Uri uri, String name, String order) {
            this.uri = uri;
            this.name = name;
            this.order = order;
        }
    }

    void importFolder(Uri tree) throws IOException {
        try {
            String id = DocumentsContract.getTreeDocumentId(tree);
            Uri directory = DocumentsContract.buildDocumentUriUsingTree(tree, id);
            List<Candidate> candidates = new ArrayList<>();
            gather(tree, id, "", new HashSet<>(), candidates, 0);
            importCandidates(displayName(directory, "本地有声书"), candidates);
        } catch (SecurityException | IllegalArgumentException e) {
            throw new IOException("无法访问这个文件夹，请在系统文件选择器中重新选择。", e);
        }
    }

    void importFiles(List<Uri> files) throws IOException {
        try {
            List<Candidate> candidates = new ArrayList<>();
            for (Uri uri : files) {
                String name = displayName(uri, "音频");
                if (isAudio(name, resolver.getType(uri))) candidates.add(new Candidate(uri, name, name));
            }
            importCandidates("本地有声书", candidates);
        } catch (SecurityException | IllegalArgumentException e) {
            throw new IOException("无法访问所选音频，请在系统文件选择器中重新选择。", e);
        }
    }

    private void gather(Uri tree, String id, String prefix, Set<String> visited,
                        List<Candidate> out, int depth) throws IOException {
        if (depth > 64 || !visited.add(id)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        List<String[]> entries = new ArrayList<>();
        try (Cursor cursor = resolver.query(children, columns, null, null, null)) {
            if (cursor == null) throw new IOException("无法列出所选文件夹的内容。");
            while (cursor.moveToNext()) entries.add(new String[]{cursor.getString(0),
                    cursor.getString(1), cursor.getString(2)});
        }
        for (String[] row : entries) {
            String name = row[1];
            if (row[0] == null || name == null || name.startsWith(".")) continue;
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(row[2])) {
                gather(tree, row[0], prefix + name + "/", visited, out, depth + 1);
            } else if (isAudio(name, row[2])) {
                out.add(new Candidate(DocumentsContract.buildDocumentUriUsingTree(tree, row[0]),
                        name, prefix + name));
            }
        }
    }

    private String displayName(Uri uri, String fallback) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        }
        return fallback;
    }

    private void importCandidates(String title, List<Candidate> candidates) throws IOException {
        if (candidates.isEmpty()) throw new IOException("没找到音频。请选含 MP3、M4A 或 M4B 的文件或文件夹。");
        synchronized (this) {
            if (loadError != null) throw new IOException(loadError);
        }
        if (!importing.compareAndSet(false, true)) throw new IOException("正在导入，请稍等。");
        File folder = new File(audioRoot, UUID.randomUUID().toString());
        boolean committed = false;
        try {
            if (!folder.mkdirs()) throw new IOException("无法创建保存音频的目录。");
            candidates.sort((a, b) -> {
                int order = compareNatural(a.order, b.order);
                return order == 0 ? a.uri.toString().compareTo(b.uri.toString()) : order;
            });
            Set<Uri> seen = new HashSet<>();
            List<Chapter> chapters = new ArrayList<>();
            byte[] buffer = new byte[128 * 1024];
            for (Candidate item : candidates) {
                if (!seen.add(item.uri)) continue;
                String ext = extension(item.name);
                String localName = (chapters.size() + 1) + "." + (ext.matches("[a-z0-9]{1,8}") ? ext : "audio");
                File local = new File(folder, localName);
                long duration;
                try (InputStream in = resolver.openInputStream(item.uri);
                     OutputStream out = new FileOutputStream(local)) {
                    if (in == null) throw new IOException("无法读取文件。");
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                } catch (IOException | SecurityException e) {
                    throw new IOException("无法复制「" + item.name + "」。请检查文件是否已下载和手机空间是否足够。", e);
                }
                MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(local.getAbsolutePath());
                    duration = Long.parseLong(retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_DURATION));
                    if (duration <= 0 || !"yes".equalsIgnoreCase(retriever.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))) throw new IllegalArgumentException();
                } catch (RuntimeException e) {
                    throw new IOException("无法读取「" + item.name + "」的音频。请先确认文件能够播放。", e);
                } finally {
                    try { retriever.release(); } catch (Exception ignored) { }
                }
                int dot = item.name.lastIndexOf('.');
                chapters.add(new Chapter(dot > 0 ? item.name.substring(0, dot) : item.name, localName, duration));
            }
            synchronized (this) {
                selectBook(new Book(folder.getName(), title, chapters), 0, 0);
                committed = true;
            }
        } finally {
            try { if (!committed) deleteTree(folder); }
            finally { importing.set(false); }
        }
    }

    private static void deleteTree(File folder) {
        File[] children = folder.listFiles();
        if (children != null) for (File file : children) file.delete();
        folder.delete();
    }

    private static boolean isAudio(String name, String mime) {
        return (mime != null && mime.startsWith("audio/")) || AUDIO_EXTENSIONS.contains(extension(name));
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    static int compareNatural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char left = a.charAt(i), right = b.charAt(j);
            if (digit(left) && digit(right)) {
                int endA = i, endB = j;
                while (endA < a.length() && digit(a.charAt(endA))) endA++;
                while (endB < b.length() && digit(b.charAt(endB))) endB++;
                while (i < endA - 1 && a.charAt(i) == '0') i++;
                while (j < endB - 1 && b.charAt(j) == '0') j++;
                int lengthOrder = Integer.compare(endA - i, endB - j);
                if (lengthOrder != 0) return lengthOrder;
                while (i < endA) {
                    int numberOrder = Character.compare(a.charAt(i++), b.charAt(j++));
                    if (numberOrder != 0) return numberOrder;
                }
            } else {
                int order = Character.compare(Character.toLowerCase(left), Character.toLowerCase(right));
                if (order != 0) return order;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }
}
