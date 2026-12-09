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
 * Watak "Jarvis" (reka bentuk asal): robot kecil yang comel dengan kepala besar,
 * skrin muka bermata LED, antena bercahaya, cakera telinga, panel dada berlampu,
 * tangan dan kaki kecil. Warna, ekspresi LED dan gerak berubah ikut keadaan Claude.
 */
public class FaceView extends View {

    public enum Mood { OFFLINE, IDLE, BUSY, ATTENTION, HAPPY, LISTEN, THINK, TALK }

    // Palet ikut susunan Mood: {cangkerang atas, cangkerang bawah, cahaya latar, LED mata, pipi}
    private static final int[][] PALETTE = {
            {0xFFD9D3F2, 0xFFA99FD6, 0xFF7C6FC4, 0xFFB8B0E8, 0xFFF0A8CC}, // OFFLINE: lilac, tidur
            {0xFF9BDCFF, 0xFFA78BFA, 0xFF5EA8FF, 0xFF5EF2FF, 0xFFFF8FB1}, // IDLE: biru → ungu, LED sian
            {0xFFFFD08A, 0xFFFF7EB3, 0xFFFF9F43, 0xFFFFE45E, 0xFFFF6B8B}, // BUSY: pic → merah jambu, LED kuning
            {0xFFFFF59A, 0xFFFFA62B, 0xFFFFD60A, 0xFFFFF27A, 0xFFFF7A9A}, // ATTENTION: kuning cerah
            {0xFFA8F7CF, 0xFF2EC4B6, 0xFF4ADE80, 0xFF7CFFB2, 0xFFFF7FA7}, // HAPPY: pudina → teal, LED hijau
            {0xFFB5F0FF, 0xFF4FB3FF, 0xFF38BDF8, 0xFF9BFBFF, 0xFFFF8FB1}, // LISTEN: akua, telinga menyala
            {0xFFE6CCFF, 0xFF9F7AEA, 0xFFA78BFA, 0xFFFFE45E, 0xFFFF8FB1}, // THINK: ungu, LED kuning
            {0xFFFFC2E2, 0xFFB794F6, 0xFFF472B6, 0xFF5EF2FF, 0xFFFF7FA7}, // TALK: merah jambu → lavender
    };
    private static final int ALERT = 0xFFFF4D6D;
    private static final int SCREEN_TOP = 0xFF2A2540;
    private static final int SCREEN_BOTTOM = 0xFF14111F;
    private static final int[] RAINBOW = {0xFFFF8FB1, 0xFFFFD166, 0xFF7CF5D9, 0xFF8FB8FF, 0xFFC39BFF, 0xFFFF9F6B};
    private static final int[] HEARTS = {0xFFFF5C8A, 0xFFFFB703, 0xFFFF8FD8, 0xFF7C5CFF, 0xFFFF6B6B, 0xFF00C2A8};
    private static final float[][] SCREWS = {{-0.41f, 0.1f}, {0.41f, 0.1f}, {-0.41f, 0.9f}, {0.41f, 0.9f}};
    private static final float[][] SPARKLES = {{-0.7f, -0.25f}, {0.68f, -0.45f}, {0.7f, 0.25f}, {-0.62f, 0.4f}};

    private Mood mood = Mood.OFFLINE;
    private boolean lowPower;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ledFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ledStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint headPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint screenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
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
        for (Paint p : new Paint[]{stroke, ledStroke}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }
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

    private void rr(Canvas c, float x, float y, float w, float h, float rad, Paint p) {
        r.set(x, y, x + w, y + h);
        c.drawRoundRect(r, rad, rad, p);
    }

