package dev.triksik.wristnfc;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure outline-icon geometry in a 0..100 box, drawn in the white
 * ion-outline style the AsteroidOS launcher uses (large stroke icons,
 * no fills except dots). No Android imports: the watch IconView and
 * the host preview harness draw the same shapes.
 *
 * Angles for ARC follow Android Canvas convention: 0 degrees at
 * 3 o'clock, positive sweeping clockwise (screen coordinates).
 */
final class IconGeometry {

    static final int LINE = 1;      // x1 y1 x2 y2
    static final int POLYLINE = 2;  // x1 y1 x2 y2 ...
    static final int POLYGON = 3;   // closed outline (or fill)
    static final int CIRCLE = 4;    // cx cy r
    static final int ARC = 5;       // cx cy r startDeg sweepDeg
    static final int RECT = 6;      // x y w h
    static final int ROUNDRECT = 7; // x y w h cornerRadius

    static final class Shape {
        final int type;
        final float[] p;
        final boolean filled;

        Shape(int type, boolean filled, float... p) {
            this.type = type;
            this.filled = filled;
            this.p = p;
        }
    }

    private IconGeometry() { }

    private static Shape line(float x1, float y1, float x2, float y2) {
        return new Shape(LINE, false, x1, y1, x2, y2);
    }

    private static Shape poly(float... p) {
        return new Shape(POLYLINE, false, p);
    }

    private static Shape gon(float... p) {
        return new Shape(POLYGON, false, p);
    }

    private static Shape fillGon(float... p) {
        return new Shape(POLYGON, true, p);
    }

    private static Shape circle(float cx, float cy, float r) {
        return new Shape(CIRCLE, false, cx, cy, r);
    }

    private static Shape dot(float cx, float cy, float r) {
        return new Shape(CIRCLE, true, cx, cy, r);
    }

    private static Shape arc(float cx, float cy, float r, float start, float sweep) {
        return new Shape(ARC, false, cx, cy, r, start, sweep);
    }

    private static Shape rect(float x, float y, float w, float h) {
        return new Shape(RECT, false, x, y, w, h);
    }

    private static Shape rrect(float x, float y, float w, float h, float r) {
        return new Shape(ROUNDRECT, false, x, y, w, h, r);
    }

    /** Rotated capsule outline (chain links, pencil bodies). */
    private static Shape capsule(float cx, float cy, float len, float wid,
                                 float angleDeg) {
        List<Float> pts = new ArrayList<Float>();
        double a = Math.toRadians(angleDeg);
        float ux = (float) Math.cos(a), uy = (float) Math.sin(a);
        float vx = -uy, vy = ux;
        float hl = len / 2f - wid / 2f, hw = wid / 2f;
        for (int i = 0; i <= 8; i++) {
            double t = Math.toRadians(-90 + i * 22.5);
            float lx = hl + hw * (float) Math.cos(t);
            float ly = hw * (float) Math.sin(t);
            pts.add(cx + lx * ux + ly * vx);
            pts.add(cy + lx * uy + ly * vy);
        }
        for (int i = 0; i <= 8; i++) {
            double t = Math.toRadians(90 + i * 22.5);
            float lx = -hl + hw * (float) Math.cos(t);
            float ly = hw * (float) Math.sin(t);
            pts.add(cx + lx * ux + ly * vx);
            pts.add(cy + lx * uy + ly * vy);
        }
        float[] p = new float[pts.size()];
        for (int i = 0; i < p.length; i++) p[i] = pts.get(i);
        return new Shape(POLYGON, false, p);
    }

