package coachless.data;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

// Your own card statistics for the live card rewards: for every card, how many runs that had it were won
// or lost, and how often you picked or skipped it when it was offered.
// The numbers are the progress.save totals of the profiles picked in the Profiles menu, added together.
public final class CardStats {
    public record Stat(int won, int lost, int picked, int skipped) {
        public int runs() { return won + lost; }

        public double winRate() { return runs() == 0 ? Double.NaN : won / (double) runs(); }

        public int offers() { return picked + skipped; }

        public double pickRate() { return offers() == 0 ? Double.NaN : picked / (double) offers(); }

        private Stat plus(Stat o) {
            return new Stat(won + o.won, lost + o.lost, picked + o.picked, skipped + o.skipped);
        }
    }

    private static List<ProgressSave> addedUp;   // the saves the maps below were made from
    private static final Map<String, Stat> cards = new HashMap<>();
    private static final Map<String, long[]> characters = new HashMap<>();   // "NECROBINDER" -> {wins, losses}

    private CardStats() { }

    // Stats for a card ("CARD.QUASAR" or "QUASAR"), or null if you've never had it in a finished run.
    public static Stat card(String id) {
        refresh();
        return cards.get(GameData.bareId(id));
    }

    // Your overall win rate with this character ("NECROBINDER"), or NaN if there are no finished runs.
    public static double characterWinRate(String character) {
        refresh();
        long[] wl = characters.get(GameData.bareId(character));
        return wl == null || wl[0] + wl[1] == 0 ? Double.NaN : wl[0] / (double) (wl[0] + wl[1]);
    }

    private static void refresh() {
        List<ProgressSave> saves = Profiles.progressSaves();
        if (saves == addedUp) return;
        addedUp = saves;
        cards.clear();
        characters.clear();
        for (ProgressSave save : saves) {
            // ProgressSave keeps cards as {picked, skipped, won, lost}
            save.cards.forEach((id, v) -> cards.merge(GameData.bareId(id),
                    new Stat((int) v[2], (int) v[3], (int) v[0], (int) v[1]), Stat::plus));
            save.characters.forEach((id, v) -> characters.merge(GameData.bareId(id), v,
                    (a, b) -> new long[] { a[0] + b[0], a[1] + b[1] }));
        }
    }
}
