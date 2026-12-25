package app.xposed.extension;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

    private static final int MAX_MEDIA = 50;
    private static final int MAX_TEXT = 100_000;

    final String name, handle, text;
    final List<Media> media;
    /** The post this one quotes, without its own quote, or null. */
    final BlockedPost quote;

    private BlockedPost(String name, String handle, String text, List<Media> media, BlockedPost quote) {
        this.name = name;
        this.handle = handle;
        this.text = text;
        this.media = Collections.unmodifiableList(media);
        this.quote = quote;
    }

    /** The post with this id, or null when the answer is about another post or has no author. */
    static BlockedPost parse(String json, String id) throws JSONException {
        JSONObject o = new JSONObject(json);
        return id.equals(o.optString("tweetID")) ? read(o, true) : null;
    }

    private static BlockedPost read(JSONObject o, boolean withQuote) {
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
        return new BlockedPost(string(o, "user_name"), handle, text, media, quoted != null ? read(quoted, false) : null);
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
