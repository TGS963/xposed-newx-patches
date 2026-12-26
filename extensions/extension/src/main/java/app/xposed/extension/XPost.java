package app.xposed.extension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes posts from VxTwitter and FxTwitter the way X's own GraphQL answers do, so X draws them
 * itself. Both services are untrusted: only X's own media is kept, and every field X's reader
 * requires is always written, because one that is missing would fail the whole page.
 */
final class XPost {
    /** Finds accounts by handle. */
    interface Accounts {
        /** The account as X's GraphQL "User", or null when it can't be found. */
        JSONObject find(String handle);
    }

    private static final int MAX_MEDIA = 50, MAX_TEXT = 100_000;
    /** Ids from here on stand in for unknown ones; X gives out much smaller ones. */
    private static final long UNKNOWN_ACCOUNT = 9_000_000_000_000_000_000L;
    private static final Pattern LINK = Pattern.compile("https?://[^\\s]+[^\\s.,;:!?)\\]'\"]");
    private static final Pattern HASHTAG = Pattern.compile("(?<![\\p{L}\\p{N}_&/])#([\\p{L}\\p{M}\\p{N}_]*[\\p{L}_][\\p{L}\\p{M}\\p{N}_]*)");

    private XPost() {
    }

    /** Whether a service's answer is this post. */
    static boolean isAbout(JSONObject o, String id) {
        return id.equals(o.optString("tweetID")) || id.equals(o.optString("id"));
    }

    /** A post from either service's answer for this id, or null when it is unusable. */
    static JSONObject from(JSONObject o, String id, Accounts accounts) throws JSONException {
        return o.has("tweetID") ? fromVx(o, id, accounts) : isAbout(o, id) ? fromFx(o, accounts) : null;
    }

