package app.xposed.extension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Puts withheld posts back into X's GraphQL answers before X reads them, so X draws them like
 * any other post. Two cases: a row that has only the post's id and a notice, and a profile
 * whose withheld posts have no row at all. Thread-safe.
 */
final class BlockedAnswers {
    interface Source {
        /** Posts by id, in X's format. Leaves out what it can't get in time, which is shorter for [silent] ones. */
        Map<String, JSONObject> posts(Collection<String> ids, Set<String> silent, XPost.Accounts seen);

        /** The post when it needs no request, else null. */
        JSONObject kept(String id, XPost.Accounts seen);

        /**
         * An account's posts as FxTwitter lists them, back to [oldest] when there is time for it.
         * Reposts come in their place among the others. Empty when unavailable.
         */
        List<JSONObject> profile(String userId, boolean media, long oldest);
    }

    /** Remembers bookmarks of withheld posts. */
    interface Marks {
        /** Says that a post is withheld, so its bookmark needs remembering. */
        void withheld(String id);

        boolean has(String id);

        void set(String id, boolean bookmarked);
    }

    /** Profile tabs whose rows are filled in. Replies, likes and highlights have no list to compare with. */
    private static final String POSTS = "UserWithProfileTweetsQueryV2", ORIGINALS = "UserProfileOriginalsTimelineQuery",
            REPOSTS = "UserProfileRepostsTimelineQuery", MEDIA = "UserProfileMediaTimelineQuery",
            PHOTOS = "UserProfilePhotosTimelineQuery", VIDEOS = "UserProfileVideosTimelineQuery";
    /** A row, repost or quote. */
    private static final String[] POST_KEYS = {"tweet_results", "repostedStatusResults", "quotedPostResults"};
    /** Rows are numbered one apart. They are spread by this much, which leaves places between them. */
    private static final long SPREAD = 1000, BLOCK = 10_000_000;
    /** X asks for about 20 posts at once; a page this much shorter had posts taken out. */
    private static final int SHORT_PAGE = 12;
    private static final int MAX_ADDED = 60, MAX_POSTS = 40, MAX_SILENT = 10;

    private final Source source;
    private final Marks marks;
    /** Accounts from X's own answers, by lower-case handle. */
    private final Map<String, JSONObject> accounts = lru(400);
    /** The oldest post shown so far, by profile tab. */
    private final Map<String, Long> shown = lru(100);

    BlockedAnswers(Source source, Marks marks) {
        this.source = source;
        this.marks = marks;
    }

