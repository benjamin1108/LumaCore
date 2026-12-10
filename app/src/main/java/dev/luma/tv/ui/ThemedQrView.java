package dev.luma.tv.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import dev.luma.tv.drive.QrCode;

/**
 * Vector QR code view backed by LumaCore's ISO/IEC 18004 QrCode.encode(text),
 * styled natively for Obsidian (rounded white plate + moon emblem),
 * Monolith (warm-ivory square plate + Signal Orange corner reticles),
 * and Aurora (rounded white plate + gradient scan brackets).
 */
public final class ThemedQrView extends View {
    private LumaTheme theme;
    private boolean[][] modules;
    private int centerIconId;

    private final Paint platePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint modulePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bracketPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();

    public ThemedQrView(Context context, LumaTheme theme) {
        super(context);
        this.theme = theme;
        this.centerIconId = theme.isMonolith()
                ? LumaIcons.BRAND_MONOLITH
                : (theme.isAurora() ? LumaIcons.BRAND_AURORA : LumaIcons.BRAND_OBSIDIAN);
        bracketPaint.setStyle(Paint.Style.STROKE);
        bracketPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setTheme(LumaTheme theme) {
        this.theme = theme;
        invalidate();
    }

    public void setCenterIcon(int iconId) {
        this.centerIconId = iconId;
        invalidate();
    }

    public void setQrContent(String text) {
        if (text == null || text.isEmpty()) {
            this.modules = null;
        } else {
            try {
                this.modules = QrCode.encode(text);
            } catch (Exception e) {
                this.modules = null;
            }
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float size = Math.min(w, h);
        float ox = (w - size) * 0.5f;
        float oy = (h - size) * 0.5f;
        float bracketInset = (theme.isMonolith() || theme.isAurora()) ? size * 0.045f : 0f;

        // Outer scan brackets for Monolith & Aurora
        if (theme.isMonolith() || theme.isAurora()) {
            float sw = Math.max(2f, LumaTheme.pxf(getContext(), 3.2f));
            bracketPaint.setStrokeWidth(sw);
            if (theme.isAurora()) {
                bracketPaint.setShader(new LinearGradient(
                        ox, oy, ox + size, oy + size,
                        new int[] {0xFF5EEAD4, 0xFF818CF8, 0xFFE879F9},
                        new float[] {0f, 0.5f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                bracketPaint.setShader(null);
                bracketPaint.setColor(theme.accent);
            }
            float arm = size * 0.085f;
            float l = ox + sw, t = oy + sw, r = ox + size - sw, b = oy + size - sw;
            c.drawLine(l, t + arm, l, t, bracketPaint);
            c.drawLine(l, t, l + arm, t, bracketPaint);
            c.drawLine(r - arm, t, r, t, bracketPaint);
            c.drawLine(r, t, r, t + arm, bracketPaint);
            c.drawLine(l, b - arm, l, b, bracketPaint);
            c.drawLine(l, b, l + arm, b, bracketPaint);
            c.drawLine(r - arm, b, r, b, bracketPaint);
            c.drawLine(r, b - arm, r, b, bracketPaint);
        }

        // White / warm-ivory QR plate
        float plateLeft = ox + bracketInset;
        float plateTop = oy + bracketInset;
        float plateSize = size - bracketInset * 2f;
        float plateRad = theme.isMonolith() ? LumaTheme.pxf(getContext(), 2f) : LumaTheme.pxf(getContext(), 26f);
        platePaint.setColor(theme.isMonolith() ? 0xFFECEAE4 : 0xFFFFFFFF);
        rf.set(plateLeft, plateTop, plateLeft + plateSize, plateTop + plateSize);
        c.drawRoundRect(rf, plateRad, plateRad, platePaint);

        if (modules == null || modules.length == 0) {
            // Loading skeleton grid
            modulePaint.setColor(0x18000000);
            float pad = plateSize * 0.14f;
            rf.set(plateLeft + pad, plateTop + pad, plateLeft + plateSize - pad, plateTop + plateSize - pad);
            c.drawRoundRect(rf, plateRad * 0.5f, plateRad * 0.5f, modulePaint);
            return;
        }

        int n = modules.length;
        float quiet = 3.2f;
        float cell = plateSize / (n + quiet * 2f);
        float startX = plateLeft + quiet * cell;
        float startY = plateTop + quiet * cell;
        modulePaint.setColor(theme.isMonolith() ? 0xFF0D0D0D : 0xFF0B0D18);

        // Clear small center badge zone (safe within ECC Level M 15% recovery budget!)
        float centerMid = n * 0.5f;
        float badgeHalf = Math.max(2.2f, n * 0.095f);

        float dotRound = theme.isMonolith() ? 0f : cell * 0.22f;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!modules[y][x]) continue;
                if (Math.abs(x + 0.5f - centerMid) < badgeHalf
                        && Math.abs(y + 0.5f - centerMid) < badgeHalf) {
                    continue;
                }
                float lx = startX + x * cell;
                float ty = startY + y * cell;
                rf.set(lx, ty, lx + cell + 0.35f, ty + cell + 0.35f);
                if (dotRound > 0.2f) {
                    c.drawRoundRect(rf, dotRound, dotRound, modulePaint);
                } else {
                    c.drawRect(rf, modulePaint);
                }
            }
        }

        // Center emblem badge
        float badgePx = badgeHalf * 2f * cell * 0.88f;
        float bx = plateLeft + (plateSize - badgePx) * 0.5f;
        float by = plateTop + (plateSize - badgePx) * 0.5f;
        rf.set(bx, by, bx + badgePx, by + badgePx);
        platePaint.setColor(theme.isAurora() ? 0xFF6366F1 : (theme.isMonolith() ? 0xFF0D0D0D : 0xFF0A0A0E));
        float br = theme.isMonolith() ? 0f : badgePx * 0.26f;
        c.drawRoundRect(rf, br, br, platePaint);

        int iconPad = Math.round(badgePx * 0.20f);
        LumaIcons.IconDrawable emblem = LumaIcons.get(centerIconId, 0xFFFFFFFF);
        emblem.setBounds(
                Math.round(bx) + iconPad,
                Math.round(by) + iconPad,
                Math.round(bx + badgePx) - iconPad,
                Math.round(by + badgePx) - iconPad);
        emblem.draw(c);
    }
}
