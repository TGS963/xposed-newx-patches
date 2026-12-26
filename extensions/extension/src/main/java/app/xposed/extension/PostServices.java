package app.xposed.extension;

import org.json.JSONArray;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The services withheld posts are read from: FxTwitter for posts, accounts and an account's list,
 * and VxTwitter for posts FxTwitter doesn't give, such as reposts. They get a post's id, an author's handle or an account's id, and nothing about the
 * user. X waits for these answers, so every call has a time limit; what comes later is kept for
 * the next time the page loads. VxTwitter answers only about 20 requests in a row before it
 * refuses more for up to an hour, so a post is asked for once and then kept. Thread-safe.
 */
final class PostServices implements BlockedAnswers.Source {
    interface Downloader {
        String get(String address) throws IOException;
    }

    /** A service's answer other than 200. */
    static final class Refused extends IOException {
        final int code;
        /** How long the service asks to wait, or 0. */
        final long waitMs;

        Refused(int code, long waitMs) {
            super("HTTP " + code);
            this.code = code;
            this.waitMs = waitMs;
        }
    }

    private static final String VX = "https://api.vxtwitter.com/status/", FX = "https://api.fxtwitter.com/", FX_POST = FX + "2/thread/", FX_LIST = FX + "2/profile/id:";
    private static final int CONNECT_MS = 10_000, READ_MS = 30_000, MAX_BYTES = 8 * 1024 * 1024;
    private static final long POSTS_WAIT_MS = 9_000, ACCOUNT_WAIT_MS = 4_000, PROFILE_WAIT_MS = 8_000, FULL_LIST_WAIT_MS = 3_000, RETRY_MS = 30_000, FRESH_MS = 180_000;
    /** Rows without a notice are mostly deleted posts, which VxTwitter takes long to say. */
    private static final long SILENT_WAIT_MS = 3_000;
    /** For a list that is already there but old. */
    private static final long REFRESH_WAIT_MS = 2_500;
    private static final long FULL_LIST_RETRY_MS = 300_000;
    private static final long DAY_MS = 86_400_000, KEEP_POST_MS = 30 * DAY_MS, KEEP_ACCOUNT_MS = 7 * DAY_MS, KEEP_MISSING_MS = DAY_MS / 24;
    /** How long FxTwitter has for a post before VxTwitter is asked too. */
    private static final long FIRST_WAIT_MS = 4_500;
    private static final long BUSY_MS = 600_000, MAX_BUSY_MS = 3_600_000;
    private static final String FULL = "/statuses";
    /** Pages of a list loaded at once. */
    private static final int MAX_PAGES = 4;

    private static final class Post {
        final Future<JSONObject> future;
        final long at = System.currentTimeMillis();

        Post(Future<JSONObject> future) {
            this.future = future;
        }
    }

    private static final class Listing {
        List<JSONObject> posts = new ArrayList<>();
        String cursor;
        boolean complete;
        long loadedAt, failedAt, oldest;
        Future<?> loading;
    }

    private final PostStore store;
    private final Downloader web;
    private final ExecutorService io = pool("xposed-post-services");
    /** Apart from {@link #io}, so slow lists don't hold up posts. */
    private final ExecutorService listIo = pool("xposed-post-lists");
    /** FxTwitter's posts and accounts. Apart from {@link #io}, whose tasks wait for these. */
    private final ExecutorService accountIo = pool("xposed-post-accounts");
    // Guarded by itself.
    private final Map<String, Post> posts = lru(300);
    private final Map<String, JSONObject> accounts = Collections.synchronizedMap(lru(300));
    // Guarded by itself, and so is every Listing in it.
    private final Map<String, Listing> listings = lru(30);
    /** Until when a service gets no requests, because it said it had too many. By its address. */
    private final Map<String, Long> busy = new ConcurrentHashMap<>();
    /** The last full list failed or was late, so pages don't wait for the next one. */
    private volatile boolean fullListFails;

    PostServices(PostStore store, Downloader web) {
        this.store = store;
        this.web = web;
    }

    private static ExecutorService pool(String name) {
        return Executors.newFixedThreadPool(6, r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    private static <V> Map<String, V> lru(int size) {
        return new LinkedHashMap<String, V>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > size;
            }
        };
    }

