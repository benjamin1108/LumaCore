package dev.luma.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import dev.luma.tv.ui.CinemaArtworkView;
import dev.luma.tv.ui.LumaTheme;
import org.json.JSONObject;

/** One window-sized image behind the navigation, gallery and movie details. */
final class PosterBackdrop extends FrameLayout {
    private final LumaTheme theme;
    private final PosterWallArtwork art;
    private final CinemaArtworkView fallback;
    private final ImageView still, original, outgoing;
    private final View gridShade;
    private boolean gridVisible;
    private boolean drawn;
    private String current = "";
    private final Runnable releasePrevious = this::dissolve;

    PosterBackdrop(Context context) {
        super(context);
        theme = LumaTheme.resolve(context);
        art = PosterWallArtwork.get(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        setVisibility(GONE);
        fallback = new CinemaArtworkView(context, theme);
        addView(fallback);
        still = newImage();
        original = newImage();
        outgoing = newImage();
        // Keep the title legible over bright artwork, without an opaque panel.
        addView(new Shade(context, true,
                new float[]{0, .16f, .36f, .51f, .60f, .71f, .86f, 1},
                new int[]{0xDE070910, 0xD0070910, 0xC3070910, 0xAC070910,
                        0x84070910, 0x39070910, 0x0B070910, 0x04070910}));
        addView(new Shade(context, false,
                new float[]{0, .07f, .14f, .23f, .60f, .82f, 1},
                new int[]{0xBE050710, 0xA3050710, 0x54050710, 0x08050710,
                        0x00050710, 0x1A050710, 0x76050710}));
        gridShade = new Shade(context, false,
                new float[]{0, .20f, .26f, .32f, .40f, .56f, .86f, 1},
                new int[]{0x00050911, 0x00050911, 0x1B050911, 0x80050911,
                        0xC5050911, 0xD8050911, 0xE4050911, 0xE8050911});
        addView(gridShade);
    }

    private ImageView newImage() {
        ImageView image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(image);
        return image;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        drawn = true;
    }

    boolean ready() {
        return still.getDrawable() != null || original.getDrawable() != null
                || !art.loading(still) && !art.loading(original);
    }

    void show(PosterWallTitle title, PosterLibrary.Item file, boolean detail) {
        String url = title.value("backdrop");
        String full = title.value("backdropOriginal");
        JSONObject watched = title.progress.get(file.key);
        String key = url.isEmpty() ? "preview/" + file.key + "/" + file.size + "/"
                + (watched == null ? 0 : watched.optLong("updatedAt")) : url;
        if (!key.equals(current)) change(key, title.name());
        setGridShade(!detail);
        if (still.getDrawable() == null && original.getDrawable() == null && !art.loading(still)) {
            if (!url.isEmpty()) art.load(still, url, 1680, () -> reveal(still));
            else PosterPreview.load(getContext(), file, watched, still, 1280, () -> reveal(still));
        }
        // Keep the current preview on screen while the higher resolution image loads.
        int width = getResources().getDisplayMetrics().widthPixels;
        if (detail && width >= 1920 && !full.isEmpty() && !full.equals(url)
                && original.getDrawable() == null && !art.loading(original)) {
            art.load(original, full, Math.min(3840, width), () -> reveal(original));
        }
    }

    void showEmpty(boolean emptyLibrary) {
        change(emptyLibrary ? "theatre" : "no-results", "Luma");
        setGridShade(!emptyLibrary);
        if (emptyLibrary) still.setImageResource(R.drawable.poster_screening_room);
    }

    private void setGridShade(boolean grid) {
        if (getVisibility() == VISIBLE && gridVisible == grid) return;
        gridVisible = grid;
        gridShade.animate().cancel();
        float alpha = grid ? 1f : 0f;
        if (getVisibility() != VISIBLE) {
            gridShade.setAlpha(alpha);
            setVisibility(VISIBLE);
        } else if (gridShade.getAlpha() != alpha) {
            gridShade.animate().alpha(alpha).setDuration(240).start();
        }
    }

    private void change(String key, String seed) {
        current = key;
        Drawable previous = original.getDrawable() != null ? original.getDrawable() : still.getDrawable();
        removeCallbacks(releasePrevious);
        if (drawn && isShown() && previous instanceof BitmapDrawable) {
            outgoing.animate().cancel();
            if (outgoing.getDrawable() == null || outgoing.getAlpha() < .5f)
                outgoing.setImageBitmap(((BitmapDrawable) previous).getBitmap());
            outgoing.setAlpha(1f);
        } else if (!isShown()) {
            outgoing.animate().cancel();
            outgoing.setImageDrawable(null);
        }
        // Dissolve *into* the next decoded image, rather than into a temporary
        // placeholder. Bound the hold when a remote image is missing.
        if (outgoing.getDrawable() != null) postDelayed(releasePrevious, 420);
        reset(original);
        reset(still);
        fallback.setVisibility(VISIBLE);
        fallback.configure(seed, theme, false, true, 0);
    }

    private void dissolve() {
        removeCallbacks(releasePrevious);
        if (outgoing.getDrawable() == null) return;
        outgoing.animate().alpha(0f).setDuration(220)
                .withEndAction(() -> outgoing.setImageDrawable(null)).start();
    }

    private void reset(ImageView image) {
        image.animate().cancel();
        image.setAlpha(1f);
        image.setVisibility(VISIBLE);
        art.clear(image);
    }

    private void reveal(ImageView image) {
        if (image == still && original.getDrawable() != null) return;
        if (!drawn || !isShown() || outgoing.getDrawable() != null) {
            image.setAlpha(1f);
            fallback.setVisibility(INVISIBLE);
            if (image == original) still.setVisibility(INVISIBLE);
            dissolve();
            return;
        }
        image.setAlpha(0f);
        image.animate().alpha(1f).setDuration(180).withEndAction(() -> {
            fallback.setVisibility(INVISIBLE);
            if (image == original) still.setVisibility(INVISIBLE);
        }).start();
    }

    void showHistory(RecentPlay play, boolean fullScreen, Bitmap capture) {
        if (capture != null) {
            change("resume", play.name);
            setGridShade(false);
            still.setImageBitmap(capture);
            reveal(still);
            return;
        }
        if (play.title != null && !play.title.value("backdrop").isEmpty()) {
            show(play.title, play.file, fullScreen);
            return;
        }
        String key = "history/" + SubtitleMemory.digest(WatchHistory.stableKey(play.row))
                + "/" + play.row.optLong("updatedAt");
        if (!key.equals(current)) {
            change(key, play.name);
            Context app = getContext().getApplicationContext();
            art.loadBitmap(still, key, () -> WatchArtwork.load(app, play.row), () -> reveal(still));
        }
        setGridShade(!fullScreen);
    }

    /** Fractional stops work across 720p, 1080p and UHD, including Android 8. */
    private static final class Shade extends View {
        private final Paint paint = new Paint(Paint.DITHER_FLAG);
        private final boolean horizontal;
        private final float[] stops;
        private final int[] colors;

        Shade(Context context, boolean horizontal, float[] stops, int[] colors) {
            super(context);
            this.horizontal = horizontal;
            this.stops = stops;
            this.colors = colors;
        }

        @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
            paint.setShader(new LinearGradient(0, 0, horizontal ? w : 0, horizontal ? 0 : h,
                    colors, stops, Shader.TileMode.CLAMP));
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        }
    }
}
