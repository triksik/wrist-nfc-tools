package dev.triksik.wristnfc;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Host-side preview of the Wear OS AsteroidOS-style UI. Renders the
 * exact MeshGeometry / IconGeometry shapes the watch draws, at
 * 800x800 (2x a 400dp watch face), with the same layout metrics as
 * MainActivity: 24dp side padding, 22sp title, 64dp rows, 38dp icons,
 * 19sp primary / 13sp secondary text. Not shipped in the APK.
 *
 * Usage: AsteroidPreview <output-dir>
 */
public final class AsteroidPreview {

    private static final int W = 800;
    private static final int H = 800;
    private static final float S = 2f; // px per dp

    private final Font light;
    private Graphics2D g;
    private float y;

    private AsteroidPreview() throws Exception {
        Font font;
        File noto = new File("/usr/share/fonts/truetype/noto/NotoSans-Light.ttf");
        if (noto.exists()) {
            font = Font.createFont(Font.TRUETYPE_FONT, noto);
        } else {
            font = new Font("SansSerif", Font.PLAIN, 12);
        }
        light = font;
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "preview");
        outDir.mkdirs();
        AsteroidPreview preview = new AsteroidPreview();
        preview.home(new File(outDir, "home.png"));
        preview.profiles(new File(outDir, "profiles.png"));
        preview.savedTags(new File(outDir, "saved-tags.png"));
        preview.toolbox(new File(outDir, "toolbox.png"));
        preview.totp(new File(outDir, "totp.png"));
        System.out.println("previews written to " + outDir.getPath());
    }

    // ------------------------------------------------------------------
    // Pages (demo data mirrors the AsteroidOS emulator screenshots)
    // ------------------------------------------------------------------

    private void home(File out) throws Exception {
        begin();
        title("NFC Tools");
        body("Active: My link\nhttps://asteroidos.org");
        row("star", "* Office badge", "NTAG215 \u00b7 04:A3:B2:C1");
        row("list", "Profiles", null);
        row("radio", "Share", null);
        end(out);
    }

    private void profiles(File out) throws Exception {
        begin();
        title("Profiles");
        row("link", "My link \u00b7", "https://asteroidos.org");
        row("lock", "Demo secret", "encrypted secret");
        row("timer", "Demo TOTP", "TOTP code \u00b7 Demo:achraf");
        row("smile", "Fortune", "3 fortunes, random per tap");
        end(out);
    }

    private void savedTags(File out) throws Exception {
        begin();
        title("Saved tags");
        row("archive", "* Office badge", "NTAG215 \u00b7 04:A3:B2:C1 \u00b7 504 B");
        row("archive", "Metro card", "MIFARE Classic 1K \u00b7 8A:11:22:33");
        row("plus", "Add manually", null);
        row("back", "Back", null);
        end(out);
    }

    private void toolbox(File out) throws Exception {
        begin();
        title("Tag toolbox");
        row("eye", "Reader: off", null);
        body("This watch does not expose tag reading to apps \u2014 its "
                + "NFC is for payments / card emulation only.");
        row("pulse", "Diagnostics", null);
        row("back", "Back", null);
        end(out);
    }

    private void totp(File out) throws Exception {
        begin();
        title("TOTP code");
        body("Demo:achraf");
        bigCode("030623");
        body("New code in 7 s");
        row("list", "Change profile", null);
        row("back", "Back", null);
        end(out);
    }

    // ------------------------------------------------------------------
    // Drawing, mirroring MainActivity metrics
    // ------------------------------------------------------------------

    private BufferedImage image;

    private void begin() {
        image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        for (MeshGeometry.Triangle t : MeshGeometry.generate(W, H)) {
            Path2D path = new Path2D.Float();
            path.moveTo(t.x[0], t.y[0]);
            path.lineTo(t.x[1], t.y[1]);
            path.lineTo(t.x[2], t.y[2]);
            path.closePath();
            g.setColor(new Color(t.color));
            g.fill(path);
        }
        y = 28 * S;
    }

    private void end(File out) throws Exception {
        g.dispose();
        ImageIO.write(image, "png", out);
    }

    private Font font(float sp) {
        return light.deriveFont(sp * S);
    }

    private void centered(String text, float sp, Color color, float lineHeightDp) {
        g.setFont(font(sp));
        g.setColor(color);
        FontMetrics fm = g.getFontMetrics();
        for (String line : wrap(text, W - 56 * S)) {
            float x = (W - fm.stringWidth(line)) / 2f;
            g.drawString(line, x, y + fm.getAscent());
            y += lineHeightDp * S;
        }
    }

    private void title(String text) {
        centered(text, 22, Color.WHITE, 30);
        y += 8 * S;
    }

    private void body(String text) {
        centered(text, 15, new Color(0xB4, 0xB4, 0xB4), 19);
        y += 4 * S;
    }

    private void bigCode(String text) {
        centered(text, 40, Color.WHITE, 48);
        y += 2 * S;
    }

    private void row(String icon, String primary, String secondary) {
        float rowH = 64 * S;
        float iconSize = 38 * S;
        float iconX = 24 * S + 2 * S;
        float iconY = y + (rowH - iconSize) / 2f;
        drawIcon(icon, iconX, iconY, iconSize);
        float textX = iconX + iconSize + 15 * S;
        if (secondary == null) {
            g.setFont(font(19));
            g.setColor(Color.WHITE);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(primary, textX,
                    y + rowH / 2f + fm.getAscent() / 2f - 2);
        } else {
            g.setFont(font(19));
            g.setColor(Color.WHITE);
            FontMetrics fm = g.getFontMetrics();
            g.drawString(primary, textX, y + 30 * S);
            g.setFont(font(13));
            g.setColor(new Color(0x9A, 0x9A, 0x9A));
            g.drawString(secondary, textX, y + 50 * S);
        }
        y += rowH;
    }

    private void drawIcon(String name, float ox, float oy, float size) {
        float scale = size / 100f;
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(Math.max(2f, size * 0.045f),
                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (IconGeometry.Shape shape : IconGeometry.forName(name)) {
            float[] p = shape.p;
            java.awt.Shape awt = null;
            switch (shape.type) {
                case IconGeometry.LINE:
                    awt = new Line2D.Float(ox + p[0] * scale, oy + p[1] * scale,
                            ox + p[2] * scale, oy + p[3] * scale);
                    break;
                case IconGeometry.POLYLINE:
                case IconGeometry.POLYGON: {
                    Path2D path = new Path2D.Float();
                    path.moveTo(ox + p[0] * scale, oy + p[1] * scale);
                    for (int i = 2; i + 1 < p.length; i += 2) {
                        path.lineTo(ox + p[i] * scale, oy + p[i + 1] * scale);
                    }
                    if (shape.type == IconGeometry.POLYGON) path.closePath();
                    awt = path;
                    break;
                }
                case IconGeometry.CIRCLE:
                    awt = new Ellipse2D.Float(
                            ox + (p[0] - p[2]) * scale, oy + (p[1] - p[2]) * scale,
                            p[2] * 2 * scale, p[2] * 2 * scale);
                    break;
                case IconGeometry.ARC:
                    // Android angles sweep clockwise from east; AWT
                    // measures counter-clockwise, so negate both.
                    awt = new Arc2D.Float(
                            ox + (p[0] - p[2]) * scale, oy + (p[1] - p[2]) * scale,
                            p[2] * 2 * scale, p[2] * 2 * scale,
                            -p[3], -p[4], Arc2D.OPEN);
                    break;
                case IconGeometry.RECT:
                    awt = new Rectangle2D.Float(ox + p[0] * scale,
                            oy + p[1] * scale, p[2] * scale, p[3] * scale);
                    break;
                case IconGeometry.ROUNDRECT:
                    awt = new RoundRectangle2D.Float(ox + p[0] * scale,
                            oy + p[1] * scale, p[2] * scale, p[3] * scale,
                            p[4] * 2 * scale, p[4] * 2 * scale);
                    break;
                default:
                    break;
            }
            if (awt != null) {
                if (shape.filled) g.fill(awt);
                else g.draw(awt);
            }
        }
    }

    private List<String> wrap(String text, float maxWidth) {
        List<String> lines = new ArrayList<String>();
        FontMetrics fm = g.getFontMetrics();
        for (String paragraph : text.split("\n")) {
            StringBuilder line = new StringBuilder();
            for (String word : paragraph.split(" ")) {
                String candidate = line.length() == 0
                        ? word : line + " " + word;
                if (fm.stringWidth(candidate) > maxWidth
                        && line.length() > 0) {
                    lines.add(line.toString());
                    line = new StringBuilder(word);
                } else {
                    line = new StringBuilder(candidate);
                }
            }
            lines.add(line.toString());
        }
        return lines;
    }
}
