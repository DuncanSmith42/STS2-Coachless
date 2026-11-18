package coachless.data;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

// Loads relics.json once and looks relics up by id (the part after "RELIC.", e.g. "HAPPY_FLOWER").
public final class RelicCatalog {
    private RelicCatalog() {}

    private static final String[] PATHS = {"/descriptions/relics.json", "/data/relics.json", "/game_data/relics.json", "/coachless/game_data/relics.json"};

    private static Map<String, RelicInfo> byId;
    private static boolean found;

    // The relic's info, or a readable fallback if relics.json wasn't found.
    public static synchronized RelicInfo get(String id) {
        load();
        RelicInfo info = byId.get(id);
        return info != null ? info : RelicInfo.unknown(id);
    }

    // False if relics.json couldn't be found/read, so the UI can say so.
    public static synchronized boolean isLoaded() {
        load();
        return found;
    }

    private static void load() {
        if (byId != null) return;
        byId = new HashMap<>();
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