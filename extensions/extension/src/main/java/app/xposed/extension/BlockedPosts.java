package app.xposed.extension;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import kotlin.jvm.functions.Function1;

/**
 * The fallback for withheld posts that {@link BlockedAnswers} couldn't put into X's answer in
 * time: draws the post itself where X's notice, or nothing, would be. The post is read from
 * VxTwitter when its row is drawn. Only the id is sent.
 */
final class BlockedPosts {
    /** What a row shows. Main thread. */
    interface Callback {
        void onPost(Result result);
    }

    static final class Result {
        /** Null when it couldn't be loaded. */
        final BlockedPost post;
        final String error;
        private final long at = System.currentTimeMillis();

        Result(BlockedPost post, String error) {
            this.post = post;
            this.error = error;
        }
    }

    /** Failures are tried again after this long, when their row is drawn again. */
    private static final long RETRY_MS = 60_000;

    private static final class Row {
        final String postId;
        final boolean missing;
        final Function1<Object, Object> update;

        Row(String postId, boolean missing) {
            this.postId = postId;
            this.missing = missing;
            // One lambda per row, so recompositions compare equal and skip.
            update = view -> {
                ((BlockedPostView) view).bind(postId, missing);
                return null;
            };
        }
    }

    /** By the message object of the notice: X passes that same object on to it. */
    private static final WeakIdentityMap<Row> rows = new WeakIdentityMap<>();
    private static final Function1<Object, Object> FACTORY = context -> new BlockedPostView((Context) context);

    // Main thread.
    private static final Map<String, Result> results = new LinkedHashMap<String, Result>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > 300;
        }
    };
    private static final Map<String, List<Callback>> pending = new HashMap<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ExecutorService io = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "xposed-blocked-posts");
        t.setDaemon(true);
        return t;
    });
    private static volatile boolean broken;

    private BlockedPosts() {
    }

    /** X made an unavailable post with this id and notice message (RichText). */
    static void onUnavailable(Object id, Object message) {
        if (broken || id == null || message == null) return;
        try {
            String postId = id.toString(), text = message.toString();
            boolean missing = text.contains(BlockedPost.MISSING);
            if (!BlockedPost.isPostId(postId) || !missing && !BlockedPost.isLocalRegulation(text)) return;
            synchronized (rows) {
                if (rows.get(message) == null) rows.put(message, new Row(postId, missing));
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** Draws the post in place of its notice. False leaves the notice to X. */
    static boolean draw(Object message, Object modifier, Object composer) {
        if (broken) return false;
        Row row;
        Object fill;
        try {
            synchronized (rows) {
                row = rows.get(message);
            }
            if (row == null) return false;
            fill = ComposeBridge.fillMaxWidth(modifier);
        } catch (Throwable t) {
            fail(t);
            return false;
        }
        // Not caught: a failure inside a composable leaves the composition unusable anyway.
        ComposeBridge.androidView(FACTORY, fill, row.update, composer);
        return true;
    }

    /** The post when it is already loaded or failed recently, else null. Main thread. */
    static Result known(String postId) {
        Result r = results.get(postId);
        return r != null && (r.post != null || System.currentTimeMillis() - r.at < RETRY_MS) ? r : null;
    }

    static void forget(String postId) {
        results.remove(postId);
    }

    /** Loads the post once for all rows that show it. Main thread. */
    static void load(String postId, Callback callback) {
        List<Callback> waiting = pending.get(postId);
        if (waiting != null) {
            waiting.add(callback);
            return;
        }
        waiting = new ArrayList<>();
        waiting.add(callback);
        pending.put(postId, waiting);
        io.execute(() -> {
            Result result = request(postId);
            main.post(() -> {
                results.put(postId, result);
                if (result.post != null) SavedPosts.loaded(postId);
                List<Callback> done = pending.remove(postId);
                if (done != null) for (Callback c : done) c.onPost(result);
            });
        });
    }

    private static Result request(String postId) {
        try {
            BlockedPost post = BlockedPost.parse(Hooks.postServices().answer(postId).toString(), postId);
            return new Result(post, post == null ? "FxTwitter and VxTwitter don't have this post." : null);
        } catch (Exception e) {
            // The message can name the post, so only the kind of failure is logged.
            Log.w(Hooks.TAG, "Couldn't load a blocked post: " + e.getClass().getSimpleName());
            if (e instanceof PostServices.Refused && ((PostServices.Refused) e).code == 429) {
                return new Result(null, "The services that have it get too many requests right now. Try again later.");
            }
            return new Result(null, "FxTwitter and VxTwitter couldn't load this post.");
        }
    }

    private static void fail(Throwable t) {
        broken = true;
        Log.e(Hooks.TAG, "Showing blocked posts is unavailable", t);
    }
}
