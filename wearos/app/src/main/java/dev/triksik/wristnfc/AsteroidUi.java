package dev.triksik.wristnfc;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Android views for the AsteroidOS look: a fixed faceted teal mesh
 * behind scrolling content, large white outline icons, and minimal
 * underlined form fields. Geometry lives in MeshGeometry /
 * IconGeometry so a host preview can render the identical shapes.
 */
final class AsteroidUi {

    private AsteroidUi() { }

    /** Faceted FlatMesh-style background; paths precomputed per size. */
    static final class MeshView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<Path> paths = new ArrayList<Path>();
        private final List<Integer> colors = new ArrayList<Integer>();

        MeshView(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            paths.clear();
            colors.clear();
            for (MeshGeometry.Triangle t : MeshGeometry.generate(w, h)) {
                Path path = new Path();
                path.moveTo(t.x[0], t.y[0]);
                path.lineTo(t.x[1], t.y[1]);
                path.lineTo(t.x[2], t.y[2]);
                path.close();
                paths.add(path);
                colors.add(t.color);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < paths.size(); i++) {
                paint.setColor(colors.get(i));
                canvas.drawPath(paths.get(i), paint);
            }
        }
    }

    /** Large white outline icon, ion style. */
    static final class IconView extends View {
        private final List<IconGeometry.Shape> shapes;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconView(Context context, String iconName) {
            super(context);
            shapes = IconGeometry.forName(iconName);
            paint.setColor(Color.WHITE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = Math.min(getWidth(), getHeight());
            if (size <= 0) return;
            float ox = (getWidth() - size) / 2f;
            float oy = (getHeight() - size) / 2f;
            float scale = size / 100f;
            paint.setStrokeWidth(Math.max(2f, size * 0.045f));
            for (IconGeometry.Shape shape : shapes) {
                paint.setStyle(shape.filled
                        ? Paint.Style.FILL : Paint.Style.STROKE);
                float[] p = shape.p;
                switch (shape.type) {
                    case IconGeometry.LINE:
                        canvas.drawLine(ox + p[0] * scale, oy + p[1] * scale,
                                ox + p[2] * scale, oy + p[3] * scale, paint);
                        break;
                    case IconGeometry.POLYLINE:
                    case IconGeometry.POLYGON: {
                        Path path = new Path();
                        path.moveTo(ox + p[0] * scale, oy + p[1] * scale);
                        for (int i = 2; i + 1 < p.length; i += 2) {
                            path.lineTo(ox + p[i] * scale, oy + p[i + 1] * scale);
                        }
                        if (shape.type == IconGeometry.POLYGON) path.close();
                        canvas.drawPath(path, paint);
                        break;
                    }
                    case IconGeometry.CIRCLE:
                        canvas.drawCircle(ox + p[0] * scale, oy + p[1] * scale,
                                p[2] * scale, paint);
                        break;
                    case IconGeometry.ARC: {
                        RectF oval = new RectF(
                                ox + (p[0] - p[2]) * scale,
                                oy + (p[1] - p[2]) * scale,
                                ox + (p[0] + p[2]) * scale,
                                oy + (p[1] + p[2]) * scale);
                        canvas.drawArc(oval, p[3], p[4], false, paint);
                        break;
                    }
                    case IconGeometry.RECT:
                        canvas.drawRect(ox + p[0] * scale, oy + p[1] * scale,
                                ox + (p[0] + p[2]) * scale,
                                oy + (p[1] + p[3]) * scale, paint);
                        break;
                    case IconGeometry.ROUNDRECT: {
                        RectF rect = new RectF(
                                ox + p[0] * scale, oy + p[1] * scale,
                                ox + (p[0] + p[2]) * scale,
                                oy + (p[1] + p[3]) * scale);
                        canvas.drawRoundRect(rect, p[4] * scale, p[4] * scale,
                                paint);
                        break;
                    }
                    default:
                        break;
                }
            }
        }
    }

    /** Subtle pressed highlight only — no pill, card or border. */
    static Drawable rowBackground() {
        return new RippleDrawable(
                ColorStateList.valueOf(0x550E7C86), null, null);
    }

    /** Transparent field with a single teal underline. */
    static final class UnderlineDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;

        UnderlineDrawable(float density) {
            this.density = density;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            boolean focused = false;
            for (int state : getState()) {
                if (state == android.R.attr.state_focused) focused = true;
            }
            paint.setColor(focused ? 0xFF17A7B8 : 0xFF0E7C86);
            paint.setStrokeWidth(Math.max(1f, density * (focused ? 2f : 1.2f)));
            float y = bounds.bottom - paint.getStrokeWidth() / 2f;
            canvas.drawLine(bounds.left, y, bounds.right, y, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            invalidateSelf();
            return true;
        }
    }
}
