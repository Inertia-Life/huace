package cn.huayingdie.huace;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;
import android.webkit.MimeTypeMap;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

final class TrashStore {
    private static final String PREFIX = "trash:";
    private final File folder;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;

    record Entry(Uri uri, String name, Gallery.Album album, boolean video, long date, long removed,
                 String mime, File backup, Uri restoreUri) {}

    enum State { ACTIVE, TRASHED, PENDING, MISSING, UNKNOWN }

    TrashStore(Context context) {
        folder = new File(context.getFilesDir(), "recycle");
        resolver = context.getContentResolver();
        prefs = context.getSharedPreferences("huace", Context.MODE_PRIVATE);
    }

    void save(Gallery.Media item) throws IOException {
        Entry existing = find(item.uri());
        if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("Cannot create recycle storage");
        File temporary = File.createTempFile("capturing-", ".part", folder);
        File backup = new File(folder, UUID.randomUUID() + ".media");
        boolean committed = false;
        try {
            long copied;
            long expected = sourceSize(item.uri());
            try (InputStream in = resolver.openInputStream(item.uri()); FileOutputStream out = new FileOutputStream(temporary)) {
                if (in == null) throw new IOException("Cannot read source");
                copied = copy(in, out);
                out.getFD().sync();
            }
            if (copied == 0 || copied != temporary.length() || (expected > 0 && copied != expected)
                    || !temporary.renameTo(backup)) {
                throw new IOException("Incomplete recycle copy");
            }
            String mime = resolver.getType(item.uri());
            if (mime == null) {
                String extension = MimeTypeMap.getFileExtensionFromUrl(Uri.encode(item.name(), "."));
                mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
            }
            if (mime == null) mime = item.video() ? "video/mp4" : "image/jpeg";
            JSONObject json = new JSONObject().put("name", item.name()).put("album", item.album().key())
                .put("video", item.video()).put("date", item.date()).put("time", System.currentTimeMillis())
                .put("mime", mime).put("backup", backup.getName());
            committed = prefs.edit().putString(PREFIX + item.uri(), json.toString()).commit();
            if (!committed) throw new IOException("Cannot save recycle record");
            if (existing != null && existing.backup() != null) existing.backup().delete();
        } catch (JSONException error) {
            throw new IOException(error);
        } finally {
            temporary.delete();
            if (!committed) backup.delete();
        }
    }

    private long sourceSize(Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[] {MediaColumns.SIZE}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    Entry find(Uri uri) {
        return parse(uri, prefs.getString(PREFIX + uri, null));
    }

    List<Entry> list() {
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<String, ?> item : prefs.getAll().entrySet()) {
            if (!item.getKey().startsWith(PREFIX) || !(item.getValue() instanceof String data)) continue;
            Entry entry = parse(Uri.parse(item.getKey().substring(PREFIX.length())), data);
            if (entry != null) entries.add(entry);
        }
        entries.sort(Comparator.comparingLong(Entry::removed).reversed());
        return entries;
    }

    private Entry parse(Uri uri, String data) {
        if (data == null) return null;
        try {
            JSONObject json = new JSONObject(data);
            String filename = json.optString("backup");
            File backup = filename.matches("[0-9a-f-]{36}\\.media") ? new File(folder, filename) : null;
            if (backup != null && !backup.isFile()) backup = null;
            String restoreUri = json.optString("restoreUri");
            Gallery.Album album = Gallery.Album.fromKey(json.getString("album"));
            if (album == null) return null;
            return new Entry(uri, json.getString("name"), album, json.getBoolean("video"), json.optLong("date"),
                json.getLong("time"), json.optString("mime"), backup, restoreUri.isEmpty() ? null : Uri.parse(restoreUri));
        } catch (JSONException invalid) {
            return null;
        }
    }

    State state(Entry entry) { return state(entry.uri(), entry.name()); }

    State state(Uri uri) { return state(uri, null); }

    private State state(Uri uri, String expectedName) {
        Bundle options = new Bundle();
        options.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
        options.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
        try (Cursor cursor = resolver.query(uri,
                new String[] {MediaColumns.IS_TRASHED, MediaColumns.IS_PENDING, MediaColumns.DISPLAY_NAME}, options, null)) {
            if (cursor == null) return State.UNKNOWN;
            if (!cursor.moveToFirst()) return State.MISSING;
            if (expectedName != null && !expectedName.equals(cursor.getString(2))) return State.MISSING;
            if (cursor.getInt(0) != 0) return State.TRASHED;
            return cursor.getInt(1) == 0 ? State.ACTIVE : State.PENDING;
        } catch (RuntimeException unavailable) {
            return State.UNKNOWN;
        }
    }

