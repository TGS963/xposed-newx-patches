package app.xposed.extension;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Which posts "Filter only replies in open threads" applies to: confirmed replies below the
 * post the user opened, as X-Posed's isInPostScope decides from the page's address. The app
 * has no address, so each timeline X composes remembers the post opened in it. Home and Lists
 * never have one, so nothing there is filtered. Main thread, except {@link #wasInside}.
 */
final class ReplyScope {
    private static final int LIMIT = 5000;

    /** A timeline with an opened post, and the quotes shown in it. */
    private static final class OpenThread {
        final long root;
        /** Ids and author handles of quotes in replies, and of those in any other post. */
        final Set<Object> inside = new HashSet<>(), outside = new HashSet<>();

        OpenThread(long root) {
            this.root = root;
        }
    }

    private static final WeakIdentityMap<OpenThread> threads = new WeakIdentityMap<>();
    /** Posts last shown in scope, for client events, which don't say where a post was shown. */
    private static final Set<Long> shown = Collections.synchronizedSet(Collections.newSetFromMap(
            new LinkedHashMap<Long, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
                    return size() > LIMIT;
                }
            }));

    private ReplyScope() {
    }

    /** Remembers the post opened in a timeline; true when it wasn't known before. */
    static boolean open(Object timeline, long postId) {
        if (timeline == null || postId == 0 || root(timeline) == postId) return false;
        threads.put(timeline, new OpenThread(postId));
        return true;
    }

    /** The post opened in a timeline, or 0. */
    static long root(Object timeline) {
        OpenThread t = threads.get(timeline);
        return t != null ? t.root : 0;
    }

    static boolean contains(Object timeline, long postId, PostRelations relations) {
        return relations.isReplyBelow(postId, root(timeline));
    }

    /** Notes that a post in a timeline shows this quote, by its id and its author's handle. */
    static void quote(Object timeline, long quotedId, String author, boolean inside) {
        OpenThread t = threads.get(timeline);
        if (t == null) return;
        Set<Object> quotes = inside ? t.inside : t.outside;
        if (quotedId != 0) quotes.add(quotedId);
        if (author != null) quotes.add(author);
    }

    /**
     * True when only replies show this quote. The quote card doesn't say which post it is in,
     * so one that the opened post shows as well stays visible.
     */
    static boolean containsQuote(Object timeline, Object idOrHandle) {
        OpenThread t = threads.get(timeline);
        return t != null && t.inside.contains(idOrHandle) && !t.outside.contains(idOrHandle);
    }

    static void noted(long postId, boolean inside) {
        if (postId == 0) return;
        if (inside) shown.add(postId);
        else shown.remove(postId);
    }

    /** True when the post was last shown as a reply in scope. Any thread. */
    static boolean wasInside(long postId) {
        return shown.contains(postId);
    }
}
