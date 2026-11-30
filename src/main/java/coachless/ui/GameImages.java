package coachless.ui;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Loads PNGs from src/main/resources/images/<folder>/<name>.png and scales them nicely.
 * Everything is cached, and a missing picture just returns null (callers draw a fallback).
 */
final class GameImages {
    private static final Object MISSING = new Object();
    private static final Map<String, Object> originals = new HashMap<>();
    private static final Map<String, BufferedImage> scaled = new HashMap<>();

    private GameImages() { }

    /** The first of the given names that exists in /images/<folder>/, or null. */
    static synchronized BufferedImage get(String folder, String... names) {
        for (String n : names) {
            if (n == null || n.isEmpty()) continue;
            String path = "/images/" + folder + "/" + n.toLowerCase(Locale.ROOT) + ".png";
            Object o = originals.get(path);
            if (o == null) {
                o = MISSING;
                try (InputStream in = GameImages.class.getResourceAsStream(path)) {
                    if (in != null) {
                        BufferedImage img = ImageIO.read(in);
                        if (img != null) o = img;
                    }
                } catch (Exception ignored) {
                    // unreadable file counts as missing
                }
                originals.put(path, o);
            }
            if (o instanceof BufferedImage img) return img;
        }
        return null;
    }

    /** The image shrunk (keeping its shape) to fit inside w x h. Never enlarged past 2x. */
    static synchronized BufferedImage fit(BufferedImage src, int w, int h) {
        if (src == null || w <= 0 || h <= 0) return null;
        double s = Math.min(2.0, Math.min(w / (double) src.getWidth(), h / (double) src.getHeight()));
        int tw = Math.max(1, (int) Math.round(src.getWidth() * s));
        int th = Math.max(1, (int) Math.round(src.getHeight() * s));
        String key = System.identityHashCode(src) + ":" + tw + "x" + th;
        BufferedImage hit = scaled.get(key);
        if (hit != null) return hit;

        BufferedImage cur = src;
        int cw = src.getWidth(), ch = src.getHeight();
        do {   // halve in steps for a smooth result, then do the last step exactly
            cw = Math.max(tw, cw / 2);
            ch = Math.max(th, ch / 2);
            if (cw < tw * 2 || ch < th * 2) { cw = tw; ch = th; }
            BufferedImage next = new BufferedImage(cw, ch, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(cur, 0, 0, cw, ch, null);
            g.dispose();
            cur = next;
        } while (cw != tw || ch != th);
        scaled.put(key, cur);
        return cur;
    }

    /** Draws the image centred in the box (x, y, w, h). Returns false if there was no image. */
    static boolean draw(Graphics2D g, BufferedImage src, int x, int y, int w, int h) {
        BufferedImage img = fit(src, w, h);
        if (img == null) return false;
        g.drawImage(img, x + (w - img.getWidth()) / 2, y + (h - img.getHeight()) / 2, null);
        return true;
    }
}
