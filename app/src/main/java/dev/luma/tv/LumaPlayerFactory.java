package dev.luma.tv;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.text.TextUtils;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioOffloadSupport;
import androidx.media3.exoplayer.audio.AudioRendererEventListener;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import java.util.ArrayList;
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
        return create(context, mediaUri, driveId, userAgent, parallel, false, false, new EmbeddedSubtitleTimeline());
    }

    static ExoPlayer create(
            Context context, Uri mediaUri, String driveId, String userAgent, boolean parallel, boolean pcmOnly,
            boolean trueHdPcm, EmbeddedSubtitleTimeline timeline) {
        String effectiveUa = TextUtils.isEmpty(userAgent) ? "LumaCore/1.0" : userAgent;
        String scheme = mediaUri == null ? "" : mediaUri.getScheme();
        boolean isHttp = "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        String pathLower = mediaUri == null || mediaUri.getPath() == null
                ? "" : mediaUri.getPath().toLowerCase(Locale.ROOT);
        boolean isAdaptive = pathLower.endsWith(".m3u8") || pathLower.endsWith(".mpd");

        boolean parallelHttp = parallel && isHttp && !isAdaptive;
        DataSource.Factory http = parallelHttp
                ? new ParallelHttpDataSource.Factory(context, MediaHttp.create(context, driveId), effectiveUa)
                : new OkHttpDataSource.Factory(MediaHttp.create(context, driveId)).setUserAgent(effectiveUa);

        DefaultDataSource.Factory sources = new DefaultDataSource.Factory(context, http);
        if (!parallelHttp && isHttp) {
            sources.setTransferListener(new androidx.media3.datasource.TransferListener() {
                @Override public void onTransferInitializing(DataSource source, DataSpec spec, boolean network) {}
                @Override public void onTransferStart(DataSource source, DataSpec spec, boolean network) {}
                @Override public void onTransferEnd(DataSource source, DataSpec spec, boolean network) {}
                @Override public void onBytesTransferred(DataSource source, DataSpec spec, boolean network, int bytes) {
                    if (network) ParallelHttpDataSource.recordDownloadedBytes(bytes);
                }
            });
        }
        // A TV with no passthrough or platform decoder also needs FFmpeg at normal speed.
        DefaultRenderersFactory renderers = new DecodingRenderersFactory(context, pcmOnly, trueHdPcm);
        renderers.setEnableDecoderFallback(true);
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 1_500, 2_500)
                .build();

        ExoPlayer player = new ExoPlayer.Builder(context, renderers)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(sources, timeline))
                .build();

        AudioAttributes audio = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build();
        player.setAudioAttributes(audio, true);
        player.setHandleAudioBecomingNoisy(true);
        return player;
    }

    /** Keep normal HDMI output for codecs outside the requested decode policy. */
    private static final class DecodingRenderersFactory extends DefaultRenderersFactory {
        private final boolean forSpeed, trueHdPcm;
        DecodingRenderersFactory(Context context, boolean forSpeed, boolean trueHdPcm) {
            super(context);
            this.forSpeed = forSpeed;
            this.trueHdPcm = trueHdPcm;
        }

        @Override
        protected void buildAudioRenderers(Context context, int extensionMode, MediaCodecSelector selector,
                boolean enableDecoderFallback, AudioSink sink, Handler eventHandler,
                AudioRendererEventListener listener, ArrayList<Renderer> out) {
            // Append the FFmpeg audio fallback after MediaCodec. Keep the normal video renderer.
            super.buildAudioRenderers(context, EXTENSION_RENDERER_MODE_ON, selector, enableDecoderFallback,
                    sink, eventHandler, listener, out);
        }

        @Override
        protected AudioSink buildAudioSink(Context context, boolean enableFloatOutput, boolean enableTrackSpeed) {
            if (!forSpeed && !trueHdPcm) {
                return super.buildAudioSink(context, enableFloatOutput, enableTrackSpeed);
            }
            AudioSink pcm = new DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(false)
                    .build();
            return new ForwardingAudioSink(pcm) {
                @Override
                public boolean supportsFormat(Format format) {
                    return getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED;
                }

                @Override
                public int getFormatSupport(Format format) {
                    return AudioTracks.requireDecoder(format.sampleMimeType, forSpeed, trueHdPcm)
                            ? AudioSink.SINK_FORMAT_UNSUPPORTED : super.getFormatSupport(format);
                }

                @Override
                public AudioOffloadSupport getFormatOffloadSupport(Format format) {
                    return AudioTracks.requireDecoder(format.sampleMimeType, forSpeed, trueHdPcm)
                            ? AudioOffloadSupport.DEFAULT_UNSUPPORTED : super.getFormatOffloadSupport(format);
                }
            };
        }
    }

    /** Returns live aggregate download speed in bytes/sec for parallel cloud streams. */
    public static long currentBytesPerSecond() {
        return ParallelHttpDataSource.currentBytesPerSecond();
    }
}
