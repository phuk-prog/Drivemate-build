package com.drivemate.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;


/**
 * The map's markers painted once into small pictures for DriveMate's GPU engine: speed-limit signs, the lane
 * board, roadside hazards, incident and place markers, the destination pin and the car. Each looks exactly like
 * DriveMate's established marker designs; the GPU engine keeps them on one texture sheet and draws
 * them all in a single call, on its own thread.
 *
 * {@link #anchorX}/{@link #anchorY} is the pixel of the picture that sits on the map point.
 */
final class OverlaySprites {
    final Bitmap bitmap;
    final float anchorX, anchorY;

    OverlaySprites(Bitmap bitmap, float anchorX, float anchorY) {
        this.bitmap = bitmap; this.anchorX = anchorX; this.anchorY = anchorY;
    }

    private static Paint paint() {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
        return p;
    }

    private static Bitmap bitmap(float w, float h) {
        return Bitmap.createBitmap(Math.max(2, (int) Math.ceil(w)), Math.max(2, (int) Math.ceil(h)), Bitmap.Config.ARGB_8888);
    }

    /** Red-ringed speed-limit roundel. */
    static OverlaySprites limit(String text, float d) {
        float size = 24 * d, c = size / 2;
        Bitmap b = bitmap(size, size); Canvas canvas = new Canvas(b); Paint p = paint();
        p.setColor(0xffb7232c); canvas.drawCircle(c, c, 11 * d, p);
        p.setColor(Color.WHITE); canvas.drawCircle(c, c, 8 * d, p);
        p.setColor(0xff192635); p.setTextSize(9 * d);
        canvas.drawText(text, c - p.measureText(text) / 2, c + 3 * d, p);
        return new OverlaySprites(b, c, c);
    }

    /** A round marker with a letter or two (incident, entrance, parked car). */
    static OverlaySprites marker(int color, String text, float d) {
        float size = 20 * d, c = size / 2;
        Bitmap b = bitmap(size, size); Canvas canvas = new Canvas(b); Paint p = paint();
        p.setColor(color); canvas.drawCircle(c, c, 9 * d, p);
        p.setColor(Color.WHITE); p.setTextSize(10 * d);
        canvas.drawText(text, c - p.measureText(text) / 2, c + 3 * d, p);
        return new OverlaySprites(b, c, c);
    }

