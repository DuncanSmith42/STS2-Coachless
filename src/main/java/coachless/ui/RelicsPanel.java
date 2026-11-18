package coachless.ui;

import coachless.data.CurrentRun;
import coachless.data.RelicCatalog;
import coachless.data.RelicInfo;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.*;

// The relics you hold, as small icons. Hover one for a tooltip of what it does; click one to pin its
// details underneath. Call setRun(...) whenever the run changes (it only rebuilds if the relics changed).
public class RelicsPanel extends JPanel {
    private static final Color ACCENT = new Color(0x7C9CFF);
    private static final int TILE = 52;
    private static final int ICON = 40;

    private static final Map<String, Color> RARITY = Map.of(
        "Starter", new Color(0x9AA4B2),
        "Common", new Color(0xD5DAE1),
        "Uncommon", new Color(0x6CB4FF),
        "Rare", new Color(0xF2C14E),
        "Ancient", new Color(0xC79BFF),
        "Event", new Color(0x6FDC8C),
        "Shop", new Color(0xFB923C));

    private static final Map<String, String> TAG_COLORS = Map.of("gold", "#F2C14E", "blue", "#6CB4FF", 
        "red", "#FF7A7A", "green", "#6FDC8C", "purple", "#C79BFF");

    private final JLabel title = new JLabel("RELICS");
    private final JPanel grid = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 8));
    private final JLabel detail = new JLabel(" ");
    private final Map<String, BufferedImage> pictures = new HashMap<>();
    private final List<Tile> tiles = new ArrayList<>();

    private List<String> shownIds = List.of();
    private String shownCharacter = "";
    private int lastWidth;

    public RelicsPanel() {
        super(new BorderLayout(0, 6));
        setOpaque(false);

        title.setFont(title.getFont().deriveFont(Font.BOLD, 13f));
        title.setForeground(UIManager.getColor("Label.disabledForeground"));
        grid.setOpaque(false);
        detail.setVerticalAlignment(SwingConstants.TOP);

        add(title, BorderLayout.NORTH);
        add(grid, BorderLayout.CENTER);
        add(detail, BorderLayout.SOUTH);

        // tooltips: show quickly and stay up while you read
        ToolTipManager.sharedInstance().setInitialDelay(120);
        ToolTipManager.sharedInstance().setDismissDelay(30000);

        // re-wrap the rows when the width changes
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                if (getWidth() != lastWidth) {
                    lastWidth = getWidth();
                    grid.revalidate();
                }
            }
        });
        setRun(null);
    }

    // Shows the relics of this run (null = no run)
    public void setRun(CurrentRun run) {
        List<String> ids = run == null ? List.of() : run.relicIds;
        String character = run == null ? "" : run.characterId;
        if (ids.equals(shownIds) && character.equals(shownCharacter)) return;
        shownIds = List.copyOf(ids);
        shownCharacter = character;

        grid.removeAll();
        tiles.clear();
        for (String id : ids) {
            Tile t = new Tile(RelicCatalog.get(id), character);
            tiles.add(t);
            grid.add(t);
        }
        title.setText(ids.isEmpty() ? "RELICS" : "RELICS  -  " + ids.size());
        if (ids.isEmpty()) {
            detail.setText(htmlLine("No relics yet."));
        } else if (!RelicCatalog.isLoaded()) {
            detail.setText(htmlLine("relics.json was not found, so descriptions and pictures are missing. "
                    + "Put it in src/main/resources/descriptions."));
        } else {
            detail.setText(htmlLine("Hover a relic to see what it does. Click one to pin its details here."));
        }
        revalidate();
        repaint();
    }

    @Override public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }


    private static String htmlLine(String text) {
        Color c = UIManager.getColor("Label.disabledForeground");
        String hex = c == null ? "#888888" : String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
        return "<html><div style='width:420px;color:" + hex + "'>" + text + "</div></html>";
    }

    // Turns the game's tags into HTML: [gold]x[/gold] -> colored text, [energy:2] -> "2 Energy", [star:3] -> "3 Stars"
    static String toHtml(String markup) {
        String s = markup.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        s = replaceCounts(s, "energy", "Energy", "Energy");
        s = replaceCounts(s, "star", "Star", "Stars");
        for (Map.Entry<String, String> e : TAG_COLORS.entrySet()) {
            s = s.replace("[" + e.getKey() + "]", "<span style='color:" + e.getValue() + "'>")
                    .replace("[/" + e.getKey() + "]", "</span>");
        }
        s = s.replaceAll("\\[/?[a-zA-Z_]+(:[^\\]]*)?\\]", "");
        return s.replace("\n", "<br>");
    }

    private static String replaceCounts(String s, String tag, String one, String many) {
        Matcher m = Pattern.compile("\\[" + tag + ":(\\d+)\\]").matcher(s);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            int n = Integer.parseInt(m.group(1));
            m.appendReplacement(out, n + " " + (n == 1 ? one : many));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static Color rarityColor(RelicInfo info) {
        return RARITY.getOrDefault(info.rarityShort(), new Color(0x9AA4B2));
    }

    private static String hex(Color c) {
        return String.format("#%02x%02x%02x", c.getRed(), c.getGreen(), c.getBlue());
    }

    // Name, rarity and description as HTML
    private static String card(RelicInfo info, String character, int width) {
        String rarity = info.rarityShort().isEmpty() ? "" :
                "<div style='color:" + hex(rarityColor(info)) + "'>" + info.rarityShort() + " relic</div>";
        return "<html><div style='width:" + width + "px'><b style='font-size:110%'>" + toHtml(info.nameFor(character))
                + "</b>" + rarity + "<div style='margin-top:4px'>" + toHtml(info.description()) + "</div></div></html>";
    }

    private BufferedImage picture(String path, int size) {
        if (path == null || path.isEmpty()) return null;
        BufferedImage raw = pictures.computeIfAbsent(path, p -> {
            try (InputStream in = RelicsPanel.class.getResourceAsStream(p)) {
                return in == null ? null : ImageIO.read(in);
            } catch (Exception e) {
                return null;
            }
        });
        return raw == null ? null : MapArt.fit(raw, size);
    }

    private class Tile extends JComponent {
        private final RelicInfo info;
        private final String character;
        private final BufferedImage img;
        private boolean hover;

        Tile(RelicInfo info, String character) {
            this.info = info;
            this.character = character;
            this.img = picture(info.imageFor(character), ICON);
            setPreferredSize(new Dimension(TILE, TILE));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(card(info, character, 300));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) { select(Tile.this); }
            });
        }

        boolean selected() { return selectedTile == this; }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            Color panel = UIManager.getColor("Panel.background");
            g.setColor(hover ? panel.brighter().brighter() : panel.brighter());
            g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);

            g.setColor(selected() ? ACCENT : rarityColor(info));
            g.setStroke(new BasicStroke(selected() ? 3f : 2f));
            g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 12, 12);

            if (img != null) {
                g.drawImage(img, (getWidth() - img.getWidth()) / 2, (getHeight() - img.getHeight()) / 2, null);
            } else {
                // no picture found: show the first letters of the name
                String t = info.nameFor(character).replaceAll("[^A-Za-z ]", "");
                String initials = t.isBlank() ? "?" : t.trim().substring(0, 1) + (t.contains(" ") ? t.substring(t.indexOf(' ') + 1, t.indexOf(' ') + 2) : "");
                g.setFont(getFont().deriveFont(Font.BOLD, 16f));
                g.setColor(UIManager.getColor("Label.foreground"));
                FontMetrics fm = g.getFontMetrics();
                g.drawString(initials, (getWidth() - fm.stringWidth(initials)) / 2, (getHeight() + fm.getAscent()) / 2 - 3);
            }
            g.dispose();
        }
    }

    private Tile selectedTile;

    private void select(Tile t) {
        selectedTile = selectedTile == t ? null : t;
        for (Tile x : tiles) x.repaint();
        detail.setText(selectedTile == null
                ? htmlLine("Hover a relic to see what it does. Click one to pin its details here.")
                : card(t.info, t.character, 420));
    }
}