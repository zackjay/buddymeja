package com.msims.buddymeja;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

/**
 * Watak "Buddy" (reka bentuk asal): makhluk mochi berwarna-warni dengan antena,
 * mata berkilau dan pipi merah jambu. Warna, gerak dan kesan sekeliling berubah
 * ikut keadaan Claude.
 */
public class FaceView extends View {

    public enum Mood { OFFLINE, IDLE, BUSY, ATTENTION, HAPPY }

    // Palet ikut susunan Mood: {atas badan, bawah badan, cahaya latar, mentol antena, pipi}
    private static final int[][] PALETTE = {
            {0xFFD9D3F2, 0xFFA99FD6, 0xFF7C6FC4, 0xFFC9C0F0, 0xFFF0A8CC}, // OFFLINE: lilac tidur
            {0xFF9BDCFF, 0xFFA78BFA, 0xFF5EA8FF, 0xFFFFD166, 0xFFFF8FB1}, // IDLE: biru langit → ungu
            {0xFFFFD08A, 0xFFFF7EB3, 0xFFFF9F43, 0xFF5EF2D0, 0xFFFF6B8B}, // BUSY: pic → merah jambu
            {0xFFFFF59A, 0xFFFFA62B, 0xFFFFD60A, 0xFFFF4D6D, 0xFFFF7A9A}, // ATTENTION: kuning cerah
            {0xFFA8F7CF, 0xFF2EC4B6, 0xFF4ADE80, 0xFFFF8FD8, 0xFFFF7FA7}, // HAPPY: pudina → teal
    };
    private static final int INK = 0xFF2B2140;
    private static final int TONGUE = 0xFFFF7A9A;
    private static final int[] RAINBOW = {0xFFFF8FB1, 0xFFFFD166, 0xFF7CF5D9, 0xFF8FB8FF, 0xFFC39BFF, 0xFFFF9F6B};
    private static final int[] HEARTS = {0xFFFF5C8A, 0xFFFFB703, 0xFFFF8FD8, 0xFF7C5CFF, 0xFFFF6B6B, 0xFF00C2A8};

    private Mood mood = Mood.OFFLINE;
    private boolean lowPower;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Path path = new Path();
    private final Path heart = new Path();
    private final Path star = new Path();

    // Shader dicache; dibina semula bila mood atau saiz berubah
    private Mood shaderMood;
    private float shaderSize, shaderW, shaderH;

    public FaceView(Context c) {
        super(c);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);

        heart.moveTo(0, 0.3f);
        heart.cubicTo(-0.5f, -0.05f, -0.35f, -0.55f, 0, -0.25f);
        heart.cubicTo(0.35f, -0.55f, 0.5f, -0.05f, 0, 0.3f);
        heart.close();

