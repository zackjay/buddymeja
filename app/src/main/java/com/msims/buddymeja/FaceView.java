package com.msims.buddymeja;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** Watak ringkas (reka bentuk asal) yang menunjukkan keadaan Claude. */
public class FaceView extends View {

    public enum Mood { OFFLINE, IDLE, BUSY, ATTENTION, HAPPY }

    private Mood mood = Mood.OFFLINE;
    private boolean lowPower;

    private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    public FaceView(Context c) {
        super(c);
        white.setColor(0xFFF5F7FA);
        ink.setColor(0xFF0B0F14);
        stroke.setColor(0xFF0B0F14);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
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

    private int color() {
        switch (mood) {
            case IDLE: return 0xFF3B82F6;
            case BUSY: return 0xFFF59E0B;
            case ATTENTION: return 0xFFFACC15;
            case HAPPY: return 0xFF22C55E;
            default: return 0xFF475569;
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float t = (SystemClock.uptimeMillis() % 1_000_000L) / 1000f;

        float size = Math.min(w, h) * 0.82f;
        if (mood == Mood.ATTENTION) size *= 1f + 0.035f * (float) Math.sin(t * 7);
        if (mood == Mood.IDLE) size *= 1f + 0.012f * (float) Math.sin(t * 1.6);
        float cx = w / 2f, cy = h / 2f;

        body.setColor(color());
        r.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2);
        c.drawRoundRect(r, size * 0.3f, size * 0.3f, body);

        float eyeDx = size * 0.2f, eyeY = cy - size * 0.07f;
        float eyeR = size * (mood == Mood.ATTENTION ? 0.13f : 0.105f);
        boolean blink = (t % 4.2f) < 0.13f && mood != Mood.ATTENTION;
        stroke.setStrokeWidth(size * 0.035f);

        for (int side = -1; side <= 1; side += 2) {
            float ex = cx + side * eyeDx;
            if (mood == Mood.OFFLINE || blink) {
                c.drawLine(ex - eyeR * 0.8f, eyeY, ex + eyeR * 0.8f, eyeY, stroke);
            } else if (mood == Mood.HAPPY) {
                r.set(ex - eyeR, eyeY - eyeR * 0.6f, ex + eyeR, eyeY + eyeR * 1.4f);
                c.drawArc(r, 200, 140, false, stroke);
            } else {
                c.drawCircle(ex, eyeY, eyeR, white);
                float px = 0, py = 0;
                if (mood == Mood.BUSY) {
                    px = (float) Math.sin(t * 2.6) * eyeR * 0.45f;
                    py = -eyeR * 0.15f;
                }
                c.drawCircle(ex + px, eyeY + py, eyeR * 0.48f, ink);
            }
        }

        float my = cy + size * 0.2f, mw = size * 0.16f;
        switch (mood) {
            case ATTENTION:
                c.drawCircle(cx, my, size * 0.055f, ink);
                break;
            case HAPPY:
                r.set(cx - mw * 1.3f, my - mw, cx + mw * 1.3f, my + mw * 0.9f);
                c.drawArc(r, 20, 140, false, stroke);
                break;
            case IDLE:
                r.set(cx - mw, my - mw * 0.6f, cx + mw, my + mw * 0.5f);
                c.drawArc(r, 25, 130, false, stroke);
                break;
            default:
                c.drawLine(cx - mw * 0.7f, my, cx + mw * 0.7f, my, stroke);
        }

        long next = (mood == Mood.OFFLINE || lowPower) ? 250 : 33;
        postInvalidateDelayed(next);
    }
}