    private static <V> Map<String, V> lru(int size) {
        return Collections.synchronizedMap(new LinkedHashMap<String, V>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > size;
            }
        });
    }

    /** The answer to give X instead, or null to keep it as it is. [path] ends in the query's name. */
    String rewrite(String path, String body) throws JSONException {
        if (path == null || body == null || !path.contains("/graphql/")) return null;
        String query = path.substring(path.lastIndexOf('/') + 1);
        boolean profile = isProfile(query);
        if (!profile && !isWithheld(body) && !hasEmpty(body)) return null;
        JSONObject root = new JSONObject(body);
        List<Hole> holes = new ArrayList<>();
        visit(root, holes, 0);
        boolean changed = fill(holes, query.startsWith("Bookmark"));
        if (profile) changed |= fillProfile(query, root, body);
        return changed ? root.toString() : null;
    }

    private static boolean isProfile(String query) {
        return query.equals(POSTS) || query.equals(ORIGINALS) || query.equals(REPOSTS) || isGrid(query);
    }

    private static boolean isGrid(String query) {
        return query.equals(MEDIA) || query.equals(PHOTOS) || query.equals(VIDEOS);
    }

    /** Whether a post is left out without a notice. Runs on every answer, so without a regex. */
    static boolean hasEmpty(String body) {
        for (String key : POST_KEYS) {
            String start = '"' + key + "\":{";
            for (int at = body.indexOf(start); at >= 0; at = body.indexOf(start, at)) {
                at += start.length();
                char c = 0;
                while (at < body.length() && (c = body.charAt(at)) != '{' && c != '}') at++;
                if (c == '}') return true;
            }
        }
        return false;
    }

    private static boolean isWithheld(String text) {
        return text.contains("ocal regulation");
    }

    // Rows with only an id.

    /** A "TweetResults" object without its post. */
    private static final class Hole {
        final JSONObject parent, results;
        final String key, id;
        /** No notice says why, so only sensitive posts are filled in. */
        final boolean silent;

        Hole(JSONObject parent, String key, JSONObject results, String id, boolean silent) {
            this.parent = parent;
            this.key = key;
            this.results = results;
            this.id = id;
            this.silent = silent;
        }
    }

    private void visit(Object node, List<Hole> holes, int depth) {
        if (depth > 60) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) visit(a.opt(i), holes, depth + 1);
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if ("User".equals(o.optString("__typename"))) rememberAccount(o);
            for (Iterator<String> keys = o.keys(); keys.hasNext(); ) {
                String key = keys.next();
                Object child = o.opt(key);
                if (child instanceof JSONObject) {
                    JSONObject results = (JSONObject) child;
                    String id = results.optString("rest_id");
                    if (BlockedPost.isPostId(id)) {
                        JSONObject result = results.optJSONObject("result");
                        String type = result != null ? result.optString("__typename") : "";
                        if (result == null ? key.equals("tweet_results") || key.equals("repostedStatusResults") || key.equals("quotedPostResults")
                                : (type.equals("TweetTombstone") || type.equals("TweetUnavailable")) && isWithheld(result.toString())) {
                            holes.add(new Hole(o, key, results, id, result == null));
                            continue;
                        }
                    }
                }
                visit(child, holes, depth + 1);
            }
        }
    }

    private void rememberAccount(JSONObject user) {
        JSONObject core = user.optJSONObject("core");
        String handle = core != null ? core.optString("screen_name") : "";
        // Some places have only a name; a post's author needs the rest too.
        if (!handle.isEmpty() && user.has("avatar") && user.has("relationship_perspectives") && BlockedPost.isPostId(user.optString("rest_id"))) {
            accounts.put(handle.toLowerCase(Locale.ROOT), user);
        }
    }

    private JSONObject account(String handle) {
        return accounts.get(handle.toLowerCase(Locale.ROOT));
    }

    /** One withheld post in X's format, or null when it can't be found in time. */
    JSONObject post(String id) {
        return source.posts(Collections.singleton(id), Collections.emptySet(), this::account).get(id);
    }

    /** The same without a request, or null. */
    JSONObject kept(String id) {
        return source.kept(id, this::account);
    }

    /** Sets whether a post, or the one it reposts, shows as bookmarked. */
    static void mark(JSONObject post, boolean bookmarked) throws JSONException {
        original(post).getJSONObject("perspective").put("bookmarked", bookmarked);
    }

    private static JSONObject original(JSONObject post) throws JSONException {
        JSONObject results = post.getJSONObject("legacy").optJSONObject("repostedStatusResults");
        return results != null ? results.getJSONObject("result") : post;
    }

    private void applyMark(JSONObject post) throws JSONException {
        String id = original(post).getString("rest_id");
        marks.withheld(id);
        mark(post, marks.has(id));
    }

    /** [bookmarks]: the answer is the user's own list of bookmarks. */
    private boolean fill(List<Hole> holes, boolean bookmarks) throws JSONException {
        if (holes.isEmpty()) return false;
        Set<String> ids = new LinkedHashSet<>(), silent = new HashSet<>();
        for (Hole h : holes) if (!h.silent && ids.size() < MAX_POSTS) ids.add(h.id);
        // After the others, and fewer: most are deleted posts, and the service answers only so many.
        for (Hole h : holes) if (h.silent && silent.size() < MAX_SILENT && ids.add(h.id)) silent.add(h.id);
        Map<String, JSONObject> posts = source.posts(ids, silent, this::account);
        boolean changed = false;
        for (Hole h : holes) {
            JSONObject post = posts.get(h.id);
            if (post == null || h.silent && !XPost.isSensitive(post)) continue;
            if (bookmarks && h.key.equals("tweet_results")) marks.set(original(post).getString("rest_id"), true);
            applyMark(post);
            h.results.put("result", post);
            // The quote is asked for twice: in full, and as an id only.
            if (h.key.equals("quotedPostResults")) h.parent.put("quoted_tweet_results", XPost.reference(h.id));
            changed = true;
        }
        return changed;
    }

    // Profiles.

    /** One of X's rows, or one that is added. [key] orders by time: a post id. */
    private static final class Row {
        final long key;
        final long sort;

        Row(long key, long sort) {
            this.key = key;
            this.sort = sort;
        }
    }

    private static final class Added {
        final long key;
        final JSONObject post;

        Added(long key, JSONObject post) {
            this.key = key;
            this.post = post;
        }
    }

    private boolean fillProfile(String query, JSONObject root, String body) throws JSONException {
        JSONArray instructions = (JSONArray) find(root, "instructions", 0);
        String userId = profileId(root);
        if (instructions == null || userId == null) return false;

        List<Row> rows = new ArrayList<>();
        // Every id X sent, and reposts by the id of their original.
        Set<String> known = new HashSet<>();
        Map<String, Long> reposts = new LinkedHashMap<>();
        JSONArray entries = null, grid = null;
        String gridPrefix = null;
        long bottom = -1;
        boolean spread = false;
        for (int i = 0; i < instructions.length(); i++) {
            JSONObject instruction = instructions.optJSONObject(i);
            if (instruction == null) continue;
            JSONObject single = instruction.optJSONObject("entry");
            if (single != null) {
                spread |= spread(single);
                JSONObject pinned = post(item(single));
                if (pinned != null) note(pinned, known, null);
            }
            JSONArray items = instruction.optJSONArray("module_items");
            if (items != null) {
                grid = items;
                gridPrefix = instruction.optString("module_entry_id") + "-tweet-";
                for (int j = 0; j < items.length(); j++) addRow(rows, known, reposts, post(moduleItem(items.optJSONObject(j))), 0);
            }
            if (!"TimelineAddEntries".equals(instruction.optString("__typename")) || instruction.optJSONArray("entries") == null) continue;
            entries = instruction.optJSONArray("entries");
            for (int j = 0; j < entries.length(); j++) {
                JSONObject entry = entries.optJSONObject(j);
                JSONObject content = entry != null ? entry.optJSONObject("content") : null;
                if (content == null) continue;
                spread |= spread(entry);
                long sort = entry.optLong("sort_index");
                JSONArray module = content.optJSONArray("items");
                if (module != null) {
                    long newest = 0;
                    for (int k = 0; k < module.length(); k++) {
                        newest = Math.max(newest, note(post(moduleItem(module.optJSONObject(k))), known, reposts));
                    }
                    if (newest > 0) rows.add(new Row(newest, sort));
                    if (isGrid(query) && newest > 0) {
                        grid = module;
                        gridPrefix = entry.optString("entry_id") + "-tweet-";
                        rows.remove(rows.size() - 1);
                        for (int k = 0; k < module.length(); k++) addRow(rows, known, reposts, post(moduleItem(module.optJSONObject(k))), sort);
                    }
                } else if ("TimelineTimelineCursor".equals(content.optString("__typename"))) {
                    if ("Bottom".equals(content.optString("cursor_type"))) bottom = sort;
                } else {
                    addRow(rows, known, reposts, post(item(entry)), sort);
                }
            }
        }

        // Only profiles that look like they have withheld posts are looked up.
        String tab = userId + "/" + query;
        if (rows.size() >= SHORT_PAGE && !body.contains("\"possibly_sensitive\":true") && !isWithheld(body)
                && !body.contains("\"profile_interstitial_type\":\"sensitive")) {
            return spread;
        }
        Long before = shown.get(tab);
        long newest = 0, oldest = Long.MAX_VALUE;
        for (Row r : rows) {
            newest = Math.max(newest, r.key);
            oldest = Math.min(oldest, r.key);
        }
        // A page that only has posts older than those shown continues the list; any other starts it.
        boolean continues = before != null && newest < before && (!rows.isEmpty() || bottom >= 0);
        long high = continues ? before : Long.MAX_VALUE, low = rows.isEmpty() ? 0 : oldest;
        if (!rows.isEmpty()) shown.put(tab, oldest);

        List<Added> added = missing(query, source.profile(userId, isGrid(query), low), known, reposts, low, high);
        if (added.isEmpty()) return spread;
        if (rows.isEmpty()) shown.put(tab, added.get(added.size() - 1).key);
        if (isGrid(query)) return addToGrid(added, grid, gridPrefix, entries, instructions, bottom) || spread;
        if (entries == null) {
            entries = new JSONArray();
            instructions.put(new JSONObject().put("__typename", "TimelineAddEntries").put("entries", entries));
        }
        addEntries(added, rows, entries, bottom);
        return true;
    }

    /** The listed posts X left out that belong between [low] and [high], newest first. */
    private List<Added> missing(String query, List<JSONObject> listed, Set<String> known, Map<String, Long> reposts,
                                long low, long high) throws JSONException {
        List<Added> added = new ArrayList<>();
        long[] keys = keys(listed, reposts);
        for (int i = 0; i < listed.size() && added.size() < MAX_ADDED; i++) {
            JSONObject o = listed.get(i), by = o.optJSONObject("reposted_by");
            String id = o.optString("id");
            boolean repost = by != null;
            if (keys[i] <= low || keys[i] >= high || (repost ? reposts.containsKey(id) : known.contains(id))) continue;
            if (repost ? query.equals(ORIGINALS) || isGrid(query) : query.equals(REPOSTS)) continue;
            JSONObject post = XPost.fromFx(o, this::account);
            if (post == null || query.equals(PHOTOS) && !XPost.has(post, false) || query.equals(VIDEOS) && !XPost.has(post, true)) continue;
            // X's own answer has every other post, so the rest are gaps for another reason.
            if (!XPost.isSensitive(post)) continue;
            if (repost) {
                JSONObject user = XPost.fxUser(by, this::account);
                if (user == null) continue;
                post = XPost.repostBy(user, post);
            }
            applyMark(post);
            if (known.add(post.getString("rest_id"))) added.add(new Added(keys[i], post));
        }
        Collections.sort(added, (a, b) -> Long.compare(b.key, a.key));
        return added;
    }

    /**
     * When each listed post appeared on the profile. A post's own id says it. A repost is listed
     * with the original's id, so it goes right below the row above it.
     */
    private static long[] keys(List<JSONObject> listed, Map<String, Long> reposts) {
        long[] keys = new long[listed.size()];
        long newest = 0;
        int start = 0;
        for (int i = 0; i < keys.length; i++) {
            JSONObject o = listed.get(i);
            String id = o.optString("id");
            if (o.optJSONObject("reposted_by") == null) keys[i] = BlockedPost.isPostId(id) ? Long.parseLong(id) : 0;
            else if (reposts.containsKey(id)) keys[i] = reposts.get(id);
            newest = Math.max(newest, keys[i]);
        }
        // A pinned post comes first whatever its age.
        if (keys.length > 0 && keys[0] > 0 && keys[0] < newest) start = 1;
        long above = newest + keys.length + 1;
        for (int i = start; i < keys.length; i++) {
            if (keys[i] == 0) keys[i] = above - 1;
            above = keys[i];
        }
        return keys;
    }

    private static void addEntries(List<Added> added, List<Row> rows, JSONArray entries, long bottom) throws JSONException {
        Map<Long, Integer> used = new LinkedHashMap<>();
        for (int i = 0; i < added.size(); i++) {
            Added a = added.get(i);
            Row above = null, first = null;
            for (Row r : rows) {
                if (r.key >= a.key && (above == null || r.key < above.key)) above = r;
                if (first == null || r.sort > first.sort) first = r;
            }
            long sort;
            if (above != null) {
                int n = used.containsKey(above.sort) ? used.get(above.sort) + 1 : 1;
                used.put(above.sort, n);
                sort = above.sort - n;
            } else {
                long base = first != null ? first.sort : bottom >= 0 ? bottom : spread(added.get(added.size() - 1).key);
                sort = base + added.size() - i;
            }
            JSONObject entry = new JSONObject().put("entry_id", "tweet-" + a.post.getString("rest_id"))
                    .put("sort_index", Long.toString(sort)).put("content", timelineItem(a.post, "Tweet"));
            entries.put(entry);
        }
    }

    private static boolean addToGrid(List<Added> added, JSONArray grid, String prefix, JSONArray entries, JSONArray instructions,
                                     long bottom) throws JSONException {
        if (grid != null) {
            for (Added a : added) {
                int at = 0;
                while (at < grid.length() && key(post(moduleItem(grid.optJSONObject(at)))) >= a.key) at++;
                insert(grid, at, gridItem(prefix, a.post));
            }
            return true;
        }
        // X makes the grid with its first posts. Without any, it is made here.
        JSONArray items = new JSONArray();
        for (Added a : added) items.put(gridItem("profile-grid-0-tweet-", a.post));
        if (entries == null) {
            entries = new JSONArray();
            instructions.put(new JSONObject().put("__typename", "TimelineAddEntries").put("entries", entries));
        }
        entries.put(new JSONObject().put("entry_id", "profile-grid-0")
                .put("sort_index", Long.toString((bottom >= 0 ? bottom : spread(added.get(0).key)) + 1))
                .put("content", new JSONObject().put("__typename", "TimelineTimelineModule").put("display_type", "VerticalGrid").put("items", items)));
        return true;
    }

    private static JSONObject gridItem(String prefix, JSONObject post) throws JSONException {
        return new JSONObject().put("entry_id", prefix + post.getString("rest_id")).put("item", timelineItem(post, "MediaGrid"));
    }

    private static JSONObject timelineItem(JSONObject post, String display) throws JSONException {
        return new JSONObject().put("__typename", "TimelineTimelineItem").put("content",
                new JSONObject().put("__typename", "TimelineTweet").put("tweet_display_type", display).put("tweet_results", XPost.results(post)));
    }

    private static void insert(JSONArray array, int at, Object value) throws JSONException {
        for (int i = array.length(); i > at; i--) array.put(i, array.get(i - 1));
        array.put(at, value);
    }

    private static boolean spread(JSONObject entry) throws JSONException {
        String sort = entry.optString("sort_index");
        if (!sort.matches("[0-9]{10,18}|[1-8][0-9]{18}")) return false;
        long spread = spread(Long.parseLong(sort));
        entry.put("sort_index", entry.opt("sort_index") instanceof Number ? (Object) spread : Long.toString(spread));
        return true;
    }

    /**
     * Keeps the order of rows and depends on nothing else, so pages loaded apart still fit
     * together. Rows numbered by their post's id stay apart too, as ids seconds apart differ by
     * billions. Only two rows on either side of a multiple of BLOCK would swap, about one page in a million.
     */
    static long spread(long sort) {
        long end = (sort / BLOCK + 1) * BLOCK;
        return end - (end - sort) * SPREAD;
    }

    private static void addRow(List<Row> rows, Set<String> known, Map<String, Long> reposts, JSONObject post, long sort) {
        long key = note(post, known, reposts);
        if (key > 0) rows.add(new Row(key, sort));
    }

    /** Remembers a row's post, given as "TweetResults". Its id as a number, or 0. */
    private static long note(JSONObject results, Set<String> known, Map<String, Long> reposts) {
        long key = key(results);
        if (key == 0) return 0;
        known.add(results.optString("rest_id"));
        JSONObject post = results.optJSONObject("result");
        if (post != null && post.optJSONObject("tweet") != null) post = post.optJSONObject("tweet");
        JSONObject legacy = post != null ? post.optJSONObject("legacy") : null;
        JSONObject original = legacy != null ? legacy.optJSONObject("repostedStatusResults") : null;
        if (original != null && reposts != null) reposts.put(original.optString("rest_id"), key);
        return key;
    }

    private static long key(JSONObject results) {
        String id = results != null ? results.optString("rest_id") : "";
        return BlockedPost.isPostId(id) ? Long.parseLong(id) : 0;
    }

    private static JSONObject item(JSONObject entry) {
        return entry != null ? entry.optJSONObject("content") : null;
    }

    private static JSONObject moduleItem(JSONObject item) {
        return item != null ? item.optJSONObject("item") : null;
    }

    private static JSONObject post(JSONObject item) {
        JSONObject content = item != null ? item.optJSONObject("content") : null;
        return content != null ? content.optJSONObject("tweet_results") : null;
    }

    private static String profileId(JSONObject root) {
        JSONObject data = root.optJSONObject("data"), results = data != null ? data.optJSONObject("user_result") : null;
        if (results == null) return null;
        JSONObject user = results.optJSONObject("result");
        String id = user != null ? user.optString("rest_id") : "";
        if (!BlockedPost.isPostId(id)) id = results.optString("rest_id");
        return BlockedPost.isPostId(id) ? id : null;
    }

    private static Object find(JSONObject o, String key, int depth) {
        if (o.optJSONArray(key) != null) return o.optJSONArray(key);
        if (depth > 8) return null;
        for (Iterator<String> keys = o.keys(); keys.hasNext(); ) {
            JSONObject child = o.optJSONObject(keys.next());
            Object found = child != null ? find(child, key, depth + 1) : null;
            if (found != null) return found;
        }
        return null;
    }
}
