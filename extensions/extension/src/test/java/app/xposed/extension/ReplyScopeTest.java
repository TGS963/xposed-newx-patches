package app.xposed.extension;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ReplyScopeTest {
    @Test
    public void onlyTheTimelineWithTheOpenedPostHasReplies() {
        PostRelations relations = new PostRelations();
        relations.put(new PostRelations.Relation(11, 0, "alice", null, 10, "op", 0));
        Object thread = new Object(), home = new Object();
        assertFalse(ReplyScope.contains(thread, 11, relations));
        assertTrue(ReplyScope.open(thread, 10));
        assertFalse(ReplyScope.open(thread, 10));
        assertEquals(10, ReplyScope.root(thread));
        assertTrue(ReplyScope.contains(thread, 11, relations));
        assertFalse(ReplyScope.contains(thread, 10, relations));
        assertFalse(ReplyScope.contains(home, 11, relations));
        assertFalse(ReplyScope.contains(null, 11, relations));
        assertFalse(ReplyScope.open(null, 10));
    }

    @Test
    public void quotesCountOnlyWhileNoPostOutsideShowsThem() {
        Object thread = new Object();
        ReplyScope.open(thread, 20);
        ReplyScope.quote(thread, 30, "alice", true);
        assertTrue(ReplyScope.containsQuote(thread, 30L));
        assertTrue(ReplyScope.containsQuote(thread, "alice"));
        assertFalse(ReplyScope.containsQuote(thread, "bob"));
        assertFalse(ReplyScope.containsQuote(new Object(), 30L));
        ReplyScope.quote(thread, 30, "alice", false);
        assertFalse(ReplyScope.containsQuote(thread, 30L));
    }

    @Test
    public void eventsFollowWhereAPostWasLastShown() {
        ReplyScope.noted(40, true);
        assertTrue(ReplyScope.wasInside(40));
        ReplyScope.noted(40, false);
        assertFalse(ReplyScope.wasInside(40));
    }
}