    @Override
    public Map<String, JSONObject> posts(Collection<String> ids, Set<String> silent, XPost.Accounts seen) {
        long start = System.currentTimeMillis();
        XPost.Accounts all = accounts(seen);
        Map<String, JSONObject> found = new HashMap<>();
        Map<String, Future<JSONObject>> waiting = new LinkedHashMap<>();
        for (String id : ids) {
            JSONObject listed = listed(id, all);
            if (listed != null) found.put(id, listed);
            else waiting.put(id, ask(id, seen, silent.contains(id), RETRY_MS));
        }
        for (Map.Entry<String, Future<JSONObject>> e : waiting.entrySet()) {
            long end = start + (silent.contains(e.getKey()) ? SILENT_WAIT_MS : POSTS_WAIT_MS);
            try {
                JSONObject answer = e.getValue().get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                JSONObject post = XPost.from(answer, e.getKey(), all);
                if (post != null) found.put(e.getKey(), post);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception late) {
                // Late, unknown to the service or unreadable: X's notice stays.
            }
        }
        return found;
    }

    @Override
    public JSONObject kept(String id, XPost.Accounts seen) {
        XPost.Accounts all = accounts(seen);
        JSONObject listed = listed(id, all);
        if (listed != null) return listed;
        try {
            Post post;
            synchronized (posts) {
                post = posts.get(id);
            }
            JSONObject answer = post != null && post.future.isDone() ? post.future.get() : store.read("p-" + id, KEEP_POST_MS);
            if (answer == null) return null;
            Set<String> handles = new HashSet<>();
            addHandles(answer, handles, 2);
            for (String handle : handles) {
                if (all.find(handle) == null) {
                    JSONObject user = store.read("u-" + handle, KEEP_ACCOUNT_MS);
                    if (user != null) accounts.put(handle, user);
                }
            }
            return XPost.from(answer, id, all);
        } catch (Exception e) {
            return null;
        }
    }

