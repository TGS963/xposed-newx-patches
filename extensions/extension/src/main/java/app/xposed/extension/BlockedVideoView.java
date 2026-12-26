package app.xposed.extension;

import android.content.Context;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * A video or GIF in a blocked post. GIFs play by themselves, videos when tapped; tapping again
 * pauses. The player only exists while the row is on screen. Main thread.
 */
final class BlockedVideoView extends BlockedPostView.RatioFrame implements TextureView.SurfaceTextureListener {
    private static final float MAX_RATIO = 1.78f;

    private final BlockedPost.Media media;
    private final ImageView still;
    private final TextView status;
    private final String play;
    private TextureView texture;
    private Surface surface;
    private MediaPlayer player;
    private boolean prepared, paused;

    BlockedVideoView(Context context, Ui ui, BlockedPost.Media media) {
        super(context, ui, media.ratio > 0 ? media.ratio : 9 / 16f, MAX_RATIO);
        this.media = media;
        play = media.gif ? "\u25B6  GIF" : "\u25B6  Play video";
        still = new ImageView(context);
        still.setScaleType(ImageView.ScaleType.FIT_CENTER);
        still.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(still, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        status = ui.text(play, 15, true, Color.WHITE);
        status.setBackgroundColor(0xB3000000);
        status.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12));
        addView(status, BlockedPostView.centered());
        String kind = media.gif ? "GIF" : "Video";
        setContentDescription(media.description.isEmpty() ? kind : kind + ": " + media.description);
        setOnClickListener(v -> toggle());
        if (media.image != null) RemoteImages.load(media.image, getResources().getDisplayMetrics().widthPixels, still::setImageBitmap);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (media.gif) start();
    }

    @Override
    protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (player == null || !prepared) return;
        // Leaving X or locking the phone stops the sound; a GIF goes on when X is back.
        if (visibility != View.VISIBLE) pause();
        else if (media.gif) resume();
    }

    private void toggle() {
        if (texture == null) start();
        else if (!prepared) release();
        else if (paused) resume();
        else pause();
    }

    private void start() {
        if (texture != null) return;
        paused = false;
        show("Loading\u2026");
        texture = new TextureView(getContext());
        texture.setSurfaceTextureListener(this);
        // Behind the still, which goes away with the first frame.
        addView(texture, 0, new FrameLayout.LayoutParams(videoWidth(), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
    }

    /** A video taller than the frame is as high as the frame, and narrower. */
    private int videoWidth() {
        if (media.ratio <= MAX_RATIO || getHeight() == 0) return ViewGroup.LayoutParams.MATCH_PARENT;
        return Math.round(getHeight() / media.ratio);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surfaceTexture, int width, int height) {
        surface = new Surface(surfaceTexture);
        MediaPlayer p = new MediaPlayer();
        player = p;
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            p.setSurface(surface);
            p.setLooping(true);
            if (media.gif) p.setVolume(0, 0);
            p.setOnPreparedListener(ready -> {
                if (player != p) return;
                prepared = true;
                resume();
            });
            p.setOnErrorListener((failed, what, extra) -> {
                if (player == p) fail();
                return true;
            });
            p.setDataSource(getContext(), Uri.parse(media.url));
            p.prepareAsync();
        } catch (Exception e) {
            Log.w(Hooks.TAG, "Couldn't play a blocked post's video: " + e.getClass().getSimpleName());
            // Not while the texture reports its surface.
            post(() -> {
                if (player == p) fail();
            });
        }
    }

    private void resume() {
        paused = false;
        if (!media.gif) audio().requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
        player.start();
        setKeepScreenOn(!media.gif);
        status.setVisibility(GONE);
    }

    private void pause() {
        paused = true;
        player.pause();
        quiet();
        show(play);
    }

    private void quiet() {
        setKeepScreenOn(false);
        if (!media.gif) audio().abandonAudioFocus(null);
    }

    private AudioManager audio() {
        return (AudioManager) getContext().getSystemService(Context.AUDIO_SERVICE);
    }

    private void show(String text) {
        status.setText(text);
        status.setVisibility(VISIBLE);
    }

    private void fail() {
        release();
        show("Couldn't play. Tap to try again");
    }

    private void release() {
        if (player != null) {
            if (prepared) quiet();
            player.release();
            player = null;
        }
        prepared = false;
        if (surface != null) {
            surface.release();
            surface = null;
        }
        if (texture != null) {
            TextureView old = texture;
            texture = null;
            removeView(old);
        }
        still.setVisibility(VISIBLE);
        show(play);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surfaceTexture, int width, int height) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surfaceTexture) {
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surfaceTexture) {
        // The first frame is there.
        if (prepared && still.getVisibility() == VISIBLE) still.setVisibility(GONE);
    }
}
