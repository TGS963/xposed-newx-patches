package app.xposed.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class BlockedPostTest {
    private static JSONObject post(Object... media) throws Exception {
        JSONArray all = new JSONArray();
        for (Object m : media) all.put(m);
        return new JSONObject().put("tweetID", "2134").put("user_name", "Some One").put("user_screen_name", "someone")
                .put("text", " Hello ").put("media_extended", all);
    }

    private static JSONObject media(String type, String url) throws Exception {
        return new JSONObject().put("type", type).put("url", url).put("altText", JSONObject.NULL)
                .put("size", new JSONObject().put("width", 1000).put("height", 500));
    }

    @Test
    public void readsTextAuthorAndSeveralImages() throws Exception {
        BlockedPost p = BlockedPost.parse(post(media("image", "https://pbs.twimg.com/media/A1.jpg"),
                media("image", "https://pbs.twimg.com/media/B2.png")).toString(), "2134");
        assertEquals("Some One", p.name);
        assertEquals("someone", p.handle);
        assertEquals("Hello", p.text);
        assertEquals(2, p.media.size());
        assertFalse(p.media.get(0).video);
        assertEquals("https://pbs.twimg.com/media/A1?format=jpg&name=large", p.media.get(0).image);
        assertEquals("", p.media.get(0).description);
        assertEquals(0.5f, p.media.get(0).ratio, 0.001f);
        assertNull(p.quote);
    }

    @Test
    public void readsVideosAndGifsWithTheirStill() throws Exception {
        String still = "https://pbs.twimg.com/ext_tw_video_thumb/1/pu/img/x.jpg";
        BlockedPost p = BlockedPost.parse(post(
                media("video", "https://video.twimg.com/a/vid.mp4?tag=12").put("thumbnail_url", still),
                media("gif", "https://video.twimg.com/tweet_video/g.mp4")).toString(), "2134");
        assertTrue(p.media.get(0).video);
        assertEquals("https://video.twimg.com/a/vid.mp4?tag=12", p.media.get(0).url);
        assertEquals("https://pbs.twimg.com/ext_tw_video_thumb/1/pu/img/x?format=jpg&name=large", p.media.get(0).image);
        assertTrue(p.media.get(1).video);
        assertNull(p.media.get(1).image);
        assertFalse(p.media.get(0).gif);
        assertTrue(p.media.get(1).gif);
    }

    @Test
    public void keepsOnlyXsOwnMedia() throws Exception {
        BlockedPost p = BlockedPost.parse(post(media("image", "https://example.com/a.jpg"),
                media("image", "http://pbs.twimg.com/media/A.jpg"), media("image", "https://pbs.twimg.com@example.com/a.jpg"),
                media("video", "https://pbs.twimg.com.example.com/a.mp4"), media("other", "https://pbs.twimg.com/media/A.jpg"),
                "not an object").toString(), "2134");
        assertEquals(0, p.media.size());
    }

    @Test
    public void readsOneQuotedPost() throws Exception {
        JSONObject inner = post().put("tweetID", "7").put("user_screen_name", "inner");
        JSONObject quoted = post(media("image", "https://pbs.twimg.com/media/Q.jpg")).put("tweetID", "8")
                .put("user_screen_name", "quoted").put("qrt", inner);
        BlockedPost p = BlockedPost.parse(post().put("qrt", quoted).toString(), "2134");
        assertEquals("quoted", p.quote.handle);
        assertEquals(1, p.quote.media.size());
        assertNull(p.quote.quote);
    }

    @Test
    public void readsTheOriginalOfARepost() throws Exception {
        JSONObject original = post(media("video", "https://video.twimg.com/a/v.mp4")).put("tweetID", "9")
                .put("user_screen_name", "original").put("possibly_sensitive", true)
                .put("user_profile_image_url", "https://pbs.twimg.com/profile_images/1/a_normal.jpg");
        BlockedPost p = BlockedPost.parse(post().put("text", "RT @original: Hel\u2026").put("retweet", original).toString(), "2134");
        assertEquals("original", p.handle);
        assertEquals("Hello", p.text);
        assertEquals("Some One", p.repostedBy);
        assertEquals(1, p.media.size());
        assertTrue(p.sensitive);
        assertEquals("https://pbs.twimg.com/profile_images/1/a_normal.jpg", p.avatar);
    }

    @Test
    public void knowsWhetherAPostIsSensitive() throws Exception {
        assertFalse(BlockedPost.parse(post().toString(), "2134").sensitive);
        assertFalse(BlockedPost.parse(post().put("possibly_sensitive", JSONObject.NULL).toString(), "2134").sensitive);
        JSONObject quoted = post().put("possibly_sensitive", true);
        assertTrue(BlockedPost.parse(post().put("qrt", quoted).toString(), "2134").sensitive);
        assertEquals("", BlockedPost.parse(post().put("retweet", JSONObject.NULL).toString(), "2134").repostedBy);
    }

    @Test
    public void checksPostIds() {
        assertTrue(BlockedPost.isPostId("2134707970978255318"));
        assertFalse(BlockedPost.isPostId(null));
        assertFalse(BlockedPost.isPostId(""));
        assertFalse(BlockedPost.isPostId("0"));
        assertFalse(BlockedPost.isPostId("12/../3"));
        assertFalse(BlockedPost.isPostId("99999999999999999999"));
    }

    @Test
    public void refusesOtherPostsAndAnswersWithoutAnAuthor() throws Exception {
        assertNull(BlockedPost.parse(post().toString(), "2135"));
        assertNull(BlockedPost.parse(post().put("user_screen_name", "no/such").toString(), "2134"));
        assertNull(BlockedPost.parse("{\"error\":\"not found\"}", "2134"));
    }

    @Test
    public void onlyLocalRegulationNoticesAreReplaced() {
        assertTrue(BlockedPost.isLocalRegulation("RichText(text=Due to local regulations, this content is restricted on X)"));
        assertFalse(BlockedPost.isLocalRegulation("RichText(text=This Post was deleted by the Post author.)"));
        assertFalse(BlockedPost.isLocalRegulation("RichText(text=You're unable to view this Post because this account owner limits who can view their Posts.)"));
        assertFalse(BlockedPost.isLocalRegulation(null));
    }
}
