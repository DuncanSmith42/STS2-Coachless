package coachless.ui;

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
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.*;


// The relics you hold, as small icons. Hover one for a tooltip of what it does; click one to pin its
public class RelicsPanel extends JPanel {
    private static final Color ACCENT = new Color(0x7C9CFF);
    private static final int TILE = 38;      // size of one icon tile
    private static final int ICON = 30;      // the picture inside it

    private static final Map<String, Color> RARITY = Map.of(
            "Starter", new Color(0x9AA4B2),
            "Common", new Color(0xD5DAE1),
            "Uncommon", new Color(0x6CB4FF),
            "Rare", new Color(0xF2C14E),
            "Ancient", new Color(0xC79BFF),
            "Event", new Color(0x6FDC8C),
            "Shop", new Color(0xFB923C));

    private static final Map<String, String> TAG_COLORS = Map.of(
            "gold", "#F2C14E", "blue", "#6CB4FF", "red", "#FF7A7A", "green", "#6FDC8C", "purple", "#C79BFF");

    private static final String PREF_COMBAT_ONLY = "relicsCombatOnly";
    private final Preferences prefs = Preferences.userNodeForPackage(RelicsPanel.class);

    private final JLabel title = new JLabel("RELICS");
    private final JCheckBox combatOnly = new JCheckBox("Combat relics only", true);
    private final JPanel grid = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 4));
    private final JLabel detail = new JLabel(" ");
    private final Map<String, BufferedImage> pictures = new HashMap<>();
    private final List<Tile> tiles = new ArrayList<>();

    private List<String> shownIds = null;
    private String shownCharacter = "";
    private int lastWidth;

    public RelicsPanel() {
        super(new BorderLayout(0, 2));
        setOpaque(false);

        title.setFont(title.getFont().deriveFont(Font.BOLD, 13f));
        title.setForeground(UIManager.getColor("Label.disabledForeground"));
        grid.setOpaque(false);
        detail.setVerticalAlignment(SwingConstants.TOP);

        combatOnly.setSelected(prefs.getBoolean(PREF_COMBAT_ONLY, true));
        combatOnly.setOpaque(false);
        combatOnly.setToolTipText("Hide relics that don't affect fights (gold, shop, rest site and reward relics...)");
        combatOnly.addActionListener(e -> {
            prefs.putBoolean(PREF_COMBAT_ONLY, combatOnly.isSelected());
            rebuild();
        });
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(title, BorderLayout.WEST);
        top.add(combatOnly, BorderLayout.EAST);

        add(top, BorderLayout.NORTH);
        add(grid, BorderLayout.CENTER);
        add(detail, BorderLayout.SOUTH);

        ToolTipManager.sharedInstance().setInitialDelay(120);
        ToolTipManager.sharedInstance().setDismissDelay(30000);

        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentResized(java.awt.event.ComponentEvent e) {
                if (getWidth() != lastWidth) {
                    lastWidth = getWidth();
                    grid.revalidate();
                }
            }
        });
        setRelics(null, null);
    }

    // Redraws the icons at the current window scale (BattleView.px).
    public void rescale() { rebuild(); }

    // Shows these relics (ids without the "RELIC." prefix, as in CurrentRun) for this character.
    public void setRelics(List<String> relicIds, String characterId) {
        List<String> ids = relicIds == null ? List.of() : relicIds;
        String character = characterId == null ? "" : characterId;
        if (ids.equals(shownIds) && character.equals(shownCharacter)) return;   // nothing changed
        shownIds = List.copyOf(ids);
        shownCharacter = character;
        rebuild();
    }

    // Draws the icons for shownIds, leaving out non-combat relics when the box is ticked
    private void rebuild() {
        List<String> ids = shownIds == null ? List.of() : shownIds;
        List<String> visible = new ArrayList<>();
        for (String id : ids) {
            if (!combatOnly.isSelected() || RelicCatalog.isCombat(id)) visible.add(id);
        }

        selectedTile = null;
        grid.removeAll();
        tiles.clear();
        for (String id : visible) {
            Tile t = new Tile(RelicCatalog.get(id), shownCharacter);
            tiles.add(t);
            grid.add(t);
        }

        int hidden = ids.size() - visible.size();
        title.setText(ids.isEmpty() ? "RELICS" : "RELICS  -  " + visible.size()
                + (hidden > 0 ? "  (" + hidden + " hidden)" : ""));
        if (ids.isEmpty()) {
            detail.setText(htmlLine("No relics yet."));
        } else if (!RelicCatalog.isLoaded()) {
            detail.setText(htmlLine("relics.json was not found, so descriptions and pictures are missing. "
                    + "Put it in src/main/resources."));
        } else if (visible.isEmpty()) {
            detail.setText(htmlLine("None of your relics affect combat. Untick the box to see all of them."));
        } else {
            detail.setText(htmlLine(""));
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

    // Turns the game's tags into HTML: [gold]x[/gold] -> colored text, [energy:2] -> "2 Energy", [star:3] -> "3 Stars". 
    static String toHtml(String markup) {
        String s = markup.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        s = replaceCounts(s, "energy", "Energy", "Energy");
        s = replaceCounts(s, "star", "Star", "Stars");
        for (Map.Entry<String, String> e : TAG_COLORS.entrySet()) {
            s = s.replace("[" + e.getKey() + "]", "<span style='color:" + e.getValue() + "'>").replace("[/" + e.getKey() + "]", "</span>");
        }
        // drop any tag we don't know
        s = s.replaceAll("\\[/?[a-zA-Z_]+(:[^\\]]*)?\\]", "");     // drop any tag we don't know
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

    /** Name, rarity and description as HTML (used for both the tooltip and the pinned details). */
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
            this.img = picture(info.imageFor(character), BattleView.px(ICON));
            setPreferredSize(new Dimension(BattleView.px(TILE), BattleView.px(TILE)));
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
            ? ""
            : card(t.info, t.character, 420));
    }
}