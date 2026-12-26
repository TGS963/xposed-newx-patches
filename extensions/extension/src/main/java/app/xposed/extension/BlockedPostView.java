package app.xposed.extension;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A blocked post inside X's timeline, with its pictures and videos. Main thread. */
final class BlockedPostView extends LinearLayout {
    /** Pictures shown before "Show more", so one post can't fill many screens. */
    private static final int FIRST_MEDIA = 4;

    private final Ui ui;
    private String postId;
    private boolean missing;
    private static final long X_DRAWS_MS = 4_000;
    /** Until when X has time to draw the loaded post itself, or 0 before it is loaded. */
    private long xDrawsUntil;
    /** Whether this row shows its final content, so binding it again changes nothing. */
    private boolean done;

    BlockedPostView(Context context) {
        super(context);
        ui = new Ui(context);
        setOrientation(VERTICAL);
    }

    /** Shows a post. X's rows call this again when they are redrawn. */
    void bind(String id, boolean isMissing) {
        if (id.equals(postId) && done) return;
        boolean same = id.equals(postId);
        if (!same) xDrawsUntil = 0;
        postId = id;
        missing = isMissing;
        BlockedPosts.Result known = BlockedPosts.known(id);
        if (known != null) {
            show(known);
        } else if (!same) {
            load();
        }
    }

    private void load() {
        done = false;
        showLoading();
        String wanted = postId;
        BlockedPosts.load(wanted, result -> {
            if (wanted.equals(postId)) show(result);
        });
    }

    private void showLoading() {
        removeAllViews();
        // A missing post may turn out not to be ours to show, so it takes no room until it is.
        setVisibility(missing ? GONE : VISIBLE);
        if (!missing) add(ui.text("Loading blocked post\u2026", 15, false, ui.secondary), 0);
    }

    /** True while X gets time to draw the post in place of this view, which is for when it can't. */
    private boolean leaveToX(BlockedPosts.Result result) {
        if (result.post == null || missing && !result.post.sensitive || !SavedPosts.isSaved(postId)) return false;
        long now = SystemClock.uptimeMillis();
        if (xDrawsUntil == 0) {
            xDrawsUntil = now + X_DRAWS_MS;
            String wanted = postId;
            postDelayed(() -> {
                if (wanted.equals(postId) && !done) show(result);
            }, X_DRAWS_MS);
        }
        return now < xDrawsUntil;
    }

    private void show(BlockedPosts.Result result) {
        if (leaveToX(result)) {
            showLoading();
            return;
        }
        removeAllViews();
        done = result.post != null;
        // X also leaves out posts for other reasons, such as deletion; only sensitive ones are shown.
        boolean hide = missing && result.post != null && !result.post.sensitive;
        setVisibility(hide ? GONE : VISIBLE);
        if (hide) return;
        if (result.post == null) {
            String why = missing ? BlockedPost.MISSING : "Due to local regulations, X restricted this post.";
            add(ui.text(why + " " + result.error, 15, false, ui.secondary), 0);
            TextView retry = ui.text("Try again", 15, true, ui.text);
            retry.setPadding(0, ui.dp(12), 0, ui.dp(12));
            retry.setOnClickListener(v -> {
                BlockedPosts.forget(postId);
                load();
            });
            add(retry, 0);
            return;
        }
        addPost(result.post, 0);
        if (result.post.quote != null) {
            add(ui.text("Quoted post", 13, false, ui.secondary), 12);
            addPost(result.post.quote, 4);
        }
        add(ui.text("Blocked by X in your country \u00B7 from FxTwitter or VxTwitter", 13, false, ui.secondary), 10);
    }

    private void add(View view, int topDp) {
        LayoutParams lp = Ui.matchWidth();
        lp.topMargin = ui.dp(topDp);
        addView(view, lp);
    }