        star.moveTo(0, -1);
        star.quadTo(0.15f, -0.15f, 1, 0);
        star.quadTo(0.15f, 0.15f, 0, 1);
        star.quadTo(-0.15f, 0.15f, -1, 0);
        star.quadTo(-0.15f, -0.15f, 0, -1);
        star.close();
    }

    public void setMood(Mood m) {
        if (m != mood) {
            mood = m;
            invalidate();
        }
    }

    /** Kurangkan kadar animasi semasa skrin dimalapkan. */
    public void setLowPower(boolean v) {
        lowPower = v;
    }

    // ------------------------------------------------------------------ bantuan

    private static int withAlpha(int color, float a) {
        int alpha = Math.max(0, Math.min(255, Math.round(a * 255)));
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private static int darker(int color, float f) {
        return Color.argb(255, (int) (Color.red(color) * f), (int) (Color.green(color) * f),
                (int) (Color.blue(color) * f));
    }

    private static float frac(float x) {
        return x - (float) Math.floor(x);
    }

    private static float sin(double x) {
        return (float) Math.sin(x);
    }

    private void oval(Canvas c, float cx, float cy, float rx, float ry, Paint p) {
        r.set(cx - rx, cy - ry, cx + rx, cy + ry);
        c.drawOval(r, p);
    }

    /** Lengkok seperti ctx.arc kanvas HTML (sudut dalam radian). */
    private void arc(Canvas c, float cx, float cy, float rad, double a0, double a1) {
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(r, (float) Math.toDegrees(a0), (float) Math.toDegrees(a1 - a0), false, stroke);
    }

    private void drawShape(Canvas c, Path shape, float x, float y, float scale, int color) {
        c.save();
        c.translate(x, y);
        c.scale(scale, scale);
        fill.setColor(color);
        c.drawPath(shape, fill);
        c.restore();
    }

    private void ensureShaders(int[] pal, float size, float w, float h, float cx, float glowY) {
        if (shaderMood == mood && shaderSize == size && shaderW == w && shaderH == h) return;
        shaderMood = mood;
        shaderSize = size;
        shaderW = w;
        shaderH = h;
        bodyPaint.setShader(new LinearGradient(0, -size / 2, 0, size / 2, pal[0], pal[1],
                Shader.TileMode.CLAMP));
        glowPaint.setShader(new RadialGradient(cx, glowY, size * 1.05f,
                new int[]{withAlpha(pal[2], 0.38f), withAlpha(pal[2], 0f)}, null,
                Shader.TileMode.CLAMP));
    }

    // ------------------------------------------------------------------ lukisan

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float t = (SystemClock.uptimeMillis() % 3_600_000L) / 1000f;
        int[] pal = PALETTE[mood.ordinal()];

        float size = Math.min(W, H) * 0.56f;
        float cx = W / 2f, baseY = H / 2f + size * 0.14f;
        float glowY = baseY - size * 0.1f;
        ensureShaders(pal, size, W, H, cx, glowY);

        // Cahaya latar + titik warna-warni
        c.drawRect(0, 0, W, H, glowPaint);
        for (int i = 0; i < 7; i++) {
            double ang = i * 0.9 + t * 0.08 * (i % 2 == 1 ? 1 : -1);
            float rr = size * (0.85f + 0.12f * (i % 3));
            float bx = cx + (float) Math.cos(ang) * rr;
            float by = glowY + (float) Math.sin(ang) * rr * 0.7f;
            fill.setColor(withAlpha(RAINBOW[i % 6], 0.45f + 0.25f * sin(t * 1.3 + i)));
            c.drawCircle(bx, by, size * (0.016f + 0.01f * (i % 3)), fill);
        }

        // Lompatan, condong dan picit-regang
        float bounce = 0, amp = 0, tilt = 0, squash = 0;
        switch (mood) {
            case IDLE:
                squash = sin(t * 2.4) * 0.025f;
                break;
            case BUSY:
                amp = size * 0.05f;
                bounce = Math.abs(sin(t * 5)) * amp;
                tilt = sin(t * 2.5) * 4;
                break;
            case ATTENTION:
                amp = size * 0.07f;
                bounce = Math.abs(sin(t * 7)) * amp;
                tilt = sin(t * 14) * 4;
                break;
            case HAPPY:
                amp = size * 0.13f;
                bounce = Math.abs(sin(t * 4.5)) * amp;
                break;
            default: // OFFLINE: bernafas perlahan
                squash = sin(t * 1.2) * 0.03f;
        }
        if (amp > 0) squash = (1 - bounce / amp) * 0.07f - 0.02f;
        float sx = 1 + squash, sy = 1 - squash;

        // Bayang
        fill.setColor(0x47000000);
        oval(c, cx, baseY + size * 0.56f, size * 0.42f * (1 - 0.35f * bounce / size), size * 0.06f, fill);

        float s = size;
        float pulse = 0.5f + 0.5f * sin(t * (mood == Mood.ATTENTION ? 10 : 3));

        c.save();
        c.translate(cx, baseY + s * 0.5f - bounce);
        c.rotate(tilt);
        c.scale(sx, sy);
        c.translate(0, -s * 0.5f);

        // Antena
        float sway = sin(t * (mood == Mood.OFFLINE ? 0.8 : 2.2)) * s * 0.05f;
        float bulbX = sway + s * 0.05f, bulbY = -s * 0.7f, bulbR = s * 0.06f;
        stroke.setColor(darker(pal[1], 0.75f));
        stroke.setStrokeWidth(s * 0.03f);
        path.reset();
        path.moveTo(0, -s * 0.46f);
        path.quadTo(s * 0.02f, -s * 0.6f, bulbX, bulbY);
        c.drawPath(path, stroke);
        fill.setColor(withAlpha(pal[3], 0.25f + 0.25f * pulse));
        c.drawCircle(bulbX, bulbY, bulbR * 2, fill);
        fill.setColor(pal[3]);
        c.drawCircle(bulbX, bulbY, bulbR, fill);
        fill.setColor(0xB3FFFFFF);
        c.drawCircle(bulbX - s * 0.02f, bulbY - s * 0.02f, bulbR * 0.35f, fill);

        // Kaki
        fill.setColor(darker(pal[1], 0.8f));
        oval(c, -s * 0.2f, s * 0.47f, s * 0.11f, s * 0.065f, fill);
        oval(c, s * 0.2f, s * 0.47f, s * 0.11f, s * 0.065f, fill);

        // Tangan kecil (tangan kanan melambai bila gembira / perlu perhatian)
        float wave = (mood == Mood.HAPPY || mood == Mood.ATTENTION) ? sin(t * 10) * 0.5f : 0.15f * sin(t * 2);
        fill.setColor(darker(pal[1], 0.92f));
        for (int d = -1; d <= 1; d += 2) {
            c.save();
            c.translate(d * s * 0.49f, s * 0.12f);
            c.rotate((float) Math.toDegrees(d * (0.5f + (d > 0 ? wave : 0.1f))));
            oval(c, 0, 0, s * 0.07f, s * 0.11f, fill);
            c.restore();
        }

        // Badan + kilat
        r.set(-s / 2, -s / 2, s / 2, s / 2);
        c.drawRoundRect(r, s * 0.46f, s * 0.46f, bodyPaint);
        c.save();
        c.translate(-s * 0.24f, -s * 0.3f);
        c.rotate((float) Math.toDegrees(-0.5));
        fill.setColor(0x8CFFFFFF);
        oval(c, 0, 0, s * 0.12f, s * 0.055f, fill);
        c.restore();
        fill.setColor(0x99FFFFFF);
        c.drawCircle(-s * 0.1f, -s * 0.36f, s * 0.02f, fill);

        // Pipi
        fill.setColor(withAlpha(pal[4], 0.65f));
        oval(c, -s * 0.3f, s * 0.07f, s * 0.075f, s * 0.045f, fill);
        oval(c, s * 0.3f, s * 0.07f, s * 0.075f, s * 0.045f, fill);

        // Mata
        float big = mood == Mood.ATTENTION ? 1.15f : 1f;
        float ew = s * 0.105f * big, eh = s * 0.14f * big;
        boolean blink = (t % 3.8f) < 0.14f && (mood == Mood.IDLE || mood == Mood.BUSY);
        float look = 0;
        if (mood == Mood.BUSY) look = sin(t * 1.7) * ew * 0.35f;
        if (mood == Mood.IDLE) look = sin(t * 0.6) * ew * 0.15f;
        stroke.setColor(INK);
        stroke.setStrokeWidth(s * 0.035f);
        for (int d = -1; d <= 1; d += 2) {
            float ex = d * s * 0.17f + look, ey = -s * 0.05f;
            if (mood == Mood.OFFLINE) {
                arc(c, ex, ey - eh * 0.1f, ew * 0.75f, 0.15 * Math.PI, 0.85 * Math.PI);
            } else if (mood == Mood.HAPPY) {
                arc(c, ex, ey + eh * 0.35f, ew * 0.8f, 1.15 * Math.PI, 1.85 * Math.PI);
            } else if (blink) {
                c.drawLine(ex - ew * 0.7f, ey, ex + ew * 0.7f, ey, stroke);
            } else {
                fill.setColor(INK);
                oval(c, ex, ey, ew, eh, fill);
                fill.setColor(Color.WHITE);
                c.drawCircle(ex - ew * 0.3f, ey - eh * 0.35f, ew * 0.38f, fill);
                c.drawCircle(ex + ew * 0.3f, ey + eh * 0.3f, ew * 0.16f, fill);
                if (mood == Mood.ATTENTION) {
                    drawShape(c, star, ex + ew * 0.35f, ey - eh * 0.1f, ew * 0.22f * (0.7f + 0.3f * pulse), Color.WHITE);
                }
            }
        }

        // Mulut
        float my = s * 0.13f;
        stroke.setStrokeWidth(s * 0.028f);
        switch (mood) {
            case IDLE: // mulut "w"
                arc(c, -s * 0.035f, my, s * 0.035f, 0.1 * Math.PI, 0.9 * Math.PI);
                arc(c, s * 0.035f, my, s * 0.035f, 0.1 * Math.PI, 0.9 * Math.PI);
                break;
            case BUSY: // berkerut sedikit
                path.reset();
                path.moveTo(-s * 0.06f, my + s * 0.01f);
                path.quadTo(-s * 0.03f, my - s * 0.02f, 0, my + s * 0.01f);
                path.quadTo(s * 0.03f, my + s * 0.04f, s * 0.06f, my + s * 0.01f);
                c.drawPath(path, stroke);
                break;
            case ATTENTION: // "o" terkejut
                fill.setColor(INK);
                oval(c, 0, my + s * 0.02f, s * 0.045f, s * 0.055f, fill);
                fill.setColor(TONGUE);
                oval(c, 0, my + s * 0.05f, s * 0.028f, s * 0.018f, fill);
                break;
            case HAPPY: // senyum lebar dengan lidah
                path.reset();
                path.moveTo(-s * 0.1f, my - s * 0.01f);
                path.quadTo(0, my - s * 0.03f, s * 0.1f, my - s * 0.01f);
                path.quadTo(s * 0.09f, my + s * 0.12f, 0, my + s * 0.12f);
                path.quadTo(-s * 0.09f, my + s * 0.12f, -s * 0.1f, my - s * 0.01f);
                path.close();
                fill.setColor(INK);
                c.drawPath(path, fill);
                fill.setColor(TONGUE);
                oval(c, 0, my + s * 0.085f, s * 0.05f, s * 0.03f, fill);
                break;
            default: // tidur: mulut kecil berdengkur
                c.drawCircle(s * 0.02f, my + s * 0.02f, s * 0.025f, stroke);
        }
        c.restore();

        // Kesan di sekeliling watak
        float top = baseY - bounce - size * 0.5f;
        switch (mood) {
            case OFFLINE:
                for (int i = 0; i < 3; i++) {
                    float p = frac(t * 0.25f + i / 3f);
                    textPaint.setColor(withAlpha(0xFFD9D3F2, (1 - p) * 0.9f));
                    textPaint.setTextSize(size * (0.08f + 0.08f * p));
                    c.drawText("Z", cx + size * 0.35f + p * size * 0.3f, top - size * 0.05f - p * size * 0.35f, textPaint);
                }
                break;
            case BUSY: {
                float bx = cx + size * 0.42f, by = top - size * 0.02f;
                fill.setColor(0xEBFFFFFF);
                r.set(bx - size * 0.02f, by - size * 0.2f, bx + size * 0.32f, by - size * 0.04f);
                c.drawRoundRect(r, size * 0.08f, size * 0.08f, fill);
                c.drawCircle(bx - size * 0.02f, by, size * 0.025f, fill);
                c.drawCircle(bx - size * 0.07f, by + size * 0.05f, size * 0.014f, fill);
                int on = (int) Math.floor(t * 3) % 3;
                for (int i = 0; i < 3; i++) {
                    fill.setColor(on == i ? RAINBOW[i + 1] : 0xFFC8C3DA);
                    c.drawCircle(bx + size * (0.07f + 0.1f * i), by - size * 0.12f,
                            size * (on == i ? 0.032f : 0.024f), fill);
                }
                break;
            }
            case ATTENTION: {
                float pop = 1 + 0.08f * sin(t * 10);
                c.save();
                c.translate(cx + size * 0.5f, top - size * 0.02f);
                c.scale(pop, pop);
                fill.setColor(Color.WHITE);
                r.set(-size * 0.1f, -size * 0.26f, size * 0.1f, -size * 0.02f);
                c.drawRoundRect(r, size * 0.07f, size * 0.07f, fill);
                path.reset();
                path.moveTo(-size * 0.06f, -size * 0.04f);
                path.lineTo(-size * 0.13f, size * 0.04f);
                path.lineTo(0, -size * 0.04f);
                path.close();
                c.drawPath(path, fill);
                textPaint.setColor(0xFFFF4D6D);
                textPaint.setTextSize(size * 0.2f);
                c.drawText("!", 0, -size * 0.07f, textPaint);
                c.restore();
                break;
            }
            default:
                break;
        }

        // Bintang berkelip (sedia / gembira)
        if (mood == Mood.IDLE || mood == Mood.HAPPY) {
            float[][] pts = {{-0.62f, -0.25f}, {0.6f, -0.4f}, {0.66f, 0.2f}, {-0.55f, 0.35f}};
            for (int i = 0; i < pts.length; i++) {
                float a = 0.5f + 0.5f * sin(t * 2 + i * 1.7);
                drawShape(c, star, cx + pts[i][0] * size, glowY + pts[i][1] * size,
                        size * 0.035f * (0.6f + 0.6f * a), withAlpha(RAINBOW[i], 0.5f + 0.5f * a));
            }
        }

        // Hati terapung (gembira)
        if (mood == Mood.HAPPY) {
            for (int i = 0; i < 6; i++) {
                float p = frac(t * 0.35f + i / 6f);
                float hx = cx + sin(i * 2.1 + p * 5) * size * 0.15f
                        + (i % 2 == 1 ? 1 : -1) * size * (0.35f + 0.1f * (i % 3));
                float hy = baseY - size * 0.2f - p * size * 0.9f;
                drawShape(c, heart, hx, hy, size * (0.09f + 0.04f * (i % 2)),
                        withAlpha(HEARTS[i], Math.min(1f, (1 - p) * 1.5f)));
            }
        }

        postInvalidateDelayed((lowPower || mood == Mood.OFFLINE) ? (lowPower ? 250 : 50) : 33);
    }
}