    /** What {@link BlockedPost} reads of an answer, in VxTwitter's format. */
    static JSONObject toVx(JSONObject o) throws JSONException {
        JSONObject author = o.optJSONObject("author"), holder = o.optJSONObject("media"), quoted = o.optJSONObject("quote");
        if (o.has("tweetID") || author == null) return o;
        JSONArray media = new JSONArray(), all = holder != null ? holder.optJSONArray("all") : null;
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject m = all.optJSONObject(i);
            if (m == null) continue;
            String type = m.optString("type");
            media.put(new JSONObject().put("type", type.equals("photo") ? "image" : type).put("url", m.optString("url"))
                    .put("thumbnail_url", m.optString("thumbnail_url")).put("altText", string(m, "altText"))
                    .put("size", new JSONObject().put("width", m.optInt("width")).put("height", m.optInt("height"))));
        }
        JSONObject vx = new JSONObject().put("tweetID", o.optString("id")).put("user_name", string(author, "name"))
                .put("user_screen_name", author.optString("screen_name")).put("user_profile_image_url", author.optString("avatar_url"))
                .put("text", string(o, "text")).put("possibly_sensitive", o.optBoolean("possibly_sensitive")).put("media_extended", media);
        return quoted != null ? vx.put("qrt", toVx(quoted)) : vx;
    }

    /** A post from VxTwitter's answer for this id, or null when it is unusable. */
    static JSONObject fromVx(JSONObject o, String id, Accounts accounts) throws JSONException {
        return id.equals(o.optString("tweetID")) ? vx(o, accounts, true) : null;
    }

    private static JSONObject vx(JSONObject o, Accounts accounts, boolean nested) throws JSONException {
        String id = o.optString("tweetID"), handle = o.optString("user_screen_name");
        if (!BlockedPost.isPostId(id) || !isHandle(handle)) return null;
        JSONObject user = accounts.find(handle);
        // The post names its author but not the author's id. Without it the post still shows, and
        // only its author's profile can't be opened from it.
        if (user == null) {
            user = user(Long.toString(UNKNOWN_ACCOUNT + (handle.toLowerCase(Locale.ROOT).hashCode() & 0x7fffffffL)), handle,
                    string(o, "user_name"), o.optString("user_profile_image_url"), 0, 0, false);
        }
        JSONArray media = new JSONArray(), all = o.optJSONArray("media_extended");
        for (int i = 0; all != null && i < all.length() && media.length() < MAX_MEDIA; i++) {
            JSONObject m = all.optJSONObject(i);
            if (m == null) continue;
            JSONObject size = m.optJSONObject("size");
            JSONArray variants = new JSONArray();
            addVariant(variants, m.optString("url"), 0);
            add(media, media(id, m.optString("id_str"), m.optString("type"), m.optString("url"), m.optString("thumbnail_url"),
                    size != null ? size.optInt("width") : 0, size != null ? size.optInt("height") : 0,
                    m.optLong("duration_millis"), variants, string(m, "altText")));
        }
        JSONObject tweet = tweet(id, user, string(o, "text"), o.optLong("date_epoch") * 1000, string(o, "lang"),
                "true".equals(o.optString("possibly_sensitive")), media, o.optLong("likes"), o.optLong("retweets"),
                o.optLong("replies"), 0, 0, -1);
        reply(tweet, string(o, "replyingToID"));
        if (nested) {
            JSONObject quoted = o.optJSONObject("qrt"), original = o.optJSONObject("retweet");
            if (quoted != null) quote(tweet, vx(quoted, accounts, false));
            if (original != null) {
                JSONObject post = vx(original, accounts, true);
                if (post == null) return null;
                repost(tweet, post);
            }
        }
        return tweet;
    }
    /** A post from a FxTwitter list. For a repost this is the original post. Null when unusable. */
    static JSONObject fromFx(JSONObject o, Accounts accounts) throws JSONException {
        return fx(o, accounts, true);
    }

    private static JSONObject fx(JSONObject o, Accounts accounts, boolean nested) throws JSONException {
        String id = o.optString("id");
        JSONObject author = o.optJSONObject("author");
        if (!BlockedPost.isPostId(id) || author == null) return null;
        JSONObject user = fxUser(author, accounts);
        if (user == null) return null;
        JSONObject holder = o.optJSONObject("media");
        JSONArray media = new JSONArray(), all = holder != null ? holder.optJSONArray("all") : null;
        for (int i = 0; all != null && i < all.length() && media.length() < MAX_MEDIA; i++) {
            JSONObject m = all.optJSONObject(i);
            if (m == null) continue;
            JSONArray variants = new JSONArray(), formats = m.optJSONArray("formats");
            for (int f = 0; formats != null && f < formats.length(); f++) {
                JSONObject format = formats.optJSONObject(f);
                if (format != null) addVariant(variants, format.optString("url"), format.optInt("bitrate"));
            }
            if (variants.length() == 0) addVariant(variants, m.optString("url"), 0);
            add(media, media(id, m.optString("id"), m.optString("type"), m.optString("url"), m.optString("thumbnail_url"),
                    m.optInt("width"), m.optInt("height"), (long) (m.optDouble("duration", 0) * 1000), variants, string(m, "altText")));
        }
        JSONObject tweet = tweet(id, user, string(o, "text"), o.optLong("created_timestamp") * 1000, string(o, "lang"),
                "true".equals(o.optString("possibly_sensitive")), media, o.optLong("likes"), o.optLong("reposts"),
                o.optLong("replies"), o.optLong("quotes"), o.optLong("bookmarks"), o.isNull("views") ? -1 : o.optLong("views", -1));
        JSONObject parent = o.optJSONObject("replying_to"), quoted = o.optJSONObject("quote");
        if (parent != null) reply(tweet, string(parent, "status"));
        if (nested && quoted != null) quote(tweet, fx(quoted, accounts, false));
        return tweet;
    }

    /** An account from FxTwitter: X's own copy when it was seen, as that knows whether you follow it. */
    static JSONObject fxUser(JSONObject o, Accounts known) throws JSONException {
        String handle = o.optString("screen_name");
        if (!isHandle(handle)) return null;
        JSONObject seen = known.find(handle);
        if (seen != null) return seen;
        JSONObject verification = o.optJSONObject("verification");
        return user(o.optString("id"), handle, string(o, "name"), o.optString("avatar_url"), o.optLong("followers"),
                o.optLong("following"), verification != null && verification.optBoolean("verified"));
    }

    /**
     * The repost of [post] by [user]. The services don't give a repost's own id, so one is made
     * from the original's: the same moment, with the low bits taken from both ids.
     */
    static JSONObject repostBy(JSONObject user, JSONObject post) throws JSONException {
        long original = Long.parseLong(post.getString("rest_id")), low = (1L << 22) - 1;
        long mark = (user.getString("rest_id") + "/" + original).hashCode() & low;
        if (mark == (original & low)) mark ^= 1;
        JSONObject details = post.getJSONObject("details");
        JSONObject tweet = tweet(Long.toString(original & ~low | mark), user, details.getString("full_text"),
                details.getLong("created_at_ms"), "", post.getJSONObject("legacy").getBoolean("possibly_sensitive"),
                new JSONArray(), 0, 0, 0, 0, 0, -1);
        repost(tweet, post);
        return tweet;
    }

    static boolean isSensitive(JSONObject tweet) {
        return isSensitive(tweet, 2);
    }

    private static boolean isSensitive(JSONObject tweet, int depth) {
        if (tweet == null) return false;
        JSONObject legacy = tweet.optJSONObject("legacy");
        if (legacy != null && legacy.optBoolean("possibly_sensitive")) return true;
        return depth > 0 && (isSensitive(result(tweet, "quotedPostResults"), depth - 1)
                || isSensitive(result(legacy, "repostedStatusResults"), depth - 1));
    }

    private static JSONObject result(JSONObject o, String key) {
        JSONObject results = o != null ? o.optJSONObject(key) : null;
        return results != null ? results.optJSONObject("result") : null;
    }

    /** Whether a post made here has a picture ([video] false) or a video or GIF ([video] true). */
    static boolean has(JSONObject tweet, boolean video) {
        JSONArray media = tweet.optJSONArray("media_entities");
        for (int i = 0; media != null && i < media.length(); i++) {
            JSONObject result = result(media.optJSONObject(i), "media_results");
            JSONObject info = result != null ? result.optJSONObject("media_info") : null;
            if (info != null && video != "ApiImage".equals(info.optString("__typename"))) return true;
        }
        return false;
    }

    /** A "TweetResults" object. */
    static JSONObject results(JSONObject tweet) throws JSONException {
        String id = tweet.getString("rest_id");
        return new JSONObject().put("__typename", "TweetResults").put("id", "TweetResults:" + id).put("rest_id", id).put("result", tweet);
    }

    private static JSONObject tweet(String id, JSONObject user, String text, long created, String lang, boolean sensitive,
                                    JSONArray media, long likes, long reposts, long replies, long quotes, long bookmarks,
                                    long views) throws JSONException {
        if (text.length() > MAX_TEXT) text = text.substring(0, Character.isHighSurrogate(text.charAt(MAX_TEXT - 1)) ? MAX_TEXT - 1 : MAX_TEXT);
        JSONObject details = new JSONObject().put("created_at_ms", created).put("full_text", text)
                .put("display_text_range", range(0, text.codePointCount(0, text.length())))
                .put("hashtag_entities", hashtags(text)).put("cashtag_entities", new JSONArray());
        JSONObject legacy = new JSONObject().put("possibly_sensitive", sensitive);
        if (!lang.isEmpty()) legacy.put("lang", lang);
        JSONObject tweet = new JSONObject().put("__typename", "Tweet").put("rest_id", id).put("id", "Tweet:" + id)
                .put("legacy", legacy).put("details", details)
                .put("counts", new JSONObject().put("bookmark_count", bookmarks).put("favorite_count", likes)
                        .put("quote_count", quotes).put("reply_count", replies).put("retweet_count", reposts))
                .put("perspective", new JSONObject().put("retweeted", false).put("favorited", false).put("bookmarked", false))
                .put("media_entities", media).put("url_entities", links(text)).put("mention_entities", new JSONArray())
                .put("core", new JSONObject().put("user_results", new JSONObject().put("rest_id", user.getString("rest_id")).put("result", user)));
        if (views >= 0) tweet.put("views", new JSONObject().put("count", Long.toString(views)));
        return tweet;
    }

    private static void reply(JSONObject tweet, String parent) throws JSONException {
        if (BlockedPost.isPostId(parent)) tweet.put("reply_to_results", new JSONObject().put("rest_id", parent));
    }

    private static void quote(JSONObject tweet, JSONObject quoted) throws JSONException {
        if (quoted == null) return;
        tweet.put("quotedPostResults", results(quoted));
        tweet.put("quoted_tweet_results", reference(quoted.getString("rest_id")));
    }

    private static void repost(JSONObject tweet, JSONObject original) throws JSONException {
        tweet.getJSONObject("legacy").put("repostedStatusResults", results(original));
    }

    /** A post's id only, as X answers for `quoted_tweet_results`. */
    static JSONObject reference(String id) throws JSONException {
        return new JSONObject().put("rest_id", id).put("result", new JSONObject().put("__typename", "Tweet").put("rest_id", id));
    }

    private static JSONObject user(String id, String handle, String name, String avatar, long followers, long following,
                                   boolean verified) throws JSONException {
        if (!BlockedPost.isPostId(id) || !isHandle(handle)) return null;
        JSONObject user = new JSONObject().put("__typename", "User").put("rest_id", id)
                .put("core", new JSONObject().put("name", name.isEmpty() ? handle : name).put("screen_name", handle))
                .put("relationship_counts", new JSONObject().put("followers", followers).put("following", following))
                .put("verification", new JSONObject().put("is_blue_verified", verified).put("verified", false));
        // The services give the full picture; X's app expects the small one and derives the rest.
        if (BlockedPost.isFrom(avatar, "pbs.twimg.com")) {
            user.put("avatar", new JSONObject().put("image_url",
                    avatar.replaceFirst("(?:_normal|_bigger|_mini|_200x200|_400x400)?(\\.(?:jpg|jpeg|png|webp|gif))$", "_normal$1")));
        }
        return user;
    }

    private static void add(JSONArray media, JSONObject entity) {
        if (entity != null) media.put(entity);
    }

    private static void addVariant(JSONArray variants, String url, int bitrate) throws JSONException {
        if (!BlockedPost.isFrom(url, "video.twimg.com")) return;
        boolean playlist = url.replaceFirst("[?#].*", "").endsWith(".m3u8");
        JSONObject variant = new JSONObject().put("__typename", "VideoVariant").put("url", url)
                .put("content_type", playlist ? "application/x-mpegURL" : "video/mp4");
        if (!playlist) variant.put("bit_rate", Math.max(0, bitrate));
        variants.put(variant);
    }

    private static JSONObject media(String postId, String id, String type, String url, String still, int width, int height,
                                    long duration, JSONArray variants, String description) throws JSONException {
        boolean video = type.equals("video"), gif = type.equals("gif") || type.equals("animated_gif");
        if (!video && !gif && !type.equals("image") && !type.equals("photo")) return null;
        if (width <= 0 || height <= 0) width = height = 1000;
        if (!BlockedPost.isPostId(id)) id = Long.toString(Math.max(1, url.hashCode() & 0x7fffffffL));
        JSONObject image = image(video || gif ? still : url, width, height, description), info;
        if (video || gif) {
            if (variants.length() == 0) return null;
            info = new JSONObject().put("__typename", video ? "ApiVideo" : "ApiGif").put("variants", variants)
                    .put("aspect_ratio", new JSONObject().put("numerator", width).put("denominator", height));
            if (image != null) info.put("preview_image", image);
            if (video) info.put("duration_millis", Math.max(0, duration));
            else if (!description.isEmpty()) info.put("alt_text", description);
        } else {
            if (image == null) return null;
            info = image;
        }
        // X's own save buttons follow allow_download.
        JSONObject media = new JSONObject().put("__typename", "ApiMedia").put("id", "ApiMedia:" + id).put("media_id", id)
                .put("media_info", info).put("allow_download_status", new JSONObject().put("allow_download", true))
                .put("media_availability_v2", new JSONObject().put("status", "Available"));
        return new JSONObject().put("__typename", "ApiMediaEntity").put("id_str", id)
                .put("media_results", new JSONObject().put("id", "ApiMediaResults:" + id).put("result", media))
                .put("source_status_id_str", postId);
    }

    private static JSONObject image(String url, int width, int height, String description) throws JSONException {
        if (!BlockedPost.isFrom(url, "pbs.twimg.com")) return null;
        // X's app adds the size it wants to the plain address.
        String plain = url.replaceFirst("[?#].*", "");
        if (plain.matches(".+\\.(?:jpg|jpeg|png|webp)")) url = plain;
        JSONObject image = new JSONObject().put("__typename", "ApiImage").put("original_img_url", url)
                .put("original_img_width", width).put("original_img_height", height);
        if (!description.isEmpty()) image.put("alt_text", description);
        return image;
    }

    /** Positions in X's entities count code points. */
    private static JSONArray range(int start, int end) {
        return new JSONArray().put(start).put(end);
    }

    private static JSONArray range(String text, int start, int end) {
        int from = text.codePointCount(0, start);
        return range(from, from + text.codePointCount(start, end));
    }

    private static JSONArray links(String text) throws JSONException {
        JSONArray links = new JSONArray();
        for (Matcher m = LINK.matcher(text); m.find(); ) {
            String url = m.group(), shown = url.replaceFirst("^https?://(?:www\\.)?", "");
            links.put(new JSONObject().put("url", url).put("expanded_url", url)
                    .put("display_url", shown.length() > 30 ? shown.substring(0, 29) + "…" : shown)
                    .put("indices", range(text, m.start(), m.end())));
        }
        return links;
    }

    private static JSONArray hashtags(String text) throws JSONException {
        JSONArray tags = new JSONArray();
        for (Matcher m = HASHTAG.matcher(text); m.find(); ) {
            tags.put(new JSONObject().put("text", m.group(1)).put("indices", range(text, m.start(), m.end())));
        }
        return tags;
    }

    private static boolean isHandle(String handle) {
        return handle.matches("[A-Za-z0-9_]{1,20}");
    }

    private static String string(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key).trim();
    }
}
