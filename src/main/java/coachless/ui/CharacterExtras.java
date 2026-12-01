package coachless.ui;

import coachless.data.CombatState;
import coachless.data.GameData;
import coachless.data.Json;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static coachless.ui.BattleView.pt;
import static coachless.ui.BattleView.px;

// The extra things some characters have in a fight, drawn for the battle view:
// - the Regent's stars (a badge next to energy) and the star cost on Regent cards
// - the Defect's orbs (up to 10 slots, the first one is evoked next)
// The Necrobinder's Osty is drawn by BattleView itself, like a small enemy but on your side.
final class CharacterExtras {
    static final int MAX_ORB_SLOTS = 10;
    private static final Color STAR_TOP = new Color(0xB8E6FF), STAR_BOTTOM = new Color(0x4FA3E0);

    private CharacterExtras() { }

    // ---- stars ---------------------------------------------------------------

    // Whether to show the star badge: the Regent, or anyone who somehow has stars
    static boolean showsStars(CombatState s) {
        return s.stars > 0 || (s.stars >= 0 && GameData.bareId(s.character).equals("REGENT"));
    }

    // Stars this card costs: the live value from the mod, else cards.json. "" if it doesn't cost stars.
    static String starCost(CombatState.Card c, Map<String, Object> info) {
        if (!c.starCost().isEmpty()) return c.starCost();
        if (Boolean.TRUE.equals(info.get("is_x_star_cost"))) return "X";
        return info.get("star_cost") instanceof Number n && n.intValue() >= 0 ? String.valueOf(n.intValue()) : "";
    }

    // "Attack  -  costs 1" plus " + 2 stars" when the card also spends stars
    static String costText(String energyCost, String starCost) {
        String text = energyCost.isEmpty() ? "" : "costs " + energyCost;
        if (!starCost.isEmpty()) {
            String stars = starCost + ("1".equals(starCost) ? " star" : " stars");
            text = text.isEmpty() ? "costs " + stars : text + " + " + stars;
        }
        return text;
    }

