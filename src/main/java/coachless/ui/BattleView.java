package coachless.ui;

import coachless.data.CombatState;
import coachless.data.CombatWatcher;
import coachless.data.GameData;
import coachless.data.Json;
import coachless.data.ModInstaller;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class BattleView extends JPanel {
    private static final Color ATTACK = new Color(0xF87171);
    private static final Color SKILL = new Color(0x7C9CFF);
    private static final Color POWER = new Color(0xFACC15);
    private static final Color OTHER = new Color(0x9AA4B2);
    private static final Color HP_RED = new Color(0xD9534F);
    private static final Color BLOCK_BLUE = new Color(0x5B8DEF);
    private static final Color BUFF = new Color(0x7EE08A);
    private static final Color DEBUFF = new Color(0xFF8A7A);
    private static final Color HIGHLIGHT = new Color(0x7C9CFF);

    private enum Pile { HAND, DRAW, DISCARD, EXHAUST }

    private final CombatWatcher watcher;
    private final ModInstaller installer;

    private final JLabel title = new JLabel("COMBAT");
    private final JLabel turnLabel = new JLabel(" ");
    private final JLabel modStatus = new JLabel(" ");
    private final JButton installBtn = new JButton("Install combat tracker");
    private final JButton folderBtn = new JButton("Change game folder...");
    private final JLabel emptyLabel = new JLabel(" ");
    private final JPanel enemiesBox = new JPanel(new WrapLayout(FlowLayout.LEFT, 12, 12));
    private final JPanel playerBox = new RoundPanel(new BorderLayout(16, 0));
    private Pile shownPile = Pile.HAND;
    private int ascension; //enemies hit harder from Ascension 9

    public BattleView(CombatWatcher watcher, ModInstaller installer) {
        this.watcher = watcher;
        this.installer = installer;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setOpaque(false);

        title.setFont(title.getFont().deriveFont(Font.BOLD, 13f));
        title.setForeground(muted());
        turnLabel.setFont(turnLabel.getFont().deriveFont(Font.BOLD, 13f));
        modStatus.setForeground(muted());
        emptyLabel.setForeground(muted());
        installBtn.addActionListener(e -> onInstall());
        folderBtn.addActionListener(e -> onChangeFolder());
        folderBtn.putClientProperty("JButton.buttonType", "borderless");

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setOpaque(false);
        left.add(title);
        left.add(Box.createHorizontalStrut(12));
        left.add(turnLabel);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        right.setOpaque(false);
        right.add(modStatus);
        right.add(installBtn);
        right.add(folderBtn);
        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(left, BorderLayout.WEST);
        top.add(right, BorderLayout.EAST);
        top.setMaximumSize(new Dimension(Integer.MAX_VALUE, top.getPreferredSize().height));

        enemiesBox.setOpaque(false);
        playerBox.setBorder(BorderFactory.createEmptyBorder(14, 14, 14, 14));

        for (JComponent c : new JComponent[] { top, emptyLabel, enemiesBox, playerBox }) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        add(top);
        add(Box.createVerticalStrut(6));
        add(emptyLabel);
        add(enemiesBox);

        watcher.addListener(this::refresh);
        refresh();
    }

    @Override public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    // Your side of the fight (picture, HP, energy, powers, hand and piles). LivePanel places it under your player.
    public JComponent playerPanel() { return playerBox; }

    // Enemies use their Ascension damage numbers (monsters.json "ascension") from Ascension 9 up. */
    public void setAscension(int level) {
        if (level == ascension) return;
        ascension = level;
        refresh();
    }

    // The character in the current fight
    public String fightCharacter() {
        CombatState s = watcher.current();
        return s == null ? null : GameData.bareId(s.character);
    }

    private void refresh() {
        updateInstallRow();
        CombatState s = watcher.current();
        enemiesBox.removeAll();
        playerBox.removeAll();

        boolean fight = s != null;
        emptyLabel.setVisible(!fight);
        enemiesBox.setVisible(fight);
        playerBox.setVisible(fight);
        if (!fight) {
            turnLabel.setText(" ");
            emptyLabel.setText(emptyMessage());
        } else {
            turnLabel.setText("Turn " + s.round + "  -  " + (s.enemyTurn ? "enemy turn" : "your turn"));
            for (CombatState.Enemy e : s.enemies) enemiesBox.add(new EnemyView(e, s.powers, ascension >= 9));
            buildPlayer(s);
        }
        revalidate();
        repaint();
        playerBox.revalidate();
        playerBox.repaint();
    }

    private String emptyMessage() {
        switch (installer.status()) {
            case INSTALLED:
                return watcher.modIsReporting()
                        ? "No fight right now. The battle shows up here when one starts."
                        : "Waiting for the game. Start Slay the Spire 2 and enter a fight.";
            case NO_BUNDLED_FILES:
                return watcher.modIsReporting()
                        ? "No fight right now. The battle shows up here when one starts."
                        : "Waiting for the CoachlessLive mod (start the game with the mod installed).";
            default:
                return "Install the combat tracker to see the fight here: enemies, intents, your hand and piles.";
        }
    }

    // ================= player ==================================================

    private void buildPlayer(CombatState s) {
        // left column: picture, HP, energy, powers
        JPanel col = column();
        String charId = GameData.bareId(s.character);
        BufferedImage portrait = GameImages.get("characters", charId.toLowerCase(Locale.ROOT));
        col.add(new Portrait(portrait, pretty(charId), 150, 150));
        col.add(gap(4));
        JLabel name = new JLabel(pretty(charId));
        name.setFont(name.getFont().deriveFont(Font.BOLD, 13f));
        name.setAlignmentX(LEFT_ALIGNMENT);
        col.add(name);
        col.add(gap(4));
        col.add(new HpBar(s.hp, s.maxHp, s.block, 150));
        col.add(gap(6));
        col.add(new EnergyBadge(s.energy));
        if (!s.powers.isEmpty()) {
            col.add(gap(6));
            col.add(powerRow(s.powers, 150));
        }

        // right side: pile tabs + cards
        JPanel tabs = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        tabs.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        JPanel cards = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 8));
        cards.setOpaque(false);
        for (Pile p : Pile.values()) {
            List<CombatState.Card> list = pile(s, p);
            JToggleButton b = new JToggleButton(label(p) + "  " + list.size());
            b.putClientProperty("JButton.buttonType", "roundRect");
            b.setFocusable(false);
            b.setSelected(p == shownPile);
            b.addActionListener(e -> {
                shownPile = p;
                fillCards(cards, s);
            });
            group.add(b);
            tabs.add(b);
        }
        fillCards(cards, s);

        JPanel right = new JPanel(new BorderLayout(0, 10));
        right.setOpaque(false);
        right.add(tabs, BorderLayout.NORTH);
        right.add(cards, BorderLayout.CENTER);

        playerBox.add(col, BorderLayout.WEST);
        playerBox.add(right, BorderLayout.CENTER);
    }

    private void fillCards(JPanel box, CombatState s) {
        box.removeAll();
        List<CombatState.Card> list = pile(s, shownPile);
        if (list.isEmpty()) {
            JLabel none = new JLabel(label(shownPile) + " is empty.");
            none.setForeground(muted());
            box.add(none);
        } else if (shownPile == Pile.HAND) {
            for (CombatState.Card c : list) box.add(new CardTile(c, 1, true));
        } else {
            // same card several times -> one tile with a count
            Map<String, List<CombatState.Card>> groups = new LinkedHashMap<>();
            for (CombatState.Card c : list) {
                groups.computeIfAbsent(c.name() + (c.upgraded() ? "+" : ""), k -> new ArrayList<>()).add(c);
            }
            for (List<CombatState.Card> g : groups.values()) box.add(new CardTile(g.get(0), g.size(), false));
        }
        box.revalidate();
        box.repaint();
        // the parent BoxLayout needs to learn the new height
        SwingUtilities.invokeLater(playerBox::revalidate);
    }

    private static List<CombatState.Card> pile(CombatState s, Pile p) {
        switch (p) {
            case DRAW: return s.draw;
            case DISCARD: return s.discard;
            case EXHAUST: return s.exhaust;
            default: return s.hand;
        }
    }

    private static String label(Pile p) {
        switch (p) {
            case DRAW: return "Draw";
            case DISCARD: return "Discard";
            case EXHAUST: return "Exhaust";
            default: return "Hand";
        }
    }

    // ================= enemies =================================================

    /** One enemy: picture/HP/powers on the left, intent and move pattern on the right. */
    private static class EnemyView extends RoundPanel {
        EnemyView(CombatState.Enemy e, List<CombatState.Power> playerPowers, boolean ascDamage) {
            super(new BorderLayout(14, 0));
            setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 14));
            Map<String, Object> info = GameData.monster(e.id(), e.name());

            JPanel col = column();
            BufferedImage img = GameImages.get("monsters", GameData.imageName(info, e.id()),
                    GameData.bareId(e.id()).toLowerCase(Locale.ROOT));
            col.add(new Portrait(img, e.name(), 140, 140));
            col.add(gap(4));
            JLabel name = new JLabel(e.name());
            name.setFont(name.getFont().deriveFont(Font.BOLD, 13f));
            col.add(name);
            col.add(gap(4));
            col.add(new HpBar(e.hp(), e.maxHp(), e.block(), 140));
            if (!e.powers().isEmpty()) {
                col.add(gap(6));
                col.add(powerRow(e.powers(), 140));
            }
            add(col, BorderLayout.WEST);
            add(intentColumn(e, info, playerPowers, ascDamage), BorderLayout.CENTER);
        }

        @Override public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            return new Dimension(Math.max(d.width, 380), d.height);
        }
    }

    private static JPanel intentColumn(CombatState.Enemy e, Map<String, Object> info, List<CombatState.Power> playerPowers, boolean ascDamage) {
        JPanel col = column();
        col.add(caption("INTENT"));
        col.add(gap(4));
        JPanel now = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        now.setOpaque(false);
        if (e.intents().isEmpty()) {
            JLabel l = new JLabel("-");
            l.setForeground(muted());
            now.add(l);
        }
        for (CombatState.Intent i : e.intents()) now.add(new IntentIcon(i.type(), i.damage(), i.hits(), 40, true));
        now.setAlignmentX(LEFT_ALIGNMENT);
        col.add(now);

        List<Map<String, Object>> moves = new ArrayList<>();
        for (Object o : Json.list(info.get("moves"))) moves.add(Json.map(o));
        if (moves.isEmpty()) return col;

        col.add(gap(10));
        col.add(caption("MOVES"));
        col.add(gap(2));
        Map<String, Object> current = currentMove(moves, e.intents());
        Pattern pattern = pattern(info, moves);
        Damage dmg = Damage.of(e, playerPowers, ascDamage);
        for (Map<String, Object> m : pattern.order) col.add(moveRow(m, m == current, dmg));
        if (!pattern.footer.isEmpty()) {
            JLabel f = new JLabel(pattern.footer);
            f.setForeground(muted());
            f.setFont(f.getFont().deriveFont(11f));
            f.setAlignmentX(LEFT_ALIGNMENT);
            col.add(gap(2));
            col.add(f);
        }
        return col;
    }

    private static JComponent moveRow(Map<String, Object> move, boolean current, Damage dmg) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 1)) {
            @Override protected void paintComponent(Graphics g0) {
                if (current) {
                    Graphics2D g = (Graphics2D) g0.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(new Color(HIGHLIGHT.getRed(), HIGHLIGHT.getGreen(), HIGHLIGHT.getBlue(), 50));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                    g.dispose();
                }
                super.paintComponent(g0);
            }

            @Override public Dimension getMaximumSize() { return getPreferredSize(); }
        };
        row.setOpaque(false);
        String intent = Json.str(move, "intent", "Unknown");
        for (String part : intent.split("\\s*\\+\\s*")) row.add(new IntentIcon(part, 0, 0, 18, false));

        StringBuilder text = new StringBuilder("<html>");
        if (current) text.append("<b>");
        text.append(GameText.esc(Json.str(move, "name", "?")));
        if (current) text.append("</b>");
        String numbers = moveNumbers(move, dmg);
        if (!numbers.isEmpty()) text.append("&nbsp;&nbsp;<span style='color:#9AA4B2'>").append(numbers).append("</span>");
        JLabel l = new JLabel(text.append("</html>").toString());
        l.setFont(l.getFont().deriveFont(12f));
        row.add(l);
        row.setToolTipText(moveTooltip(move, dmg));
        row.setAlignmentX(LEFT_ALIGNMENT);
        return row;
    }

    private static String moveNumbers(Map<String, Object> move, Damage calc) {
        List<String> parts = new ArrayList<>();
        int base = calc.base(move);
        if (base >= 0) {
            int now = calc.apply(base);
            int hits = calc.hits(move);
            // red = hits harder than the base number, green = weaker
            String color = now > base ? "#FF8A7A" : now < base ? "#7EE08A" : null;
            String n = now + (hits > 1 ? "x" + hits : "") + " dmg";
            parts.add(color == null ? GameText.esc(n) : "<span style='color:" + color + "'>" + GameText.esc(n) + "</span>");
        }
        if (move.get("block") instanceof Number b) parts.add(GameText.esc(b.intValue() + " block"));
        for (Object o : Json.list(move.get("powers"))) {
            Map<String, Object> p = Json.map(o);
            String pid = Json.str(p, "power_id", "");
            String pname = Json.str(GameData.power(pid, null), "name", pretty(pid));
            int amt = p.get("amount") instanceof Number a ? a.intValue() : 0;
            String target = "player".equals(Json.str(p, "target", "")) ? " (you)" : "";
            parts.add(GameText.esc(pname + " " + amt + target));
        }
        return String.join(", ", parts);
    }

    private static String moveTooltip(Map<String, Object> move, Damage calc) {
        StringBuilder sb = new StringBuilder();
        int base = calc.base(move);
        if (base >= 0) {
            int hits = calc.hits(move);
            String x = hits > 1 ? "x" + hits : "";
            sb.append("Base damage ").append(base).append(x);
            String why = calc.explain();
            if (!why.isEmpty()) sb.append("\nRight now ").append(calc.apply(base)).append(x).append(" (").append(why).append(")");
            if (calc.ascension()) sb.append("\nAscension 9+ numbers");
        }
        return GameText.tooltip(Json.str(move, "name", "?"), Json.str(move, "intent", ""), sb.toString());
    }

    // What a move's damage would be right now, the way the game works it out:
    // (base + the enemy's Strength), x0.75 if the enemy is Weak, x1.5 if you are Vulnerable, rounded down.
    // It also checks the move the enemy is showing to tell whether this run uses the Ascension numbers.
    private record Damage(int strength, boolean weak, boolean vulnerable, boolean ascension) {
        static Damage of(CombatState.Enemy e, List<CombatState.Power> playerPowers, boolean ascDamage) {
            int str = amount(e.powers(), "STRENGTH");
            boolean weak = amount(e.powers(), "WEAK") > 0;
            boolean vuln = amount(playerPowers, "VULNERABLE") > 0;
            return new Damage(str, weak, vuln, ascDamage);
        }

        /** Base damage per hit from monsters.json, or -1 if the move doesn't attack. */
        int base(Map<String, Object> move) {
            Map<String, Object> d = Json.map(move.get("damage"));
            if (ascension && d.get("ascension") instanceof Number a) return a.intValue();
            return d.get("normal") instanceof Number n ? n.intValue() : -1;
        }

        int hits(Map<String, Object> move) {
            Map<String, Object> d = Json.map(move.get("damage"));
            if (ascension && d.get("hit_count_ascension") instanceof Number h) return h.intValue();
            return d.get("hit_count") instanceof Number h ? h.intValue() : 1;
        }

        int apply(int base) {
            double d = base + strength;
            if (weak) d *= 0.75;
            if (vulnerable) d *= 1.5;
            return Math.max(0, (int) Math.floor(d));
        }

        String explain() {
            List<String> parts = new ArrayList<>();
            if (strength != 0) parts.add((strength > 0 ? "+" : "") + strength + " Strength");
            if (weak) parts.add("enemy Weak -25%");
            if (vulnerable) parts.add("you are Vulnerable +50%");
            return String.join(", ", parts);
        }

        /** Amount of a power by id (STRENGTH or STRENGTH_POWER) or name, 0 if missing. */
        private static int amount(List<CombatState.Power> powers, String key) {
            for (CombatState.Power p : powers) {
                String id = GameData.bareId(p.id());
                if (id.endsWith("_POWER")) id = id.substring(0, id.length() - 6);
                if (id.equals(key) || p.name().equalsIgnoreCase(key)) return p.amount();
            }
            return 0;
        }
    }

    /** Which listed move matches what the enemy shows right now (null if we can't tell). */
    private static Map<String, Object> currentMove(List<Map<String, Object>> moves, List<CombatState.Intent> intents) {
        if (intents.isEmpty()) return null;
        Set<String> now = new HashSet<>();
        int perHit = 0, hits = 0;
        for (CombatState.Intent i : intents) {
            now.add(intentKey(i.type()));
            if (i.damage() > 0) { perHit = i.damage(); hits = Math.max(1, i.hits()); }
        }
        List<Map<String, Object>> same = new ArrayList<>();
        for (Map<String, Object> m : moves) {
            Set<String> kinds = new HashSet<>();
            for (String part : Json.str(m, "intent", "").split("\\s*\\+\\s*")) kinds.add(intentKey(part));
            if (kinds.equals(now)) same.add(m);
        }
        if (same.size() <= 1) return same.isEmpty() ? null : same.get(0);

        // several moves look alike: pick the one whose hit count and base damage are closest
        Map<String, Object> best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Map<String, Object> m : same) {
            Map<String, Object> d = Json.map(m.get("damage"));
            int h = d.get("hit_count") instanceof Number n ? n.intValue() : 1;
            int base = d.get("normal") instanceof Number n ? n.intValue() : 0;
            int asc = d.get("ascension") instanceof Number n ? n.intValue() : base;
            int score = (h == hits ? 0 : 1000) + Math.min(Math.abs(base - perHit), Math.abs(asc - perHit));
            if (score < bestScore) { bestScore = score; best = m; }
        }
        return best;
    }

    private record Pattern(List<Map<String, Object>> order, String footer) { }

    /** Moves in the order the enemy uses them (following attack_pattern), with a note on what repeats. */
    private static Pattern pattern(Map<String, Object> info, List<Map<String, Object>> moves) {
        Map<String, Map<String, Object>> moveById = new LinkedHashMap<>();
        for (Map<String, Object> m : moves) moveById.put(Json.str(m, "id", ""), m);

        Map<String, Object> ap = Json.map(info.get("attack_pattern"));
        Map<String, Map<String, Object>> stateById = new LinkedHashMap<>();
        for (Object o : Json.list(ap.get("states"))) {
            Map<String, Object> st = Json.map(o);
            stateById.put(Json.str(st, "id", ""), st);
        }

        List<Map<String, Object>> order = new ArrayList<>();
        String footer = "";
        String initial = Json.str(ap, "initial_move", "");
        Map<String, Object> st = null;
        for (Map<String, Object> s : stateById.values()) {
            if (initial.equals(Json.str(s, "move_id", ""))) { st = s; break; }
        }
        Set<String> seen = new HashSet<>();
        boolean linked = false;
        while (st != null) {
            String sid = Json.str(st, "id", "");
            if (!seen.add(sid)) {
                Map<String, Object> m = moveById.get(Json.str(st, "move_id", ""));
                footer = order.size() <= 1 ? "Repeats every turn"
                        : "Then repeats from " + (m == null ? "the start" : Json.str(m, "name", "?"));
                break;
            }
            Map<String, Object> m = moveById.get(Json.str(st, "move_id", ""));
            if (m != null && !order.contains(m)) order.add(m);
            String next = Json.str(st, "next", "");
            if (next.isEmpty()) break;
            linked = true;
            st = stateById.get(next);
        }
        for (Map<String, Object> m : moves) if (!order.contains(m)) order.add(m);
        if (!linked && moves.size() > 1) footer = "Order varies";
        return new Pattern(order, footer);
    }

    /** Maps the game's intent names and monsters.json's words onto one vocabulary. */
    private static String intentKey(String type) {
        String t = type.toLowerCase(Locale.ROOT);
        if (t.contains("attack") || t.contains("deathblow")) return "attack";
        if (t.contains("debuff") || t.contains("carddebuff")) return "debuff";
        if (t.contains("buff")) return "buff";
        if (t.contains("defend") || t.contains("block")) return "defend";
        if (t.contains("status")) return "status";
        if (t.contains("summon")) return "summon";
        if (t.contains("stun")) return "stun";
        if (t.contains("sleep")) return "sleep";
        if (t.contains("heal")) return "heal";
        if (t.contains("escape") || t.contains("flee")) return "escape";
        return "unknown";
    }

    // ================= small painted pieces ====================================

    /** Picture in a box, or the name's initials when the picture is missing. */
    private static class Portrait extends JComponent {
        private final BufferedImage img;
        private final String name;

        Portrait(BufferedImage img, String name, int w, int h) {
            this.img = img;
            this.name = name;
            Dimension d = new Dimension(w, h);
            setPreferredSize(d);
            setMaximumSize(d);
            setMinimumSize(d);
            setAlignmentX(LEFT_ALIGNMENT);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            if (!GameImages.draw(g, img, 0, 0, getWidth(), getHeight())) {
                g.setColor(new Color(255, 255, 255, 20));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
                g.setColor(muted());
                g.setFont(getFont().deriveFont(Font.BOLD, 28f));
                drawCentered(g, initials(name), getWidth() / 2, getHeight() / 2);
            }
            g.dispose();
        }
    }

    /** HP bar with the numbers on it, and a blue shield showing block on the left when there is any. */
    private static class HpBar extends JComponent {
        private final int hp, max, block;

        HpBar(int hp, int max, int block, int width) {
            this.hp = hp;
            this.max = max;
            this.block = block;
            Dimension d = new Dimension(width, 20);
            setPreferredSize(d);
            setMaximumSize(d);
            setAlignmentX(LEFT_ALIGNMENT);
            setToolTipText("HP " + hp + "/" + max + (block > 0 ? "  -  Block " + block : ""));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int x = 0, h = getHeight(), w = getWidth();
            if (block > 0) {
                int s = h;
                g.setColor(BLOCK_BLUE);
                g.fillRoundRect(0, 0, s + 6, s, 8, 8);
                g.setColor(Color.WHITE);
                g.setFont(getFont().deriveFont(Font.BOLD, 11f));
                drawCentered(g, String.valueOf(block), (s + 6) / 2, s / 2);
                x = s + 10;
            }
            int bw = w - x;
            g.setColor(new Color(0, 0, 0, 90));
            g.fillRoundRect(x, 2, bw, h - 4, h - 4, h - 4);
            double f = max <= 0 ? 0 : Math.max(0, Math.min(1, hp / (double) max));
            g.setColor(block > 0 ? BLOCK_BLUE.darker() : HP_RED);
            g.fillRoundRect(x, 2, (int) Math.round(bw * f), h - 4, h - 4, h - 4);
            g.setColor(Color.WHITE);
            g.setFont(getFont().deriveFont(Font.BOLD, 11f));
            drawCentered(g, hp + " / " + max, x + bw / 2, h / 2);
            g.dispose();
        }
    }

    private static class EnergyBadge extends JComponent {
        private final int energy;

        EnergyBadge(int energy) {
            this.energy = energy;
            Dimension d = new Dimension(150, 30);
            setPreferredSize(d);
            setMaximumSize(d);
            setAlignmentX(LEFT_ALIGNMENT);
            setToolTipText("Energy left this turn");
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int s = 28;
            g.setPaint(new GradientPaint(0, 0, new Color(0xFFB347), 0, s, new Color(0xE2572B)));
            g.fillOval(1, 1, s - 2, s - 2);
            g.setColor(Color.WHITE);
            g.setFont(getFont().deriveFont(Font.BOLD, 14f));
            drawCentered(g, String.valueOf(energy), s / 2, s / 2);
            g.setColor(UIManager.getColor("Label.foreground"));
            g.setFont(getFont().deriveFont(12f));
            g.drawString("Energy", s + 8, s / 2 + 5);
            g.dispose();
        }
    }

    private static JComponent powerRow(List<CombatState.Power> powers, int width) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 3, 3)) {
            @Override public Dimension getMaximumSize() { return new Dimension(width, getPreferredSize().height); }
            @Override public Dimension getPreferredSize() {
                // wrap at our own width, not the parent's
                int perRow = Math.max(1, (width - 3) / 33);
                int rows = (getComponentCount() + perRow - 1) / perRow;
                return new Dimension(width, rows * 33 + 3);
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);
        for (CombatState.Power p : powers) row.add(new PowerIcon(p));
        return row;
    }

    /** A buff/debuff icon with its amount in the corner. */
    private static class PowerIcon extends JComponent {
        private final BufferedImage img;
        private final String label;
        private final int amount;
        private final boolean debuff;

        PowerIcon(CombatState.Power p) {
            Map<String, Object> info = GameData.power(p.id(), p.name());
            String name = !p.name().isEmpty() ? p.name() : Json.str(info, "name", pretty(GameData.bareId(p.id())));
            String bare = GameData.bareId(p.id()).toLowerCase(Locale.ROOT);
            String base = bare.endsWith("_power") ? bare : bare + "_power";
            img = GameImages.get("powers", GameData.imageName(info, ""), base, bare);
            label = name;
            amount = p.amount();
            debuff = "Debuff".equals(Json.str(info, "type", ""));
            setPreferredSize(new Dimension(30, 30));
            setToolTipText(GameText.tooltip(name + (amount != 0 ? " " + amount : ""),
                    Json.str(info, "type", ""), Json.str(info, "description", "")));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int s = getWidth();
            if (!GameImages.draw(g, img, 1, 1, s - 2, s - 2)) {
                g.setColor(debuff ? DEBUFF : BUFF);
                g.fillOval(2, 2, s - 4, s - 4);
                g.setColor(Color.BLACK);
                g.setFont(getFont().deriveFont(Font.BOLD, 10f));
                drawCentered(g, initials(label), s / 2, s / 2);
            }
            if (amount != 0) {
                String a = String.valueOf(amount);
                g.setFont(getFont().deriveFont(Font.BOLD, 11f));
                FontMetrics fm = g.getFontMetrics();
                int tx = s - fm.stringWidth(a) - 1, ty = s - 2;
                g.setColor(Color.BLACK);
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) g.drawString(a, tx + dx, ty + dy);
                g.setColor(debuff ? DEBUFF : Color.WHITE);
                g.drawString(a, tx, ty);
            }
            g.dispose();
        }
    }

    /** An intent picture from /images/intents/ (with the damage under it), or a coloured dot when missing. */
    private static class IntentIcon extends JComponent {
        private final BufferedImage img;
        private final String key;
        private final String text;
        private final int size;

        IntentIcon(String type, int damage, int hits, int size, boolean withText) {
            this.key = intentKey(type);
            this.size = size;
            this.text = withText && damage > 0 ? damage + (hits > 1 ? "x" + hits : "") : "";
            this.img = intentImage(type, key, damage * Math.max(1, hits));
            setPreferredSize(new Dimension(Math.max(size, text.isEmpty() ? 0 : 44), size + (text.isEmpty() ? 0 : 16)));
            String tip = pretty(type) + (damage > 0 ? ": " + damage + " damage" + (hits > 1 ? " x " + hits + " hits" : "") : "");
            setToolTipText(tip);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int x = (getWidth() - size) / 2;
            if (!GameImages.draw(g, img, x, 0, size, size)) {
                g.setColor(intentColor(key));
                g.fillOval(x + 1, 1, size - 2, size - 2);
                g.setColor(Color.BLACK);
                g.setFont(getFont().deriveFont(Font.BOLD, size * 0.45f));
                drawCentered(g, key.substring(0, 1).toUpperCase(Locale.ROOT), x + size / 2, size / 2);
            }
            if (!text.isEmpty()) {
                g.setColor(ATTACK);
                g.setFont(getFont().deriveFont(Font.BOLD, 13f));
                drawCentered(g, text, getWidth() / 2, size + 8);
            }
            g.dispose();
        }
    }

    /**
     * Tries the common ways intent pictures are named: attack.png, intent_attack.png, attack_intent.png,
     * and for attacks the sized versions attack_1 ... attack_5 (bigger hits, bigger icon), like the game uses.
     */
    private static BufferedImage intentImage(String rawType, String key, int totalDamage) {
        String raw = rawType.toLowerCase(Locale.ROOT).replace(' ', '_');
        String snake = rawType.replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT).replace(' ', '_');
        List<String> names = new ArrayList<>();
        if (key.equals("attack")) {
            int tier = totalDamage < 5 ? 1 : totalDamage < 10 ? 2 : totalDamage < 20 ? 3 : totalDamage < 30 ? 4 : 5;
            for (int t = tier; t >= 1; t--) {
                names.add("attack_" + t);
                names.add("intent_attack_" + t);
                names.add("attack" + t);
            }
        }
        for (String n : new String[] { snake, raw, key }) {
            names.add(n);
            names.add("intent_" + n);
            names.add(n + "_intent");
        }
        return GameImages.get("intents", names.toArray(new String[0]));
    }

    private static Color intentColor(String key) {
        switch (key) {
            case "attack": return ATTACK;
            case "defend": return BLOCK_BLUE;
            case "buff": return BUFF;
            case "debuff": return new Color(0xC79BFF);
            case "status": return new Color(0x9AA4B2);
            default: return new Color(0xE8C15A);
        }
    }

    /** A small card: art, cost, name, coloured by type. Piles show "x2" for duplicates. */
    private static class CardTile extends JComponent {
        private static final int W = 104, H = 146;
        private final CombatState.Card card;
        private final int count;
        private final boolean dimIfUnplayable;
        private final BufferedImage art;
        private final String cost;
        private final String type;

        CardTile(CombatState.Card c, int count, boolean dimIfUnplayable) {
            this.card = c;
            this.count = count;
            this.dimIfUnplayable = dimIfUnplayable;
            Map<String, Object> info = GameData.card(c.id(), c.name());
            String bare = GameData.bareId(c.id()).toLowerCase(Locale.ROOT);
            art = GameImages.get("cards", GameData.imageName(info, ""), bare);
            type = !c.type().isEmpty() ? c.type() : Json.str(info, "type", "");
            boolean x = Boolean.TRUE.equals(info.get("is_x_cost"));
            cost = x ? "X" : c.cost();
            setPreferredSize(new Dimension(W, H));

            String desc = !c.description().isEmpty() ? c.description()
                    : Json.str(info, c.upgraded() ? "upgrade_description" : "description", "");
            String sub = type + (cost.isEmpty() ? "" : "  -  costs " + cost);
            setToolTipText(GameText.tooltip(c.name(), sub, desc));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            Color edge = typeColor(type);
            g.setColor(new Color(0x1E2230));
            g.fillRoundRect(1, 1, W - 2, H - 2, 14, 14);
            g.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 40));
            g.fillRoundRect(1, 1, W - 2, H - 2, 14, 14);

            int ax = 8, ay = 10, aw = W - 16, ah = 78;
            Shape clip = g.getClip();
            g.clip(new java.awt.geom.RoundRectangle2D.Float(ax, ay, aw, ah, 8, 8));
            if (art != null) {
                // fill the art box (crop the sides/top a little rather than leave gaps)
                double s = Math.max(aw / (double) art.getWidth(), ah / (double) art.getHeight());
                BufferedImage a = GameImages.fit(art, (int) Math.ceil(art.getWidth() * s), (int) Math.ceil(art.getHeight() * s));
                g.drawImage(a, ax + (aw - a.getWidth()) / 2, ay + (ah - a.getHeight()) / 2, null);
            } else {
                g.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 70));
                g.fillRect(ax, ay, aw, ah);
            }
            g.setClip(clip);

            g.setStroke(new BasicStroke(2f));
            g.setColor(edge);
            g.drawRoundRect(1, 1, W - 3, H - 3, 14, 14);

            // name (green when upgraded) and type
            g.setFont(getFont().deriveFont(Font.BOLD, 12f));
            g.setColor(card.upgraded() ? new Color(0x7EE08A) : Color.WHITE);
            drawCentered(g, fitText(g, card.name(), W - 10), W / 2, ay + ah + 18);
            g.setFont(getFont().deriveFont(10f));
            g.setColor(new Color(0xB8C0CC));
            drawCentered(g, type, W / 2, ay + ah + 36);

            if (!cost.isEmpty()) {
                int s = 24;
                g.setPaint(new GradientPaint(0, 0, new Color(0xFFB347), 0, s, new Color(0xE2572B)));
                g.fillOval(0, 0, s, s);
                g.setColor(new Color(0x1E2230));
                g.setStroke(new BasicStroke(1.5f));
                g.drawOval(0, 0, s, s);
                g.setColor(Color.WHITE);
                g.setFont(getFont().deriveFont(Font.BOLD, 13f));
                drawCentered(g, cost, s / 2, s / 2);
            }
            if (count > 1) {
                String t = "x" + count;
                g.setFont(getFont().deriveFont(Font.BOLD, 12f));
                int tw = g.getFontMetrics().stringWidth(t) + 10;
                g.setColor(new Color(0, 0, 0, 190));
                g.fillRoundRect(W - tw - 4, 4, tw, 18, 9, 9);
                g.setColor(Color.WHITE);
                drawCentered(g, t, W - 4 - tw / 2, 13);
            }
            if (dimIfUnplayable && !card.playable()) {
                g.setColor(new Color(0, 0, 0, 120));
                g.fillRoundRect(1, 1, W - 2, H - 2, 14, 14);
            }
            g.dispose();
        }
    }

    private static Color typeColor(String type) {
        switch (type) {
            case "Attack": return ATTACK;
            case "Skill": return SKILL;
            case "Power": return POWER;
            case "Curse": return new Color(0xA78BFA);
            default: return OTHER;
        }
    }

    // ================= install button ==========================================

    private void updateInstallRow() {
        ModInstaller.Status st = installer.status();
        folderBtn.setVisible(st != ModInstaller.Status.NO_BUNDLED_FILES && st != ModInstaller.Status.GAME_NOT_FOUND);
        Path where = installer.modFolder();
        String tip = where == null ? null : "Mod folder: " + where;
        modStatus.setToolTipText(tip);
        folderBtn.setToolTipText(tip);
        switch (st) {
            case INSTALLED:
                modStatus.setText("Combat tracker installed");
                installBtn.setVisible(false);
                break;
            case OUTDATED:
                modStatus.setText("Update available");
                installBtn.setText("Update combat tracker");
                installBtn.setVisible(true);
                break;
            case GAME_NOT_FOUND:
                modStatus.setText("Game folder not found");
                installBtn.setText("Find game folder...");
                installBtn.setVisible(true);
                break;
            case NOT_INSTALLED:
                modStatus.setText(" ");
                installBtn.setText("Install combat tracker");
                installBtn.setVisible(true);
                break;
            default:   // NO_BUNDLED_FILES: the app was built without the mod files in resources/mod/
                modStatus.setText(" ");
                installBtn.setVisible(false);
        }
    }

    /** Asks for the Slay the Spire 2 folder. Returns false if the player cancelled or picked a wrong folder. */
    private boolean pickGameFolder() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("Select the Slay the Spire 2 install folder");
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (installer.gameDir() != null) fc.setCurrentDirectory(installer.gameDir().toFile());
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return false;
        if (!installer.setGameDir(fc.getSelectedFile().toPath())) {
            JOptionPane.showMessageDialog(this,
                    "<html>That isn't the Slay the Spire 2 folder.<br>Pick the folder that has SlayTheSpire2.exe in it "
                            + "(in Steam: right-click the game > Manage > Browse local files).</html>",
                    "Combat tracker", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        return true;
    }

    private void onInstall() {
        if (installer.status() == ModInstaller.Status.GAME_NOT_FOUND && !pickGameFolder()) return;
        install();
    }

    /** Moves the mod to a different game folder, offering to remove the copy from the old one. */
    private void onChangeFolder() {
        // the copy to clean up: the one in the current folder, or one left in a wrong folder from before
        boolean wasInstalled = installer.isInstalledHere() || installer.strayModFolder() != null;
        Path oldFolder = installer.isInstalledHere() ? installer.modFolder() : installer.strayModFolder();
        if (!pickGameFolder()) return;
        Path newFolder = installer.modFolder();
        if (newFolder.equals(oldFolder)) {
            refresh();
            return;
        }
        if (wasInstalled) {
            int answer = JOptionPane.showConfirmDialog(this,
                    "<html>Remove the old copy of the mod from<br>" + GameText.esc(oldFolder.toString()) + " ?</html>",
                    "Combat tracker", JOptionPane.YES_NO_OPTION);
            if (answer == JOptionPane.YES_OPTION) {
                try {
                    new ModInstaller(oldFolder.getParent().getParent()).uninstall();
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(this, "Could not remove the old copy: " + ex.getMessage(),
                            "Combat tracker", JOptionPane.WARNING_MESSAGE);
                }
            }
        }
        if (installer.status() != ModInstaller.Status.INSTALLED) install();
        else refresh();
    }

    private void install() {
        try {
            installer.install();
            JOptionPane.showMessageDialog(this, "<html>Installed in " + GameText.esc(installer.modFolder().toString())
                            + "<br>Restart Slay the Spire 2 and accept the mod prompt.</html>",
                    "Combat tracker", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Could not install: " + ex.getMessage(), "Combat tracker",
                    JOptionPane.ERROR_MESSAGE);
        }
        refresh();
    }

    // ================= helpers =================================================

    /** A panel with a softly rounded, slightly lighter background. */
    private static class RoundPanel extends JPanel {
        RoundPanel(LayoutManager lm) {
            super(lm);
            setOpaque(false);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            Color bg = UIManager.getColor("Panel.background");
            g.setColor(bg == null ? new Color(0x2B2F3A) : bg.brighter());
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 18, 18);
            g.dispose();
        }

        @Override public Dimension getMaximumSize() {
            return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }
    }

    private static JPanel column() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        return p;
    }

    private static Component gap(int h) {
        Component c = Box.createVerticalStrut(h);
        ((JComponent) c).setAlignmentX(LEFT_ALIGNMENT);
        return c;
    }

    private static JLabel caption(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, 11f));
        l.setForeground(muted());
        l.setAlignmentX(LEFT_ALIGNMENT);
        return l;
    }

    private static Color muted() {
        Color c = UIManager.getColor("Label.disabledForeground");
        return c == null ? Color.GRAY : c;
    }

    private static Graphics2D smooth(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g;
    }

    private static void drawCentered(Graphics2D g, String s, int cx, int cy) {
        FontMetrics fm = g.getFontMetrics();
        g.drawString(s, cx - fm.stringWidth(s) / 2, cy + (fm.getAscent() - fm.getDescent()) / 2);
    }

    private static String fitText(Graphics2D g, String s, int max) {
        FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(s) <= max) return s;
        while (s.length() > 1 && fm.stringWidth(s + "...") > max) s = s.substring(0, s.length() - 1);
        return s + "...";
    }

    private static String initials(String name) {
        StringBuilder sb = new StringBuilder();
        for (String w : name.trim().split("[\\s_]+")) {
            if (!w.isEmpty() && sb.length() < 2) sb.append(Character.toUpperCase(w.charAt(0)));
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }

    /** IRONCLAD -> Ironclad, EYE_LASERS -> Eye Lasers, DebuffStrong -> Debuff Strong */
    static String pretty(String id) {
        String s = id.replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ').toLowerCase(Locale.ROOT).trim();
        StringBuilder sb = new StringBuilder();
        for (String w : s.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }
}