    /** Lengkok seperti ctx.arc kanvas HTML (sudut dalam radian, ikut jam). */
    private void arc(Canvas c, float cx, float cy, float rad, double a0, double a1, Paint p) {
        r.set(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawArc(r, (float) Math.toDegrees(a0), (float) Math.toDegrees(a1 - a0), false, p);
    }

    private void drawShape(Canvas c, Path shape, float x, float y, float scale, int color) {
        c.save();
        c.translate(x, y);
        c.scale(scale, scale);
        fill.setColor(color);
        c.drawPath(shape, fill);
        c.restore();
    }

    private void glowDot(Canvas c, float x, float y, float rad, int color, float glowAlpha) {
        if (glowAlpha > 0) {
            fill.setColor(withAlpha(color, glowAlpha));
            c.drawCircle(x, y, rad * 2, fill);
        }
        fill.setColor(color);
        c.drawCircle(x, y, rad, fill);
    }

    private void ensureShaders(int[] pal, float s, float w, float h, float cx, float glowY) {
        if (shaderMood == mood && shaderSize == s && shaderW == w && shaderH == h) return;
        shaderMood = mood;
        shaderSize = s;
        shaderW = w;
        shaderH = h;
        // Koordinat tempatan: asalan di tapak kaki robot
        bodyPaint.setShader(new LinearGradient(0, -s * 0.48f, 0, -s * 0.08f, pal[0], pal[1], Shader.TileMode.CLAMP));
        headPaint.setShader(new LinearGradient(0, -s * 1.15f, 0, -s * 0.53f, pal[0], pal[1], Shader.TileMode.CLAMP));
        float vy = -s * 1.15f + s * 0.62f * 0.17f, vh = s * 0.62f * 0.66f;
        screenPaint.setShader(new LinearGradient(0, vy, 0, vy + vh, SCREEN_TOP, SCREEN_BOTTOM, Shader.TileMode.CLAMP));
        glowPaint.setShader(new RadialGradient(cx, glowY, s * 1.1f,
                new int[]{withAlpha(pal[2], 0.38f), withAlpha(pal[2], 0f)}, null, Shader.TileMode.CLAMP));
    }

    // ------------------------------------------------------------------ lukisan

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float t = (SystemClock.uptimeMillis() % 3_600_000L) / 1000f;
        int[] pal = PALETTE[mood.ordinal()];

        float s = Math.min(W * 0.52f, H * 0.5f);
        float cx = W / 2f, baseY = H / 2f + s * 0.74f;   // baseY = tapak kaki robot
        float glowY = baseY - s * 0.7f;
        ensureShaders(pal, s, W, H, cx, glowY);

        // Cahaya latar + titik warna-warni
        c.drawRect(0, 0, W, H, glowPaint);
        for (int i = 0; i < 7; i++) {
            double ang = i * 0.9 + t * 0.08 * (i % 2 == 1 ? 1 : -1);
            float rad = s * (0.9f + 0.12f * (i % 3));
            fill.setColor(withAlpha(RAINBOW[i % 6], 0.45f + 0.25f * sin(t * 1.3 + i)));
            c.drawCircle(cx + (float) Math.cos(ang) * rad, glowY + (float) Math.sin(ang) * rad * 0.75f,
                    s * (0.016f + 0.01f * (i % 3)), fill);
        }

        // Gerak: terapung / lompat / goyang / picit-regang
        float bounce = 0, amp = 0, tilt = 0, squash = 0;
        switch (mood) {
            case IDLE:
                bounce = (0.5f + 0.5f * sin(t * 2)) * s * 0.03f;
                break;
            case BUSY:
                amp = s * 0.04f;
                bounce = Math.abs(sin(t * 6)) * amp;
                tilt = sin(t * 3) * 3;
                break;
            case ATTENTION:
                amp = s * 0.07f;
                bounce = Math.abs(sin(t * 7)) * amp;
                tilt = sin(t * 14) * 4;
                break;
            case HAPPY:
                amp = s * 0.13f;
                bounce = Math.abs(sin(t * 4.5)) * amp;
                break;
            case LISTEN: // condong mendengar
                bounce = (0.5f + 0.5f * sin(t * 3)) * s * 0.02f;
                tilt = 6 + sin(t * 2) * 1.5f;
                break;
            case THINK: // bergoyang perlahan sambil berfikir
                bounce = (0.5f + 0.5f * sin(t * 1.5)) * s * 0.02f;
                tilt = sin(t * 1.6) * 4;
                break;
            case TALK: // terangguk kecil bila bercakap
                bounce = Math.abs(sin(t * 9)) * s * 0.015f;
                break;
            default: // OFFLINE: bernafas perlahan
                squash = sin(t * 1.2) * 0.02f;
        }
        if (amp > 0) squash = (1 - bounce / amp) * 0.05f - 0.015f;

        // Bayang
        fill.setColor(0x47000000);
        oval(c, cx, baseY + s * 0.03f, s * 0.36f * (1 - 0.4f * bounce / s), s * 0.05f, fill);

        float pulse = 0.5f + 0.5f * sin(t * (mood == Mood.ATTENTION ? 10 : 3));
        int shellDark = darker(pal[1], 0.78f);
        int led = pal[3];
        boolean offline = mood == Mood.OFFLINE;

        c.save();
        c.translate(cx, baseY - bounce);
        c.rotate(tilt);
        c.scale(1 + squash, 1 - squash);

        // Kaki
        fill.setColor(shellDark);
        rr(c, -s * 0.26f, -s * 0.09f, s * 0.2f, s * 0.1f, s * 0.05f, fill);
        rr(c, s * 0.06f, -s * 0.09f, s * 0.2f, s * 0.1f, s * 0.05f, fill);

        // Tangan (kanan melambai bila gembira / perlu perhatian)
        boolean waving = mood == Mood.HAPPY || mood == Mood.ATTENTION;
        for (int d = -1; d <= 1; d += 2) {
            c.save();
            c.translate(d * s * 0.29f, -s * 0.4f);
            float ang = (d > 0 && waving) ? 2.4f + 0.45f * sin(t * 10) : 0.55f + 0.08f * sin(t * 2 + d);
            c.rotate((float) Math.toDegrees(-d * ang));
            fill.setColor(darker(pal[1], 0.9f));
            rr(c, -s * 0.045f, 0, s * 0.09f, s * 0.2f, s * 0.045f, fill);
            fill.setColor(pal[0]);
            c.drawCircle(0, s * 0.21f, s * 0.055f, fill);
            c.restore();
        }

        // Badan + panel dada berlampu
        rr(c, -s * 0.3f, -s * 0.48f, s * 0.6f, s * 0.4f, s * 0.14f, bodyPaint);
        fill.setColor(SCREEN_BOTTOM);
        rr(c, -s * 0.17f, -s * 0.38f, s * 0.34f, s * 0.15f, s * 0.05f, fill);
        for (int i = 0; i < 3; i++) {
            boolean on;
            if (mood == Mood.BUSY) on = (int) Math.floor(t * 6) % 3 == i;
            else if (mood == Mood.ATTENTION) on = pulse > 0.5f;
            else if (offline) on = false;
            else if (mood == Mood.LISTEN) on = 0.5f + 0.5f * sin(t * 9 + i * 1.1) > 0.3f;
            else if (mood == Mood.THINK) on = (int) Math.floor(t * 3) % 3 == i;
            else if (mood == Mood.TALK) on = sin(t * 12 + i * 1.3) > -0.2f;
            else on = 0.5f + 0.5f * sin(t * 2 + i * 2) > 0.4f;
            int col = mood == Mood.ATTENTION ? ALERT : RAINBOW[i + (mood == Mood.HAPPY ? 3 : 0)];
            float lx = -s * 0.1f + i * s * 0.1f, ly = -s * 0.305f;
            if (on) {
                fill.setColor(withAlpha(col, 0.35f));
                c.drawCircle(lx, ly, s * 0.04f, fill);
            }
            fill.setColor(on ? col : withAlpha(col, 0.25f));
            c.drawCircle(lx, ly, s * 0.022f, fill);
        }

        // Leher
        fill.setColor(shellDark);
        rr(c, -s * 0.08f, -s * 0.53f, s * 0.16f, s * 0.07f, s * 0.02f, fill);

        // Kepala: bawah di hy, atas di top
        float hy = -s * 0.53f, hh = s * 0.62f, hw = s * 0.86f, top = hy - hh;

        // Cakera telinga dengan lampu kecil
        for (int d = -1; d <= 1; d += 2) {
            float ex = d * hw * 0.52f, ey = hy - hh * 0.5f;
            fill.setColor(shellDark);
            rr(c, d > 0 ? ex - s * 0.04f : ex - s * 0.06f, ey - s * 0.12f, s * 0.1f, s * 0.24f, s * 0.04f, fill);
            if (mood == Mood.LISTEN) {
                glowDot(c, ex + d * s * 0.015f, ey, s * 0.035f, led, 0.35f + 0.35f * pulse);
            } else {
                fill.setColor(withAlpha(led, offline ? 0.3f : 0.6f + 0.4f * pulse));
                c.drawCircle(ex + d * s * 0.015f, ey, s * 0.03f, fill);
            }
        }

        // Antena
        float sway = sin(t * (offline ? 0.8 : 2.2)) * s * 0.04f;
        stroke.setColor(shellDark);
        stroke.setStrokeWidth(s * 0.025f);
        c.drawLine(0, top, sway, top - s * 0.17f, stroke);
        fill.setColor(shellDark);
        rr(c, -s * 0.06f, top - s * 0.03f, s * 0.12f, s * 0.05f, s * 0.025f, fill);
        int bulb = mood == Mood.ATTENTION ? ALERT : (offline ? 0xFF9C94C9 : led);
        glowDot(c, sway, top - s * 0.19f, s * 0.045f, bulb, offline ? 0.15f : 0.25f + 0.3f * pulse);
        fill.setColor(0xB3FFFFFF);
        c.drawCircle(sway - s * 0.015f, top - s * 0.205f, s * 0.015f, fill);

        // Tempurung kepala, kilat dan skru
        rr(c, -hw / 2, top, hw, hh, s * 0.2f, headPaint);
        c.save();
        c.translate(-hw * 0.3f, top + hh * 0.1f);
        c.rotate((float) Math.toDegrees(-0.35));
        fill.setColor(0x80FFFFFF);
        oval(c, 0, 0, s * 0.1f, s * 0.03f, fill);
        c.restore();
        fill.setColor(0x8CFFFFFF);
        for (float[] sc : SCREWS) c.drawCircle(sc[0] * hw, top + sc[1] * hh, s * 0.012f, fill);

        // Skrin muka
        float vw = hw * 0.76f, vh = hh * 0.66f, vx = -vw / 2, vy = top + hh * 0.17f;
        rr(c, vx, vy, vw, vh, s * 0.13f, screenPaint);
        stroke.setColor(0x1FFFFFFF);
        stroke.setStrokeWidth(s * 0.012f);
        rr(c, vx + s * 0.02f, vy + s * 0.02f, vw - s * 0.04f, vh - s * 0.04f, s * 0.11f, stroke);
        float vcy = vy + vh * 0.5f;

        // Pipi LED
        fill.setColor(withAlpha(pal[4], offline ? 0.35f : 0.75f));
        rr(c, -vw * 0.36f - s * 0.04f, vcy + vh * 0.14f, s * 0.08f, s * 0.035f, s * 0.018f, fill);
        rr(c, vw * 0.36f - s * 0.04f, vcy + vh * 0.14f, s * 0.08f, s * 0.035f, s * 0.018f, fill);

        // Mata LED bercahaya
        int ledColor = offline ? withAlpha(led, 0.45f) : led;
        float glow = s * 0.06f;
        ledFill.setColor(ledColor);
        ledFill.setShadowLayer(glow, 0, 0, led);
        ledStroke.setColor(ledColor);
        ledStroke.setShadowLayer(glow, 0, 0, led);

        float big = mood == Mood.ATTENTION ? 1.2f : (mood == Mood.LISTEN ? 1.1f : 1f);
        float ew = s * 0.085f * big, eh = s * 0.13f * big;
        boolean blink = (t % 3.8f) < 0.14f && (mood == Mood.IDLE || mood == Mood.BUSY || mood == Mood.TALK);
        float look = 0, lookY = 0;
        if (mood == Mood.BUSY) look = sin(t * 2) * vw * 0.08f;
        if (mood == Mood.IDLE) look = sin(t * 0.6) * vw * 0.03f;
        if (mood == Mood.THINK) {
            look = vw * 0.07f;
            lookY = -vh * 0.07f; // pandang ke atas-kanan
        }
        for (int d = -1; d <= 1; d += 2) {
            float ex = d * vw * 0.22f + look, ey = vcy - vh * 0.08f + lookY;
            if (offline) {
                ledStroke.setStrokeWidth(s * 0.03f);
                arc(c, ex, ey - eh * 0.2f, ew * 0.7f, 0.2 * Math.PI, 0.8 * Math.PI, ledStroke);
            } else if (mood == Mood.HAPPY) {
                ledStroke.setStrokeWidth(s * 0.04f);
                arc(c, ex, ey + eh * 0.35f, ew * 0.85f, 1.15 * Math.PI, 1.85 * Math.PI, ledStroke);
            } else if (blink) {
                ledStroke.setStrokeWidth(s * 0.035f);
                c.drawLine(ex - ew * 0.7f, ey, ex + ew * 0.7f, ey, ledStroke);
            } else if (mood == Mood.BUSY || mood == Mood.THINK) {
                rr(c, ex - ew, ey - eh * 0.35f, ew * 2, eh * 0.7f, eh * 0.35f, ledFill);
            } else {
                rr(c, ex - ew, ey - eh, ew * 2, eh * 2, ew, ledFill);
            }
            if (!blink && (mood == Mood.IDLE || mood == Mood.ATTENTION || mood == Mood.LISTEN || mood == Mood.TALK)) {
                fill.setColor(0xD9FFFFFF);
                c.drawCircle(ex - ew * 0.35f, ey - eh * 0.45f, ew * 0.3f, fill);
                if (mood == Mood.ATTENTION) {
                    drawShape(c, star, ex + ew * 0.3f, ey + eh * 0.35f, ew * 0.28f * (0.7f + 0.3f * pulse), 0xD9FFFFFF);
                }
            }
        }

        // Mulut LED
        float my = vcy + vh * 0.24f;
        ledStroke.setStrokeWidth(s * 0.025f);
        switch (mood) {
            case IDLE:
                arc(c, 0, my - s * 0.03f, s * 0.045f, 0.2 * Math.PI, 0.8 * Math.PI, ledStroke);
                break;
            case BUSY:
                path.reset();
                for (int i = 0; i <= 8; i++) {
                    float x = -s * 0.06f + i * s * 0.015f, y = my + sin(t * 8 + i) * s * 0.008f;
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                c.drawPath(path, ledStroke);
                break;
            case ATTENTION:
            case LISTEN:
                oval(c, 0, my, s * 0.025f, s * 0.03f, ledStroke);
                break;
            case THINK:
                c.drawLine(-s * 0.01f, my + s * 0.012f, s * 0.05f, my - s * 0.008f, ledStroke);
                break;
            case TALK: {
                float open = 0.15f + 0.85f * Math.abs(sin(t * 13) * sin(t * 7.3));
                oval(c, 0, my + s * 0.01f, s * 0.05f, s * (0.008f + 0.04f * open), ledFill);
                break;
            }
            case HAPPY:
                path.reset();
                path.moveTo(-s * 0.07f, my - s * 0.02f);
                path.quadTo(0, my - s * 0.03f, s * 0.07f, my - s * 0.02f);
                path.quadTo(s * 0.06f, my + s * 0.06f, 0, my + s * 0.06f);
                path.quadTo(-s * 0.06f, my + s * 0.06f, -s * 0.07f, my - s * 0.02f);
                path.close();
                c.drawPath(path, ledFill);
                break;
            default:
                c.drawLine(-s * 0.03f, my, s * 0.03f, my, ledStroke);
        }
        c.restore();

        // Kesan di sekeliling robot
        float headTop = baseY - bounce - s * 1.15f, headRight = cx + s * 0.43f;
        switch (mood) {
            case OFFLINE:
                for (int i = 0; i < 3; i++) {
                    float p = frac(t * 0.25f + i / 3f);
                    textPaint.setColor(withAlpha(0xFFD9D3F2, (1 - p) * 0.9f));
                    textPaint.setTextSize(s * (0.08f + 0.08f * p));
                    c.drawText("Z", headRight + s * 0.02f + p * s * 0.3f, headTop + s * 0.1f - p * s * 0.35f, textPaint);
                }
                break;
            case LISTEN:
            case TALK: {
                // gelombang bunyi dari cakera telinga (mendengar: kedua-dua belah; bercakap: dari mulut ke kanan)
                float earY = baseY - bounce - s * 0.84f;
                stroke.setStrokeWidth(s * 0.018f);
                for (int k = 0; k < 3; k++) {
                    float p = frac(t * 1.4f + k / 3f);
                    stroke.setColor(withAlpha(led, (1 - p) * 0.9f));
                    float rad = s * (0.06f + 0.16f * p);
                    if (mood == Mood.LISTEN) {
                        arc(c, cx - s * 0.47f, earY, rad, Math.toRadians(140), Math.toRadians(220), stroke);
                        arc(c, cx + s * 0.47f, earY, rad, Math.toRadians(-40), Math.toRadians(40), stroke);
                    } else {
                        arc(c, cx + s * 0.47f, earY + s * 0.12f, rad, Math.toRadians(-35), Math.toRadians(35), stroke);
                    }
                }
                break;
            }
            case BUSY:
            case THINK: {
                float bx = headRight + s * 0.02f, by = headTop + s * 0.02f;
                fill.setColor(0xEBFFFFFF);
                rr(c, bx - s * 0.02f, by - s * 0.2f, s * 0.34f, s * 0.16f, s * 0.08f, fill);
                c.drawCircle(bx - s * 0.03f, by, s * 0.025f, fill);
                c.drawCircle(bx - s * 0.08f, by + s * 0.05f, s * 0.014f, fill);
                int on = (int) Math.floor(t * 3) % 3;
                for (int i = 0; i < 3; i++) {
                    fill.setColor(on == i ? RAINBOW[i + 1] : 0xFFC8C3DA);
                    c.drawCircle(bx + s * (0.07f + 0.1f * i), by - s * 0.12f, s * (on == i ? 0.032f : 0.024f), fill);
                }
                break;
            }
            case ATTENTION: {
                float pop = 1 + 0.08f * sin(t * 10);
                c.save();
                c.translate(headRight + s * 0.1f, headTop + s * 0.02f);
                c.scale(pop, pop);
                fill.setColor(Color.WHITE);
                rr(c, -s * 0.1f, -s * 0.26f, s * 0.2f, s * 0.24f, s * 0.07f, fill);
                path.reset();
                path.moveTo(-s * 0.06f, -s * 0.04f);
                path.lineTo(-s * 0.13f, s * 0.04f);
                path.lineTo(0, -s * 0.04f);
                path.close();
                c.drawPath(path, fill);
                textPaint.setColor(ALERT);
                textPaint.setTextSize(s * 0.2f);
                c.drawText("!", 0, -s * 0.07f, textPaint);
                c.restore();
                break;
            }
            default:
                break;
        }

        // Bintang berkelip (sedia / gembira)
        if (mood == Mood.IDLE || mood == Mood.HAPPY) {
            for (int i = 0; i < SPARKLES.length; i++) {
                float a = 0.5f + 0.5f * sin(t * 2 + i * 1.7);
                drawShape(c, star, cx + SPARKLES[i][0] * s, glowY + SPARKLES[i][1] * s,
                        s * 0.035f * (0.6f + 0.6f * a), withAlpha(RAINBOW[i], 0.5f + 0.5f * a));
            }
        }

        // Hati terapung (gembira)
        if (mood == Mood.HAPPY) {
            for (int i = 0; i < 6; i++) {
                float p = frac(t * 0.35f + i / 6f);
                float hx = cx + sin(i * 2.1 + p * 5) * s * 0.15f
                        + (i % 2 == 1 ? 1 : -1) * s * (0.42f + 0.1f * (i % 3));
                float hyy = baseY - s * 0.5f - p * s * 0.9f;
                drawShape(c, heart, hx, hyy, s * (0.09f + 0.04f * (i % 2)),
                        withAlpha(HEARTS[i], Math.min(1f, (1 - p) * 1.5f)));
            }
        }

        postInvalidateDelayed(lowPower ? 250 : (offline ? 50 : 33));
    }
}
