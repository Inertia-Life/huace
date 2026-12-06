package cn.huayingdie.huace;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.MediaStore.MediaColumns;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Gallery {
    static final String PRIMARY = MediaStore.VOLUME_EXTERNAL_PRIMARY;

    record Album(String volume, String path) {
        String key() { return volume + ":" + path; }

        String label() {
            String folder = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
            folder = folder.substring(folder.lastIndexOf('/') + 1);
            return switch (folder.toLowerCase(Locale.ROOT)) {
                case "" -> "存储根目录";
                case "camera" -> "相机";
                case "screenshots", "screenshot" -> "截屏";
                case "screenrecorder", "screenrecords", "screenrecord", "screen recordings" -> "录屏";
                case "download", "downloads" -> "下载";
                case "wechat", "weixin", "micromsg" -> "微信";
                case "movies" -> "影片";
                case "pictures" -> "图片";
                default -> folder;
            };
        }

        boolean isDefaultInbox() {
            String lower = path.toLowerCase(Locale.ROOT);
            String name = label();
            return lower.isEmpty() || lower.equals("pictures/") || lower.startsWith("download/")
                || name.equals("相机") || name.equals("截屏") || name.equals("录屏")
                || name.equals("微信") || lower.equals("movies/");
        }

        boolean accepts(boolean video) {
            if (path.isEmpty()) return false;
            String top = path.split("/", 2)[0];
            return top.equalsIgnoreCase("DCIM") || top.equalsIgnoreCase("Pictures")
                || (video && top.equalsIgnoreCase("Movies"));
        }

        static Album fromKey(String key) {
            if (key == null) return null;
            int separator = key.indexOf(':');
            return separator < 1 ? null : new Album(key.substring(0, separator), key.substring(separator + 1));
        }
    }

    record Media(Uri uri, String name, Album album, long date, long duration, boolean video) {}

    private final ContentResolver resolver;

    Gallery(ContentResolver resolver) { this.resolver = resolver; }

    List<Media> scan(boolean images, boolean videos) {
        List<Media> files = new ArrayList<>();
        if (images) read(files, false);
        if (videos) read(files, true);
        files.sort(Comparator.comparingLong(Media::date).reversed()
            .thenComparing(Comparator.comparingLong((Media media) -> ContentUris.parseId(media.uri())).reversed())
            .thenComparing(media -> media.uri().toString()));
        return files;
    }

    static Map<Album, Integer> albums(Iterable<Media> files) {
        Map<Album, Integer> counts = new LinkedHashMap<>();
        for (Media media : files) counts.merge(media.album(), 1, Integer::sum);
        return counts;
    }

    private void read(List<Media> files, boolean video) {
        String[] columns = {
            MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.RELATIVE_PATH,
            MediaColumns.VOLUME_NAME, MediaColumns.DATE_TAKEN, MediaColumns.DATE_ADDED, MediaColumns.DURATION
        };
        try (Cursor cursor = resolver.query(collection(MediaStore.VOLUME_EXTERNAL, video), columns,
                MediaColumns.IS_PENDING + "=0 AND " + MediaColumns.IS_TRASHED + "=0", null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String volume = cursor.getString(3);
                if (volume == null || volume.equals(MediaStore.VOLUME_EXTERNAL)) continue;
                String path = cursor.getString(2);
                if (path == null || path.equals("/")) path = "";
                if (!path.isEmpty() && !path.endsWith("/")) path += "/";
                long date = cursor.getLong(4);
                if (date <= 0) date = cursor.getLong(5) * 1000;
                Uri uri = ContentUris.withAppendedId(collection(volume, video), cursor.getLong(0));
                String name = cursor.getString(1);
                files.add(new Media(uri, name == null ? "未命名" : name, new Album(volume, path),
                    date, cursor.getLong(6), video));
            }
        }
    }

    Media move(Media file, Album target) {
        return move(file, target, null);
    }

    Media move(Media file, Album target, String originalName) {
        ContentValues values = new ContentValues();
        values.put(MediaColumns.RELATIVE_PATH, target.path());
        if (originalName != null && !originalName.equals(file.name())) values.put(MediaColumns.DISPLAY_NAME, originalName);
        // Constrain the update to the reviewed item while it is still in its original album.
        String selection = file.album().path().isEmpty()
            ? "(" + MediaColumns.RELATIVE_PATH + " IS NULL OR " + MediaColumns.RELATIVE_PATH + " IN ('','/'))"
            : MediaColumns.RELATIVE_PATH + "=?";
        String[] args = file.album().path().isEmpty() ? null : new String[] { file.album().path() };
        if (resolver.update(file.uri(), values, selection, args) != 1) return null;
        // MediaStore may add a suffix if the destination already has a file of the same name.
        String name = file.name();
        try (Cursor cursor = resolver.query(file.uri(), new String[] { MediaColumns.DISPLAY_NAME },
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) name = cursor.getString(0);
        } catch (RuntimeException ignored) {
            // The move is already committed. A later scan can refresh the display name.
        }
        return new Media(file.uri(), name, target, file.date(), file.duration(), file.video());
    }

    private static Uri collection(String volume, boolean videos) {
        return videos ? MediaStore.Video.Media.getContentUri(volume) : MediaStore.Images.Media.getContentUri(volume);
    }
}
