package com.atlas.fm1station;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Where things are kept, in ordinary phone folders so other apps (Files, a DAW, Drive) see them:
 * songs (Sloop backups) in Download/FM1 Station, recordings in Music/FM1 Station.
 */
final class Store {
    static final String SONG_DIR = "Download/FM1 Station/";
    static final String REC_DIR = "Music/FM1 Station/";

    static final class Item {
        Uri uri;
        String name;
        long modified;   // seconds
        long size;
    }

    private Store() {}

    static Uri saveSong(Context ctx, String name, String json) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".json");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, SONG_DIR);
        ContentResolver cr = ctx.getContentResolver();
        Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("Couldn't create the song file");
        try (OutputStream os = cr.openOutputStream(uri)) {
            if (os == null) throw new IOException("Couldn't write the song file");
            os.write(json.getBytes(StandardCharsets.UTF_8));
        }
        return uri;
    }

    static Uri saveRecording(Context ctx, String name, File wav) throws IOException {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".wav");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, REC_DIR);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        ContentResolver cr = ctx.getContentResolver();
        Uri uri = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("Couldn't create the recording");
        try (OutputStream os = cr.openOutputStream(uri); InputStream is = new FileInputStream(wav)) {
            if (os == null) throw new IOException("Couldn't write the recording");
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, v, null, null);
        return uri;
    }

    static List<Item> songs(Context ctx) { return list(ctx, MediaStore.Downloads.EXTERNAL_CONTENT_URI, SONG_DIR); }

    static List<Item> recordings(Context ctx) { return list(ctx, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, REC_DIR); }

    private static List<Item> list(Context ctx, Uri table, String dir) {
        List<Item> out = new ArrayList<>();
        String[] cols = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE};
        try (Cursor c = ctx.getContentResolver().query(table, cols,
                MediaStore.MediaColumns.RELATIVE_PATH + "=?", new String[]{dir},
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                Item it = new Item();
                it.uri = Uri.withAppendedPath(table, Long.toString(c.getLong(0)));
                it.name = c.getString(1);
                it.modified = c.getLong(2);
                it.size = c.getLong(3);
                out.add(it);
            }
        } catch (Exception ignored) {
            // nothing listed rather than a crash
        }
        return out;
    }

    static String readText(Context ctx, Uri uri) throws IOException {
        try (InputStream is = ctx.getContentResolver().openInputStream(uri)) {
            if (is == null) throw new IOException("Couldn't open the file");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static boolean delete(Context ctx, Uri uri) {
        try { return ctx.getContentResolver().delete(uri, null, null) > 0; } catch (Exception e) { return false; }
    }
}
