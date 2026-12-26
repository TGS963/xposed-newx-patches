package app.xposed.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BlockedAnswersTest {
    private static final String HOME = "/graphql/x/HomeTimeline", PROFILE = "/graphql/x/UserWithProfileTweetsQueryV2",
            MEDIA = "/graphql/x/UserProfileMediaTimelineQuery";
    private static final String NOTICE = "Due to local regulations, this content is restricted on X.";
    /** Post ids a minute apart. */
    private static final long T = 2_000_000_000_000_000_000L, MINUTE = 60_000L << 22;

    private static final class Fake implements BlockedAnswers.Source {
        final Map<String, JSONObject> vx = new HashMap<>();
        List<JSONObject> listed = new ArrayList<>();
        int profiles;

        @Override
        public Map<String, JSONObject> posts(Collection<String> ids, java.util.Set<String> silent, XPost.Accounts seen) {
            Map<String, JSONObject> found = new HashMap<>();
            try {
                for (String id : ids) {
                    if (!vx.containsKey(id)) continue;
                    found.put(id, XPost.fromVx(vx.get(id), id, handle -> {
                        JSONObject user = seen.find(handle);
                        try {
                            return user != null ? user : XPost.fxUser(new JSONObject().put("id", "77").put("screen_name", handle).put("name", "N"), h -> null);
                        } catch (Exception e) {
                            throw new AssertionError(e);
                        }
                    }));
                }
            } catch (Exception e) {
                throw new AssertionError(e);
            }
            return found;
        }

        @Override
        public JSONObject kept(String id, XPost.Accounts seen) {
            return posts(java.util.Collections.singleton(id), java.util.Collections.emptySet(), seen).get(id);
        }

        @Override
        public List<JSONObject> profile(String userId, boolean media, long oldest) {
            assertEquals("5", userId);
            profiles++;
            return listed;
        }
    }

    private final Fake source = new Fake();
    private final java.util.Set<String> bookmarked = new java.util.HashSet<>(), withheld = new java.util.HashSet<>();
    private final BlockedAnswers.Marks marks = new BlockedAnswers.Marks() {
        @Override
        public void withheld(String id) {
            withheld.add(id);
        }

        @Override
        public boolean has(String id) {
            return bookmarked.contains(id);
        }

        @Override
        public void set(String id, boolean on) {
            if (on) bookmarked.add(id);
            else bookmarked.remove(id);
        }
    };
    private final BlockedAnswers answers = new BlockedAnswers(source, marks);

    private static String id(int minutesAgo) {
        return Long.toString(T - minutesAgo * MINUTE);
    }

    private static JSONObject vx(String id, boolean sensitive) throws Exception {
        return new JSONObject().put("tweetID", id).put("user_screen_name", "someone").put("text", "Hi \uD83D\uDE00 https://a.example/b #tag")
                .put("date_epoch", 1_700_000_000).put("possibly_sensitive", sensitive).put("likes", 3).put("media_extended", new JSONArray()
                        .put(new JSONObject().put("type", "image").put("id_str", "11").put("url", "https://pbs.twimg.com/media/A.jpg")
                                .put("size", new JSONObject().put("width", 800).put("height", 600)))
                        .put(new JSONObject().put("type", "video").put("id_str", "12").put("url", "https://video.twimg.com/a.mp4?tag=1")
                                .put("thumbnail_url", "https://pbs.twimg.com/t.jpg").put("duration_millis", 1500))
                        .put(new JSONObject().put("type", "gif").put("id_str", "13").put("url", "https://video.twimg.com/g.mp4"))
                        .put(new JSONObject().put("type", "image").put("url", "https://example.com/bad.jpg")));
    }

    private static JSONObject fx(String id, boolean sensitive, boolean repost) throws Exception {
        JSONObject o = new JSONObject().put("id", id).put("text", "Text").put("created_timestamp", 1_700_000_000).put("possibly_sensitive", sensitive)
                .put("author", new JSONObject().put("id", repost ? "6" : "5").put("screen_name", repost ? "other" : "owner").put("name", "Name")
                        .put("avatar_url", "https://pbs.twimg.com/profile_images/1/a_200x200.jpg"))
                .put("media", new JSONObject().put("all", new JSONArray().put(new JSONObject().put("type", "photo").put("id", "9")
                        .put("url", "https://pbs.twimg.com/media/Z.jpg?name=orig").put("width", 10).put("height", 20))));
        return o.put("reposted_by", repost ? new JSONObject().put("id", "5").put("screen_name", "owner").put("name", "Owner") : JSONObject.NULL);
    }

    private static JSONObject results(String id, Object result) throws Exception {
        return new JSONObject().put("id", "r" + id).put("rest_id", id).put("result", result);
    }

    private static JSONObject notice() throws Exception {
        return new JSONObject().put("__typename", "TweetTombstone").put("tombstone", new JSONObject().put("__typename", "TextTombstone")
                .put("text", new JSONObject().put("text", NOTICE)));
    }

    private static JSONObject row(JSONObject results) throws Exception {
        return new JSONObject().put("__typename", "TimelineTimelineItem").put("content",
                new JSONObject().put("__typename", "TimelineTweet").put("tweet_display_type", "Tweet").put("tweet_results", results));
    }

    private static JSONObject entry(String id, long sort, JSONObject content) throws Exception {
        return new JSONObject().put("entry_id", id).put("sort_index", Long.toString(sort)).put("content", content);
    }

    private static JSONObject seen(String id) throws Exception {
        return results(id, new JSONObject().put("__typename", "Tweet").put("rest_id", id).put("legacy", new JSONObject().put("possibly_sensitive", false)));
    }

    private static JSONObject answer(JSONObject... entries) throws Exception {
        JSONArray all = new JSONArray();
        for (JSONObject e : entries) all.put(e);
        return new JSONObject().put("data", new JSONObject().put("user_result", new JSONObject().put("rest_id", "5").put("result",
                new JSONObject().put("__typename", "User").put("rest_id", "5").put("timeline_response", new JSONObject().put("timeline",
                        new JSONObject().put("instructions", new JSONArray().put(new JSONObject().put("__typename", "TimelineAddEntries").put("entries", all))))))));
    }

    private static JSONArray entries(String answer) throws Exception {
        return new JSONObject(answer).getJSONObject("data").getJSONObject("user_result").getJSONObject("result").getJSONObject("timeline_response")
                .getJSONObject("timeline").getJSONArray("instructions").getJSONObject(0).getJSONArray("entries");
    }

    /** Entry ids as X shows them: by sort index, highest first. */
    private static List<String> order(JSONArray entries) throws Exception {
        List<JSONObject> all = new ArrayList<>();
        for (int i = 0; i < entries.length(); i++) all.add(entries.getJSONObject(i));
        all.sort((a, b) -> Long.compare(Long.parseLong(b.optString("sort_index")), Long.parseLong(a.optString("sort_index"))));
        List<String> ids = new ArrayList<>();
        long last = Long.MAX_VALUE;
        for (JSONObject o : all) {
            long sort = Long.parseLong(o.getString("sort_index"));
            assertTrue("two rows share a place", sort < last);
            last = sort;
            ids.add(o.getString("entry_id"));
        }
        return ids;
    }

    /** What X 12.53's reader throws on when it is missing, by type. */
    static void assertReadable(Object node) throws Exception {
        if (node instanceof JSONArray) {
            for (int i = 0; i < ((JSONArray) node).length(); i++) assertReadable(((JSONArray) node).get(i));
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            switch (o.optString("__typename")) {
                case "Tweet": need(o, "rest_id"); if (o.has("core")) need(o, "id", "legacy", "details", "core"); break;
                case "User": need(o, "rest_id"); if (o.has("verification")) need(o.getJSONObject("core"), "name", "screen_name"); break;
                case "ApiMedia": need(o, "id", "media_info"); break;
                case "ApiImage": need(o, "original_img_url", "original_img_width", "original_img_height"); break;
                case "ApiVideo": need(o, "variants", "aspect_ratio", "duration_millis"); break;
                case "ApiGif": need(o, "variants", "aspect_ratio"); break;
                case "VideoVariant": need(o, "url", "content_type"); break;
                case "TimelineTweet": need(o, "tweet_display_type", "tweet_results"); need(o.getJSONObject("tweet_results"), "id", "rest_id"); break;
                case "TimelineTimelineModule": need(o, "display_type", "items"); break;
                default:
            }
            if (o.has("aspect_ratio")) need(o.getJSONObject("aspect_ratio"), "numerator", "denominator");
            if (o.has("perspective")) need(o.getJSONObject("perspective"), "favorited", "retweeted");
            if (o.has("media_results")) need(o.getJSONObject("media_results"), "id");
            if (o.has("user_results")) need(o.getJSONObject("user_results"), "rest_id", "result");
            if (o.has("media_availability_v2")) need(o.getJSONObject("media_availability_v2"), "status");
            for (java.util.Iterator<String> keys = o.keys(); keys.hasNext(); ) assertReadable(o.get(keys.next()));
        }
    }

    private static void need(JSONObject o, String... keys) {
        for (String key : keys) assertFalse(o.optString("__typename") + " needs " + key, o.isNull(key));
    }

    @Test
    public void leavesOtherAnswersAlone() throws Exception {
        assertNull(answers.rewrite("/1.1/x.json", NOTICE));
        assertNull(answers.rewrite(HOME, answer(entry("tweet-1", 1, row(seen("1")))).toString()));
        // A quote's id without its post is how X always answers.
        assertNull(answers.rewrite(HOME, "{\"quoted_tweet_results\":{\"rest_id\":\"5\"}}"));
        assertNull(answers.rewrite(HOME, answer(entry("tweet-1", 1, row(results("1", notice())))).toString()));
    }

    @Test
    public void putsAWithheldPostWhereItsNoticeWas() throws Exception {
        source.vx.put("21", vx("21", true));
        String changed = answers.rewrite(HOME, answer(entry("tweet-21", 5, row(results("21", notice())))).toString());
        assertReadable(new JSONObject(changed));
        JSONObject post = entries(changed).getJSONObject(0).getJSONObject("content").getJSONObject("content").getJSONObject("tweet_results").getJSONObject("result");
        assertEquals("Tweet", post.getString("__typename"));
        assertEquals(3, post.getJSONArray("media_entities").length());
        assertTrue(XPost.has(post, true) && XPost.has(post, false));
        // Positions count code points, so the emoji is one.
        assertEquals("[5,24]", post.getJSONArray("url_entities").getJSONObject(0).getJSONArray("indices").toString());
        assertEquals("[25,29]", post.getJSONObject("details").getJSONArray("hashtag_entities").getJSONObject(0).getJSONArray("indices").toString());
        assertFalse(changed.contains("example.com"));
    }

    @Test
    public void fillsInRepostsAndQuotes() throws Exception {
        source.vx.put("21", vx("21", true));
        JSONObject outer = seen("30");
        outer.getJSONObject("result").getJSONObject("legacy").put("repostedStatusResults", results("21", notice()));
        JSONObject quoting = seen("31");
        quoting.getJSONObject("result").put("quotedPostResults", results("21", notice())).put("quoted_tweet_results", new JSONObject().put("rest_id", "21"));
        String changed = answers.rewrite(HOME, answer(entry("a", 5, row(outer)), entry("b", 4, row(quoting))).toString());
        assertFalse(changed.contains(NOTICE));
        assertEquals("Tweet", new JSONObject(changed).toString().contains("quoted_tweet_results") ? entries(changed).getJSONObject(1).getJSONObject("content")
                .getJSONObject("content").getJSONObject("tweet_results").getJSONObject("result").getJSONObject("quoted_tweet_results")
                .getJSONObject("result").getString("__typename") : "");
    }

    @Test
    public void fillsInQuotesWithoutANotice() throws Exception {
        source.vx.put("21", vx("21", true));
        JSONObject quoting = seen("31");
        quoting.getJSONObject("result").put("quotedPostResults", new JSONObject().put("rest_id", "21"));
        String changed = answers.rewrite(HOME, answer(entry("b", 4, row(quoting))).toString());
        assertReadable(new JSONObject(changed));
        assertTrue(changed.contains("media_entities"));
        source.vx.clear();
        assertNull(answers.rewrite(HOME, answer(entry("b", 4, row(quoting))).toString()));
    }

    @Test
    public void fillsInRowsWithoutANoticeOnlyWhenSensitive() throws Exception {
        source.vx.put("21", vx("21", false));
        String body = answer(entry("tweet-21", 5, row(results("21", JSONObject.NULL)))).toString();
        assertNull(answers.rewrite(HOME, body));
        source.vx.put("21", vx("21", true));
        assertNotNull(answers.rewrite(HOME, body));
    }

    @Test
    public void addsMissingPostsToAProfileInOrder() throws Exception {
        // X sent 1, 3 and 6; 2, 4 and a repost after 4 are missing, 5 isn't sensitive, 9 is on a later page.
        for (int i = 1; i <= 4; i++) source.listed.add(fx(id(i), true, false));
        source.listed.add(fx("1234567890123456789", true, true));
        source.listed.add(fx(id(5), false, false));
        source.listed.add(fx(id(6), true, false));
        source.listed.add(fx(id(9), true, false));
        long sort = 2_100_000_000_000_500_000L;
        String changed = answers.rewrite(PROFILE, answer(entry("tweet-" + id(1), sort, row(seen(id(1)))), entry("tweet-" + id(3), sort - 1, row(seen(id(3)))),
                entry("tweet-" + id(6), sort - 2, row(seen(id(6)))), entry("cursor-bottom", sort - 3,
                        new JSONObject().put("__typename", "TimelineTimelineCursor").put("cursor_type", "Bottom").put("value", "c"))).toString());
        assertReadable(new JSONObject(changed));
        List<String> order = order(entries(changed));
        assertEquals(7, order.size());
        assertEquals("tweet-" + id(1), order.get(0));
        assertEquals("tweet-" + id(2), order.get(1));
        assertEquals("tweet-" + id(3), order.get(2));
        assertEquals("tweet-" + id(4), order.get(3));
        assertEquals("tweet-" + id(6), order.get(5));
        assertEquals("cursor-bottom", order.get(6));

        // The next page: 9 was already due, 12 closes it.
        source.listed.add(fx(id(12), true, false));
        changed = answers.rewrite(PROFILE, answer(entry("tweet-" + id(12), sort - 10, row(seen(id(12))))).toString());
        assertEquals("[tweet-" + id(9) + ", tweet-" + id(12) + "]", order(entries(changed)).toString());
    }

    @Test
    public void fillsAnEmptyProfileAndGrid() throws Exception {
        source.listed.add(fx(id(1), true, false));
        source.listed.add(fx(id(2), true, false));
        JSONObject bottom = entry("cursor-bottom", 2_100_000_000_000_000_000L,
                new JSONObject().put("__typename", "TimelineTimelineCursor").put("cursor_type", "Bottom").put("value", "c"));
        assertEquals("[tweet-" + id(1) + ", tweet-" + id(2) + ", cursor-bottom]", order(entries(answers.rewrite(PROFILE, answer(bottom).toString()))).toString());
        String changed = answers.rewrite(MEDIA, answer(bottom).toString());
        assertReadable(new JSONObject(changed));
        assertEquals("[profile-grid-0, cursor-bottom]", order(entries(changed)).toString());

        JSONArray items = new JSONArray().put(new JSONObject().put("entry_id", "profile-grid-0-tweet-" + id(0)).put("item", row(seen(id(0)))))
                .put(new JSONObject().put("entry_id", "profile-grid-0-tweet-" + id(3)).put("item", row(seen(id(3)))));
        changed = new BlockedAnswers(source, marks).rewrite(MEDIA, answer(entry("profile-grid-0", 2_100_000_000_000_000_001L,
                new JSONObject().put("__typename", "TimelineTimelineModule").put("display_type", "VerticalGrid").put("items", items)), bottom).toString());
        items = entries(changed).getJSONObject(0).getJSONObject("content").getJSONArray("items");
        for (int i = 0; i < 4; i++) assertEquals("profile-grid-0-tweet-" + id(i), items.getJSONObject(i).getString("entry_id"));
    }

    @Test
    public void looksUpOnlyProfilesThatSeemToMissPosts() throws Exception {
        JSONObject[] rows = new JSONObject[15];
        for (int i = 0; i < rows.length; i++) rows[i] = entry("tweet-" + id(i), 2_100_000_000_000_500_000L - i, row(seen(id(i))));
        String changed = answers.rewrite(PROFILE, answer(rows).toString());
        assertEquals(0, source.profiles);
        // Its rows are still spread, so later pages fit.
        assertEquals(15, order(entries(changed)).size());
    }

    @Test
    public void showsAPostWhoseAuthorIsNotFound() throws Exception {
        JSONObject post = XPost.fromVx(vx("21", true).put("user_name", "Some One"), "21", handle -> null);
        assertReadable(post);
        JSONObject user = post.getJSONObject("core").getJSONObject("user_results").getJSONObject("result");
        assertEquals("Some One", user.getJSONObject("core").getString("name"));
        assertTrue(user.getString("rest_id").matches("9[0-9]{18}"));
        assertNull(XPost.fromVx(vx("21", true), "22", handle -> null));
    }

    @Test
    public void remembersBookmarks() throws Exception {
        source.vx.put("21", vx("21", true));
        String body = answer(entry("tweet-21", 5, row(results("21", notice())))).toString();
        assertTrue(answers.rewrite(HOME, body).contains("\"bookmarked\":false"));
        assertTrue(withheld.contains("21"));
        // The list of bookmarks has only bookmarked posts.
        assertTrue(answers.rewrite("/graphql/x/BookmarksTimelineQuery", body).contains("\"bookmarked\":true"));
        assertTrue(answers.rewrite(HOME, body).contains("\"bookmarked\":true"));
    }

    @Test
    public void spreadKeepsTheOrder() {
        long[] sorts = {2_300_000_000_000_000_001L, 2_100_000_000_005_000_000L, 2_100_000_000_000_999_999L, 2_100_000_000_000_000_000L, T, T - (4000L << 22), 0};
        for (int i = 1; i < sorts.length; i++) assertTrue(BlockedAnswers.spread(sorts[i - 1]) - BlockedAnswers.spread(sorts[i]) >= 1000);
    }
}
