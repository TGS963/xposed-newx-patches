package app.xposed.extension;

import android.util.Log;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Withheld posts in X's own database. X saves each timeline and draws it from there, so a post
 * that was saved as unavailable, before this patch or because its lookup was slow, would stay
 * so. When X reads one, it gets the real post instead, made from a kept copy by X's own reader.
 * Without a copy the post is loaded, and then X is made to read it again. Thread-safe.
 */
final class SavedPosts {
    private static final class Saved {
        /** The post in X's format, or null while it isn't loaded. */
        JSONObject results;
        Object model;
        boolean bookmarked, loading, checked;
        long failedAt;
        int failures;
    }

    private static final int MAX = 300;
    /** How long after each failure a post is tried again. After that, only when X reads it again. */
    private static final long[] RETRIES_MS = {10_000, 35_000, 120_000};
    private static final long RETRY_MS = 30_000;

    // Guarded by itself, and so is every Saved in it.
    private static final Map<String, Saved> entries = new LinkedHashMap<String, Saved>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Saved> eldest) {
            return size() > MAX && !eldest.getValue().loading;
        }
    };
    private static final ScheduledExecutorService io = Executors.newScheduledThreadPool(4, r -> {
        Thread t = new Thread(r, "xposed-saved-posts");
        t.setDaemon(true);
        return t;
    });

    private SavedPosts() {
    }

    /** Whether X read this post from its database and will draw it itself once it is loaded. */
    static boolean isSaved(String id) {
        synchronized (entries) {
            return entries.containsKey(id);
        }
    }

    /** The post was loaded elsewhere, so a saved row of it can now be drawn by X. */
    static void loaded(String id) {
        synchronized (entries) {
            Saved e = entries.get(id);
            if (e == null) return;
            e.checked = false;
        }
        PostsDatabase.redraw(id);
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
            if (e.results == null && !e.checked) {
                e.checked = true;
                JSONObject kept = answers.kept(id);
                if (kept != null && (!silent || XPost.isSensitive(kept))) e.results = XPost.results(kept);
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
        synchronized (entries) {
            // Loaded elsewhere before this retry.
            if (e.results != null) {
                e.loading = false;
                return;
            }
        }
        JSONObject results = null;
        try {
            JSONObject post = answers.post(id);
            if (post != null && (!silent || XPost.isSensitive(post))) {
                results = XPost.results(post);
            }
        } catch (Exception ex) {
            Log.w(Hooks.TAG, "Couldn't load a saved post: " + ex.getClass().getSimpleName());
        }
        synchronized (entries) {
            e.results = results;
            if (results == null) {
                e.failedAt = System.currentTimeMillis();
                if (e.failures < RETRIES_MS.length) {
                    // Still counts as loading, so X's reads don't start another try.
                    io.schedule(() -> load(e, id, silent, answers), RETRIES_MS[e.failures++], TimeUnit.MILLISECONDS);
                    return;
                }
            }
            e.loading = false;
        }
        if (results != null) PostsDatabase.redraw(id);
    }
}