    /** A post in VxTwitter's format, for the view that draws it without X. Blocks. */
    JSONObject answer(String id) throws Exception {
        try {
            return XPost.toVx(ask(id, handle -> null, false, 0).get(READ_MS, TimeUnit.MILLISECONDS));
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }

    private Future<JSONObject> ask(String id, XPost.Accounts seen, boolean silent, long retryMs) {
        synchronized (posts) {
            Post post = posts.get(id);
            long age = post != null ? System.currentTimeMillis() - post.at : 0;
            if (post == null || failed(post.future) && age >= retryMs || age > KEEP_MISSING_MS && isMissing(post.future, id)) {
                post = new Post(io.submit(() -> load(id, seen, silent)));
                posts.put(id, post);
            }
            return post.future;
        }
    }

    private XPost.Accounts accounts(XPost.Accounts seen) {
        return handle -> {
            JSONObject user = seen.find(handle);
            return user != null ? user : accounts.get(handle.toLowerCase(Locale.ROOT));
        };
    }

    /** The post from a profile's list that is already loaded, or null. */
    private JSONObject listed(String id, XPost.Accounts all) {
        JSONObject found = null;
        synchronized (listings) {
            for (Listing listing : listings.values()) {
                for (JSONObject o : listing.posts) if (id.equals(o.optString("id"))) found = o;
            }
        }
        try {
            return found != null ? XPost.fromFx(found, all) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isMissing(Future<JSONObject> future, String id) {
        try {
            return future.isDone() && !XPost.isAbout(future.get(), id);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean failed(Future<JSONObject> future) {
        if (!future.isDone()) return false;
        try {
            future.get();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** The post from the first service that has it. */
    private JSONObject fetch(String id, boolean silent) throws Exception {
        Future<JSONObject> first = accountIo.submit(() -> {
            JSONObject post = new JSONObject(get(FX_POST + id)).optJSONObject("status");
            // For a repost it gives the original.
            if (post == null || !XPost.isAbout(post, id)) throw new IOException("Another post");
            return post;
        });
        boolean late = false;
        try {
            return first.get(FIRST_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            late = true;
        } catch (ExecutionException e) {
            // A row without a notice is then taken as deleted.
            if (silent && e.getCause() instanceof Refused && ((Refused) e.getCause()).code == 404) return new JSONObject();
        }
        try {
            return new JSONObject(get(VX + id));
        } catch (Exception e) {
            if (late) return first.get(READ_MS, TimeUnit.MILLISECONDS);
            throw e;
        }
    }

    private String get(String address) throws IOException {
        String service = address.startsWith(VX) ? VX : FX;
        Long until = busy.get(service);
        long wait = until != null ? until - System.currentTimeMillis() : 0;
        if (wait > 0) throw new Refused(429, wait);
        try {
            return web.get(address);
        } catch (Refused e) {
            if (e.code == 429) busy.put(service, System.currentTimeMillis() + (e.waitMs > 0 ? Math.min(e.waitMs, MAX_BUSY_MS) : BUSY_MS));
            throw e;
        }
    }

    /** A service's answer for a post, once the accounts it names are known too. */
    private JSONObject load(String id, XPost.Accounts seen, boolean silent) throws Exception {
        JSONObject post = store.read("p-" + id, KEEP_POST_MS);
        if (post == null) post = store.read("n-" + id, KEEP_MISSING_MS);
        if (post == null) {
            post = fetch(id, silent);
            // An answer without the post is about a deleted one, or a passing failure, so it is kept for less long.
            store.write((XPost.isAbout(post, id) ? "p-" : "n-") + id, post);
        }
        Set<String> handles = new HashSet<>();
        addHandles(post, handles, 2);
        List<Future<?>> lookups = new ArrayList<>();
        for (String handle : handles) {
            if (seen.find(handle) == null && !accounts.containsKey(handle)) lookups.add(accountIo.submit(() -> loadAccount(handle)));
        }
        long end = System.currentTimeMillis() + ACCOUNT_WAIT_MS;
        for (Future<?> lookup : lookups) {
            try {
                lookup.get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            } catch (TimeoutException late) {
                // The post shows without it.
            }
        }
        return post;
    }

    /** A service fails now and then, and answers the second time. */
    private void loadAccount(String handle) {
        JSONObject kept = store.read("u-" + handle, KEEP_ACCOUNT_MS);
        if (kept != null) {
            accounts.put(handle, kept);
            return;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                JSONObject answer = new JSONObject(get(FX + handle)).optJSONObject("user");
                JSONObject user = answer != null ? XPost.fxUser(answer, h -> null) : null;
                if (user != null) {
                    accounts.put(handle, user);
                    store.write("u-" + handle, user);
                }
                return;
            } catch (Exception e) {
                // Tried again, or left out.
            }
        }
    }

    private static void addHandles(JSONObject post, Set<String> handles, int depth) {
        if (post == null || depth < 0) return;
        String handle = post.optString("user_screen_name");
        if (handle.matches("[A-Za-z0-9_]{1,20}")) handles.add(handle.toLowerCase(Locale.ROOT));
        addHandles(post.optJSONObject("qrt"), handles, depth - 1);
        addHandles(post.optJSONObject("retweet"), handles, depth - 1);
    }

    @Override
    public List<JSONObject> profile(String userId, boolean media, long oldest) {
        long start = System.currentTimeMillis();
        Listing own = listing(userId + "/media", oldest), all = media ? null : listing(userId + FULL, oldest);
        // The media list has nearly every withheld post and is the quicker one. The full list adds reposts.
        await(own, start, PROFILE_WAIT_MS, oldest);
        if (all != null && !fullListFails) {
            if (!await(all, start, FULL_LIST_WAIT_MS, oldest)) fullListFails = true;
        }
        synchronized (listings) {
            if (all == null) return new ArrayList<>(own.posts);
            List<JSONObject> posts = new ArrayList<>(all.posts);
            Set<String> ids = new HashSet<>();
            for (JSONObject o : posts) ids.add(id(o));
            for (JSONObject o : own.posts) if (ids.add(id(o))) posts.add(o);
            return posts;
        }
    }

    /** The list, which starts loading when it is old or doesn't reach far enough. */
    private Listing listing(String key, long oldest) {
        synchronized (listings) {
            Listing listing = listings.get(key);
            if (listing == null) listings.put(key, listing = new Listing());
            long now = System.currentTimeMillis();
            boolean stale = now - listing.loadedAt > FRESH_MS, enough = !listing.posts.isEmpty() && (listing.complete || listing.oldest < oldest);
            if (listing.loading == null && now - listing.failedAt > (key.endsWith(FULL) ? FULL_LIST_RETRY_MS : RETRY_MS) && (stale || !enough)) {
                Listing target = listing;
                listing.loading = listIo.submit(() -> load(target, key, stale, oldest));
            }
            return listing;
        }
    }

    /** False when it is still loading. */
    private boolean await(Listing listing, long start, long waitMs, long oldest) {
        Future<?> loading;
        long end;
        synchronized (listings) {
            loading = listing.loading;
            boolean usable = !listing.posts.isEmpty() && (listing.complete || listing.oldest < oldest);
            end = start + (usable ? Math.min(waitMs, REFRESH_WAIT_MS) : waitMs);
        }
        if (loading == null) return true;
        try {
            loading.get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception late) {
            // What is loaded so far is used.
        }
        return loading.isDone();
    }

    private void load(Listing listing, String key, boolean restart, long oldest) {
        List<JSONObject> loaded = new ArrayList<>();
        String url = FX_LIST + key, cursor = null;
        boolean full = key.endsWith(FULL);
        try {
            if (!restart) {
                synchronized (listings) {
                    loaded.addAll(listing.posts);
                    cursor = listing.cursor;
                }
            }
            Set<String> ids = new HashSet<>();
            for (JSONObject o : loaded) ids.add(id(o));
            for (int page = 0; page < (oldest > 0 ? MAX_PAGES : 2); page++) {
                String address = cursor == null ? url : url + "?cursor=" + URLEncoder.encode(cursor, "UTF-8");
                JSONObject answer;
                try {
                    answer = new JSONObject(get(address));
                } catch (Exception e) {
                    // The full list takes half a minute to fail, and then fails again.
                    if (full || e instanceof Refused && ((Refused) e).code == 429) throw e;
                    // FxTwitter fails now and then, and usually answers the second time.
                    answer = new JSONObject(get(address));
                }
                if (full) fullListFails = false;
                JSONArray results = answer.optJSONArray("results");
                int before = loaded.size();
                for (int i = 0; results != null && i < results.length(); i++) {
                    JSONObject o = results.optJSONObject(i);
                    if (o != null && ids.add(id(o))) loaded.add(o);
                }
                JSONObject cursors = answer.optJSONObject("cursor");
                String next = cursors != null && !cursors.isNull("bottom") ? cursors.optString("bottom") : "";
                boolean complete = next.isEmpty() || next.equals(cursor) || loaded.size() == before;
                long reached = oldest(loaded);
                synchronized (listings) {
                    listing.posts = new ArrayList<>(loaded);
                    listing.cursor = cursor = next;
                    listing.complete = complete;
                    listing.oldest = reached;
                    listing.loadedAt = System.currentTimeMillis();
                }
                if (complete || reached < oldest) return;
            }
        } catch (Exception e) {
            if (full) fullListFails = true;
            synchronized (listings) {
                listing.failedAt = System.currentTimeMillis();
            }
        } finally {
            synchronized (listings) {
                listing.loading = null;
            }
        }
    }

    private static String id(JSONObject o) {
        return o.optString("id") + (o.optJSONObject("reposted_by") != null ? "/repost" : "");
    }

    /** The oldest post of the account's own. A pinned post, which comes first, and reposts don't count. */
    private static long oldest(List<JSONObject> posts) {
        long oldest = Long.MAX_VALUE;
        for (int i = 1; i < posts.size(); i++) {
            JSONObject o = posts.get(i);
            if (o.optJSONObject("reposted_by") == null && BlockedPost.isPostId(o.optString("id"))) {
                oldest = Math.min(oldest, Long.parseLong(o.optString("id")));
            }
        }
        return oldest;
    }

    static String download(String address) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        try {
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            // Android's default names the phone's model, and VxTwitter refuses names that look like a browser.
            c.setRequestProperty("User-Agent", CloudCache.USER_AGENT);
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new Refused(code, Math.max(0, c.getHeaderFieldInt("Retry-After", 0)) * 1000L);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (out.size() + n > MAX_BYTES) throw new IOException("Too large");
                    out.write(buffer, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }
}
