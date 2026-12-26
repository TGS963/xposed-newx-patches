package app.xposed.extension;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Which withheld posts the user bookmarked. X sends the bookmark with the post's id as for any
 * post, but later answers have only the notice, which doesn't say that it is bookmarked. Only
 * the ids of withheld posts are kept, on the phone. Thread-safe.
 */
final class Bookmarks implements BlockedAnswers.Marks {
    static final Bookmarks INSTANCE = new Bookmarks();
    private static final String PREFS = "xposed_bookmarks", IDS = "ids";
    private static final int MAX = 2000;

    /** The operation whose variables are being written on this thread. */
    private final ThreadLocal<Boolean> adding = new ThreadLocal<>();
    // Guarded by this.
    private final Set<String> withheld = new LinkedHashSet<>();
    private Set<String> marked;
    private String lastAdded;

    private Bookmarks() {
    }

    void begin(String operation) {
        if ("BookmarkAddMutation".equals(operation)) adding.set(true);
        else if ("BookmarkRemoveMutation".equals(operation)) adding.set(false);
        else adding.remove();
    }

    void variables(String json) throws Exception {
        Boolean add = adding.get();
        if (add == null) return;
        adding.remove();
        String id = new JSONObject(json).optString("tweet_id");
        synchronized (this) {
            if (!withheld.contains(id)) return;
            lastAdded = add ? id : null;
        }
        set(id, add);
    }

    /** X's answer to a bookmark. When X refuses it, the post isn't shown as bookmarked. */
    void answered(String path, String body) {
        if (!path.endsWith("/BookmarkAddMutation") || !body.contains("\"errors\"")) return;
        String id;
        synchronized (this) {
            id = lastAdded;
            lastAdded = null;
        }
        if (id != null) set(id, false);
    }

    @Override
    public synchronized void withheld(String id) {
        if (withheld.size() >= MAX) withheld.remove(withheld.iterator().next());
        withheld.add(id);
    }

    @Override
    public synchronized boolean has(String id) {
        return marked().contains(id);
    }

    @Override
    public synchronized void set(String id, boolean on) {
        Set<String> all = marked();
        if (!(on ? all.add(id) : all.remove(id))) return;
        if (all.size() > MAX) all.remove(all.iterator().next());
        SharedPreferences p = prefs();
        if (p != null) p.edit().putString(IDS, String.join(",", all)).apply();
    }

    private Set<String> marked() {
        if (marked == null) {
            SharedPreferences p = prefs();
            if (p == null) return new LinkedHashSet<>();
            marked = new LinkedHashSet<>(Arrays.asList(p.getString(IDS, "").split(",")));
            marked.remove("");
        }
        return marked;
    }

    private static SharedPreferences prefs() {
        Context c = Hooks.app();
        return c != null ? c.getSharedPreferences(PREFS, Context.MODE_PRIVATE) : null;
    }
}
