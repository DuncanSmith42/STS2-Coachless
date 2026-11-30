package coachless.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

// Your own card statistics from the game's progress.save: for every card, how many runs that had it
// were won or lost, and how often you picked or skipped it when it was offered.
// It finds progress.save by itself (the newest one under the game's user-data folder) and re-reads it
// when the game saves, so the numbers stay current. Call use(path) to point it at a specific file instead.
public final class CardStats {
    public record Stat(int won, int lost, int picked, int skipped) {
        public int runs() { return won + lost; }

        public double winRate() { return runs() == 0 ? Double.NaN : won / (double) runs(); }

        public int offers() { return picked + skipped; }

        public double pickRate() { return offers() == 0 ? Double.NaN : picked / (double) offers(); }
    }

    private static final long CHECK_EVERY_MS = 3000;

    private static Path file;
    private static boolean fileChosen;          // true when use() was called
    private static long loadedModified = Long.MIN_VALUE;
    private static long lastCheck;
    private static Map<String, Stat> cards = new HashMap<>();
    private static Map<String, int[]> characters = new HashMap<>();   // CHARACTER id -> {wins, losses}

    private CardStats() { }

    // Read this progress.save instead of searching for one.
    public static synchronized void use(Path progressSave) {
        file = progressSave;
        fileChosen = progressSave != null;
        loadedModified = Long.MIN_VALUE;
        lastCheck = 0;
    }

    // Stats for a card ("CARD.QUASAR" or "QUASAR"), or null if you've never had it in a finished run.
    public static synchronized Stat card(String id) {
        refresh();
        return cards.get(GameData.bareId(id));
    }

    // Your overall win rate with this character ("NECROBINDER"), or NaN if there are no finished runs.
    public static synchronized double characterWinRate(String character) {
        refresh();
        int[] wl = characters.get(GameData.bareId(character));
        return wl == null || wl[0] + wl[1] == 0 ? Double.NaN : wl[0] / (double) (wl[0] + wl[1]);
    }

    private static void refresh() {
        long now = System.currentTimeMillis();
        if (now - lastCheck < CHECK_EVERY_MS) return;
        lastCheck = now;
        if (!fileChosen) {
            Path found = find();
            if (found != null && !found.equals(file)) {
                file = found;
                loadedModified = Long.MIN_VALUE;
            }
        }
        if (file == null) return;
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            if (modified == loadedModified) return;
            load(Files.readString(file));
            loadedModified = modified;
        } catch (Exception e) {
            // missing or half-written: keep the old numbers and try again later
        }
    }

    private static void load(String json) {
        Map<String, Object> root = Json.map(Json.parse(json));
        Map<String, Stat> c = new HashMap<>();
        for (Object o : Json.list(root.get("card_stats"))) {
            Map<String, Object> m = Json.map(o);
            c.put(GameData.bareId(Json.str(m, "id", "")), new Stat((int) Json.num(m, "times_won", 0),
                    (int) Json.num(m, "times_lost", 0), (int) Json.num(m, "times_picked", 0),
                    (int) Json.num(m, "times_skipped", 0)));
        }
        Map<String, int[]> ch = new HashMap<>();
        for (Object o : Json.list(root.get("character_stats"))) {
            Map<String, Object> m = Json.map(o);
            ch.put(GameData.bareId(Json.str(m, "id", "")),
                    new int[] { (int) Json.num(m, "total_wins", 0), (int) Json.num(m, "total_losses", 0) });
        }
        cards = c;
        characters = ch;
    }

    // The most recently saved progress.save under the game's user-data folder (the profile you play on).
    private static Path find() {
        Path base = CombatWatcher.defaultFile().getParent();
        if (base == null || !Files.isDirectory(base)) return null;
        try (Stream<Path> files = Files.walk(base, 6)) {
            return files.filter(p -> p.getFileName().toString().equals("progress.save"))
                    .max((a, b) -> Long.compare(modified(a), modified(b)))
                    .orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static long modified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }
}
