package app.xposed.extension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** A post read from VxTwitter's answer. The answer is untrusted: only X's own media is kept. */
final class BlockedPost {
    static final class Media {
        final boolean video;
        /** A video without sound that X shows as a GIF. */
        final boolean gif;
        /** The image, or the video's file. */
        final String url;
        /** The image to show: the picture itself or the video's still. Null when there is none. */
        final String image;
        final String description;
        /** Height divided by width, or 0 when unknown. */
        final float ratio;

        Media(boolean video, boolean gif, String url, String image, String description, float ratio) {
            this.video = video;
            this.gif = gif;
            this.url = url;
            this.image = image;
            this.description = description;
            this.ratio = ratio;
        }
    }

    /**
     * The notice of a post whose row X's app would skip, because the answer had only its id.
     * It is stored with X's timelines, so later versions must still know it.
     */
    static final String MISSING = "X left this post out.";

    private static final int MAX_MEDIA = 50;
    private static final int MAX_TEXT = 100_000;

    final String name, handle, text;
    /** The profile picture, or null. */
    final String avatar;
    /** The name of the account that reposted this post, or empty. */
    final String repostedBy;
    /** Whether X marks the post, or the one it quotes, as sensitive. */
    final boolean sensitive;
    final List<Media> media;
    /** The post this one quotes, without its own quote, or null. */
    final BlockedPost quote;

    private BlockedPost(String name, String handle, String text, String avatar, String repostedBy, boolean sensitive,
                        List<Media> media, BlockedPost quote) {
        this.name = name;
        this.handle = handle;
        this.text = text;
        this.avatar = avatar;
        this.repostedBy = repostedBy;
        this.sensitive = sensitive;
        this.media = Collections.unmodifiableList(media);
        this.quote = quote;
    }

    /**
     * Whether a notice is about local regulations. Posts that are deleted, private or from
     * accounts that blocked the user have other notices, and those stay as they are.
     */
    static boolean isLocalRegulation(String message) {
        return message != null && message.toLowerCase(Locale.ROOT).contains("local regulation");
    }

    static boolean isPostId(String id) {
        return id != null && id.matches("[1-9][0-9]{0,18}");
    }

    /** The post with this id, or null when the answer is about another post or has no author. */
    static BlockedPost parse(String json, String id) throws JSONException {
        JSONObject o = new JSONObject(json);
        if (!id.equals(o.optString("tweetID"))) return null;
        // A repost has only the start of the text and no media; the original comes with it.
        JSONObject original = o.optJSONObject("retweet");
        if (original == null) return read(o, "", true);
        String by = string(o, "user_name");
        return read(original, by.isEmpty() ? "@" + o.optString("user_screen_name") : by, true);
    }

    private static BlockedPost read(JSONObject o, String repostedBy, boolean withQuote) {
        String handle = o.optString("user_screen_name");
        if (!handle.matches("[A-Za-z0-9_]{1,20}")) return null;
        String text = string(o, "text");
        if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
        List<Media> media = new ArrayList<>();
        JSONArray all = o.optJSONArray("media_extended");
        for (int i = 0; all != null && i < all.length() && media.size() < MAX_MEDIA; i++) {
            Media m = media(all.optJSONObject(i));
            if (m != null) media.add(m);
        }
        JSONObject quoted = withQuote ? o.optJSONObject("qrt") : null;
        BlockedPost quote = quoted != null ? read(quoted, "", false) : null;
        String avatar = o.optString("user_profile_image_url");
        return new BlockedPost(string(o, "user_name"), handle, text, isFrom(avatar, "pbs.twimg.com") ? avatar : null, repostedBy,
                "true".equals(o.optString("possibly_sensitive")) || quote != null && quote.sensitive, media, quote);
    }

    private static Media media(JSONObject o) {
        if (o == null) return null;
        String type = o.optString("type"), url = o.optString("url");
        JSONObject size = o.optJSONObject("size");
        double width = size != null ? size.optDouble("width", 0) : 0, height = size != null ? size.optDouble("height", 0) : 0;
        float ratio = width > 0 && height > 0 ? (float) (height / width) : 0;
        String description = string(o, "altText");
        if (type.equals("image")) {
            return isFrom(url, "pbs.twimg.com") ? new Media(false, false, url, large(url), description, ratio) : null;
        }
        if (!type.equals("video") && !type.equals("gif") || !isFrom(url, "video.twimg.com")) return null;
        String still = o.optString("thumbnail_url");
        return new Media(true, type.equals("gif"), url, isFrom(still, "pbs.twimg.com") ? large(still) : null, description, ratio);
    }

    private static String string(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key).trim();
    }

    static boolean isFrom(String url, String host) {
        try {
            URI uri = new URI(url);
            return "https".equals(uri.getScheme()) && host.equals(uri.getRawAuthority());
        } catch (Exception e) {
            return false;
        }
    }

    /** X's large copy of an image, up to 2048 pixels; the original can be many megabytes. */
    static String large(String url) {
        return url.matches("https://[^?#]+\\.(jpg|png|webp)")
                ? url.substring(0, url.lastIndexOf('.')) + "?format=jpg&name=large" : url;
    }
}