    boolean removeCopy(Entry entry) {
        return removeCopies(List.of(entry)) == 1;
    }

    int removeCopies(List<Entry> entries) {
        if (entries.isEmpty()) return 0;
        SharedPreferences.Editor editor = prefs.edit();
        int removed = 0;
        for (Entry entry : entries) {
            if (entry.backup() != null && entry.backup().isFile() && !entry.backup().delete()) continue;
            editor.remove(PREFIX + entry.uri());
            removed++;
        }
        return editor.commit() ? removed : 0;
    }

    State purgeTrashed(Entry entry) {
        Bundle options = new Bundle();
        options.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY);
        options.putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
            MediaColumns.IS_TRASHED + "=1 AND " + MediaColumns.DISPLAY_NAME + "=?");
        options.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, new String[] {entry.name()});
        resolver.delete(entry.uri(), options);
        return state(entry);
    }

    String restoreCopy(Entry entry) throws IOException {
        if (entry.backup() == null || entry.backup().length() == 0) throw new IOException("Missing local copy");
        Uri destination = entry.restoreUri();
        if (destination != null && state(destination) == State.ACTIVE) return "已恢复到本机相册。";
        if (destination == null || state(destination) != State.PENDING) {
            destination = insert(entry, entry.album());
            recordDestination(entry, destination);
        }
        ParcelFileDescriptor destinationFd = resolver.openFileDescriptor(destination, "rwt");
        if (destinationFd == null) throw new IOException("Cannot open restore destination");
        try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(destinationFd);
             InputStream in = new FileInputStream(entry.backup())) {
            if (copy(in, out) != entry.backup().length()) throw new IOException("Incomplete restore");
            out.getFD().sync();
        }
        ContentValues published = new ContentValues();
        published.put(MediaColumns.IS_PENDING, 0);
        if (resolver.update(destination, published, null, null) != 1) throw new IOException("Cannot publish restored media");
        return "已从花册副本恢复到本机相册。";
    }

    private Uri insert(Entry entry, Gallery.Album original) throws IOException {
        Gallery.Album fallback = new Gallery.Album(Gallery.PRIMARY, "Pictures/花册恢复/");
        if (original.accepts(entry.video())) {
            try {
                Uri uri = insertAt(entry, original);
                if (uri != null) return uri;
            } catch (RuntimeException unavailable) {
                // A removed volume or protected directory can use the restoration album instead.
            }
        }
        Uri uri = insertAt(entry, fallback);
        if (uri == null) throw new IOException("Cannot create restored media");
        return uri;
    }

    private Uri insertAt(Entry entry, Gallery.Album album) {
        ContentValues values = new ContentValues();
        values.put(MediaColumns.DISPLAY_NAME, entry.name());
        values.put(MediaColumns.MIME_TYPE, entry.mime());
        values.put(MediaColumns.RELATIVE_PATH, album.path());
        if (entry.date() > 0) values.put(MediaColumns.DATE_TAKEN, entry.date());
        values.put(MediaColumns.IS_PENDING, 1);
        Uri collection = entry.video() ? MediaStore.Video.Media.getContentUri(album.volume())
            : MediaStore.Images.Media.getContentUri(album.volume());
        return resolver.insert(collection, values);
    }

    private void recordDestination(Entry entry, Uri destination) throws IOException {
        String key = PREFIX + entry.uri();
        try {
            JSONObject record = new JSONObject(Objects.requireNonNull(prefs.getString(key, null)));
            record.put("restoreUri", destination.toString());
            if (!prefs.edit().putString(key, record.toString()).commit()) throw new IOException("Cannot save restore progress");
        } catch (JSONException error) {
            throw new IOException(error);
        }
    }

    private static long copy(InputStream from, OutputStream to) throws IOException {
        long length = 0;
        byte[] buffer = new byte[128 * 1024];
        int read;
        while ((read = from.read(buffer)) != -1) {
            to.write(buffer, 0, read);
            length += read;
        }
        return length;
    }
}
