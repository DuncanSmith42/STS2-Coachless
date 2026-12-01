package coachless.data;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    // A friend's runs. skipped: co-op runs left out because we can't tell which player is the friend.
    public record Friend(List<Run> runs, int skipped) { }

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
        } catch (IOException | UncheckedIOException e) {
            // folder went away while reading: return what we have
        }
        return runs;
    }

    // The runs in a folder a friend gave you (their history folder, or any folder above it).
    // Which player is the friend in co-op runs: the Steam id in the path if there is one, else the only player
    // who is in every other co-op run. It's never you (myIds). If it isn't clear, co-op runs are skipped,
    // because guessing could show your own runs as theirs. Exact copies of a run count once.
    public static Friend loadFriend(Path folder, Set<String> myIds) {
        Map<Map<String, Object>, Path> files = new LinkedHashMap<>();   // contents -> file, so copies match
        try (Stream<Path> walk = Files.walk(folder, 7)) {
            for (Path f : (Iterable<Path>) walk.limit(20000).filter(p -> p.toString().endsWith(".run"))::iterator) {
                try {
                    // of two copies, keep one that has the friend's Steam id in its path
                    files.merge(Json.map(Json.parse(Files.readString(f))), f,
                            (a, b) -> friendId(a, myIds) != null ? a : b);
                } catch (Exception e) {
                    // not a run file: skip it
                }
            }
        } catch (IOException | UncheckedIOException e) {
            // part of the folder can't be read: use what we have
        }

        Set<Object> inEveryRun = null;
        for (Map.Entry<Map<String, Object>, Path> e : files.entrySet()) {
            List<Object> players = Json.list(e.getKey().get("players"));
            if (players.size() < 2 || friendId(e.getValue(), myIds) != null) continue;
            Set<Object> ids = new HashSet<>();
            for (Object p : players) ids.add(Json.map(p).get("id"));
            if (inEveryRun == null) inEveryRun = ids;
            else inEveryRun.retainAll(ids);
        }
        if (inEveryRun != null) {
            inEveryRun.removeIf(id -> myIds.stream().anyMatch(me -> me.matches("\\d+") && sameId(me, id)));
        }
        Object owner = inEveryRun != null && inEveryRun.size() == 1 ? inEveryRun.iterator().next() : null;

        List<Run> runs = new ArrayList<>();
        int skipped = 0;
        for (Map.Entry<Map<String, Object>, Path> e : files.entrySet()) {
            List<Object> players = Json.list(e.getKey().get("players"));
            String pathId = friendId(e.getValue(), myIds);
            Map<String, Object> player = players.size() == 1 ? Json.map(players.get(0)) : null;
            if (players.size() > 1) {
                for (Object o : players) {
                    Map<String, Object> p = Json.map(o);
                    if (pathId != null ? sameId(pathId, p.get("id")) : sameValue(owner, p.get("id"))) player = p;
                }
                if (player == null) skipped++;
            }
            if (player == null) continue;
            try {
                runs.add(toRun(e.getValue(), e.getKey(), player));
            } catch (RuntimeException notARun) {
                // unexpected contents: skip it
            }
        }
        return new Friend(runs, skipped);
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
            return toRun(file, root, player);
        } catch (Exception e) {
            return null;   // not a run file, or half-written
        }
    }

    // The run from this player's point of view.
    private static Run toRun(Path file, Map<String, Object> root, Map<String, Object> player) {
        List<Object> players = Json.list(root.get("players"));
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
    }

    // The Steam id in a friend's path, or null. Any folder named like a Steam id counts (17 digits starting with
    // 7656119), it doesn't have to be inside "steam". Your own ids are ignored, and the folder closest to the
    // file wins, so a friend's folder can even be inside yours.
    private static String friendId(Path file, Set<String> myIds) {
        Path p = file.toAbsolutePath();
        for (int i = p.getNameCount() - 2; i >= 0; i--) {
            String name = p.getName(i).toString();
            if (name.matches("7656119\\d{10}") && !myIds.contains(name)) return name;
        }
        return null;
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
