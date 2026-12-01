package coachless.ui;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;


// Loads PNGs from src/main/resources/images/<folder>/<name>.png and scales them nicely.
// Recently used pictures are kept in memory up to a limit; older ones are dropped and read again when
// needed. A missing picture just returns null (callers draw a fallback).

final class GameImages {
    private static final int MAX_SIDE = 512;                    // bigger pictures are shrunk when loaded
    private static final long MAX_BYTES = 64L * 1024 * 1024;    // total size of the pictures kept
    private static final int MAX_SIZES = 8;                     // scaled copies kept per picture

    private static final Set<String> missing = new HashSet<>();
    // path -> picture, least recently used first (that's what "true" does)
    private static final Map<String, BufferedImage> originals = new LinkedHashMap<>(64, 0.75f, true);
    private static long originalBytes;
    // picture -> its scaled copies. Weak: once nothing uses a picture, its copies can be freed too.
    private static final Map<BufferedImage, Map<String, BufferedImage>> scaled = new WeakHashMap<>();

    private GameImages() { }

    // The first of the given names that exists in /images/<folder>/, or null.
    static synchronized BufferedImage get(String folder, String... names) {
        for (String n : names) {
            if (n == null || n.isEmpty()) continue;
            String path = "/images/" + folder + "/" + n.toLowerCase(Locale.ROOT) + ".png";
            BufferedImage img = load(path);
            if (img != null) return img;
        }
        return null;
    }

    // The picture at this resource path ("/images/relics/anchor.png"), or null.
    static synchronized BufferedImage load(String path) {
        BufferedImage img = originals.get(path);
        if (img != null || missing.contains(path)) return img;
        try (InputStream in = GameImages.class.getResourceAsStream(path)) {
            if (in != null) img = ImageIO.read(in);
        } catch (Exception ignored) {
            // unreadable file counts as missing
        }
        if (img == null) {
            missing.add(path);
            return null;
        }
        if (Math.max(img.getWidth(), img.getHeight()) > MAX_SIDE) img = resize(img, MAX_SIDE, MAX_SIDE);
        originals.put(path, img);
        originalBytes += bytes(img);

        // over the limit: drop the pictures that haven't been used for the longest time
        Iterator<BufferedImage> oldest = originals.values().iterator();
        while (originalBytes > MAX_BYTES && originals.size() > 1) {
            originalBytes -= bytes(oldest.next());
            oldest.remove();
        }
        return img;
    }

    // At most 4 bytes per pixel (red, green, blue, transparency)
    private static long bytes(BufferedImage img) {
        return 4L * img.getWidth() * img.getHeight();
    }

    // An empty map for one picture's scaled copies. It keeps only the most recently used sizes.
    static Map<String, BufferedImage> newSizes() {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
                return size() > MAX_SIZES;
            }
        };
    }

    // The image shrunk (keeping its shape) to fit inside w x h. Never enlarged past 2x.
    static synchronized BufferedImage fit(BufferedImage src, int w, int h) {
        if (src == null || w <= 0 || h <= 0) return null;
        return scaled.computeIfAbsent(src, k -> newSizes()).computeIfAbsent(w + "x" + h, k -> resize(src, w, h));
    }

    // Always makes a new image, so a scaled copy never keeps its original in memory.
    private static BufferedImage resize(BufferedImage src, int w, int h) {
        double s = Math.min(2.0, Math.min(w / (double) src.getWidth(), h / (double) src.getHeight()));
        int tw = Math.max(1, (int) Math.round(src.getWidth() * s));
        int th = Math.max(1, (int) Math.round(src.getHeight() * s));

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
        return cur;
    }

        // ---- small icons for long lists (Cards / Relics tabs) ----------------------

    private static final int MAX_THUMBS = 1500;   // 40x30 icons are ~5 KB each, so this is only a few MB
    private static final Object THUMB_LOCK = new Object();
    private static final Map<String, BufferedImage> thumbs = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
            return size() > MAX_THUMBS;
        }
    };

    /** A small icon (fits in w x h) of the first of the names that exists in /images/<folder>/, or null. */
    static BufferedImage thumbnail(String folder, int w, int h, String... names) {
        for (String n : names) {
            if (n == null || n.isEmpty()) continue;
            BufferedImage img = thumbnail("/images/" + folder + "/" + n.toLowerCase(Locale.ROOT) + ".png", w, h);
            if (img != null) return img;
        }
        return null;
    }


    // A small icon (fits in w x h) of the picture at this resource path, or null.
    // Unlike load(), the full picture is never kept: the file is decoded at a reduced size (every 2nd / 4th...pixel) 
    // and shrunk straight to the icon, so a 900 KB card picture costs a few KB once loaded.
    // Safe to call from a background thread.
    static BufferedImage thumbnail(String path, int w, int h) {
        if (path == null || path.isEmpty() || w <= 0 || h <= 0) return null;
        String key = path + "@" + w + "x" + h;
        synchronized (THUMB_LOCK) {
            BufferedImage hit = thumbs.get(key);
            if (hit != null) return hit;
        }
        synchronized (GameImages.class) {
            if (missing.contains(path)) return null;
        }
        BufferedImage small = null;
        try (InputStream in = GameImages.class.getResourceAsStream(path);
             ImageInputStream iis = in == null ? null : ImageIO.createImageInputStream(in)) {
            Iterator<ImageReader> readers = iis == null ? null : ImageIO.getImageReaders(iis);
            if (readers != null && readers.hasNext()) {
                ImageReader reader = readers.next();
                try {
                    reader.setInput(iis, true, true);
                    int sw = reader.getWidth(0), sh = reader.getHeight(0);
                    // skip pixels while decoding, but keep at least 2x the icon size so it still looks smooth
                    int step = Math.max(1, Math.min(sw / (w * 2), sh / (h * 2)));
                    ImageReadParam param = reader.getDefaultReadParam();
                    param.setSourceSubsampling(step, step, 0, 0);
                    small = resize(reader.read(0, param), w, h);
                } finally {
                    reader.dispose();
                }
            }
        } catch (Exception ignored) {
            // unreadable file counts as missing
        }
        if (small == null) {
            synchronized (GameImages.class) { missing.add(path); }
            return null;
        }
        synchronized (THUMB_LOCK) { thumbs.put(key, small); }
        return small;
    }

    // Draws the image centred in the box (x, y, w, h). Returns false if there was no image.
    static boolean draw(Graphics2D g, BufferedImage src, int x, int y, int w, int h) {
        BufferedImage img = fit(src, w, h);
        if (img == null) return false;
        g.drawImage(img, x + (w - img.getWidth()) / 2, y + (h - img.getHeight()) / 2, null);
        return true;
    }
}
