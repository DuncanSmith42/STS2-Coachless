package coachless.data;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Loads relics.json once and looks relics up by id (the part after "RELIC.", e.g. "HAPPY_FLOWER").
 * Put relics.json in src/main/resources (any of the folders in PATHS works).
 */
public final class RelicCatalog {
    private RelicCatalog() {}

    private static final String[] PATHS = {
            "/relics.json", "/data/relics.json", "/game_data/relics.json", "/coachless/game_data/relics.json"};

    private static final String[] COMBAT_PATHS = {
            "/combat_relics.txt", "/data/combat_relics.txt", "/game_data/combat_relics.txt",
            "/coachless/game_data/combat_relics.txt"};

    private static Map<String, RelicInfo> byId;
    private static boolean found;
    private static Set<String> combatIds;

    // The relic's info, or a readable fallback if relics.json doesn't list it (or wasn't found).
    public static synchronized RelicInfo get(String id) {
        load();
        RelicInfo info = byId.get(id);
        return info != null ? info : RelicInfo.unknown(id);
    }

    // The relic ids held by one player, read from that player's object in current_run.save (null-safe).
    public static List<String> idsFrom(Map<String, Object> player) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.list(player.get("relics"))) {
            String id = Json.str(Json.map(o), "id", "");
            if (!id.isEmpty()) out.add(id.substring(id.indexOf('.') + 1));
        }
        return out;
    }

    //  True if this relic matters during a fight. Everything shows when combat_relics.txt is missing, and 
    // relics that aren't in relics.json at all are not hidden.
    public static synchronized boolean isCombat(String id) {
        load();
        if (combatIds == null || !byId.containsKey(id)) return true;
        return combatIds.contains(id);
    }

    /** False if relics.json couldn't be found/read, so the UI can say so. */
    public static synchronized boolean isLoaded() {
        load();
        return found;
    }

    private static void loadCombatList() {
        for (String path : COMBAT_PATHS) {
            try (InputStream in = RelicCatalog.class.getResourceAsStream(path)) {
                if (in == null) continue;
                Set<String> ids = new HashSet<>();
                for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                    String t = line.strip();
                    if (!t.isEmpty() && !t.startsWith("#")) ids.add(t);
                }
                combatIds = ids;
                return;
            } catch (Exception ignored) {
                // unreadable: try the next location
            }
        }
    }

    private static void load() {
        if (byId != null) return;
        byId = new HashMap<>();
        loadCombatList();
        for (String path : PATHS) {
            try (InputStream in = RelicCatalog.class.getResourceAsStream(path)) {
                if (in == null) continue;
                for (Object o : Json.list(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)))) {
                    Map<String, Object> r = Json.map(o);
                    String id = Json.str(r, "id", "");
                    if (id.isEmpty()) continue;
                    byId.put(id, new RelicInfo(id, Json.str(r, "name", id), Json.str(r, "description", ""),
                            Json.str(r, "rarity", ""), Json.str(r, "image_url", ""),
                            strings(r.get("image_variants")), strings(r.get("name_variants"))));
                }
                found = true;
                return;
            } catch (Exception ignored) {
                // unreadable file: try the next location
            }
        }
    }

    private static Map<String, String> strings(Object o) {
        Map<String, String> out = new LinkedHashMap<>();
        if (o instanceof Map) {
            for (Map.Entry<String, Object> e : Json.map(o).entrySet()) {
                if (e.getValue() instanceof String s) out.put(e.getKey(), s);
            }
        }
        return out;
    }
}