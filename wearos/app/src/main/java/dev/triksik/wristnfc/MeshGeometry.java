package dev.triksik.wristnfc;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure geometry for the AsteroidOS-style faceted background.
 *
 * The mesh is deterministic: the same size always produces the same
 * low-poly triangles, dark deep teal in the centre (#04252E) brightening
 * to teal at the edges (#0E7C86), with a small per-facet brightness
 * variation like qml-asteroid's FlatMesh. Kept free of Android imports
 * so the host preview harness renders exactly what the watch draws.
 */
final class MeshGeometry {

    static final int CENTER_COLOR = 0xFF04252E;
    static final int OUTER_COLOR = 0xFF0E7C86;

    static final class Triangle {
        final float[] x = new float[3];
        final float[] y = new float[3];
        final int color;

        Triangle(float x0, float y0, float x1, float y1,
                 float x2, float y2, int color) {
            x[0] = x0; x[1] = x1; x[2] = x2;
            y[0] = y0; y[1] = y1; y[2] = y2;
            this.color = color;
        }
    }

    private MeshGeometry() { }

    static List<Triangle> generate(float width, float height) {
        List<Triangle> out = new ArrayList<Triangle>();
        if (width <= 0 || height <= 0) return out;

        final int cols = 6;
        final int rows = 7;
        // Grid extends past every edge so jittered border points still
        // cover the whole surface (round screens included).
        float[][] px = new float[rows + 1][cols + 1];
        float[][] py = new float[rows + 1][cols + 1];
        for (int r = 0; r <= rows; r++) {
            for (int c = 0; c <= cols; c++) {
                float cellW = width * 1.24f / cols;
                float cellH = height * 1.24f / rows;
                float x = -width * 0.12f + c * cellW;
                float y = -height * 0.12f + r * cellH;
                // Deterministic jitter, kept off the outer ring so the
                // mesh always covers the corners.
                if (c > 0 && c < cols) x += (hash(c, r, 1) - 0.5f) * cellW * 0.72f;
                if (r > 0 && r < rows) y += (hash(c, r, 2) - 0.5f) * cellH * 0.72f;
                px[r][c] = x;
                py[r][c] = y;
            }
        }

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                float x00 = px[r][c],     y00 = py[r][c];
                float x10 = px[r][c + 1], y10 = py[r][c + 1];
                float x01 = px[r + 1][c], y01 = py[r + 1][c];
                float x11 = px[r + 1][c + 1], y11 = py[r + 1][c + 1];
                // Alternate the diagonal so facets don't read as a grid.
                if (((c + r) & 1) == 0) {
                    out.add(triangle(width, height, x00, y00, x10, y10, x01, y01,
                            hash(c, r, 3)));
                    out.add(triangle(width, height, x10, y10, x11, y11, x01, y01,
                            hash(c, r, 4)));
                } else {
                    out.add(triangle(width, height, x00, y00, x10, y10, x11, y11,
                            hash(c, r, 5)));
                    out.add(triangle(width, height, x00, y00, x11, y11, x01, y01,
                            hash(c, r, 6)));
                }
            }
        }
        return out;
    }

    private static Triangle triangle(float w, float h,
                                     float x0, float y0, float x1, float y1,
                                     float x2, float y2, float variation) {
        float cx = (x0 + x1 + x2) / 3f;
        float cy = (y0 + y1 + y2) / 3f;
        float dx = (cx - w / 2f) / (w / 2f);
        float dy = (cy - h / 2f) / (h / 2f);
        float dist = (float) Math.sqrt(dx * dx + dy * dy) / 1.4142f;
        float t = clamp(dist);
        // Stay dark through the middle where text sits, brighten late.
        t = (float) Math.pow(t, 1.35);
        int color = mix(CENTER_COLOR, OUTER_COLOR, t);
        // Per-facet variation, FlatMesh style.
        float scale = 0.86f + variation * 0.28f;
        // Slight darkening toward the top, like the launcher header shade.
        float topShade = cy < h * 0.20f
                ? 0.72f + 0.28f * clamp(cy / (h * 0.20f)) : 1f;
        color = scaleColor(color, scale * topShade);
        return new Triangle(x0, y0, x1, y1, x2, y2, color);
    }

    /** Stable pseudo-random in [0,1) from integer coordinates. */
    private static float hash(int a, int b, int salt) {
        int h = a * 374761393 + b * 668265263 + salt * 0x85EBCA6B;
        h = (h ^ (h >>> 13)) * 1274126177;
        h = h ^ (h >>> 16);
        return (h & 0xFFFFFF) / (float) 0x1000000;
    }

    private static float clamp(float v) {
        return v < 0f ? 0f : v > 1f ? 1f : v;
    }

    private static int mix(int from, int to, float t) {
        int r = Math.round(channel(from, 16) + (channel(to, 16) - channel(from, 16)) * t);
        int g = Math.round(channel(from, 8) + (channel(to, 8) - channel(from, 8)) * t);
        int b = Math.round(channel(from, 0) + (channel(to, 0) - channel(from, 0)) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int scaleColor(int color, float scale) {
        int r = Math.min(255, Math.round(channel(color, 16) * scale));
        int g = Math.min(255, Math.round(channel(color, 8) * scale));
        int b = Math.min(255, Math.round(channel(color, 0) * scale));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int channel(int color, int shift) {
        return (color >> shift) & 0xFF;
    }
}
