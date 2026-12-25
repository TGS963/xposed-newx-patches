package app.xposed.extension;

import android.app.Activity;
import android.util.Log;

import java.util.Locale;

import kotlin.jvm.functions.Function0;

/**
 * Adds "Show" to X's notice for posts it withholds because of local regulations. X's servers
 * leave such a post out of their answer and send only its id and the notice, so the post is
 * read from VxTwitter when the user taps. Nothing is requested before that.
 */
final class BlockedPosts {
    /** What the tap does, by the message object of the notice: X passes that same object on to it. */
    private static final WeakIdentityMap<Function0<Object>> actions = new WeakIdentityMap<>();
    private static Object label;
    private static volatile boolean broken;

    private BlockedPosts() {
    }

    /**
     * Whether a notice is about local regulations. Posts that are deleted, private or from
     * accounts that blocked the user have other notices, and those stay as they are.
     */
    static boolean isLocalRegulation(String message) {
        return message != null && message.toLowerCase(Locale.ROOT).contains("local regulation");
    }

    /** X made an unavailable post with this id and notice message (RichText). */
    static void onUnavailable(Object id, Object message) {
        if (broken || id == null || message == null) return;
        try {
            String postId = id.toString();
            if (!postId.matches("[0-9]{1,20}") || !isLocalRegulation(message.toString())) return;
            synchronized (actions) {
                if (actions.get(message) == null) actions.put(message, () -> show(postId));
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** What the notice's call to action does, or null to leave the notice as X made it. */
    static Function0<Object> action(Object message, Object cta) {
        if (broken || cta != null) return null;
        try {
            synchronized (actions) {
                Function0<Object> action = actions.get(message);
                if (action != null && label == null) label = ComposeBridge.richText("Show");
                return action;
            }
        } catch (Throwable t) {
            fail(t);
            return null;
        }
    }

    /** The call to action's text. Only asked for after {@link #action} returned one. */
    static Object label() {
        return label;
    }

    private static Object show(String postId) {
        try {
            Activity activity = Activities.current();
            if (activity != null) new BlockedPostSheet(activity, postId).show();
        } catch (Throwable t) {
            Log.e(Hooks.TAG, "Couldn't open the blocked post", t);
        }
        return null;
    }

    private static void fail(Throwable t) {
        broken = true;
        Log.e(Hooks.TAG, "Showing blocked posts is unavailable", t);
    }
}