    static List<Shape> forName(String name) {
        List<Shape> s = new ArrayList<Shape>();
        if (name == null) name = "tag";
        switch (name) {
            case "star": {
                float[] p = new float[20];
                for (int i = 0; i < 10; i++) {
                    double t = Math.toRadians(-90 + i * 36);
                    float r = (i % 2 == 0) ? 42f : 17.5f;
                    p[i * 2] = 50f + r * (float) Math.cos(t);
                    p[i * 2 + 1] = 52f + r * (float) Math.sin(t);
                }
                s.add(new Shape(POLYGON, false, p));
                break;
            }
            case "list":
                s.add(rect(14, 14, 72, 72));
                for (int i = 0; i < 3; i++) {
                    float y = 32 + i * 18;
                    s.add(dot(28, y, 3.2f));
                    s.add(line(40, y, 72, y));
                }
                break;
            case "radio":
                s.add(dot(50, 50, 6));
                for (float r : new float[] { 17, 29, 41 }) {
                    s.add(arc(50, 50, r, -55, 110));
                    s.add(arc(50, 50, r, 125, 110));
                }
                break;
            case "eye":
                s.add(poly(6, 50, 22, 30, 40, 20, 60, 20, 78, 30, 94, 50,
                        78, 70, 60, 80, 40, 80, 22, 70, 6, 50));
                s.add(circle(50, 50, 15));
                s.add(dot(50, 50, 5));
                break;
            case "archive":
                s.add(rect(8, 14, 84, 20));
                s.add(poly(15, 34, 15, 88, 85, 88, 85, 34));
                s.add(rrect(37, 50, 26, 12, 6));
                break;
            case "plus":
                s.add(circle(50, 50, 40));
                s.add(line(50, 30, 50, 70));
                s.add(line(30, 50, 70, 50));
                break;
            case "minus":
                s.add(circle(50, 50, 40));
                s.add(line(30, 50, 70, 50));
                break;
            case "back":
                s.add(poly(62, 18, 34, 50, 62, 82));
                break;
            case "check":
                s.add(poly(16, 54, 40, 78, 86, 24));
                break;
            case "check-circle":
                s.add(circle(50, 50, 40));
                s.add(poly(32, 52, 45, 65, 70, 36));
                break;
            case "circle":
                s.add(circle(50, 50, 34));
                break;
            case "close":
                s.add(line(26, 26, 74, 74));
                s.add(line(74, 26, 26, 74));
                break;
            case "key":
                s.add(circle(67, 67, 23));
                s.add(dot(75, 75, 4));
                s.add(line(51, 51, 18, 18));
                s.add(line(29, 29, 38, 20));
                s.add(line(39, 39, 48, 30));
                break;
            case "lock":
                s.add(rect(22, 44, 56, 42));
                s.add(arc(50, 44, 19, 180, 180));
                s.add(dot(50, 62, 5));
                s.add(line(50, 65, 50, 74));
                break;
            case "unlock":
                s.add(rect(22, 44, 56, 42));
                s.add(arc(56, 44, 19, 180, 180));
                s.add(dot(50, 62, 5));
                s.add(line(50, 65, 50, 74));
                break;
            case "hash":
                s.add(line(38, 12, 32, 88));
                s.add(line(68, 12, 62, 88));
                s.add(line(14, 38, 88, 38));
                s.add(line(12, 64, 86, 64));
                break;
            case "link":
                s.add(capsule(37, 63, 64, 33, -45));
                s.add(capsule(63, 37, 64, 33, -45));
                break;
            case "doc":
                s.add(poly(26, 8, 58, 8, 76, 26, 76, 92, 26, 92, 26, 8));
                s.add(poly(58, 8, 58, 26, 76, 26));
                s.add(line(36, 44, 66, 44));
                s.add(line(36, 58, 66, 58));
                s.add(line(36, 72, 56, 72));
                break;
            case "phone":
                s.add(poly(28, 12, 42, 12, 48, 34, 38, 44, 46, 56, 56, 62,
                        66, 52, 88, 58, 88, 74, 76, 88, 58, 84, 34, 64,
                        16, 40, 12, 22, 28, 12));
                break;
            case "mail":
                s.add(rect(10, 24, 80, 52));
                s.add(poly(12, 28, 50, 56, 88, 28));
                break;
            case "chat":
                s.add(rrect(12, 16, 76, 54, 12));
                s.add(poly(30, 70, 30, 88, 52, 70));
                s.add(dot(32, 43, 4));
                s.add(dot(50, 43, 4));
                s.add(dot(68, 43, 4));
                break;
            case "pin":
                s.add(poly(50, 92, 24, 58, 24, 36));
                s.add(arc(50, 38, 26, 145, 250));
                s.add(poly(76, 36, 76, 58, 50, 92));
                s.add(circle(50, 38, 10));
                break;
            case "person":
                s.add(circle(50, 32, 17));
                s.add(arc(50, 88, 30, 180, 180));
                break;
            case "wifi":
                s.add(dot(50, 76, 6));
                for (float r : new float[] { 20, 34, 48 }) {
                    s.add(arc(50, 76, r, 215, 110));
                }
                break;
            case "bluetooth":
                s.add(line(50, 10, 50, 90));
                s.add(poly(50, 10, 79, 34, 50, 50, 79, 66, 50, 90));
                s.add(line(36, 34, 64, 66));
                s.add(line(36, 66, 64, 34));
                break;
            case "crypto":
                s.add(circle(50, 50, 40));
                s.add(line(40, 28, 40, 72));
                s.add(arc(46, 39, 11, -90, 180));
                s.add(arc(46, 61, 12, -90, 180));
                s.add(line(40, 28, 46, 28));
                s.add(line(40, 50, 46, 50));
                s.add(line(40, 72, 46, 72));
                break;
            case "timer":
                s.add(arc(50, 54, 38, -65, 305));
                s.add(line(50, 54, 36, 68));
                s.add(dot(50, 54, 4));
                break;
            case "smile":
                s.add(circle(50, 50, 40));
                s.add(dot(36, 42, 4.5f));
                s.add(dot(64, 42, 4.5f));
                s.add(arc(50, 52, 22, 25, 130));
                break;
            case "cube":
                s.add(gon(50, 10, 88, 30, 88, 70, 50, 90, 12, 70, 12, 30));
                s.add(poly(12, 30, 50, 50, 88, 30));
                s.add(line(50, 50, 50, 90));
                break;
            case "dice":
                s.add(gon(50, 10, 88, 30, 88, 70, 50, 90, 12, 70, 12, 30));
                s.add(poly(12, 30, 50, 50, 88, 30));
                s.add(line(50, 50, 50, 90));
                s.add(dot(31, 47, 4));
                s.add(dot(31, 66, 4));
                s.add(dot(69, 47, 4));
                s.add(dot(69, 66, 4));
                break;
            case "coin":
                s.add(circle(50, 50, 40));
                s.add(circle(50, 50, 29));
                break;
            case "clock":
                s.add(circle(50, 50, 40));
                s.add(poly(50, 28, 50, 52, 68, 62));
                break;
            case "history":
                s.add(arc(50, 50, 38, -40, 300));
                s.add(poly(82, 18, 88, 38, 68, 34));
                s.add(poly(50, 32, 50, 52, 64, 60));
                break;
            case "pulse":
                s.add(poly(6, 54, 30, 54, 40, 28, 54, 76, 64, 54, 94, 54));
                break;
            case "gear":
                s.add(circle(50, 50, 15));
                s.add(circle(50, 50, 29));
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45);
                    float c = (float) Math.cos(a), sn = (float) Math.sin(a);
                    s.add(line(50 + 29 * c, 50 + 29 * sn,
                            50 + 41 * c, 50 + 41 * sn));
                }
                break;
            case "wrench":
                s.add(arc(35, 33, 21, 0, 270));
                s.add(line(47, 47, 80, 80));
                s.add(line(67, 87, 87, 67));
                break;
            case "trash":
                s.add(line(14, 26, 86, 26));
                s.add(poly(24, 26, 30, 88, 70, 88, 76, 26));
                s.add(poly(38, 26, 42, 12, 58, 12, 62, 26));
                s.add(line(42, 42, 44, 72));
                s.add(line(58, 42, 56, 72));
                break;
            case "pencil":
                s.add(gon(18, 82, 24, 58, 66, 16, 84, 34, 42, 76));
                s.add(line(58, 24, 76, 42));
                s.add(line(18, 82, 34, 68));
                break;
            case "copy":
                s.add(rect(32, 32, 56, 56));
                s.add(poly(68, 32, 68, 12, 12, 12, 12, 68, 32, 68));
                break;
            case "code":
                s.add(poly(34, 26, 14, 50, 34, 74));
                s.add(poly(66, 26, 86, 50, 66, 74));
                s.add(line(58, 18, 42, 82));
                break;
            case "card":
                s.add(rrect(8, 22, 84, 56, 8));
                s.add(line(8, 38, 92, 38));
                s.add(rect(18, 52, 20, 15));
                break;
            case "tag":
                s.add(gon(14, 14, 58, 14, 88, 44, 52, 86, 14, 48));
                s.add(circle(32, 32, 6));
                break;
            case "download":
                s.add(arc(36, 64, 18, 90, 180));
                s.add(arc(59, 54, 25, 180, 180));
                s.add(line(18, 64, 84, 64));
                s.add(line(84, 54, 84, 64));
                s.add(line(50, 34, 50, 60));
                s.add(poly(39, 49, 50, 62, 61, 49));
                break;
            case "upload":
                s.add(arc(36, 64, 18, 90, 180));
                s.add(arc(59, 54, 25, 180, 180));
                s.add(line(18, 64, 84, 64));
                s.add(line(84, 54, 84, 64));
                s.add(line(50, 62, 50, 36));
                s.add(poly(39, 47, 50, 34, 61, 47));
                break;
            case "refresh":
                s.add(arc(50, 50, 36, -30, 300));
                s.add(poly(80, 16, 86, 38, 64, 32));
                break;
            case "play":
                s.add(gon(32, 18, 82, 50, 32, 82));
                break;
            case "pause":
                s.add(line(36, 20, 36, 80));
                s.add(line(64, 20, 64, 80));
                break;
            default:
                s.add(gon(14, 14, 58, 14, 88, 44, 52, 86, 14, 48));
                s.add(circle(32, 32, 6));
                break;
        }
        return s;
    }
}
