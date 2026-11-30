package coachless.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

// Your finished runs, read from the game's run history (.run files, one per run).
// Each run keeps whether it was won, your character, the relics and cards you had at the end, and every
// card reward you were offered (picked or skipped; shop offers are left out).
// In multiplayer runs only your own player is used: the one whose id matches the Steam id
// in the save folder path (steam/<id>/...), or the first player if that can't be told.
public final class RunHistory {
    public record CardChoice(String card, boolean picked) { }

    public record Run(Path file, boolean win, boolean abandoned, String character, List<String> relics,
        List<String> deck, List<CardChoice> cardChoices, int ascension, long startTime,int players) { }

    private record Cached(long modified, Run run) { }

    private static final Map<Path, Cached> cache = new HashMap<>();

    private RunHistory() { }

    // All runs in this folder (and its subfolders). Files that haven't changed aren't read again.
    public static synchronized List<Run> load(Path folder) {
        List<Run> runs = new ArrayList<>();
        if (folder == null || !Files.isDirectory(folder)) return runs;
        String me = steamId(folder);
        try (Stream<Path> files = Files.walk(folder, 4)) {
            for (Path f : (Iterable<Path>) files.filter(p -> p.getFileName().toString().endsWith(".run"))::iterator) {
                long modified = Files.getLastModifiedTime(f).toMillis();
                Cached c = cache.get(f);
                if (c == null || c.modified() != modified) {
                    c = new Cached(modified, read(f, me));
                    cache.put(f, c);
                }
                if (c.run() != null) runs.add(c.run());
            }
        } catch (IOException e) {
            // folder went away while reading: return what we have
        }
        return runs;
    }

    // The history folder of the profile you play on: next to the newest progress.save, or any folder
    // with .run files under the game's user-data folder. Null if none is found.
    public static Path defaultFolder() {
        Path base = CombatWatcher.defaultFile().getParent();
        if (base == null || !Files.isDirectory(base)) return null;
        Path newestRun = null;
        long newest = Long.MIN_VALUE;
        try (Stream<Path> files = Files.walk(base, 7)) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.getFileName().toString().endsWith(".run"))::iterator) {
                long m = Files.getLastModifiedTime(p).toMillis();
                if (m > newest) { newest = m; newestRun = p; }
            }
        } catch (IOException e) {
            return null;
        }
        return newestRun == null ? null : newestRun.getParent();
    }

    private static Run read(Path file, String me) {
        try {
            Map<String, Object> root = Json.map(Json.parse(Files.readString(file)));
            List<Object> players = Json.list(root.get("players"));
            if (players.isEmpty()) return null;
            Map<String, Object> player = Json.map(players.get(0));
            for (Object o : players) {
                Map<String, Object> p = Json.map(o);
                if (me != null && sameId(me, p.get("id"))) player = p;
            }
            List<String> relics = ids(player.get("relics"));
            List<String> deck = ids(player.get("deck"));

            // card rewards: map_point_history is a list per act of floors, each floor has one entry per player
            Object myId = player.get("id");
            List<CardChoice> choices = new ArrayList<>();
            for (Object act : Json.list(root.get("map_point_history"))) {
                for (Object floor : Json.list(act)) {
                    if (isShop(Json.map(floor))) continue;   // shop cards are for sale, not a "pick 1" reward
                    for (Object st : Json.list(Json.map(floor).get("player_stats"))) {
                        Map<String, Object> stats = Json.map(st);
                        if (players.size() > 1 && !sameValue(myId, stats.get("player_id"))) continue;
                        for (Object c : Json.list(stats.get("card_choices"))) {
                            Map<String, Object> choice = Json.map(c);
                            String id = Json.str(Json.map(choice.get("card")), "id", "");
                            if (!id.isEmpty()) {
                                choices.add(new CardChoice(GameData.bareId(id), Boolean.TRUE.equals(choice.get("was_picked"))));
                            }
                        }
                    }
                }
            }
            return new Run(file, Boolean.TRUE.equals(root.get("win")), Boolean.TRUE.equals(root.get("was_abandoned")),
                    GameData.bareId(Json.str(player, "character", "")), relics, deck, choices,
                    (int) Json.num(root, "ascension", 0), (long) Json.num(root, "start_time", 0), players.size());
        } catch (Exception e) {
            return null;   // not a run file, or half-written
        }
    }

    // ".../steam/76561199013271016/profile1/..." -> "76561199013271016"
    private static String steamId(Path folder) {
        Path p = folder.toAbsolutePath();
        for (int i = 0; i < p.getNameCount() - 1; i++) {
            if (p.getName(i).toString().equalsIgnoreCase("steam")) {
                String next = p.getName(i + 1).toString();
                if (next.matches("\\d+")) return next;
            }
        }
        return null;
    }

    // ["RELIC.X", ...] or [{"id": "CARD.X", ...}, ...] -> ["X", ...]
    private static List<String> ids(Object list) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.list(list)) {
            String id = o instanceof String s ? s : Json.str(Json.map(o), "id", "");
            if (!id.isEmpty()) out.add(GameData.bareId(id));
        }
        return out;
    }

    private static boolean isShop(Map<String, Object> floor) {
        if ("shop".equals(Json.str(floor, "map_point_type", ""))) return true;
        for (Object r : Json.list(floor.get("rooms"))) {
            if ("shop".equals(Json.str(Json.map(r), "room_type", ""))) return true;
        }
        return false;
    }

    private static boolean sameValue(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) return x.doubleValue() == y.doubleValue();
        return a != null && a.equals(b);
    }

    // Steam ids have 17 digits, more than a double holds exactly, so compare them the way the JSON parser
    // stores them (as doubles): the same id always rounds to the same double, different players don't.
    private static boolean sameId(String steamId, Object id) {
        if (id instanceof Number n) return Double.parseDouble(steamId) == n.doubleValue();
        return id != null && steamId.equals(id.toString());
    }
}
