package coachless.ui;

import coachless.data.GameData;
import coachless.data.Json;
import coachless.data.RunHistory;

import javax.swing.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

// Card stats from your run history, per character if you like:
// - Pick rate: how often you took the card when it was offered as a reward (shop offers don't count)
// - Win rate: of the finished runs that ended with the card in your deck, how many you won,
//   compared with your overall win rate ("vs. overall").
public class CardStatsPanel extends RunStatsPanel {
    private static final int ICON_W = 40, ICON_H = 30;
    private static final Set<String> JUNK = Set.of("Curse", "Status");

    private final JCheckBox hideStarters;
    private final JCheckBox hideJunk;
    private final Map<String, ImageIcon> icons = new HashMap<>();

    public CardStatsPanel() {
        super("Card Stats", List.of(
                new Column("", Kind.ICON, ICON_W + 12),
                new Column("Card", Kind.TEXT, 200),
                new Column("Picked", Kind.COUNT, 0),
                new Column("Skipped", Kind.COUNT, 0),
                new Column("Pick %", Kind.PERCENT, 0),
                new Column("Runs", Kind.COUNT, 0),
                new Column("Wins", Kind.COUNT, 0),
                new Column("Win %", Kind.PERCENT, 0),
                new Column("vs. overall", Kind.POINTS, 0)), 5);
        hideStarters = addFilter("Hide starting cards", "hideStarters", true);
        hideJunk = addFilter("Hide curses & statuses", "hideJunk", true);
        start();
    }

    @Override protected List<Object[]> rows(List<RunHistory.Run> runs, double baseline) {
        Map<String, int[]> stats = new TreeMap<>();   // card -> {picked, skipped, runs, wins}
        for (RunHistory.Run r : runs) {
            for (String card : new LinkedHashSet<>(r.deck())) {
                int[] s = stats.computeIfAbsent(card, k -> new int[4]);
                s[2]++;
                if (r.win()) s[3]++;
            }
            for (RunHistory.CardChoice c : r.cardChoices()) {
                int[] s = stats.computeIfAbsent(c.card(), k -> new int[4]);
                if (c.picked()) s[0]++;
                else s[1]++;
            }
        }
        List<Object[]> rows = new ArrayList<>();
        for (Map.Entry<String, int[]> e : stats.entrySet()) {
            String id = e.getKey();
            Map<String, Object> info = GameData.card(id, null);
            String rarity = Json.str(info, "rarity", "");
            if (hideStarters.isSelected() && isStarter(id, rarity)) continue;
            if (hideJunk.isSelected() && (JUNK.contains(rarity) || JUNK.contains(Json.str(info, "type", "")))) continue;
            int[] s = e.getValue();
            double winRate = rate(s[3], s[2]);
            rows.add(new Object[] { id, Json.str(info, "name", BattleView.pretty(id)), s[0], s[1], rate(s[0], s[0] + s[1]),
                    s[2], s[3], winRate, Double.isNaN(winRate) || Double.isNaN(baseline) ? Double.NaN : winRate - baseline });
        }
        return rows;
    }

    // In a character's starting deck (characters.json), a "Basic" card in cards.json, or - for characters
    // missing from the json files, like the Fool - a plain Strike/Defend such as STRIKE_FOOL
    private static boolean isStarter(String id, String rarity) {
        return GameData.startingCards().contains(id) || "Basic".equals(rarity)
                || id.matches("(STRIKE|DEFEND)_[A-Z]+");
    }

    @Override protected int runsColumn() { return 5; }

    @Override protected String tooltip(Object[] row) {
        Map<String, Object> info = GameData.card((String) row[0], null);
        String sub = Json.str(info, "rarity", "") + " " + Json.str(info, "type", "");
        return "<html><div style='width:260px'><b>" + GameText.esc((String) row[1]) + "</b>"
                + "<br><span style='color:#9AA4B2'>" + GameText.esc(sub.trim()) + "</span><br>"
                + GameText.toHtml(Json.str(info, "description", "")) + "<br><br>"
                + "Picked " + row[2] + " of " + ((int) row[2] + (int) row[3]) + " times offered<br>"
                + row[6] + " wins in " + row[5] + " runs that ended with it</div></html>";
    }

    @Override protected ImageIcon icon(String id) {
        return icons.computeIfAbsent(id, k -> {
            Map<String, Object> info = GameData.card(k, null);
            BufferedImage img = GameImages.fit(GameImages.get("cards", GameData.imageName(info, k),
                    k.toLowerCase(Locale.ROOT)), ICON_W, ICON_H);
            return img == null ? null : new ImageIcon(img);
        });
    }
}
