package dev.luma.tv.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Resolution-independent procedural vector icon set for Luma TV.
 * Renders crisp anti-aliased paths at 1080p & 4K with live tinting support for focus inversion.
 */
public final class LumaIcons {
    public static final int BRAND_OBSIDIAN = 1;
    public static final int BRAND_MONOLITH = 2;
    public static final int BRAND_AURORA = 3;

    public static final int PLAY = 10;
    public static final int PAUSE = 11;
    public static final int PREV = 12;
    public static final int NEXT = 13;
    public static final int RESTART = 14;
    public static final int LIST = 15;
    public static final int SUBTITLE = 16;
    public static final int AUDIO = 17;
    public static final int QUALITY = 18;
    public static final int SPEED = 19;
    public static final int ASPECT = 20;
    public static final int SEARCH = 21;
    public static final int CHECK = 22;
    public static final int REFRESH = 23;
    public static final int FOLDER = 24;
    public static final int VIDEO = 25;
    public static final int XUNLEI = 26;
    public static final int QUARK = 27;
    public static final int STORAGE = 28;
    public static final int CAST = 29;
    public static final int WIFI = 30;
    public static final int SETTINGS = 31;
    public static final int THEME = 32;
    public static final int STREAM = 33;
    public static final int HISTORY = 34;
    public static final int BACK = 35;
    public static final int TRASH = 36;
    public static final int CHEVRON_RIGHT = 37;
    public static final int DOWNLOAD = 38;
    public static final int LOCK = 39;
    public static final int REWIND = 40;
    public static final int FAST_FORWARD = 41;

    private LumaIcons() {}

    public static IconDrawable get(int iconId, int color) {
        return new IconDrawable(iconId, color);
    }

    public static final class IconDrawable extends Drawable {
        private final int iconId;
        private int tintColor;
        private int alpha = 255;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rf = new RectF();

        public IconDrawable(int iconId, int color) {
            this.iconId = iconId;
            this.tintColor = color;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
        }

        public void setColor(int color) {
            if (this.tintColor != color) {
                this.tintColor = color;
                invalidateSelf();
            }
        }

        @Override
        public void setTint(int tintColor) {
            setColor(tintColor);
        }

