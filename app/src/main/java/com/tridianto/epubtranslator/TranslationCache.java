package com.tridianto.epubtranslator;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TranslationCache extends SQLiteOpenHelper {

    private static final String DB_NAME = "epub_translator_cache.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_SEGMENTS = "segments";
    private static final String TABLE_PROGRESS = "progress";

    private static TranslationCache instance;

    public static final class BookProgress {
        public final String bookId;
        public final String fileName;
        public final int doneChapters;
        public final int totalChapters;
        public final int doneSegments;
        public final int totalSegments;
        public final String outputPath;
        public final long updatedAt;

        public BookProgress(
                String bookId,
                String fileName,
                int doneChapters,
                int totalChapters,
                int doneSegments,
                int totalSegments,
                String outputPath,
                long updatedAt) {
            this.bookId = bookId;
            this.fileName = fileName;
            this.doneChapters = doneChapters;
            this.totalChapters = totalChapters;
            this.doneSegments = doneSegments;
            this.totalSegments = totalSegments;
            this.outputPath = outputPath;
            this.updatedAt = updatedAt;
        }
    }

    public static synchronized TranslationCache getInstance(Context context) {
        if (instance == null) {
            instance = new TranslationCache(context.getApplicationContext());
        }
        return instance;
    }

    private TranslationCache(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_SEGMENTS + " ("
                + "cache_key TEXT PRIMARY KEY, "
                + "book_id TEXT NOT NULL, "
                + "translated_text TEXT NOT NULL, "
                + "updated_at INTEGER NOT NULL"
                + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_segments_book ON "
                + TABLE_SEGMENTS + "(book_id)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_PROGRESS + " ("
                + "book_id TEXT PRIMARY KEY, "
                + "file_name TEXT, "
                + "done_chapters INTEGER NOT NULL DEFAULT 0, "
                + "total_chapters INTEGER NOT NULL DEFAULT 0, "
                + "done_segments INTEGER NOT NULL DEFAULT 0, "
                + "total_segments INTEGER NOT NULL DEFAULT 0, "
                + "output_path TEXT, "
                + "updated_at INTEGER NOT NULL"
                + ")");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Keep user cache intact across future schema bumps where possible
        onCreate(db);
    }

    public static String makeKey(String bookId, String engine, String srcLang, String tgtLang, String sourceText) {
        String payload = bookId + "\u0000" + engine + "\u0000" + srcLang + "\u0000" + tgtLang + "\u0000" + sourceText;
        return IoUtils.sha256Hex(payload);
    }

    public synchronized Map<String, String> getBatch(List<String> keys) {
        Map<String, String> result = new HashMap<>();
        if (keys == null || keys.isEmpty()) {
            return result;
        }
        SQLiteDatabase db = getReadableDatabase();
        int chunkSize = 400;
        for (int start = 0; start < keys.size(); start += chunkSize) {
            int end = Math.min(keys.size(), start + chunkSize);
            int count = end - start;
            StringBuilder placeholders = new StringBuilder();
            String[] args = new String[count];
            for (int i = 0; i < count; i++) {
                if (i > 0) {
                    placeholders.append(',');
                }
                placeholders.append('?');
                args[i] = keys.get(start + i);
            }
            String sql = "SELECT cache_key, translated_text FROM " + TABLE_SEGMENTS
                    + " WHERE cache_key IN (" + placeholders + ")";
            try (Cursor cursor = db.rawQuery(sql, args)) {
                while (cursor.moveToNext()) {
                    result.put(cursor.getString(0), cursor.getString(1));
                }
            }
        }
        return result;
    }

    public synchronized void putBatch(String bookId, Map<String, String> entries) {
        if (entries == null || entries.isEmpty()) {
            return;
        }
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                ContentValues cv = new ContentValues();
                cv.put("cache_key", e.getKey());
                cv.put("book_id", bookId);
                cv.put("translated_text", e.getValue());
                cv.put("updated_at", now);
                db.insertWithOnConflict(TABLE_SEGMENTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized int countCachedSegments(String bookId) {
        if (IoUtils.isBlank(bookId)) {
            return 0;
        }
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT COUNT(*) FROM " + TABLE_SEGMENTS + " WHERE book_id = ?",
                new String[]{bookId})) {
            if (c.moveToFirst()) {
                return c.getInt(0);
            }
        }
        return 0;
    }

    public synchronized void saveProgress(
            String bookId,
            String fileName,
            int doneChapters,
            int totalChapters,
            int doneSegments,
            int totalSegments,
            String outputPath) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("book_id", bookId);
        cv.put("file_name", fileName);
        cv.put("done_chapters", doneChapters);
        cv.put("total_chapters", totalChapters);
        cv.put("done_segments", doneSegments);
        cv.put("total_segments", totalSegments);
        cv.put("output_path", outputPath);
        cv.put("updated_at", System.currentTimeMillis());
        db.insertWithOnConflict(TABLE_PROGRESS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public synchronized BookProgress getProgress(String bookId) {
        if (IoUtils.isBlank(bookId)) {
            return null;
        }
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT book_id, file_name, done_chapters, total_chapters, done_segments, total_segments, output_path, updated_at "
                        + "FROM " + TABLE_PROGRESS + " WHERE book_id = ?",
                new String[]{bookId})) {
            if (c.moveToFirst()) {
                return new BookProgress(
                        c.getString(0),
                        c.getString(1),
                        c.getInt(2),
                        c.getInt(3),
                        c.getInt(4),
                        c.getInt(5),
                        c.getString(6),
                        c.getLong(7)
                );
            }
        }
        return null;
    }

    public synchronized void clearBook(String bookId) {
        if (IoUtils.isBlank(bookId)) {
            return;
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE_SEGMENTS, "book_id = ?", new String[]{bookId});
            db.delete(TABLE_PROGRESS, "book_id = ?", new String[]{bookId});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }
}
