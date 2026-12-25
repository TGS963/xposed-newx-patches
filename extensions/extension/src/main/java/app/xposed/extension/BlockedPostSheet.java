package app.xposed.extension;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * A post X withholds in the user's country, read from VxTwitter. Only the post's id is sent;
 * pictures and videos come from X's own media servers. Main thread.
 */
final class BlockedPostSheet {
    private static final String API = "https://api.vxtwitter.com/status/";
    private static final int TIMEOUT_MS = 15_000;
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private final Activity activity;
    private final String postId;
    private final Ui ui;
    private final Sheet sheet;
    private final List<VideoView> videos = new ArrayList<>();
    private boolean closed;

    BlockedPostSheet(Activity activity, String postId) {
        this.activity = activity;
        this.postId = postId;
        ui = new Ui(activity);
        sheet = new Sheet(activity, ui, "Blocked post");
        sheet.dialog.setOnDismissListener(d -> {
            closed = true;
            for (VideoView v : videos) v.stopPlayback();
        });
    }

    void show() {
        load();
        sheet.dialog.show();
    }

    private void load() {
        clear();
        add(ui.text("Loading from VxTwitter\u2026", 15, false, ui.secondary), 0);
        Thread thread = new Thread(() -> {
            BlockedPost post = null;
            String error = null;
            try {
                post = BlockedPost.parse(request(), postId);
                if (post == null) error = "VxTwitter doesn't have this post.";
            } catch (Exception e) {
                // The message can name the post, so only the kind of failure is logged.
                Log.w(Hooks.TAG, "Couldn't load the blocked post: " + e.getClass().getSimpleName());
                error = "Couldn't load this post from VxTwitter.";
            }
            BlockedPost loaded = post;
            String message = error;
            main.post(() -> {
                if (closed) return;
                if (loaded != null) render(loaded);
                else renderError(message);
            });
        }, "xposed-blocked-post");
        thread.setDaemon(true);
        thread.start();
    }

    private String request() throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API + postId).openConnection();
        try {
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            // Android's default names the phone's model, and VxTwitter refuses names that look like a browser.
            c.setRequestProperty("User-Agent", CloudCache.USER_AGENT);
            int code = c.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IllegalStateException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (out.size() + n > MAX_BYTES) throw new IllegalStateException("Too large");
                    out.write(buffer, 0, n);
                }
                return out.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private void clear() {
        sheet.content.removeAllViews();
        sheet.addGrabber();
    }

    private void add(View view, int topDp) {
        LinearLayout.LayoutParams lp = Ui.matchWidth();
        lp.topMargin = ui.dp(topDp);
        sheet.content.addView(view, lp);
    }

    private void renderError(String message) {
        clear();
        add(ui.text(message, 15, false, ui.text), 0);
        add(ui.pill("Try again", true, v -> load()), 16);
    }

    private void render(BlockedPost post) {
        clear();
        renderPost(post, 0);
        if (post.quote != null) {
            add(ui.divider(), 16);
            add(ui.text("Quoted post", 13, false, ui.secondary), 12);
            renderPost(post.quote, 4);
        }
        add(ui.text("Loaded from VxTwitter, which can see this post's ID and your IP address.", 13, false, ui.secondary), 16);
    }

    private void renderPost(BlockedPost post, int topDp) {
        add(ui.text(post.name.isEmpty() ? "@" + post.handle : post.name, 17, true, ui.text), topDp);
        if (!post.name.isEmpty()) add(ui.text("@" + post.handle, 15, false, ui.secondary), 0);
        if (!post.text.isEmpty()) {
            TextView text = ui.text(post.text, 17, false, ui.text);
            text.setTextIsSelectable(true);
            add(text, 12);
        }
        for (BlockedPost.Media m : post.media) addMedia(m);
    }

    private void addMedia(BlockedPost.Media m) {
        int width = sheet.widthPx - sheet.content.getPaddingLeft() - sheet.content.getPaddingRight();
        // Vertical videos fit whole; only a very long picture is scaled down into the frame.
        int height = Math.round(width * (m.ratio > 0 ? Math.min(m.ratio, 4) : 1));
        FrameLayout frame = new FrameLayout(activity);
        frame.setBackgroundColor(ui.divider);
        ImageView image = new ImageView(activity);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(!m.description.isEmpty() ? m.description : m.gif ? "GIF" : m.video ? "Video" : "Image");
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView status = ui.text(m.gif ? "\u25B6  Play GIF" : m.video ? "\u25B6  Play video" : "Loading image\u2026", 15, true, m.video ? Color.WHITE : ui.secondary);
        if (m.video) {
            status.setBackgroundColor(0xB3000000);
            status.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
            frame.setContentDescription(m.gif ? "Play GIF" : "Play video");
            frame.setOnClickListener(v -> play(frame, m));
        }
        frame.addView(status, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        lp.topMargin = ui.dp(12);
        sheet.content.addView(frame, lp);
        if (m.image != null) {
            RemoteImages.load(m.image, width, bitmap -> {
                if (closed) return;
                if (bitmap != null) image.setImageBitmap(bitmap);
                if (!m.video) {
                    if (bitmap != null) frame.removeView(status);
                    else status.setText("Couldn't load this image");
                }
            });
        }
    }

    /** Plays a video in place of its still; tapping pauses and resumes it. */
    private void play(FrameLayout frame, BlockedPost.Media m) {
        frame.removeAllViews();
        VideoView video = new VideoView(activity);
        videos.add(video);
        TextView status = ui.text("Loading video\u2026", 15, true, ui.secondary);
        frame.addView(video, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        frame.addView(status, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        frame.setContentDescription("Pause or resume video");
        frame.setOnClickListener(v -> {
            if (video.isPlaying()) video.pause();
            else video.start();
        });
        video.setOnPreparedListener(player -> {
            frame.removeView(status);
            player.setLooping(true);
            video.start();
        });
        video.setOnErrorListener((player, what, extra) -> {
            status.setText("Couldn't play this video");
            if (status.getParent() == null) frame.addView(status);
            frame.setOnClickListener(null);
            return true;
        });
        video.setVideoURI(Uri.parse(m.url));
    }
}