    /** Entrance drawn beside the destination pin, linked by a short line; anchored on the destination. */
    static OverlaySprites entranceBeside(float d) {
        float w = 40 * d, h = 24 * d, ax = 2 * d, ay = 9 * d, ex = ax + 26 * d, ey = ay + 4 * d;
        Bitmap b = bitmap(w, h); Canvas canvas = new Canvas(b); Paint p = paint();
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f * d); p.setColor(0xff267a58);
        canvas.drawLine(ax, ay, ex, ey, p);
        p.setStyle(Paint.Style.FILL); canvas.drawCircle(ex, ey, 9 * d, p);
        p.setColor(Color.WHITE); p.setTextSize(10 * d);
        canvas.drawText("E", ex - p.measureText("E") / 2, ey + 3.5f * d, p);
        return new OverlaySprites(b, ax, ay);
    }

    /**
     * Roadside symbols, about twice the old size and drawn as pictures rather than letters (owner report: the
     * "C", "Pe", "Z" plates were unreadable): a camera, a set of traffic lights, and UK-style red warning
     * triangles for crossings (stripes; a small light when signal-controlled) and traffic calming (a hump).
     */
    static OverlaySprites roadside(int kind, float d) {
        float w = 30 * d, h = 30 * d, x = w / 2, y = h / 2;
        Bitmap b = bitmap(w, h); Canvas canvas = new Canvas(b); Paint p = paint();
        if (kind == 4) {
            // Traffic lights: dark housing, three lamps.
            p.setColor(0xff10202d); canvas.drawRoundRect(x - 7 * d, y - 13 * d, x + 7 * d, y + 13 * d, 4 * d, 4 * d, p);
            p.setColor(0xffe84545); canvas.drawCircle(x, y - 7.5f * d, 3.4f * d, p);
            p.setColor(0xffefb33f); canvas.drawCircle(x, y, 3.4f * d, p);
            p.setColor(0xff4eb477); canvas.drawCircle(x, y + 7.5f * d, 3.4f * d, p);
        } else if (kind == 1) {
            // Speed camera: white plate, dark border, camera body and lens.
            p.setColor(Color.WHITE); canvas.drawRoundRect(x - 13 * d, y - 11 * d, x + 13 * d, y + 11 * d, 4 * d, 4 * d, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * d); p.setColor(0xff10202d);
            canvas.drawRoundRect(x - 13 * d, y - 11 * d, x + 13 * d, y + 11 * d, 4 * d, 4 * d, p);
            p.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(x - 9 * d, y - 5 * d, x + 6 * d, y + 6 * d, 2 * d, 2 * d, p);
            Path lens = new Path(); lens.moveTo(x + 6 * d, y - 2 * d); lens.lineTo(x + 10 * d, y - 5 * d); lens.lineTo(x + 10 * d, y + 6 * d); lens.lineTo(x + 6 * d, y + 3 * d); lens.close();
            canvas.drawPath(lens, p);
            p.setColor(Color.WHITE); canvas.drawCircle(x - 1.5f * d, y + .5f * d, 3 * d, p);
        } else {
            // Warning triangle: red border, white inside.
            Path t = new Path(); t.moveTo(x, y - 13 * d); t.lineTo(x + 14 * d, y + 11 * d); t.lineTo(x - 14 * d, y + 11 * d); t.close();
            p.setColor(0xffd7262b); canvas.drawPath(t, p);
            Path in = new Path(); in.moveTo(x, y - 7 * d); in.lineTo(x + 9 * d, y + 8 * d); in.lineTo(x - 9 * d, y + 8 * d); in.close();
            p.setColor(Color.WHITE); canvas.drawPath(in, p);
            p.setColor(0xff10202d);
            if (kind == 3) {
                // Traffic calming: a road hump.
                Path hump = new Path(); hump.moveTo(x - 7 * d, y + 7 * d); hump.quadTo(x, y - 3 * d, x + 7 * d, y + 7 * d); hump.close();
                canvas.drawPath(hump, p);
            } else {
                // Crossing: zebra stripes.
                for (int i = -1; i <= 1; i++) canvas.drawRect(x + i * 4 * d - 1.2f * d, y - .5f * d, x + i * 4 * d + 1.2f * d, y + 7 * d, p);
                boolean signals = kind == 6 || kind == 7 || kind == 8 || kind == 10 || kind == 11;
                if (signals) { p.setColor(0xffe84545); canvas.drawCircle(x, y - 2.5f * d, 1.8f * d, p); }
            }
        }
        return new OverlaySprites(b, x, y);
    }
    /** Destination: a drop pin with a flag and, when known, the place name; anchored at the pin's tip. */
    static OverlaySprites pin(String label, boolean night, float d) {
        Paint p = paint();
        float r = 13 * d;
        String t = label == null || label.isEmpty() ? "" : label.length() > 28 ? label.substring(0, 27) + "…" : label;
        p.setTextSize(12 * d); p.setTypeface(Typeface.DEFAULT_BOLD);
        float textW = t.isEmpty() ? 0 : p.measureText(t);
        float w = Math.max(2 * r + 4 * d, textW + 16 * d);
        float above = t.isEmpty() ? 22 * d + r + 2 * d : 22 * d + r + 24 * d + 2 * d;
        Bitmap b = bitmap(w, above + 2 * d); Canvas canvas = new Canvas(b);
        float x = w / 2, y = above, cy = y - 22 * d;
        Path path = new Path();
        path.moveTo(x, y); path.lineTo(x - r * .7f, cy + r * .55f); path.lineTo(x + r * .7f, cy + r * .55f); path.close();
        p.setColor(0xffd7262e); canvas.drawPath(path, p);
        canvas.drawCircle(x, cy, r, p);
        p.setColor(Color.WHITE); canvas.drawCircle(x, cy, r * .62f, p);
        p.setColor(0xffd7262e); String flag = "⚑";
        canvas.drawText(flag, x - p.measureText(flag) / 2, cy + 4.5f * d, p);
        if (!t.isEmpty()) {
            RectF box = new RectF(x - textW / 2 - 6 * d, cy - r - 24 * d, x + textW / 2 + 6 * d, cy - r - 4 * d);
            p.setColor(night ? 0xff0f2236 : 0xffffffff); canvas.drawRoundRect(box, 6 * d, 6 * d, p);
            p.setColor(night ? 0xffffffff : 0xff10202d); canvas.drawText(t, x - textW / 2, box.bottom - 5.5f * d, p);
        }
        return new OverlaySprites(b, x, y);
    }

    /** The car arrow is drawn this much larger than the original 2.3.1 arrow: it was easy to lose against white
     *  car-park lines (owner video, 29 Nov 2026); Waze and Google use a large arrow with an outline and shadow. */
    static final float CAR_SCALE = 1.6f;

    /** The car: a blue arrow with a thick white edge and a soft shadow, pointing up; the GPU engine turns it to the
     *  direction of travel. */
    static OverlaySprites car(float d) {
        float k = d * CAR_SCALE, pad = 6 * k;
        float w = 24 * k + 2 * pad, h = 30 * k + 2 * pad, x = w / 2, y = 15 * k + pad;
        Bitmap b = bitmap(w, h); Canvas canvas = new Canvas(b); Paint p = paint();
        Path path = new Path();
        path.moveTo(x, y - 13 * k); path.lineTo(x + 9 * k, y + 10 * k); path.lineTo(x, y + 5 * k); path.lineTo(x - 9 * k, y + 10 * k); path.close();
        // Soft shadow under the arrow, so it stands off any map colour.
        Path shadow = new Path(path); shadow.offset(0, 1.5f * k);
        p.setStyle(Paint.Style.FILL); p.setColor(0x66000000);
        p.setMaskFilter(new android.graphics.BlurMaskFilter(3.5f * k, android.graphics.BlurMaskFilter.Blur.NORMAL));
        canvas.drawPath(shadow, p); p.setMaskFilter(null);
        p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeWidth(4 * k); p.setColor(Color.WHITE); canvas.drawPath(path, p);
        p.setStyle(Paint.Style.FILL); p.setColor(0xff007ac9); canvas.drawPath(path, p);
        return new OverlaySprites(b, x, y);
    }
}