    private void addPost(BlockedPost post, int topDp) {
        if (!post.repostedBy.isEmpty()) {
            add(ui.text(post.repostedBy + " reposted", 13, true, ui.secondary), topDp);
            topDp = 4;
        }
        LinearLayout header = new LinearLayout(getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        if (post.avatar != null) {
            ImageView avatar = new ImageView(getContext());
            avatar.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            avatar.setClipToOutline(true);
            avatar.setBackgroundColor(ui.divider);
            avatar.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams lp = new LayoutParams(ui.dp(40), ui.dp(40));
            lp.setMarginEnd(ui.dp(10));
            header.addView(avatar, lp);
            RemoteImages.load(post.avatar, ui.dp(40), avatar::setImageBitmap);
        }
        LinearLayout names = new LinearLayout(getContext());
        names.setOrientation(VERTICAL);
        TextView name = ui.text(post.name.isEmpty() ? "@" + post.handle : post.name, 15, true, ui.text);
        name.setMaxLines(1);
        names.addView(name);
        if (!post.name.isEmpty()) names.addView(ui.text("@" + post.handle, 15, false, ui.secondary));
        header.addView(names, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        add(header, topDp);
        if (!post.text.isEmpty()) add(ui.text(post.text, 15, false, ui.text), 6);
        addMedia(post, 0, FIRST_MEDIA);
    }

    private void addMedia(BlockedPost post, int from, int to) {
        LinearLayout list = new LinearLayout(getContext());
        list.setOrientation(VERTICAL);
        int end = Math.min(to, post.media.size());
        for (int i = from; i < end; i++) {
            LayoutParams lp = Ui.matchWidth();
            lp.topMargin = ui.dp(8);
            BlockedPost.Media m = post.media.get(i);
            list.addView(m.video ? new BlockedVideoView(getContext(), ui, m) : image(m), lp);
        }
        int left = post.media.size() - end;
        if (left > 0) {
            TextView more = ui.text("Show " + left + " more", 15, true, ui.text);
            more.setPadding(0, ui.dp(12), 0, ui.dp(12));
            more.setOnClickListener(v -> {
                list.removeView(more);
                for (int i = end; i < post.media.size(); i++) {
                    LayoutParams lp = Ui.matchWidth();
                    lp.topMargin = ui.dp(8);
                    BlockedPost.Media m = post.media.get(i);
                    list.addView(m.video ? new BlockedVideoView(getContext(), ui, m) : image(m), lp);
                }
            });
            list.addView(more);
        }
        if (list.getChildCount() > 0) add(list, 0);
    }

    private View image(BlockedPost.Media m) {
        RatioFrame frame = new RatioFrame(getContext(), ui, m.ratio > 0 ? m.ratio : 1, 1.5f);
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(m.description.isEmpty() ? "Image" : m.description);
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView status = ui.text("Loading image\u2026", 15, true, ui.secondary);
        frame.addView(status, centered());
        RemoteImages.load(m.image, getResources().getDisplayMetrics().widthPixels, bitmap -> {
            if (bitmap == null) {
                status.setText("Couldn't load this image");
                return;
            }
            image.setImageBitmap(bitmap);
            frame.removeView(status);
            frame.setOnClickListener(v -> fullScreen(bitmap, image.getContentDescription()));
        });
        return frame;
    }

    static FrameLayout.LayoutParams centered() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
    }

    private static void fullScreen(Bitmap bitmap, CharSequence description) {
        Activity activity = Activities.current();
        if (activity == null) return;
        Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        ImageView image = new ImageView(activity);
        image.setBackgroundColor(Color.BLACK);
        image.setImageBitmap(bitmap);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(description);
        image.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(image);
        dialog.show();
    }

    /** A rounded frame as high as its picture at the row's width, up to a limit. */
    static class RatioFrame extends FrameLayout {
        private final float ratio;

        RatioFrame(Context context, Ui ui, float ratio, float limit) {
            super(context);
            this.ratio = Math.min(ratio, limit);
            setBackgroundColor(ui.divider);
            int radius = ui.dp(16);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
                }
            });
            setClipToOutline(true);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(Math.round(width * ratio), MeasureSpec.EXACTLY));
        }
    }
}