        @Override
        public void draw(@NonNull Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            float size = Math.min(b.width(), b.height());
            float s = size / 24f;
            c.save();
            c.translate(b.left + (b.width() - size) * 0.5f, b.top + (b.height() - size) * 0.5f);
            c.scale(s, s);

            stroke.setShader(null);
            fill.setShader(null);
            stroke.setColor(tintColor);
            fill.setColor(tintColor);
            stroke.setAlpha(alpha);
            fill.setAlpha(alpha);
            stroke.setStrokeWidth(1.95f);

            path.reset();
            switch (iconId) {
                case BRAND_OBSIDIAN:
                    // Crescent moon + inner spark
                    path.addCircle(12f, 12f, 9.5f, Path.Direction.CW);
                    Path cut = new Path();
                    cut.addCircle(15.2f, 9.2f, 6.8f, Path.Direction.CW);
                    path.op(cut, Path.Op.DIFFERENCE);
                    c.drawPath(path, fill);
                    c.drawCircle(15.6f, 9.0f, 1.5f, fill);
                    break;

                case BRAND_MONOLITH:
                    // Crisp Swiss solid square with cut play wedge
                    path.addRect(2f, 2f, 22f, 22f, Path.Direction.CW);
                    Path tri = new Path();
                    tri.moveTo(9.2f, 7.2f);
                    tri.lineTo(17.2f, 12f);
                    tri.lineTo(9.2f, 16.8f);
                    tri.close();
                    path.op(tri, Path.Op.DIFFERENCE);
                    c.drawPath(path, fill);
                    break;

                case BRAND_AURORA: {
                    Shader grad = new LinearGradient(
                            2f, 2f, 22f, 22f,
                            new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                            new float[] {0f, 0.5f, 1f},
                            Shader.TileMode.CLAMP);
                    stroke.setShader(grad);
                    stroke.setStrokeWidth(2.1f);
                    rf.set(2.5f, 2.5f, 21.5f, 21.5f);
                    c.drawRoundRect(rf, 6.5f, 6.5f, stroke);
                    path.moveTo(6.5f, 10.2f);
                    path.cubicTo(9f, 7.8f, 11.5f, 12.6f, 14f, 10.2f);
                    path.cubicTo(15.5f, 8.8f, 16.8f, 9.4f, 17.5f, 10.2f);
                    path.moveTo(6.5f, 14.4f);
                    path.cubicTo(9f, 12.0f, 11.5f, 16.8f, 14f, 14.4f);
                    path.cubicTo(15.5f, 13.0f, 16.8f, 13.6f, 17.5f, 14.4f);
                    c.drawPath(path, stroke);
                    break;
                }

                case PLAY:
                    path.moveTo(7.2f, 4.8f);
                    path.lineTo(19.2f, 12f);
                    path.lineTo(7.2f, 19.2f);
                    path.close();
                    c.drawPath(path, fill);
                    break;

                case PAUSE:
                    rf.set(6.4f, 5f, 10.2f, 19f);
                    c.drawRoundRect(rf, 1.4f, 1.4f, fill);
                    rf.set(13.8f, 5f, 17.6f, 19f);
                    c.drawRoundRect(rf, 1.4f, 1.4f, fill);
                    break;

                case PREV:
                    rf.set(5.2f, 5.5f, 7.2f, 18.5f);
                    c.drawRoundRect(rf, 1f, 1f, fill);
                    path.moveTo(18.5f, 5.8f);
                    path.lineTo(9.2f, 12f);
                    path.lineTo(18.5f, 18.2f);
                    path.close();
                    c.drawPath(path, fill);
                    break;

                case NEXT:
                    rf.set(16.8f, 5.5f, 18.8f, 18.5f);
                    c.drawRoundRect(rf, 1f, 1f, fill);
                    path.moveTo(5.5f, 5.8f);
                    path.lineTo(14.8f, 12f);
                    path.lineTo(5.5f, 18.2f);
                    path.close();
                    c.drawPath(path, fill);
                    break;

                case RESTART:
                    rf.set(4.5f, 4.5f, 19.5f, 19.5f);
                    c.drawArc(rf, -60f, 300f, false, stroke);
                    path.moveTo(12f, 2.2f);
                    path.lineTo(8.2f, 4.8f);
                    path.lineTo(12f, 7.4f);
                    c.drawPath(path, stroke);
                    break;

                case REWIND:
                case FAST_FORWARD:
                    if (iconId == REWIND) c.scale(-1f, 1f, 12f, 12f);
                    path.moveTo(3f, 5f);
                    path.lineTo(12f, 12f);
                    path.lineTo(3f, 19f);
                    path.close();
                    path.moveTo(12f, 5f);
                    path.lineTo(21f, 12f);
                    path.lineTo(12f, 19f);
                    path.close();
                    c.drawPath(path, fill);
                    break;

                case LIST:
                    c.drawCircle(5.2f, 7f, 1.2f, fill);
                    c.drawCircle(5.2f, 12f, 1.2f, fill);
                    c.drawCircle(5.2f, 17f, 1.2f, fill);
                    c.drawLine(9f, 7f, 19.5f, 7f, stroke);
                    c.drawLine(9f, 12f, 19.5f, 12f, stroke);
                    c.drawLine(9f, 17f, 19.5f, 17f, stroke);
                    break;

                case SUBTITLE:
                    rf.set(3f, 5.2f, 21f, 18.8f);
                    c.drawRoundRect(rf, 2.8f, 2.8f, stroke);
                    c.drawLine(6.8f, 11.2f, 13.2f, 11.2f, stroke);
                    c.drawLine(15.6f, 11.2f, 17.4f, 11.2f, stroke);
                    c.drawLine(6.8f, 14.8f, 10.6f, 14.8f, stroke);
                    c.drawLine(13.0f, 14.8f, 17.4f, 14.8f, stroke);
                    break;

                case AUDIO:
                    c.drawLine(4.5f, 10f, 4.5f, 14f, stroke);
                    c.drawLine(8.2f, 7f, 8.2f, 17f, stroke);
                    c.drawLine(12f, 4.2f, 12f, 19.8f, stroke);
                    c.drawLine(15.8f, 7.5f, 15.8f, 16.5f, stroke);
                    c.drawLine(19.5f, 10.2f, 19.5f, 13.8f, stroke);
                    break;

                case QUALITY:
                    path.moveTo(12f, 4.2f);
                    path.lineTo(20.5f, 8.8f);
                    path.lineTo(12f, 13.4f);
                    path.lineTo(3.5f, 8.8f);
                    path.close();
                    c.drawPath(path, stroke);
                    path.reset();
                    path.moveTo(3.5f, 13.2f);
                    path.lineTo(12f, 17.8f);
                    path.lineTo(20.5f, 13.2f);
                    path.moveTo(3.5f, 16.8f);
                    path.lineTo(12f, 21.2f);
                    path.lineTo(20.5f, 16.8f);
                    c.drawPath(path, stroke);
                    break;

                case SPEED:
                    rf.set(3.5f, 5.5f, 20.5f, 22.5f);
                    c.drawArc(rf, 180f, 180f, false, stroke);
                    c.drawLine(12f, 14f, 16.4f, 9.4f, stroke);
                    c.drawCircle(12f, 14f, 1.6f, fill);
                    break;

                case ASPECT:
                    rf.set(3f, 5.2f, 21f, 18.8f);
                    c.drawRoundRect(rf, 2.5f, 2.5f, stroke);
                    path.moveTo(6.5f, 10.5f);
                    path.lineTo(6.5f, 8.2f);
                    path.lineTo(9f, 8.2f);
                    path.moveTo(17.5f, 13.5f);
                    path.lineTo(17.5f, 15.8f);
                    path.lineTo(15f, 15.8f);
                    c.drawPath(path, stroke);
                    break;

                case SEARCH:
                    c.drawCircle(10.8f, 10.8f, 6.2f, stroke);
                    c.drawLine(15.4f, 15.4f, 20.2f, 20.2f, stroke);
                    break;

                case CHECK:
                    path.moveTo(5f, 12.5f);
                    path.lineTo(9.8f, 17.2f);
                    path.lineTo(19.2f, 7.2f);
                    c.drawPath(path, stroke);
                    break;

                case REFRESH:
                    rf.set(4.5f, 4.5f, 19.5f, 19.5f);
                    c.drawArc(rf, 25f, 295f, false, stroke);
                    path.moveTo(19.8f, 4.8f);
                    path.lineTo(19.8f, 9.6f);
                    path.lineTo(15.0f, 9.6f);
                    c.drawPath(path, stroke);
                    break;

                case FOLDER:
                    path.moveTo(3f, 7.2f);
                    path.lineTo(3f, 18.2f);
                    path.lineTo(21f, 18.2f);
                    path.lineTo(21f, 9.0f);
                    path.lineTo(12.4f, 9.0f);
                    path.lineTo(10.2f, 6.2f);
                    path.lineTo(3f, 6.2f);
                    path.close();
                    c.drawPath(path, stroke);
                    break;

                case VIDEO:
                    rf.set(3.2f, 5.2f, 20.8f, 18.8f);
                    c.drawRoundRect(rf, 2.8f, 2.8f, stroke);
                    path.moveTo(10.2f, 9.0f);
                    path.lineTo(15.6f, 12f);
                    path.lineTo(10.2f, 15.0f);
                    path.close();
                    c.drawPath(path, fill);
                    break;

                case XUNLEI:
                    // Lightning bolt
                    path.moveTo(13.4f, 3.2f);
                    path.lineTo(6.2f, 13.2f);
                    path.lineTo(11.6f, 13.2f);
                    path.lineTo(10.4f, 20.8f);
                    path.lineTo(17.8f, 10.8f);
                    path.lineTo(12.4f, 10.8f);
                    path.close();
                    c.drawPath(path, stroke);
                    break;

                case QUARK:
                    // Quark orbital ring + core
                    c.drawCircle(11.5f, 11.5f, 6.8f, stroke);
                    c.drawCircle(11.5f, 11.5f, 2.4f, fill);
                    c.drawLine(15.4f, 15.4f, 19.2f, 19.2f, stroke);
                    break;

                case STORAGE:
                    rf.set(3.2f, 7f, 20.8f, 17f);
                    c.drawRoundRect(rf, 2.6f, 2.6f, stroke);
                    c.drawLine(7f, 12f, 12.5f, 12f, stroke);
                    c.drawCircle(16.8f, 12f, 1.3f, fill);
                    break;

                case CAST:
                    path.moveTo(3.5f, 8.2f);
                    path.lineTo(3.5f, 5.5f);
                    path.lineTo(20.5f, 5.5f);
                    path.lineTo(20.5f, 18.5f);
                    path.lineTo(13.5f, 18.5f);
                    c.drawPath(path, stroke);
                    rf.set(-1.5f, 13.5f, 8.5f, 23.5f);
                    c.drawArc(rf, -90f, 90f, false, stroke);
                    rf.set(-4.5f, 10.5f, 11.5f, 26.5f);
                    c.drawArc(rf, -90f, 90f, false, stroke);
                    c.drawCircle(4.2f, 18.2f, 1.2f, fill);
                    break;

                case WIFI:
                    rf.set(2.5f, 6f, 21.5f, 25f);
                    c.drawArc(rf, -135f, 90f, false, stroke);
                    rf.set(5.8f, 9.5f, 18.2f, 22f);
                    c.drawArc(rf, -135f, 90f, false, stroke);
                    c.drawCircle(12f, 17.5f, 1.5f, fill);
                    break;

                case SETTINGS:
                    c.drawLine(4f, 7.5f, 20f, 7.5f, stroke);
                    c.drawLine(4f, 16.5f, 20f, 16.5f, stroke);
                    c.drawCircle(9.2f, 7.5f, 2.3f, fill);
                    c.drawCircle(14.8f, 16.5f, 2.3f, fill);
                    break;

                case THEME:
                    c.drawCircle(12f, 12f, 8.5f, stroke);
                    rf.set(3.5f, 3.5f, 20.5f, 20.5f);
                    c.drawArc(rf, -90f, 180f, true, fill);
                    break;

                case STREAM:
                    c.drawCircle(12f, 12f, 8.5f, stroke);
                    rf.set(7.8f, 3.5f, 16.2f, 20.5f);
                    c.drawOval(rf, stroke);
                    c.drawLine(3.8f, 12f, 20.2f, 12f, stroke);
                    break;

                case HISTORY:
                    rf.set(4f, 4f, 20f, 20f);
                    c.drawArc(rf, -60f, 310f, false, stroke);
                    path.moveTo(12f, 7.8f);
                    path.lineTo(12f, 12.2f);
                    path.lineTo(15.4f, 14.4f);
                    c.drawPath(path, stroke);
                    break;

                case BACK:
                    c.drawLine(19f, 12f, 5.5f, 12f, stroke);
                    path.moveTo(10.8f, 6.8f);
                    path.lineTo(5.2f, 12f);
                    path.lineTo(10.8f, 17.2f);
                    c.drawPath(path, stroke);
                    break;

                case TRASH:
                    c.drawLine(4.5f, 6.8f, 19.5f, 6.8f, stroke);
                    path.moveTo(9f, 6.8f);
                    path.lineTo(9f, 4.5f);
                    path.lineTo(15f, 4.5f);
                    path.lineTo(15f, 6.8f);
                    path.moveTo(6.8f, 6.8f);
                    path.lineTo(7.6f, 19.5f);
                    path.lineTo(16.4f, 19.5f);
                    path.lineTo(17.2f, 6.8f);
                    c.drawPath(path, stroke);
                    break;

                case CHEVRON_RIGHT:
                    path.moveTo(9.2f, 6.5f);
                    path.lineTo(14.8f, 12f);
                    path.lineTo(9.2f, 17.5f);
                    c.drawPath(path, stroke);
                    break;

                case DOWNLOAD:
                    c.drawLine(12f, 4.5f, 12f, 15.2f, stroke);
                    path.moveTo(7.5f, 11.2f);
                    path.lineTo(12f, 15.8f);
                    path.lineTo(16.5f, 11.2f);
                    path.moveTo(5.5f, 19.2f);
                    path.lineTo(18.5f, 19.2f);
                    c.drawPath(path, stroke);
                    break;

                case LOCK:
                    rf.set(5.5f, 11f, 18.5f, 20f);
                    c.drawRoundRect(rf, 2.2f, 2.2f, stroke);
                    rf.set(8.2f, 4.8f, 15.8f, 14f);
                    c.drawArc(rf, 180f, 180f, false, stroke);
                    break;
            }
            c.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            this.alpha = alpha;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            stroke.setColorFilter(colorFilter);
            fill.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
