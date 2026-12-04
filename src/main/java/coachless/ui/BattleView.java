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

// The fight as it is right now, drawn from the CoachlessLive mod's file:
// enemies on top (picture, HP + block, buffs/debuffs, and to the right their intent and move pattern),
// and your side (picture, HP, block, energy, powers, hand and piles), which LivePanel shows under your player.
// When there is no fight it shrinks to one line, with an install button if the mod isn't installed yet.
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
    private final JPanel enemiesBox = new JPanel(new WrapLayout(FlowLayout.LEFT, 8, 6));
    private final JPanel playerBox = new RoundPanel(new BorderLayout(12, 0));
    private int ascension;      // from the run's save file; enemies hit harder from Ascension 9
    // the move each enemy was doing the last time we looked, so its next move can be predicted from the pattern
    private record Seen(int round, String moveId) { }
    private final Map<Integer, Seen> lastMoves = new java.util.HashMap<>();
    // Co-op: each teammate's side of the fight, by net id. The panels are kept and only refilled, so they stay
    // where LivePanel put them.
    private final Map<String, JPanel> teammateBoxes = new LinkedHashMap<>();
    // Co-op numbers, worked out in the background. solo: each teammate's own numbers, by net id.
    // team: one plan per enemy.
    private record TeamNumbers(Map<String, coachless.data.TurnPlanner.Result> solo,
                               List<coachless.data.TeamPlanner.Plan> team) { }
    private CombatState teamFor;        // the snapshot teamNumbers is for (or is being worked out for)
    private TeamNumbers teamNumbers;    // null while it's being worked out
    private SwingWorker<TeamNumbers, Void> teamWorker;
    private static double scale = 1.0;   // 1 = normal size; LivePanel sets it from the window size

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

        for (JComponent c : new JComponent[] { top, emptyLabel, enemiesBox, playerBox }) {
            c.setAlignmentX(Component.LEFT_ALIGNMENT);
        }
        add(top);
        add(Box.createVerticalStrut(6));
        add(emptyLabel);
        add(enemiesBox);
        // playerBox is not added here: LivePanel puts it under the player it belongs to (see playerPanel())

        watcher.addListener(this::refresh);
        // the win rates under card rewards follow the Profiles menu
        coachless.data.Profiles.addListener(() -> { if (watcher.current() == null) refresh(); });
        refresh();
    }

    @Override public Dimension getMaximumSize() {
        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    // Your side of the fight (picture, HP, energy, powers, hand and piles). LivePanel places it under your player.
    public JComponent playerPanel() { return playerBox; }

    // One player's side of the fight. netId is "" in single player.
    public record PlayerPanel(String netId, JComponent panel) { }

    // Everyone's side of the fight, in the game's order. Empty when there's no fight.
    public List<PlayerPanel> playerPanels() {
        CombatState s = watcher.current();
        if (s == null) return List.of();
        if (!s.coop()) return List.of(new PlayerPanel("", playerBox));
        List<PlayerPanel> panels = new ArrayList<>();
        for (CombatState.Member p : s.players) {
            panels.add(new PlayerPanel(p.netId(), p.me() ? playerBox : teammateBox(p.netId())));
        }
        return panels;
    }

    private JPanel teammateBox(String netId) {
        return teammateBoxes.computeIfAbsent(netId, id -> new RoundPanel(new BorderLayout(12, 0)));
    }

    // Starts working out the co-op numbers for this snapshot, unless that's already done or in progress.
    // It can take a moment, so it runs in the background and redraws when it's ready.
    private void updateTeamNumbers(CombatState s) {
        if (s == teamFor) return;
        if (teamWorker != null) teamWorker.cancel(true);   // it was for an older snapshot
        teamWorker = null;
        teamNumbers = null;
        teamFor = s;
        if (s == null || !s.coop() || s.enemyTurn) return;
        teamWorker = new SwingWorker<>() {
            @Override protected TeamNumbers doInBackground() {
                Map<String, coachless.data.TurnPlanner.Result> solo = new java.util.HashMap<>();
                for (CombatState.Member p : s.players) {
                    if (!p.me() && p.canPlay()) solo.put(p.netId(), coachless.data.TurnPlanner.plan(p.state()));
                }
                return new TeamNumbers(solo, coachless.data.TeamPlanner.plan(s));
            }

            @Override protected void done() {
                if (isCancelled() || teamFor != s) return;   // a newer snapshot came in
                try {
                    teamNumbers = get();
                } catch (Exception e) {
                    return;   // leave the team numbers out
                }
                refresh();
            }
        };
        teamWorker.execute();
    }

    // Sizes everything by this factor (1 = normal). Returns true if it changed enough to redraw.
    public boolean setScale(double s) {
        if (Math.abs(s - scale) < 0.03) return false;
        scale = s;
        refresh();
        return true;
    }

    // A size in pixels at the current scale. Other panels (relics, potions) use these too.
    public static int px(int v) { return (int) Math.round(v * scale); }

    // A font size at the current scale.
    public static float pt(float size) { return (float) (size * scale); }

    // Enemies use their Ascension damage numbers (monsters.json "ascension") from Ascension 9 up.
    public void setAscension(int level) {
        if (level == ascension) return;
        ascension = level;
        refresh();
    }

    // The character in the current fight, e.g. IRONCLAD, or null when there is no fight.
    public String fightCharacter() {
        CombatState s = watcher.current();
        return s == null ? null : GameData.bareId(s.character);
    }

    private void refresh() {
        updateInstallRow();
        CombatState s = watcher.current();
        enemiesBox.removeAll();
        if (s != null && s.coop()) {
            // forget players from an earlier run
            teammateBoxes.keySet().removeIf(id -> s.players.stream().noneMatch(p -> p.netId().equals(id)));
        }
        List<JPanel> boxes = new ArrayList<>(teammateBoxes.values());
        boxes.add(playerBox);
        for (JPanel box : boxes) {
            box.setBorder(BorderFactory.createEmptyBorder(px(8), px(10), px(8), px(10)));
            box.removeAll();
        }
        updateTeamNumbers(s);

        boolean fight = s != null;
        CombatState rewards = fight ? null : watcher.rewardScreen();
        List<RewardsView> rewardViews = rewards == null ? List.of() : rewardViews(rewards);
        if (rewardViews.isEmpty()) rewards = null;   // only card rewards are shown
        emptyLabel.setVisible(!fight && rewards == null);
        enemiesBox.setVisible(fight || rewards != null);
        playerBox.setVisible(fight);
        if (rewards != null) {
            lastMoves.clear();
            turnLabel.setText("Rewards");
            for (RewardsView v : rewardViews) enemiesBox.add(v);
        } else if (!fight) {
            lastMoves.clear();
            turnLabel.setText(" ");
            emptyLabel.setText(emptyMessage());
        } else {
            turnLabel.setText("Turn " + s.round + "  -  " + (s.enemyTurn ? "enemy turn" : "your turn"));
            coachless.data.TurnPlanner.Result plan = coachless.data.TurnPlanner.plan(s);
            for (int i = 0; i < s.enemies.size(); i++) {
                CombatState.Enemy e = s.enemies.get(i);
                Map<String, Object> info = GameData.monster(e.id(), e.name());
                Map<String, Object> current = trackMove(e, info, s);
                enemiesBox.add(new EnemyView(e, info, current, s.powers, ascension >= 9, plan.maxDamageOn().get(i),
                        teamChip(s, i)));
            }
            buildPlayer(playerBox, s, plan, me(s));
            for (CombatState.Member p : s.players) {
                if (p.me()) continue;
                buildPlayer(teammateBox(p.netId()), p.state(),
                        teamNumbers == null ? null : teamNumbers.solo().get(p.netId()), p);
            }
        }
        revalidate();
        repaint();
        for (JPanel box : boxes) {
            box.revalidate();
            box.repaint();
        }
    }

    // You in a co-op fight, null in single player
    private static CombatState.Member me(CombatState s) {
        return s.players.stream().filter(CombatState.Member::me).findFirst().orElse(null);
    }

    // Everyone's card rewards, yours first. In single player that's only yours, without a name.
    private static List<RewardsView> rewardViews(CombatState s) {
        List<RewardsView> views = new ArrayList<>();
        if (RewardsView.hasCards(s.rewards)) {
            views.add(new RewardsView(s.rewards, s.character, s.coop() ? "YOU" : null));
        }
        for (CombatState.Member p : s.players) {
            if (p.me() || !RewardsView.hasCards(p.state().rewards)) continue;
            views.add(new RewardsView(p.state().rewards, p.state().character, p.name() + "  (win rates are yours)"));
        }
        return views;
    }

    // Under "Max dmg" in co-op: the most the whole team can deal to this enemy. Null in single player and
    // while the enemies are acting.
    private JComponent teamChip(CombatState s, int enemy) {
        if (!s.coop() || s.enemyTurn) return null;
        JComponent chip;
        if (teamNumbers == null || enemy >= teamNumbers.team().size()) {
            chip = statChip("Team dmg", "...", null, "Working out what the whole team can do");
        } else {
            coachless.data.TeamPlanner.Plan p = teamNumbers.team().get(enemy);
            chip = statChip("Team dmg", p.damage() + (p.lethal() ? "  LETHAL" : ""), p.lethal() ? BUFF : POWER,
                    teamTip(s, s.enemies.get(enemy), p));
        }
        chip.setAlignmentX(LEFT_ALIGNMENT);
        return chip;
    }

    // Who plays what, in order
    private static String teamTip(CombatState s, CombatState.Enemy e, coachless.data.TeamPlanner.Plan p) {
        StringBuilder sb = new StringBuilder("<b>Team damage to ").append(GameText.esc(e.name())).append(": ")
                .append(p.damage()).append(p.lethal() ? " (kills it)"
                        : " (it has " + (e.hp() + e.block()) + " HP + block)").append("</b>");
        if (p.steps().isEmpty()) sb.append("<br><span style='color:#9AA4B2'>No cards to play</span>");
        int i = 1;
        for (coachless.data.TeamPlanner.Step st : p.steps()) {
            sb.append("<br>").append(i++).append(". <span style='color:").append(st.me() ? "#7C9CFF" : "#F2C14E")
                    .append("'>").append(st.me() ? "You" : GameText.esc(st.player())).append("</span>: ")
                    .append(GameText.esc(st.card()));
            List<String> parts = new ArrayList<>();
            if (st.target() != null) parts.add("on " + GameText.esc(st.target()));
            if (st.damage() > 0) parts.add(st.damage() + " dmg");
            if (!st.note().isEmpty()) parts.add(GameText.esc(st.note()));
            if (!parts.isEmpty()) sb.append("  <span style='color:#9AA4B2'>").append(String.join(", ", parts)).append("</span>");
        }
        for (CombatState.Member m : s.players) {
            if (m.canPlay()) continue;
            String why = !m.alive() ? "down" : m.endedTurn() ? "ended their turn" : "cards couldn't be read";
            sb.append("<br><span style='color:#FFB067'>Not playing cards: ").append(m.me() ? "you" : GameText.esc(m.name()))
                    .append(" (").append(why).append(")</span>");
        }
        return sb.append("<br><span style='color:#9AA4B2'>Best plan found, there may be a better one. Card draw,")
                .append("<br>potions and special card effects aren't counted.</span>").toString();
    }

    private String emptyMessage() {
        switch (installer.status()) {
            case INSTALLED:
                return watcher.modIsReporting()
                        ? "No fight right now. The battle shows up here when one starts."
                        : "Waiting for the game. Start the modded version of Slay the Spire 2 and enter a fight.";
            case NO_BUNDLED_FILES:
                return watcher.modIsReporting()
                        ? "No fight right now. The battle shows up here when one starts."
                        : "Waiting for the CoachlessLive mod (start the game with the mod installed).";
            default:
                return "Install the combat tracker to see the fight here: enemies, intents, your hand and piles.";
        }
    }

    // ================= player ==================================================

    // Fills one player's panel. plan: null while it's being worked out or when they can't play.
    // member: who it is in co-op, null in single player.
    private void buildPlayer(JPanel box, CombatState s, coachless.data.TurnPlanner.Result plan,
                             CombatState.Member member) {
        // left: small picture + name + energy, HP bar, powers
        String charId = GameData.bareId(s.character);
        BufferedImage portrait = GameImages.get("characters", charId.toLowerCase(Locale.ROOT));
        JPanel col = column();
        JPanel counters = new JPanel(new FlowLayout(FlowLayout.LEFT, px(3), 0));
        counters.setOpaque(false);
        counters.add(new EnergyBadge(s.energy));
        if (CharacterExtras.showsStars(s)) counters.add(new CharacterExtras.StarBadge(Math.max(0, s.stars)));
        String title = member == null ? pretty(charId) : member.me() ? pretty(charId) + " (you)"
                : member.name() + " (" + pretty(charId) + ")";
        col.add(nameRow(new Portrait(portrait, pretty(charId), px(40), px(40)), title, counters));
        if (member != null && !member.canPlay()) {
            col.add(caption(!member.alive() ? "DOWN" : member.endedTurn() ? "ENDED TURN" : "CAN'T READ CARDS"));
        }
        col.add(gap(4));
        col.add(new HpBar(s.hp, s.maxHp, s.block, px(150)));
        if (CharacterExtras.showsOrbs(s)) {
            col.add(gap(4));
            col.add(CharacterExtras.orbRow(s, px(150)));
        }
        if (!s.powers.isEmpty()) {
            col.add(gap(4));
            col.add(powerRow(s.powers, px(150)));
        }
        for (CombatState.Ally a : s.allies) {
            col.add(gap(6));
            col.add(allyView(a));
        }

        // right: this turn's numbers, the hand as small cards, then every pile as one line of names
        JPanel right = column();
        if (plan != null) {
            right.add(turnSummary(s, plan));
            right.add(gap(4));
        }
        JPanel hand = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 0));
        hand.setOpaque(false);
        hand.setAlignmentX(LEFT_ALIGNMENT);
        if (s.hand.isEmpty()) {
            JLabel none = new JLabel("Hand is empty.");
            none.setForeground(muted());
            hand.add(none);
        }
        // number the cards in the order the recommended turn (Safe turn / Best block) plays them
        int[] order = new int[s.hand.size()];
        int step = 1;
        for (coachless.data.TurnPlanner.Step st : plan == null ? List.<coachless.data.TurnPlanner.Step>of()
                : plan.safe().steps()) {
            if (st.handIndex() >= 0 && st.handIndex() < order.length) order[st.handIndex()] = step++;
        }
        for (int i = 0; i < s.hand.size(); i++) {
            CardTile tile = new CardTile(s.hand.get(i), 1, true);
            tile.setOrder(order[i]);
            hand.add(tile);
        }
        right.add(hand);
        right.add(gap(4));
        for (Pile p : new Pile[] { Pile.DRAW, Pile.DISCARD, Pile.EXHAUST }) right.add(pileRow(label(p), pile(s, p)));

        box.add(col, BorderLayout.WEST);
        box.add(right, BorderLayout.CENTER);
    }

    // An ally on your side (the Necrobinder's Osty): small picture, name, HP bar and powers.
    private static JComponent allyView(CombatState.Ally a) {
        JPanel col = column();
        String bare = GameData.bareId(a.id()).toLowerCase(Locale.ROOT);
        BufferedImage img = GameImages.get("monsters", GameData.imageName(GameData.monster(a.id(), a.name()), ""), bare);
        String name = a.alive() ? a.name() : a.name() + " (down)";
        JComponent row = nameRow(new Portrait(img, a.name(), px(28), px(28)), name, null);
        if (!a.alive()) row.setToolTipText(a.name() + " is down and comes back when summoned again.");
        col.add(row);
        col.add(gap(2));
        col.add(new HpBar(a.alive() ? a.hp() : 0, a.maxHp(), a.block(), px(150)));
        if (!a.powers().isEmpty()) {
            col.add(gap(2));
            col.add(powerRow(a.powers(), px(150)));
        }
        return col;
    }

    // One row: Incoming, Block needed, Max block, Max damage, Safe turn. Hover any of them for the play order.
    private static JComponent turnSummary(CombatState s, coachless.data.TurnPlanner.Result r) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, px(6), px(2)));
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);

        row.add(statChip("Incoming", String.valueOf(r.incoming()), r.incoming() > 0 ? ATTACK : null,
                "<b>Incoming damage: " + r.incoming() + "</b><br>All enemy attacks this turn"
                        + (s.block > 0 ? "<br>You already have " + s.block + " block" : "")));
        String ally = s.allies.stream().filter(CombatState.Ally::alive).map(CombatState.Ally::name).findFirst().orElse(null);
        row.add(statChip("Block needed", String.valueOf(r.blockNeeded()), null,
                "<b>Block needed: " + r.blockNeeded() + "</b><br>Incoming " + r.incoming() + " minus the "
                        + s.block + " block you have"
                        + (ally == null ? "" : "<br>minus the " + r.allyShield() + " " + GameText.esc(ally)
                        + " soaks up first (his HP + block)<br>" + (r.blockNeeded() + r.allyShield())
                        + " block keeps " + GameText.esc(ally) + " from being hit too")));
        row.add(statChip("Max block", String.valueOf(r.maxBlock().block()), BLOCK_BLUE,
                planTip("Max block: " + r.maxBlock().block(), r.maxBlock())));

        coachless.data.TurnPlanner.Plan safe = r.safe();
        int youTake = r.youTake(safe), allyTakes = r.allyTakes(safe);
        String allyText = allyTakes > 0 ? ", " + ally + " takes " + allyTakes : "";
        String killText = safe.kills().isEmpty() ? "" : ", kills " + safe.kills().size();
        String randomText = safe.randomDamage() > 0 ? " + " + safe.randomDamage() + " random" : "";
        String safeText = safe.block() + " block + " + safe.damage() + " dmg" + randomText + killText
                + (r.safePossible() ? "" : ", take " + youTake) + allyText;
        row.add(statChip(r.safePossible() ? "Safe turn" : "Best block", safeText, r.safePossible() ? BUFF : DEBUFF,
                planTip(r.safePossible() ? "Safe turn: take no damage, then deal the most damage"
                        : "Most block you can get: you still take " + youTake, safe)));
        return row;
    }

    // "Max damage: 31 on Axebot" then 1. Inflame, 2. Bash -> Axebot: 10 ... for the tooltip
    private static String planTip(String title, coachless.data.TurnPlanner.Plan p) {
        StringBuilder sb = new StringBuilder("<html><b>").append(GameText.esc(title)).append("</b>");
        if (p.steps().isEmpty()) sb.append("<br><span style='color:#9AA4B2'>No cards to play</span>");
        int i = 1;
        for (coachless.data.TurnPlanner.Step st : p.steps()) {
            sb.append("<br>").append(i++).append(". ").append(GameText.esc(st.card()));
            List<String> parts = new ArrayList<>();
            if (st.damage() > 0) parts.add(st.damage() + " dmg" + (st.target() != null ? " to " + GameText.esc(st.target()) : ""));
            if (st.block() > 0) parts.add(st.block() + " block");
            if (!st.note().isEmpty()) parts.add(GameText.esc(st.note()));
            if (!parts.isEmpty()) sb.append("  <span style='color:#9AA4B2'>").append(String.join(", ", parts)).append("</span>");
        }
        sb.append("<br>Incoming after this: ").append(p.incoming());
        if (p.randomDamage() > 0) {
            sb.append("<br><span style='color:#FFB067'>").append(p.randomDamage())
                    .append(" damage goes to random enemies: it's played early and not counted on for kills.")
                    .append("<br>See where it lands, the plan updates after every card.</span>");
        }
        for (String k : p.kills()) sb.append("<br><span style='color:#7EE08A'>Kills ").append(GameText.esc(k)).append("</span>");
        for (String d : p.doomed()) sb.append("<br><span style='color:#C79BFF'>Doom kills ").append(GameText.esc(d))
                .append(" at the end of its turn (it still attacks)</span>");
        sb.append("<br><span style='color:#9AA4B2'>Card draw and special card effects aren't counted</span>");
        return sb.append("</html>").toString();
    }

    // Under each enemy: the most damage you can deal to it this turn, "lethal" if that beats its HP + block.
    // Hover for the cards to play, in order.
    private static JComponent maxDamageChip(CombatState.Enemy e, coachless.data.TurnPlanner.Plan p) {
        boolean lethal = p.damage() > 0 && p.damage() >= e.hp() + e.block();
        JComponent chip = statChip("Max dmg", p.damage() + (lethal ? "  LETHAL" : ""), lethal ? BUFF : POWER,
                planTip("Max damage to " + e.name() + ": " + p.damage()
                        + (lethal ? " (kills it)" : " (it has " + (e.hp() + e.block()) + " HP + block)"), p));
        chip.setAlignmentX(LEFT_ALIGNMENT);
        return chip;
    }

    // A small "Label value" pill; hover shows the tooltip.
    private static JComponent statChip(String label, String value, Color accent, String tooltip) {
        JPanel chip = new JPanel(new FlowLayout(FlowLayout.LEFT, px(5), 0)) {
            @Override public Dimension getMaximumSize() { return getPreferredSize(); }
        };
        chip.setOpaque(false);
        JLabel name = new JLabel(label);
        name.setFont(name.getFont().deriveFont(pt(12f)));
        name.setForeground(new Color(0x9AA4B2));
        JLabel val = new JLabel(value);
        val.setFont(val.getFont().deriveFont(Font.BOLD, pt(12f)));
        chip.add(name);
        chip.add(val);
        Color edge = accent == null ? new Color(0x5A6170) : accent;
        chip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(edge, 1, true),
                BorderFactory.createEmptyBorder(px(2), px(1), px(2), px(1))));
        String tip = tooltip.startsWith("<html>") ? tooltip : "<html>" + tooltip + "</html>";
        chip.setToolTipText(tip);
        name.setToolTipText(tip);
        val.setToolTipText(tip);
        return chip;
    }

    // "Draw 12" followed by one small chip per different card ("Strike x4"), wrapping onto more lines.
    private static JComponent pileRow(String title, List<CombatState.Card> cards) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 2));
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);
        JLabel t = new JLabel(title + " " + cards.size());
        t.setFont(t.getFont().deriveFont(Font.BOLD, pt(11f)));
        t.setForeground(muted());
        t.setPreferredSize(new Dimension(px(68), t.getPreferredSize().height));
        row.add(t);
        Map<String, List<CombatState.Card>> groups = new LinkedHashMap<>();
        for (CombatState.Card c : cards) {
            groups.computeIfAbsent(c.name() + (c.upgraded() ? "+" : ""), k -> new ArrayList<>()).add(c);
        }
        for (List<CombatState.Card> g : groups.values()) row.add(new CardChip(g.get(0), g.size()));
        return row;
    }

    // Picture, bold name and an optional extra (energy) in one short row.
    private static JComponent nameRow(JComponent picture, String name, JComponent extra) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);
        row.add(picture);
        JLabel l = new JLabel(name);
        l.setFont(l.getFont().deriveFont(Font.BOLD, pt(13f)));
        row.add(l);
        if (extra != null) row.add(extra);
        row.setMaximumSize(row.getPreferredSize());
        return row;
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

    // One enemy: picture/HP/powers on the left, intent and move pattern on the right.
    private static class EnemyView extends RoundPanel {
        EnemyView(CombatState.Enemy e, Map<String, Object> info, Map<String, Object> current,
                  List<CombatState.Power> playerPowers, boolean ascDamage, coachless.data.TurnPlanner.Plan maxDamage,
                  JComponent teamChip) {
            super(new BorderLayout(10, 0));
            setBorder(BorderFactory.createEmptyBorder(px(8), px(10), px(8), px(10)));
            JPanel col = column();
            BufferedImage img = GameImages.get("monsters", GameData.imageName(info, e.id()),
                    GameData.bareId(e.id()).toLowerCase(Locale.ROOT));
            col.add(nameRow(new Portrait(img, e.name(), px(40), px(40)), e.name(), null));
            col.add(gap(4));
            col.add(new HpBar(e.hp(), e.maxHp(), e.block(), px(140)));
            col.add(gap(4));
            col.add(maxDamageChip(e, maxDamage));
            if (teamChip != null) {
                col.add(gap(2));
                col.add(teamChip);
            }
            if (!e.powers().isEmpty()) {
                col.add(gap(4));
                col.add(powerRow(e.powers(), px(140)));
            }
            add(col, BorderLayout.WEST);
            add(intentColumn(e, info, current, playerPowers, ascDamage), BorderLayout.CENTER);
        }

        @Override public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            return new Dimension(Math.max(d.width, px(300)), d.height);
        }
    }

    private static JPanel intentColumn(CombatState.Enemy e, Map<String, Object> info, Map<String, Object> current,
                                       List<CombatState.Power> playerPowers, boolean ascDamage) {
        JPanel col = column();
        JPanel now = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        now.setOpaque(false);
        if (e.intents().isEmpty()) {
            JLabel l = new JLabel("-");
            l.setForeground(muted());
            now.add(l);
        }
        for (CombatState.Intent i : e.intents()) now.add(new IntentIcon(i.type(), i.damage(), i.hits(), px(28), true));
        now.setAlignmentX(LEFT_ALIGNMENT);
        col.add(now);

        List<Map<String, Object>> moves = new ArrayList<>();
        for (Object o : Json.list(info.get("moves"))) moves.add(Json.map(o));
        if (moves.isEmpty()) return col;

        col.add(gap(4));
        Pattern pattern = pattern(info, moves);
        Forecast forecast = Forecast.of(e, playerPowers, ascDamage, info, moves, current);
        for (Map<String, Object> m : pattern.order) {
            col.add(moveRow(m, m == current, forecast.damage(m), forecast.turnsAhead(m)));
        }
        // the footer describes the loop the enemy is in now (from the current move), else the pattern from the start
        String footer = current == null ? "" : loopText(Forecast.sequence(info, moves, current, 12));
        if (footer.isEmpty()) footer = pattern.footer;
        if (!footer.isEmpty()) {
            JLabel f = new JLabel(footer);
            f.setForeground(muted());
            f.setFont(f.getFont().deriveFont(pt(11f)));
            f.setAlignmentX(LEFT_ALIGNMENT);
            col.add(gap(2));
            col.add(f);
        }
        return col;
    }

    private static JComponent moveRow(Map<String, Object> move, boolean current, Damage dmg, int turnsAhead) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0)) {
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
        for (String part : intent.split("\\s*\\+\\s*")) row.add(new IntentIcon(part, 0, 0, px(15), false));

        StringBuilder text = new StringBuilder("<html>");
        if (current) text.append("<b>");
        text.append(GameText.esc(Json.str(move, "name", "?")));
        if (current) text.append("</b>");
        String numbers = moveNumbers(move, dmg);
        if (!numbers.isEmpty()) text.append("&nbsp;&nbsp;<span style='color:#9AA4B2'>").append(numbers).append("</span>");
        if (!current && turnsAhead == 1) text.append("&nbsp;&nbsp;<span style='color:#7C9CFF'>next</span>");
        JLabel l = new JLabel(text.append("</html>").toString());
        l.setFont(l.getFont().deriveFont(pt(11f)));
        row.add(l);
        row.setToolTipText(moveTooltip(move, dmg, current ? 0 : turnsAhead));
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

    private static String moveTooltip(Map<String, Object> move, Damage calc, int turnsAhead) {
        StringBuilder sb = new StringBuilder();
        if (turnsAhead == 1) sb.append("Next turn\n");
        else if (turnsAhead > 1) sb.append("In ").append(turnsAhead).append(" turns, if it follows the pattern\n");
        else if (turnsAhead < 0) sb.append("Order unknown: worked out as if it comes next\n");
        int base = calc.base(move);
        if (base >= 0) {
            int hits = calc.hits(move);
            String x = hits > 1 ? "x" + hits : "";
            sb.append("Base damage ").append(base).append(x);
            String why = calc.explain();
            if (!why.isEmpty()) sb.append("\nWhen it happens: ").append(calc.apply(base)).append(x).append(" (").append(why).append(")");
            if (calc.ascension()) sb.append("\nAscension 9+ numbers");
        }
        return GameText.tooltip(Json.str(move, "name", "?"), Json.str(move, "intent", ""), sb.toString());
    }

    // A move's damage, the way the game works it out:
    // (base + the enemy's Strength), x0.75 if the enemy is Weak, x1.5 if you are Vulnerable, rounded down.
    // The base is the "ascension" number from monsters.json on Ascension 9+, else the "normal" one.
    private record Damage(int strength, boolean weak, boolean vulnerable, boolean ascension) {
        // Base damage per hit from monsters.json, or -1 if the move doesn't attack.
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

        // Amount of a power by id (STRENGTH or STRENGTH_POWER) or name, 0 if missing.
        private static int amount(List<CombatState.Power> powers, String key) {
            for (CombatState.Power p : powers) {
                String id = GameData.bareId(p.id());
                if (id.endsWith("_POWER")) id = id.substring(0, id.length() - 6);
                if (id.equals(key) || p.name().equalsIgnoreCase(key)) return p.amount();
            }
            return 0;
        }
    }

    // Each move's damage on the turn it will actually happen. Starting from the move the enemy shows now and
    // following the pattern in monsters.json:
    // - Strength the enemy gives itself on earlier turns is added (and Ritual: +amount Strength every turn after)
    // - Weak on the enemy and Vulnerable on you only count while they last (they drop by 1 every round)
    // - Vulnerable the enemy puts on you on earlier turns counts for the turns it lasts
    // Moves whose turn can't be worked out (order varies) are treated as coming next turn.
    private static final class Forecast {
        private final Map<Map<String, Object>, Integer> turns = new java.util.IdentityHashMap<>();
        private final Map<Map<String, Object>, Damage> damage = new java.util.IdentityHashMap<>();

        static Forecast of(CombatState.Enemy e, List<CombatState.Power> playerPowers, boolean asc,
                           Map<String, Object> info, List<Map<String, Object>> moves, Map<String, Object> current) {
            Forecast f = new Forecast();
            int str = Damage.amount(e.powers(), "STRENGTH");
            int ritual = Damage.amount(e.powers(), "RITUAL");
            int weak = Damage.amount(e.powers(), "WEAK");
            int vuln = Damage.amount(playerPowers, "VULNERABLE");

            List<Map<String, Object>> seq = current == null ? List.of() : sequence(info, moves, current, 8);
            for (int t = 0; t < seq.size(); t++) f.turns.putIfAbsent(seq.get(t), t);
            for (Map<String, Object> m : moves) {
                Integer t = f.turns.get(m);
                if (t != null) {
                    f.damage.put(m, at(t, seq.subList(0, t), str, ritual, weak, vuln, asc));
                } else if (current != null) {
                    f.damage.put(m, at(1, List.of(current), str, ritual, weak, vuln, asc));
                } else {
                    f.damage.put(m, at(0, List.of(), str, ritual, weak, vuln, asc));   // no idea where we are: use now
                }
            }
            return f;
        }

        Damage damage(Map<String, Object> move) { return damage.get(move); }

        // 0 = this turn, 1 = next turn, ...; -1 = unknown
        int turnsAhead(Map<String, Object> move) { return turns.getOrDefault(move, -1); }

        // The enemy's numbers t turns from now, after the moves in "before" (one per turn, starting this turn).
        private static Damage at(int t, List<Map<String, Object>> before, int str, int ritual, int weak, int vuln,
                                 boolean asc) {
            int s = str + ritual * t;
            boolean vulnerable = vuln > t;
            for (int j = 0; j < before.size(); j++) {
                for (Object o : Json.list(before.get(j).get("powers"))) {
                    Map<String, Object> p = Json.map(o);
                    String id = GameData.bareId(Json.str(p, "power_id", ""));
                    boolean onSelf = !"player".equals(Json.str(p, "target", ""));
                    int amt = p.get("amount") instanceof Number n ? n.intValue() : 0;
                    if (onSelf && id.equals("STRENGTH")) s += amt;
                    if (onSelf && id.equals("RITUAL")) s += amt * Math.max(0, t - j - 1);
                    if (!onSelf && id.equals("VULNERABLE") && t > j && t <= j + amt) vulnerable = true;
                }
            }
            return new Damage(s, weak > t, vulnerable, asc);
        }

        // The moves in the order they will come, starting with the current one, following the "next" links.
        private static List<Map<String, Object>> sequence(Map<String, Object> info, List<Map<String, Object>> moves,
                                                          Map<String, Object> current, int max) {
            Map<String, Map<String, Object>> moveById = new LinkedHashMap<>();
            for (Map<String, Object> m : moves) moveById.put(Json.str(m, "id", ""), m);
            Map<String, Map<String, Object>> stateById = new LinkedHashMap<>();
            Map<String, Object> st = null;
            for (Object o : Json.list(Json.map(info.get("attack_pattern")).get("states"))) {
                Map<String, Object> state = Json.map(o);
                stateById.put(Json.str(state, "id", ""), state);
                if (st == null && Json.str(current, "id", "").equals(Json.str(state, "move_id", ""))) st = state;
            }
            List<Map<String, Object>> out = new ArrayList<>();
            while (st != null && out.size() < max) {
                Map<String, Object> m = moveById.get(Json.str(st, "move_id", ""));
                if (m == null) break;
                out.add(m);
                String next = Json.str(st, "next", "");
                st = next.isEmpty() ? null : stateById.get(next);
            }
            if (out.isEmpty()) out.add(current);
            return out;
        }
    }

    // "Repeats: Crush -> Beast Cry -> Stomp" for the part of the sequence that loops, or "" if it doesn't loop.
    private static String loopText(List<Map<String, Object>> seq) {
        for (int k = 1; k < seq.size(); k++) {
            int r = seq.subList(0, k).indexOf(seq.get(k));
            if (r < 0) continue;
            if (k - r == 1) return "Then " + Json.str(seq.get(r), "name", "?") + " every turn";
            List<String> names = new ArrayList<>();
            for (Map<String, Object> m : seq.subList(r, k)) names.add(Json.str(m, "name", "?"));
            return "Repeats: " + String.join(" -> ", names);
        }
        return "";
    }

    // Works out which move the enemy is doing now and remembers it, so next turn we know what should follow.
    private Map<String, Object> trackMove(CombatState.Enemy e, Map<String, Object> info, CombatState s) {
        List<Map<String, Object>> moves = new ArrayList<>();
        for (Object o : Json.list(info.get("moves"))) moves.add(Json.map(o));
        if (moves.isEmpty()) return null;

        // what the pattern says comes now: the move after last turn's, or the same move again on the same turn
        Set<String> expected = new HashSet<>();
        Seen last = lastMoves.get(e.combatId());
        if (last != null && last.round() == s.round) expected.add(last.moveId());
        else if (last != null && last.round() < s.round) expected.addAll(nextMoveIds(info, last.moveId()));

        Map<String, Object> current = currentMove(moves, e, s.powers, ascension >= 9, expected);
        if (current != null) lastMoves.put(e.combatId(), new Seen(s.round, Json.str(current, "id", "")));
        return current;
    }

    // The moves that can follow this one in the pattern ("next" of every state that uses it).
    private static Set<String> nextMoveIds(Map<String, Object> info, String moveId) {
        Map<String, String> moveOfState = new java.util.HashMap<>();
        List<Map<String, Object>> states = new ArrayList<>();
        for (Object o : Json.list(Json.map(info.get("attack_pattern")).get("states"))) {
            Map<String, Object> st = Json.map(o);
            states.add(st);
            moveOfState.put(Json.str(st, "id", ""), Json.str(st, "move_id", ""));
        }
        Set<String> out = new HashSet<>();
        for (Map<String, Object> st : states) {
            if (!moveId.equals(Json.str(st, "move_id", ""))) continue;
            String next = moveOfState.get(Json.str(st, "next", ""));
            if (next != null && !next.isEmpty()) out.add(next);
        }
        return out;
    }

    // Which listed move matches what the enemy shows right now (null if we can't tell).
    // 1. The intent icons must match (Attack + Buff, ...).
    // 2. For attacks, the damage the game shows must match the move's damage with the enemy's current
    //    Strength / Weak and your Vulnerable applied (so Plow 20 + 3 Strength = 23 isn't mixed up with Crush 19).
    // 3. If that still leaves a tie, the move the pattern says comes next wins.
    private static Map<String, Object> currentMove(List<Map<String, Object>> moves, CombatState.Enemy e,
                                                   List<CombatState.Power> playerPowers, boolean asc,
                                                   Set<String> expected) {
        if (e.intents().isEmpty()) return null;
        Set<String> now = new HashSet<>();
        int perHit = 0, hits = 0;
        for (CombatState.Intent i : e.intents()) {
            now.add(intentKey(i.type()));
            if (i.damage() > 0) { perHit = i.damage(); hits = Math.max(1, i.hits()); }
        }
        Damage nowCalc = new Damage(Damage.amount(e.powers(), "STRENGTH"), Damage.amount(e.powers(), "WEAK") > 0,
                Damage.amount(playerPowers, "VULNERABLE") > 0, asc);

        Map<String, Object> best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Map<String, Object> m : moves) {
            Set<String> kinds = new HashSet<>();
            for (String part : Json.str(m, "intent", "").split("\\s*\\+\\s*")) kinds.add(intentKey(part));
            if (!kinds.equals(now)) continue;

            int score = 0;
            int base = nowCalc.base(m);
            if (perHit > 0 && base >= 0) {
                score += 10 * Math.abs(nowCalc.apply(base) - perHit);
                if (nowCalc.hits(m) != hits) score += 1000;
            }
            if (expected.contains(Json.str(m, "id", ""))) score -= 5;
            if (score < bestScore) { bestScore = score; best = m; }
        }
        return best;
    }

    private record Pattern(List<Map<String, Object>> order, String footer) { }

    // Moves in the order the enemy uses them (following attack_pattern), with a note on what repeats.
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

    // Maps the game's intent names and monsters.json's words onto one vocabulary.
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

    // ================= rewards =================================================

    // The reward screen: card choices as small cards, then gold / potion / relic and other rewards as chips.
    // Rewards you already took are greyed out.
    private static class RewardsView extends RoundPanel {
        private final String character;

        // owner: whose rewards these are, shown above them (null = don't show it)
        RewardsView(List<CombatState.Reward> rewards, String character, String owner) {
            super(new BorderLayout());
            this.character = character;
            setBorder(BorderFactory.createEmptyBorder(px(8), px(10), px(8), px(10)));
            JPanel col = column();
            if (owner != null) {
                col.add(caption(owner));
                col.add(gap(4));
            }
            for (CombatState.Reward r : rewards) addCards(r, col);
            add(col, BorderLayout.CENTER);
        }

        // True if there's at least one card choice among these rewards (also inside "pick one" sets).
        static boolean hasCards(List<CombatState.Reward> rewards) {
            for (CombatState.Reward r : rewards) {
                if (!r.cards().isEmpty() || hasCards(r.choices())) return true;
            }
            return false;
        }

        // Only card rewards are shown; gold, potions and relics are left out to keep it compact.
        private void addCards(CombatState.Reward r, JPanel col) {
            for (CombatState.Reward c : r.choices()) addCards(c, col);
            if (r.cards().isEmpty()) return;
            col.add(caption(("SpecialCard".equals(r.type()) ? "CARD" : "CARD REWARD - pick 1")
                    + (r.taken() ? "  (taken)" : "")));
            col.add(gap(2));
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, px(6), 0));
            row.setOpaque(false);
            row.setAlignmentX(LEFT_ALIGNMENT);
            for (CombatState.Card c : r.cards()) row.add(cardWithStats(c));
            col.add(row);
            col.add(gap(4));
        }

        // The card, with your win rate in runs that had it underneath (progress.save of the picked profiles).
        // Green = better than your usual win rate with this character, red = worse.
        private JComponent cardWithStats(CombatState.Card c) {
            JPanel col = column();
            CardTile tile = new CardTile(c, 1, false);
            tile.setAlignmentX(CENTER_ALIGNMENT);
            col.add(tile);
            col.add(gap(2));

            coachless.data.CardStats.Stat st = coachless.data.CardStats.card(c.id());
            double base = coachless.data.CardStats.characterWinRate(character);
            JLabel l = new JLabel();
            l.setAlignmentX(CENTER_ALIGNMENT);
            l.setFont(l.getFont().deriveFont(pt(11f)));
            if (st == null || st.runs() == 0) {
                l.setText("<html><center><span style='color:#9AA4B2'>No runs yet</span></center></html>");
            } else {
                double wr = st.winRate();
                String color = Double.isNaN(base) || st.runs() < 3 ? "#DDE1E8"
                        : wr >= base + 0.05 ? "#7EE08A" : wr <= base - 0.05 ? "#FF8A7A" : "#DDE1E8";
                String pick = st.offers() == 0 ? "" : "<br><span style='color:#9AA4B2'>picked "
                        + st.picked() + "/" + st.offers() + "</span>";
                l.setText("<html><center><b style='color:" + color + "'>" + percent(wr) + " win</b>"
                        + "<span style='color:#9AA4B2'> (" + st.runs() + " run" + (st.runs() == 1 ? "" : "s") + ")</span>"
                        + pick + "</center></html>");
            }
            l.setToolTipText("<html>Runs that had " + GameText.esc(c.name()) + ": " + (st == null ? 0 : st.won()) + " won, "
                    + (st == null ? 0 : st.lost()) + " lost"
                    + (Double.isNaN(base) ? "" : "<br>Your overall win rate with " + pretty(GameData.bareId(character))
                    + ": " + percent(base)) + "<br>From progress.save: "
                    + GameText.esc(coachless.data.Profiles.describe()) + "</html>");
            col.add(l);
            return col;
        }

        private static String percent(double v) {
            return Double.isNaN(v) ? "-" : Math.round(v * 100) + "%";
        }
    }

    // ================= small painted pieces ====================================

    // Picture in a box, or the name's initials when the picture is missing.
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
                g.setFont(getFont().deriveFont(Font.BOLD, pt(28f)));
                drawCentered(g, initials(name), getWidth() / 2, getHeight() / 2);
            }
            g.dispose();
        }
    }

    // HP bar with the numbers on it, and a blue shield showing block on the left when there is any.
    private static class HpBar extends JComponent {
        private final int hp, max, block;

        HpBar(int hp, int max, int block, int width) {
            this.hp = hp;
            this.max = max;
            this.block = block;
            Dimension d = new Dimension(width, px(16));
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
                g.setFont(getFont().deriveFont(Font.BOLD, pt(10f)));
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
            g.setFont(getFont().deriveFont(Font.BOLD, pt(10f)));
            drawCentered(g, hp + " / " + max, x + bw / 2, h / 2);
            g.dispose();
        }
    }

    private static class EnergyBadge extends JComponent {
        private final int energy;

        EnergyBadge(int energy) {
            this.energy = energy;
            setPreferredSize(new Dimension(px(24), px(24)));
            setToolTipText("Energy left this turn: " + energy);
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            int s = getWidth();
            g.setPaint(new GradientPaint(0, 0, new Color(0xFFB347), 0, s, new Color(0xE2572B)));
            g.fillOval(1, 1, s - 2, s - 2);
            g.setColor(Color.WHITE);
            g.setFont(getFont().deriveFont(Font.BOLD, pt(13f)));
            drawCentered(g, String.valueOf(energy), s / 2, s / 2);
            g.dispose();
        }
    }

    private static JComponent powerRow(List<CombatState.Power> powers, int width) {
        JPanel row = new JPanel(new WrapLayout(FlowLayout.LEFT, 3, 3)) {
            @Override public Dimension getMaximumSize() { return new Dimension(width, getPreferredSize().height); }
            @Override public Dimension getPreferredSize() {
                // wrap at our own width, not the parent's
                int cell = px(24) + 3;
                int perRow = Math.max(1, (width - 3) / cell);
                int rows = (getComponentCount() + perRow - 1) / perRow;
                return new Dimension(width, rows * cell + 3);
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(LEFT_ALIGNMENT);
        for (CombatState.Power p : powers) row.add(new PowerIcon(p));
        return row;
    }

    // A buff/debuff icon with its amount in the corner.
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
            setPreferredSize(new Dimension(px(24), px(24)));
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
                g.setFont(getFont().deriveFont(Font.BOLD, pt(10f)));
                drawCentered(g, initials(label), s / 2, s / 2);
            }
            if (amount != 0) {
                String a = String.valueOf(amount);
                g.setFont(getFont().deriveFont(Font.BOLD, pt(10f)));
                FontMetrics fm = g.getFontMetrics();
                int tx = s - fm.stringWidth(a) - 1, ty = s - 1;
                g.setColor(Color.BLACK);
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) g.drawString(a, tx + dx, ty + dy);
                g.setColor(debuff ? DEBUFF : Color.WHITE);
                g.drawString(a, tx, ty);
            }
            g.dispose();
        }
    }

    // An intent picture from /images/intents/ (with the damage under it), or a coloured dot when missing.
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
            // the damage goes to the right of the icon
            int textW = text.isEmpty() ? 0 : px(4) + getFontMetrics(textFont()).stringWidth(text);
            setPreferredSize(new Dimension(size + textW, size));
            String tip = pretty(type) + (damage > 0 ? ": " + damage + " damage" + (hits > 1 ? " x " + hits + " hits" : "") : "");
            setToolTipText(tip);
        }

        // read from UIManager because the component has no parent (and no font) yet in the constructor
        private static Font textFont() { return UIManager.getFont("Label.font").deriveFont(Font.BOLD, pt(14f)); }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            if (!GameImages.draw(g, img, 0, 0, size, size)) {
                g.setColor(intentColor(key));
                g.fillOval(1, 1, size - 2, size - 2);
                g.setColor(Color.BLACK);
                g.setFont(getFont().deriveFont(Font.BOLD, size * 0.45f));
                drawCentered(g, key.substring(0, 1).toUpperCase(Locale.ROOT), size / 2, size / 2);
            }
            if (!text.isEmpty()) {
                g.setColor(ATTACK);
                g.setFont(textFont());
                FontMetrics fm = g.getFontMetrics();
                g.drawString(text, size + px(4), size / 2 + (fm.getAscent() - fm.getDescent()) / 2);
            }
            g.dispose();
        }
    }

    // Tries the common ways intent pictures are named: attack.png, intent_attack.png, attack_intent.png,
    // and for attacks the sized versions attack_1 ... attack_5 (bigger hits, bigger icon), like the game uses.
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

    // One pile entry as a tiny pill: cost, name and "x2", coloured by type. Hover for the card text.
    private static class CardChip extends JLabel {
        CardChip(CombatState.Card c, int count) {
            Map<String, Object> info = GameData.card(c.id(), c.name());
            String type = !c.type().isEmpty() ? c.type() : Json.str(info, "type", "");
            String cost = Boolean.TRUE.equals(info.get("is_x_cost")) ? "X" : c.cost();
            setText(c.name() + (count > 1 ? " x" + count : ""));
            setFont(getFont().deriveFont(pt(11f)));
            if (c.upgraded()) setForeground(new Color(0x7EE08A));
            Color edge = typeColor(type);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(edge, 1, true),
                    BorderFactory.createEmptyBorder(px(1), px(5), px(1), px(5))));
            String desc = !c.description().isEmpty() ? c.description()
                    : Json.str(info, c.upgraded() ? "upgrade_description" : "description", "");
            String costs = CharacterExtras.costText(cost, CharacterExtras.starCost(c, info));
            setToolTipText(GameText.tooltip(c.name(), type + (costs.isEmpty() ? "" : "  -  " + costs),
                    CharacterExtras.withExtras(c, desc)));
        }
    }

    // A small card: art, cost, name, coloured by type. Piles show "x2" for duplicates.
    private static class CardTile extends JComponent {
        private final int W = px(74), H = px(96);
        private final CombatState.Card card;
        private final int count;
        private final boolean dimIfUnplayable;
        private int order;   // place in the recommended play order, 0 = not played
        private final BufferedImage art;
        private final String cost;
        private final String starCost;   // Regent cards, "" otherwise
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
            starCost = CharacterExtras.starCost(c, info);
            setPreferredSize(new Dimension(W, H));

            String desc = !c.description().isEmpty() ? c.description()
                    : Json.str(info, c.upgraded() ? "upgrade_description" : "description", "");
            String costs = CharacterExtras.costText(cost, starCost);
            String sub = type + (costs.isEmpty() ? "" : "  -  " + costs);
            setToolTipText(GameText.tooltip(c.name(), sub, CharacterExtras.withExtras(c, desc)));
        }

        void setOrder(int order) {
            this.order = order;
            if (order > 0) setToolTipText(getToolTipText().replace("</div></html>",
                    "<br><span style='color:#7EE08A'>Play #" + order + " this turn</span></div></html>"));
        }

        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = smooth(g0);
            Color edge = typeColor(type);
            g.setColor(new Color(0x1E2230));
            g.fillRoundRect(1, 1, W - 2, H - 2, 10, 10);
            g.setColor(new Color(edge.getRed(), edge.getGreen(), edge.getBlue(), 40));
            g.fillRoundRect(1, 1, W - 2, H - 2, 10, 10);

            int ax = px(5), ay = px(6), aw = W - px(10), ah = px(46);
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
            g.drawRoundRect(1, 1, W - 3, H - 3, 10, 10);

            // name (green when upgraded) and type
            g.setFont(getFont().deriveFont(Font.BOLD, pt(11f)));
            g.setColor(card.upgraded() ? new Color(0x7EE08A) : Color.WHITE);
            drawCentered(g, fitText(g, card.name(), W - px(8)), W / 2, ay + ah + px(14));
            g.setFont(getFont().deriveFont(pt(9f)));
            g.setColor(new Color(0xB8C0CC));
            drawCentered(g, type, W / 2, ay + ah + px(29));

            if (!cost.isEmpty()) {
                int s = px(20);
                g.setPaint(new GradientPaint(0, 0, new Color(0xFFB347), 0, s, new Color(0xE2572B)));
                g.fillOval(0, 0, s, s);
                g.setColor(new Color(0x1E2230));
                g.setStroke(new BasicStroke(1.5f));
                g.drawOval(0, 0, s, s);
                g.setColor(Color.WHITE);
                g.setFont(getFont().deriveFont(Font.BOLD, pt(12f)));
                drawCentered(g, cost, s / 2, s / 2);
            }
            if (!starCost.isEmpty()) {
                // under the energy cost, like in the game
                int s = px(22);
                CharacterExtras.paintStar(g, starCost, -px(1), cost.isEmpty() ? 0 : px(18), s, pt(10f));
            }
            if (count > 1) {
                String t = "x" + count;
                g.setFont(getFont().deriveFont(Font.BOLD, pt(12f)));
                int tw = g.getFontMetrics().stringWidth(t) + px(10);
                g.setColor(new Color(0, 0, 0, 190));
                g.fillRoundRect(W - tw - px(4), px(4), tw, px(18), px(9), px(9));
                g.setColor(Color.WHITE);
                drawCentered(g, t, W - px(4) - tw / 2, px(13));
            }
            if (dimIfUnplayable && !card.playable()) {
                g.setColor(new Color(0, 0, 0, 120));
                g.fillRoundRect(1, 1, W - 2, H - 2, 14, 14);
            }
            if (card.plays() > 1) {
                // purple "x2" at the bottom of the art: Replay (Glam...) plays the card again
                String t = "x" + card.plays();
                g.setFont(getFont().deriveFont(Font.BOLD, pt(10f)));
                int tw = g.getFontMetrics().stringWidth(t) + px(8);
                g.setColor(new Color(0x8E5BD6));
                g.fillRoundRect(ax + px(2), ay + ah - px(16), tw, px(14), px(7), px(7));
                g.setColor(Color.WHITE);
                drawCentered(g, t, ax + px(2) + tw / 2, ay + ah - px(9));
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

    // Asks for the Slay the Spire 2 folder. Returns false if the player cancelled or picked a wrong folder.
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

    // Moves the mod to a different game folder, offering to remove the copy from the old one.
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
                            + "<br>Restart Slay the Spire 2 and launch the modded version of the game.</html>",
                    "Combat tracker", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            String why = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            boolean locked = ex instanceof java.nio.file.FileSystemException
                    && !(ex instanceof java.nio.file.NoSuchFileException);
            JOptionPane.showMessageDialog(this,
                    "<html>Could not install the combat tracker.<br>"
                            + (locked ? "<b>Close Slay the Spire 2 first</b> (the game keeps the mod file open while it runs), then try again.<br><br>" : "")
                            + "<span style='color:#9AA4B2'>" + GameText.esc(why) + "</span></html>",
                    "Combat tracker", JOptionPane.ERROR_MESSAGE);
        }
        refresh();
    }

    // ================= helpers =================================================

    // A panel with a softly rounded, slightly lighter background.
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
        Component c = Box.createVerticalStrut(px(h));
        ((JComponent) c).setAlignmentX(LEFT_ALIGNMENT);
        return c;
    }

    private static JLabel caption(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, pt(11f)));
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

    // IRONCLAD -> Ironclad, EYE_LASERS -> Eye Lasers, DebuffStrong -> Debuff Strong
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
