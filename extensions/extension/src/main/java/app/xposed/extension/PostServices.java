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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The services withheld posts are read from: VxTwitter for one post or account, FxTwitter for an
 * account's list. They get a post's id, an author's handle or an account's id, and nothing about
 * the user. X waits for these answers, so every call has a time limit; what comes later is kept
 * for the next time the page loads. Thread-safe.
 */
final class PostServices implements BlockedAnswers.Source {
    private static final String VX = "https://api.vxtwitter.com/", FX = "https://api.fxtwitter.com/2/profile/id:";
    private static final int CONNECT_MS = 10_000, READ_MS = 30_000, MAX_BYTES = 8 * 1024 * 1024;
    private static final long POSTS_WAIT_MS = 9_000, ACCOUNT_WAIT_MS = 4_000, PROFILE_WAIT_MS = 8_000, FULL_LIST_WAIT_MS = 5_000, RETRY_MS = 30_000, FRESH_MS = 180_000;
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

    private final ExecutorService io = pool("xposed-post-services");
    /** Apart from {@link #io}, whose posts wait for these. */
    private final ExecutorService accountIo = pool("xposed-post-accounts");
    // Guarded by itself.
    private final Map<String, Post> posts = lru(300);
    private final Map<String, JSONObject> accounts = Collections.synchronizedMap(lru(300));
    // Guarded by itself, and so is every Listing in it.
    private final Map<String, Listing> listings = lru(30);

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
    public Map<String, JSONObject> posts(Collection<String> ids, XPost.Accounts seen) {
        long end = System.currentTimeMillis() + POSTS_WAIT_MS;
        Map<String, Future<JSONObject>> waiting = new LinkedHashMap<>();
        synchronized (posts) {
            for (String id : ids) {
                Post post = posts.get(id);
                if (post == null || failed(post.future) && System.currentTimeMillis() - post.at > RETRY_MS) {
                    post = new Post(io.submit(() -> post(id, seen)));
                    posts.put(id, post);
                }
                waiting.put(id, post.future);
            }
        }
        XPost.Accounts all = handle -> {
            JSONObject user = seen.find(handle);
            return user != null ? user : accounts.get(handle.toLowerCase(Locale.ROOT));
        };
        Map<String, JSONObject> found = new HashMap<>();
        for (Map.Entry<String, Future<JSONObject>> e : waiting.entrySet()) {
            try {
                JSONObject answer = e.getValue().get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                JSONObject post = XPost.fromVx(answer, e.getKey(), all);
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

    private static boolean failed(Future<JSONObject> future) {
        if (!future.isDone()) return false;
        try {
            future.get();
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    /** VxTwitter's answer for a post, once the accounts it names are known too. */
    private JSONObject post(String id, XPost.Accounts seen) throws Exception {
        JSONObject post = new JSONObject(download(VX + "status/" + id));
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

    /** VxTwitter fails now and then for accounts, and answers the second time. */
    private void loadAccount(String handle) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                JSONObject user = XPost.vxUser(new JSONObject(download(VX + handle)));
                if (user != null) accounts.put(handle, user);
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
        Listing own = listing(userId + "/media", oldest), all = media ? null : listing(userId + "/statuses", oldest);
        // The media list has nearly every withheld post and is the quicker one. The full list adds reposts.
        await(own, start + PROFILE_WAIT_MS);
        if (all != null) await(all, start + FULL_LIST_WAIT_MS);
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
            if (listing.loading == null && now - listing.failedAt > RETRY_MS && (stale || !enough)) {
                Listing target = listing;
                listing.loading = io.submit(() -> load(target, FX + key, stale, oldest));
            }
            return listing;
        }
    }

    private void await(Listing listing, long end) {
        Future<?> loading;
        synchronized (listings) {
            loading = listing.loading;
        }
        if (loading == null) return;
        try {
            loading.get(Math.max(0, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception late) {
            // What is loaded so far is used.
        }
    }

    private void load(Listing listing, String url, boolean restart, long oldest) {
        List<JSONObject> loaded = new ArrayList<>();
        String cursor = null;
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
                    answer = new JSONObject(download(address));
                } catch (Exception e) {
                    // FxTwitter fails now and then, and usually answers the second time.
                    answer = new JSONObject(download(address));
                }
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
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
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
