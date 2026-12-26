package app.xposed.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

public class PostServicesTest {
    private static final String VX = "https://api.vxtwitter.com/status/", FX = "https://api.fxtwitter.com/";
    private static final XPost.Accounts NONE = handle -> null;

    /** Answers from a map. Anything else is refused with [code]. */
    private static final class Web implements PostServices.Downloader {
        final Map<String, String> pages = new HashMap<>();
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        volatile int code = 404;

        @Override
        public String get(String address) throws IOException {
            asked.add(address);
            String page = pages.get(address);
            if (page == null) throw new PostServices.Refused(code, 0);
            return page;
        }

        int count(String start) {
            int n = 0;
            for (String a : asked.toArray(new String[0])) if (a.startsWith(start)) n++;
            return n;
        }
    }

    private final Web web = new Web();
    private final File folder;

    public PostServicesTest() throws Exception {
        folder = Files.createTempDirectory("posts").toFile();
        folder.deleteOnExit();
        web.pages.put(VX + "21", new JSONObject().put("tweetID", "21").put("user_screen_name", "Someone").put("text", "Hi")
                .put("date_epoch", 1_700_000_000).put("possibly_sensitive", true).toString());
        web.pages.put(FX + "someone", new JSONObject().put("code", 200).put("user", new JSONObject().put("id", "77")
                .put("screen_name", "Someone").put("name", "N")).toString());
    }

    private PostServices services() {
        return new PostServices(new PostStore(() -> folder), web);
    }

    private static Map<String, JSONObject> ask(PostServices services, String... ids) {
        return services.posts(Arrays.asList(ids), new HashSet<>(), NONE);
    }

    private static String author(JSONObject post) throws Exception {
        return post.getJSONObject("core").getJSONObject("user_results").getString("rest_id");
    }

    @Test
    public void asksOnceAndKeepsTheAnswer() throws Exception {
        PostServices first = services();
        assertNull(first.kept("21", NONE));
        assertEquals("77", author(ask(first, "21").get("21")));
        assertNotNull(first.answer("21"));
        assertNotNull(ask(first, "21").get("21"));
        // As after X restarts.
        PostServices second = services();
        assertEquals("77", author(second.kept("21", NONE)));
        assertEquals("77", author(ask(second, "21").get("21")));
        assertEquals(3, web.asked.size());
        assertEquals(1, web.count(VX));
    }

    @Test
    public void asksFxTwitterFirst() throws Exception {
        JSONObject post = new JSONObject().put("id", "22").put("text", "T").put("created_timestamp", 1_700_000_000).put("possibly_sensitive", true)
                .put("author", new JSONObject().put("id", "8").put("screen_name", "owner").put("name", "O"))
                .put("media", new JSONObject().put("all", new JSONArray().put(new JSONObject().put("type", "photo")
                        .put("url", "https://pbs.twimg.com/media/A.jpg").put("width", 100).put("height", 50))));
        web.pages.put(FX + "2/thread/22", new JSONObject().put("code", 200).put("status", post).toString());
        // A repost, for which it gives the original.
        web.pages.put(FX + "2/thread/21", new JSONObject().put("code", 200).put("status", post).toString());
        PostServices services = services();
        assertEquals("8", author(ask(services, "22").get("22")));
        assertEquals(1, web.asked.size());
        BlockedPost shown = BlockedPost.parse(services.answer("22").toString(), "22");
        assertEquals("owner", shown.handle);
        assertEquals(1, shown.media.size());
        assertTrue(shown.sensitive);
        assertEquals("77", author(ask(services, "21").get("21")));
        assertEquals("8", author(services().kept("22", NONE)));
    }

    @Test
    public void takesRowsWithoutANoticeAsDeleted() {
        PostServices services = services();
        assertTrue(services.posts(Arrays.asList("21"), new HashSet<>(Arrays.asList("21")), NONE).isEmpty());
        assertEquals(0, web.count(VX));
    }

    @Test
    public void stopsAskingWhenTheServiceIsBusy() throws Exception {
        web.code = 429;
        PostServices services = services();
        assertTrue(ask(services, "31").isEmpty());
        assertTrue(ask(services, "32", "33").isEmpty());
        assertEquals(1, web.count(VX));
        try {
            services.answer("34");
            throw new AssertionError("answered");
        } catch (PostServices.Refused e) {
            assertEquals(429, e.code);
        }
        assertEquals(1, web.count(VX));
    }

    @Test
    public void remembersPostsThatDoNotExist() {
        web.pages.put(VX + "41", "{\"error\":\"none\"}");
        assertTrue(ask(services(), "41").isEmpty());
        assertTrue(ask(services(), "41").isEmpty());
        assertEquals(1, web.count(VX));
    }

    @Test
    public void usesPostsFromLoadedLists() throws Exception {
        web.pages.put(FX + "2/profile/id:5/media", new JSONObject().put("results", new JSONArray().put(new JSONObject()
                .put("id", "51").put("text", "T").put("created_timestamp", 1_700_000_000).put("possibly_sensitive", true)
                .put("author", new JSONObject().put("id", "5").put("screen_name", "owner").put("name", "O")))).toString());
        PostServices services = services();
        assertEquals(1, services.profile("5", true, 0).size());
        assertEquals("5", author(ask(services, "51").get("51")));
        assertNotNull(services.kept("51", NONE));
        assertEquals(0, web.count(VX));
    }

    @Test
    public void asksForAFailingFullListOnce() {
        PostServices services = services();
        services.profile("5", false, 0);
        services.profile("5", false, 0);
        assertEquals(1, web.count(FX + "2/profile/id:5/statuses"));
        assertEquals(2, web.count(FX + "2/profile/id:5/media"));
    }

    @Test
    public void storeKeepsAnswersForAWhile() throws Exception {
        PostStore store = new PostStore(() -> folder);
        store.write("p-1", new JSONObject().put("a", 1));
        assertEquals(1, store.read("p-1", 60_000).getInt("a"));
        assertTrue(new File(folder, "p-1.json").setLastModified(System.currentTimeMillis() - 120_000));
        assertNull(store.read("p-1", 60_000));
        assertNull(new PostStore(() -> null).read("p-1", 60_000));
    }

    @Test
    public void findsPostsLeftOut() {
        assertTrue(BlockedAnswers.hasEmpty("{\"tweet_results\":{\"rest_id\":\"1\"}}"));
        assertTrue(BlockedAnswers.hasEmpty("{\"tweet_results\":{\"result\":{}},\"quotedPostResults\":{\"id\":\"2\"}}"));
        assertFalse(BlockedAnswers.hasEmpty("{\"tweet_results\":{\"rest_id\":\"1\",\"result\":{}}}"));
        assertFalse(BlockedAnswers.hasEmpty("{\"tweet_results\":{\"rest_id\":\"1"));
        assertFalse(BlockedAnswers.hasEmpty(""));
    }
}
