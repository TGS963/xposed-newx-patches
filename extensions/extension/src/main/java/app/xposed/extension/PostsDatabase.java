package app.xposed.extension;

import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Makes X read saved posts again. X's timelines watch the table of posts in its database (Room),
 * so changing a post's row there redraws every timeline that shows it. The change is one
 * millisecond in the row's time, which X doesn't show. Thread-safe.
 */
final class PostsDatabase {
    /** Posts that load together redraw together. */
    private static final long TOGETHER_MS = 200;

    /** One per account. X keeps them alive while it uses them. */
    private static final Set<Object> databases = Collections.newSetFromMap(new WeakHashMap<>());
    // Guarded by itself.
    private static final Set<String> pending = new HashSet<>();
    private static final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "xposed-posts-database");
        t.setDaemon(true);
        return t;
    });

    private PostsDatabase() {
    }

    static void add(Object database) {
        if (database == null) return;
        synchronized (databases) {
            databases.add(database);
        }
    }

    static void redraw(String postId) {
        if (!BlockedPost.isPostId(postId)) return;
        synchronized (pending) {
            pending.add(postId);
            if (pending.size() > 1) return;
        }
        io.schedule(PostsDatabase::flush, TOGETHER_MS, TimeUnit.MILLISECONDS);
    }

    private static void flush() {
        String ids;
        synchronized (pending) {
            // Only digits, see isPostId.
            ids = String.join(",", pending);
            pending.clear();
        }
        List<Object> all;
        synchronized (databases) {
            all = new ArrayList<>(databases);
        }
        for (Object database : all) {
            try {
                touch(database, "UPDATE posts SET timestamp = timestamp + 1 WHERE id IN (" + ids + ")");
            } catch (Throwable t) {
                // Closed after signing out, for example. The posts then show at the next refresh.
                Log.w(Hooks.TAG, "Couldn't redraw saved posts: " + t.getClass().getSimpleName());
            }
        }
    }

    private static void touch(Object database, String sql) {
        // Room tells its watchers when the transaction ends.
        ModelBridge.databaseBegin(database);
        try {
            ModelBridge.databaseRun(database, sql);
            ModelBridge.databaseCommit(database);
        } finally {
            ModelBridge.databaseEnd(database);
        }
    }
}
