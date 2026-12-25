package app.xposed.extension;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Withheld posts in X's own database. X saves each timeline and draws it from there, so a post
 * that was saved as unavailable, before this patch or because its lookup was slow, would stay
 * so. When X reads one, it gets the real post instead, made from a kept copy by X's own reader.
 * Without a copy the post is loaded, and appears the next time X reads the timeline. Thread-safe.
 */
final class SavedPosts {
    private static final class Saved {
        /** The post in X's format, or null while it isn't loaded. */
        JSONObject results;
        Object model;
        boolean bookmarked, loading, checkedDisk;
        long failedAt;
    }

    private static final int MAX = 300, MAX_FILES = 500;
    private static final long RETRY_MS = 30_000;

    // Guarded by itself, and so is every Saved in it.
    private static final Map<String, Saved> entries = new LinkedHashMap<String, Saved>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Saved> eldest) {
            return size() > MAX && !eldest.getValue().loading;
        }
    };
    private static final ExecutorService io = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "xposed-saved-posts");
        t.setDaemon(true);
        return t;
    });

    private SavedPosts() {
    }

    /** The post to use for one X read from its database. */
    static Object restore(Object post, BlockedAnswers answers) throws Exception {
        Object postId = ModelBridge.tombstoneId(post);
        if (postId == null) return post;
        String id = postId.toString(), notice = String.valueOf(ModelBridge.tombstoneReason(post));
        boolean silent = notice.contains(BlockedPost.MISSING);
        if (!BlockedPost.isPostId(id) || !silent && !BlockedPost.isLocalRegulation(notice)) return post;
        Bookmarks.INSTANCE.withheld(id);
        boolean bookmarked = Bookmarks.INSTANCE.has(id);
        synchronized (entries) {
            Saved e = entries.get(id);
            if (e == null) entries.put(id, e = new Saved());
            if (e.results == null && !e.checkedDisk) {
                e.checkedDisk = true;
                e.results = read(id);
            }
            if (e.results != null) {
                if (e.model == null || e.bookmarked != bookmarked) {
                    BlockedAnswers.mark(e.results.getJSONObject("result"), bookmarked);
                    e.model = ModelBridge.postFromAnswer(e.results.toString());
                    e.bookmarked = bookmarked;
                }
                return e.model != null ? e.model : post;
            }
            if (e.loading || System.currentTimeMillis() - e.failedAt < RETRY_MS) return post;
            e.loading = true;
            Saved target = e;
            io.execute(() -> load(target, id, silent, answers));
        }
        return post;
    }

    private static void load(Saved e, String id, boolean silent, BlockedAnswers answers) {
        JSONObject results = null;
        try {
            JSONObject post = answers.post(id);
            if (post != null && (!silent || XPost.isSensitive(post))) {
                results = XPost.results(post);
                write(id, results.toString());
            }
        } catch (Exception ex) {
            Log.w(Hooks.TAG, "Couldn't load a saved post: " + ex.getClass().getSimpleName());
        }
        synchronized (entries) {
            e.loading = false;
            e.results = results;
            if (results == null) e.failedAt = System.currentTimeMillis();
        }
    }

    private static File folder() {
        Context c = Hooks.app();
        return c != null ? new File(c.getCacheDir(), "xposed-posts") : null;
    }

    private static JSONObject read(String id) {
        try {
            File file = new File(folder(), id + ".json");
            return file.isFile() ? new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static synchronized void write(String id, String json) {
        File folder = folder();
        if (folder == null || !folder.isDirectory() && !folder.mkdirs()) return;
        try {
            File part = new File(folder, id + ".part");
            Files.write(part.toPath(), json.getBytes(StandardCharsets.UTF_8));
            if (!part.renameTo(new File(folder, id + ".json"))) part.delete();
            File[] files = folder.listFiles();
            if (files == null || files.length <= MAX_FILES) return;
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - MAX_FILES * 4 / 5; i++) files[i].delete();
        } catch (Exception e) {
            // Loaded again next time.
        }
    }
}
