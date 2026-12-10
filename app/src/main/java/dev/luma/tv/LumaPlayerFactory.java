package dev.luma.tv;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.util.Locale;

/**
 * Headless Media3 ExoPlayer factory pre-wired with LumaCore's 6-thread parallel HTTP Range
 * engine, 32 MiB RAM+disk ring cache, Quark/Xunlei headers, and movie audio attributes.
 * Attach the returned ExoPlayer to any custom SurfaceView / PlayerView / Compose UI.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class LumaPlayerFactory {
    private LumaPlayerFactory() {}

    public static ExoPlayer create(
            Context context, Uri mediaUri, String driveId, String userAgent, boolean parallel) {
        String effectiveUa = TextUtils.isEmpty(userAgent) ? "LumaCore/1.0" : userAgent;
        String scheme = mediaUri == null ? "" : mediaUri.getScheme();
        boolean isHttp = "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        String pathLower = mediaUri == null || mediaUri.getPath() == null
                ? "" : mediaUri.getPath().toLowerCase(Locale.ROOT);
        boolean isAdaptive = pathLower.endsWith(".m3u8") || pathLower.endsWith(".mpd");

        DataSource.Factory http = (parallel && isHttp && !isAdaptive)
                ? new ParallelHttpDataSource.Factory(context, MediaHttp.create(context, driveId), effectiveUa)
                : new OkHttpDataSource.Factory(MediaHttp.create(context, driveId)).setUserAgent(effectiveUa);

        DefaultDataSource.Factory sources = new DefaultDataSource.Factory(context, http);
        DefaultRenderersFactory renderers =
                new DefaultRenderersFactory(context).setEnableDecoderFallback(true);
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 1_500, 2_500)
                .build();

        ExoPlayer player = new ExoPlayer.Builder(context, renderers)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(sources))
                .build();

        AudioAttributes audio = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        player.setAudioAttributes(audio, true);
        player.setHandleAudioBecomingNoisy(true);
        return player;
    }

    /** Returns live aggregate download speed in bytes/sec for parallel cloud streams. */
    public static long currentBytesPerSecond() {
        return ParallelHttpDataSource.currentBytesPerSecond();
    }
}