    // A light blue five-pointed star with a number on it, centered in the box (x, y, size).
    static void paintStar(Graphics2D g, String text, int x, int y, int size, float fontSize) {
        Shape star = starShape(x + size / 2.0, y + size / 2.0, size / 2.0, size / 4.4);
        g.setPaint(new GradientPaint(0, y, STAR_TOP, 0, y + size, STAR_BOTTOM));
        g.fill(star);
        g.setColor(new Color(0x1E2230));
        g.setStroke(new BasicStroke(1.2f));
        g.draw(star);
        g.setFont(UIManager.getFont("Label.font").deriveFont(Font.BOLD, fontSize));
        FontMetrics fm = g.getFontMetrics();
        int tx = x + (size - fm.stringWidth(text)) / 2, ty = y + size / 2 + (fm.getAscent() - fm.getDescent()) / 2 + 1;
        g.setColor(new Color(0x10304A));   // thin dark edge so the white number reads on the light star
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) if (dx != 0 || dy != 0) g.drawString(text, tx + dx, ty + dy);
        g.setColor(Color.WHITE);
        g.drawString(text, tx, ty);
    }

    private static Shape starShape(double cx, double cy, double outer, double inner) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < 10; i++) {
            double r = i % 2 == 0 ? outer : inner;
            double a = -Math.PI / 2 + i * Math.PI / 5;
            double px = cx + r * Math.cos(a), py = cy + r * Math.sin(a);
            if (i == 0) p.moveTo(px, py); else p.lineTo(px, py);
        }
        p.closePath();
        return p;
    }

    // A small star with the cost, for the pile chips (Falling Star  [2]).
    static Icon starIcon(String cost, int size) {
        return new Icon() {
            @Override public void paintIcon(Component c, Graphics g0, int x, int y) {
                Graphics2D g = smooth(g0);
                paintStar(g, cost, x, y, size, size * 0.55f);
                g.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    // The star counter next to the energy badge.
    static class StarBadge extends JComponent {
        private final int stars;

        StarBadge(int stars) {
            this.stars = stars;
            setPreferredSize(new Dimension(px(26), px(26)));
            setToolTipText("Stars: " + stars + " (spent by Regent cards with a star cost)");
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            paintStar(g, String.valueOf(stars), 0, 0, getWidth(), pt(12f));
            g.dispose();
        }
    }

    // ---- orbs ----------------------------------------------------------------

    // Whether to show the orb row: the Defect, or anyone with orb slots
    static boolean showsOrbs(CombatState s) {
        return s.orbSlots > 0 || !s.orbs.isEmpty();
    }

    // The orb slots as small icons, wrapping at the given width. The rightmost orb is evoked next.
    // Hover an orb for what it does with the current numbers.
    static JComponent orbRow(CombatState s, int width) {
        int slots = Math.min(MAX_ORB_SLOTS, Math.max(s.orbSlots, s.orbs.size()));
        int size = px(26), gap = 3;
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, gap, gap)) {
            @Override public Dimension getMaximumSize() { return new Dimension(width, getPreferredSize().height); }
            @Override public Dimension getPreferredSize() {
                int perRow = Math.max(1, (width - gap) / (size + gap));
                int rows = Math.max(1, (getComponentCount() + perRow - 1) / perRow);
                return new Dimension(width, rows * (size + gap) + gap);
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        // Like the game: orbs fill from the right, so the oldest orb (the next one to be evoked) is the
        // rightmost and empty slots are on the left
        for (int pos = slots - 1; pos >= 0; pos--) {
            row.add(new OrbIcon(pos < s.orbs.size() ? s.orbs.get(pos) : null, pos == 0, size));
        }
        return row;
    }

    private static class OrbIcon extends JComponent {
        private final CombatState.Orb orb;
        private final BufferedImage img;
        private final boolean showNumber;

        OrbIcon(CombatState.Orb orb, boolean evokesNext, int size) {
            this.orb = orb;
            setPreferredSize(new Dimension(size, size));
            if (orb == null) {
                img = GameImages.get("orbs", "empty_orb");
                showNumber = false;
                setToolTipText("Empty orb slot");
                return;
            }
            Map<String, Object> info = GameData.orb(orb.id(), orb.name());
            String bare = GameData.bareId(orb.id()).toLowerCase(Locale.ROOT);
            img = GameImages.get("orbs", GameData.imageName(info, ""), bare, bare + "_orb");
            String raw = Json.str(info, "description_raw", "");
            showNumber = raw.contains("{Passive}");   // Plasma has no number of its own
            String name = !orb.name().isEmpty() ? orb.name() : Json.str(info, "name", BattleView.pretty(orb.id()));
            String text = raw.isEmpty() ? Json.str(info, "description", "")
                    : raw.replace("{Passive}", String.valueOf(orb.passive())).replace("{Evoke}", String.valueOf(orb.evoke()));
            text = text.replaceAll("\\{energyPrefix:energyIcons\\((\\d+)\\)}", "$1 Energy");
            setToolTipText(GameText.tooltip(name + " Orb", evokesNext ? "Rightmost: evoked next" : "", text));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int s = Math.min(getWidth(), getHeight());
            if (img != null) {
                BufferedImage fitted = GameImages.fit(img, s, s);
                g.drawImage(fitted, (s - fitted.getWidth()) / 2, (s - fitted.getHeight()) / 2, null);
            } else {
                // no picture: a coloured circle (or an outline for an empty slot)
                g.setColor(orb == null ? new Color(255, 255, 255, 90) : new Color(0x6FA8DC));
                if (orb == null) g.drawOval(2, 2, s - 5, s - 5); else g.fillOval(2, 2, s - 5, s - 5);
            }
            if (showNumber) {
                String t = String.valueOf(orb.passive());
                g.setFont(UIManager.getFont("Label.font").deriveFont(Font.BOLD, pt(11f)));
                FontMetrics fm = g.getFontMetrics();
                int tx = s - fm.stringWidth(t) - 1, ty = s - 2;
                g.setColor(Color.BLACK);   // outline so it reads on any orb colour
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) g.drawString(t, tx + dx, ty + dy);
                g.setColor(Color.WHITE);
                g.drawString(t, tx, ty);
            }
            g.dispose();
        }
    }

    // ---- card extras -------------------------------------------------------------

    private static final java.util.Set<String> OBVIOUS = java.util.Set.of("BLOCK", "ENERGY", "HIT_POINTS", "DECK",
            "DRAW_PILE", "DISCARD_PILE", "EXHAUST_PILE", "MONEY_POUCH", "POTION_SLOT");
    private static final java.util.regex.Pattern GOLD_TERM = java.util.regex.Pattern.compile("\\[gold\\]([A-Za-z ]+)\\[/gold\\]");

    // The card text plus what's on top of it: enchantment (Glam...), affliction, Replay, and what the
    // keywords and game terms in it mean (Exhaust, Retain, Channel, Evoke...) from keywords.json / glossary.json.
    static String withExtras(CombatState.Card c, String description) {
        StringBuilder sb = new StringBuilder(description == null ? "" : description);
        java.util.Set<String> explained = new java.util.LinkedHashSet<>();
        if (c.enchantment() != null) line(sb, "[purple]" + c.enchantment().name() + "[/purple]: " + c.enchantment().description());
        if (c.affliction() != null) line(sb, "[red]" + c.affliction().name() + "[/red]: " + c.affliction().description());
        if (c.plays() > 1) {
            line(sb, "[purple]Plays " + c.plays() + " times[/purple] (Replay " + c.replay() + ")");
            explained.add("REPLAY");
        }
        List<String> terms = new java.util.ArrayList<>(c.keywords());
        java.util.regex.Matcher m = GOLD_TERM.matcher(sb.toString());
        while (m.find()) terms.add(m.group(1).trim());
        boolean first = true;
        for (String t : terms) {
            Map<String, Object> info = GameData.term(t);
            String id = Json.str(info, "id", "");
            if (info.isEmpty() || OBVIOUS.contains(id) || !explained.add(id)) continue;
            if (first && sb.length() > 0) sb.append("\n");   // blank line before the definitions
            first = false;
            line(sb, "[gold]" + Json.str(info, "name", t) + "[/gold]: " + Json.str(info, "description", ""));
        }
        return sb.toString();
    }

    private static void line(StringBuilder sb, String text) {
        if (sb.length() > 0) sb.append("\n");
        sb.append(text);
    }

    // ---- shared ----------------------------------------------------------------

    private static Graphics2D smooth(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        return g;
    }
}
