package coachless.ui;

import coachless.data.GameData;
import coachless.data.RelicCatalog;
import coachless.data.RelicInfo;
import coachless.data.RunHistory;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

// Relic win rates from your run history: for every relic, how many finished runs ended with it and how many
// of those you won, compared with your overall win rate.
public class RelicStatsPanel extends RunStatsPanel {
    private static final int ICON = 28;

    private final JCheckBox hideStarters;
    private final Map<String, ImageIcon> icons = new HashMap<>();

    public RelicStatsPanel() {
        super("Relic Win Rates", List.of(
                new Column("", Kind.ICON, ICON + 16),
                new Column("Relic", Kind.TEXT, 220),
                new Column("Runs", Kind.COUNT, 0),
                new Column("Wins", Kind.COUNT, 0),
                new Column("Win %", Kind.PERCENT, 0),
                new Column("vs. overall", Kind.POINTS, 0)), 2);
        hideStarters = addFilter("Hide starting relics", "hideStarters", true);
        start();
    }

    @Override protected List<Object[]> rows(List<RunHistory.Run> runs, double baseline) {
        Map<String, int[]> perRelic = new LinkedHashMap<>();   // relic -> {runs, wins}
        for (RunHistory.Run r : runs) {
            for (String relic : new TreeSet<>(r.relics())) {
                int[] c = perRelic.computeIfAbsent(relic, k -> new int[2]);
                c[0]++;
                if (r.win()) c[1]++;
            }
        }
        String character = selectedCharacter();
        List<Object[]> rows = new ArrayList<>();
        for (Map.Entry<String, int[]> e : perRelic.entrySet()) {
            RelicInfo info = RelicCatalog.get(e.getKey());
            if (hideStarters.isSelected() && isStarter(e.getKey(), info)) continue;
            int n = e.getValue()[0], w = e.getValue()[1];
            double winRate = rate(w, n);
            rows.add(new Object[] { e.getKey(), info.nameFor(character == null ? "" : character), n, w, winRate,
                    Double.isNaN(baseline) ? Double.NaN : winRate - baseline });
        }
        return rows;
    }

    // In a character's starting relics (characters.json), or a "Starter" relic in relics.json
    private static boolean isStarter(String id, RelicInfo info) {
        return GameData.startingRelics().contains(id) || "Starter".equals(info.rarityShort());
    }

    @Override protected int runsColumn() { return 2; }

    @Override protected String tooltip(Object[] row) {
        RelicInfo info = RelicCatalog.get((String) row[0]);
        return "<html><div style='width:260px'><b>" + GameText.esc((String) row[1]) + "</b><br>"
                + GameText.toHtml(info.description()) + "<br><br>" + row[3] + " wins in " + row[2]
                + " runs</div></html>";
    }

    @Override protected ImageIcon icon(String id) {
        return icons.computeIfAbsent(id, k -> {
            String path = RelicCatalog.get(k).imageFor("");
            if (path == null || path.isEmpty()) return null;
            try (InputStream in = RelicStatsPanel.class.getResourceAsStream(path)) {
                BufferedImage img = GameImages.fit(in == null ? null : ImageIO.read(in), ICON, ICON);
                return img == null ? null : new ImageIcon(img);
            } catch (Exception e) {
                return null;
            }
        });
    }
}
