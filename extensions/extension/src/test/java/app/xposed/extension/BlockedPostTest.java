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
    public void refusesOtherPostsAndAnswersWithoutAnAuthor() throws Exception {
        assertNull(BlockedPost.parse(post().toString(), "2135"));
        assertNull(BlockedPost.parse(post().put("user_screen_name", "no/such").toString(), "2134"));
        assertNull(BlockedPost.parse("{\"error\":\"not found\"}", "2134"));
    }

    @Test
    public void onlyLocalRegulationNoticesGetTheAction() {
        assertTrue(BlockedPosts.isLocalRegulation("RichText(text=Due to local regulations, this content is restricted on X)"));
        assertFalse(BlockedPosts.isLocalRegulation("RichText(text=This Post was deleted by the Post author.)"));
        assertFalse(BlockedPosts.isLocalRegulation("RichText(text=You're unable to view this Post because this account owner limits who can view their Posts.)"));
        assertFalse(BlockedPosts.isLocalRegulation(null));
    }
}
