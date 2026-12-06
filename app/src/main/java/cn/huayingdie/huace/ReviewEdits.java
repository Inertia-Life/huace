package cn.huayingdie.huace;

import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class ReviewEdits {
    private static final String HISTORY = "review_last_edit";

    enum Kind { RECYCLE, MOVE, RESTORE, RETURN }

    record Item(Gallery.Media file, Gallery.Album target, String originalName) {
        Item(Gallery.Media file, Gallery.Album target) { this(file, target, null); }
    }
    record Plan(List<Item> items, List<Uri> requested) {}
    record Change(Gallery.Media original, Gallery.Media moved) {}

    private final Gallery gallery;
    private final TrashStore trash;
    private final SharedPreferences prefs;

    ReviewEdits(Gallery gallery, TrashStore trash, SharedPreferences prefs) {
        this.gallery = gallery;
        this.trash = trash;
        this.prefs = prefs;
    }

    boolean hasHistory() { return prefs.contains(HISTORY); }

    Plan prepare(Kind kind, List<Item> group) {
        List<Item> ready = new ArrayList<>();
        List<Uri> requested = new ArrayList<>();
        for (Item item : group) {
            Gallery.Media file = item.file();
            try {
                switch (kind) {
                    case RECYCLE -> {
                        if (trash.state(file.uri()) != TrashStore.State.ACTIVE) continue;
                        trash.save(file);
                        requested.add(file.uri());
                    }
                    case MOVE, RETURN -> {
                        Gallery.Album target = item.target();
                        if (target.equals(file.album()) || !file.album().volume().equals(target.volume())) continue;
                        if (kind == Kind.MOVE && !target.accepts(file.video())) continue;
                        requested.add(file.uri());
                    }
                    case RESTORE -> {
                        TrashStore.Entry entry = trash.find(file.uri());
                        if (entry == null) continue;
                        TrashStore.State state = trash.state(entry);
                        if (state == TrashStore.State.TRASHED) requested.add(file.uri());
                        else if (state != TrashStore.State.ACTIVE && state != TrashStore.State.MISSING) continue;
                    }
                }
                ready.add(item);
            } catch (Exception failure) {
                // A failed copy or unavailable volume leaves the original untouched.
            }
        }
        return new Plan(ready, requested);
    }

    List<Change> complete(Kind kind, Plan plan, Set<Uri> authorized) {
        List<Change> changes = new ArrayList<>();
        for (Item item : plan.items()) {
            Gallery.Media file = item.file();
            try {
                switch (kind) {
                    case RECYCLE -> {
                        if (!authorized.contains(file.uri())) continue;
                        TrashStore.State state = trash.state(file.uri());
                        if (state == TrashStore.State.TRASHED || state == TrashStore.State.MISSING) changes.add(new Change(file, null));
                    }
                    case MOVE, RETURN -> {
                        if (!authorized.contains(file.uri())) continue;
                        Gallery.Media moved = gallery.move(file, item.target(), item.originalName());
                        if (moved != null) changes.add(new Change(file, moved));
                    }
                    case RESTORE -> {
                        TrashStore.Entry entry = trash.find(file.uri());
                        if (entry == null) continue;
                        TrashStore.State state = trash.state(entry);
                        if (state == TrashStore.State.MISSING && entry.backup() != null) trash.restoreCopy(entry);
                        else if (state != TrashStore.State.ACTIVE) continue;
                        trash.removeCopy(entry);
                        changes.add(new Change(file, null));
                    }
                }
            } catch (Exception failure) {
                // Preserve the item and its undo history so an unsuccessful operation can be retried.
            }
        }
        return changes;
    }

    List<Change> last() {
        List<Change> changes = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString(HISTORY, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONObject change = saved.getJSONObject(i);
                changes.add(new Change(readMedia(change.getJSONObject("original")),
                    change.has("moved") ? readMedia(change.getJSONObject("moved")) : null));
            }
        } catch (JSONException | IllegalArgumentException invalid) {
            changes.clear();
        }
        return changes;
    }

    void remember(List<Change> changes) {
        JSONArray output = new JSONArray();
        try {
            for (Change change : changes) {
                JSONObject item = new JSONObject().put("original", writeMedia(change.original()));
                if (change.moved() != null) item.put("moved", writeMedia(change.moved()));
                output.put(item);
            }
            if (changes.isEmpty()) prefs.edit().remove(HISTORY).apply();
            else prefs.edit().putString(HISTORY, output.toString()).apply();
        } catch (JSONException invalid) {
            // Keep the previous history if the latest operation could not be serialized.
        }
    }

    static String encodeItems(List<Item> items) {
        JSONArray output = new JSONArray();
        try {
            for (Item item : items) {
                JSONObject json = new JSONObject().put("file", writeMedia(item.file()));
                if (item.target() != null) json.put("target", item.target().key());
                if (item.originalName() != null) json.put("originalName", item.originalName());
                output.put(json);
            }
        } catch (JSONException invalid) { return "[]"; }
        return output.toString();
    }

    static List<Item> decodeItems(String serialized) {
        if (serialized == null) return List.of();
        List<Item> items = new ArrayList<>();
        try {
            JSONArray values = new JSONArray(serialized);
            for (int i = 0; i < values.length(); i++) {
                JSONObject item = values.getJSONObject(i);
                items.add(new Item(readMedia(item.getJSONObject("file")), Gallery.Album.fromKey(item.optString("target")),
                    item.optString("originalName", null)));
            }
        } catch (JSONException | IllegalArgumentException invalid) { return List.of(); }
        return items;
    }

    private static JSONObject writeMedia(Gallery.Media file) throws JSONException {
        return new JSONObject().put("uri", file.uri().toString()).put("name", file.name()).put("album", file.album().key())
            .put("date", file.date()).put("duration", file.duration()).put("video", file.video());
    }

    private static Gallery.Media readMedia(JSONObject item) throws JSONException {
        Gallery.Album album = Gallery.Album.fromKey(item.getString("album"));
        if (album == null) throw new JSONException("Unknown album");
        return new Gallery.Media(Uri.parse(item.getString("uri")), item.getString("name"), album,
            item.getLong("date"), item.getLong("duration"), item.getBoolean("video"));
    }
}
