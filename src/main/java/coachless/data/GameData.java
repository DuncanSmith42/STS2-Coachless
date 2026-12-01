package coachless.data;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;


// Card, monster, power, potion and affliction info from the JSON files in src/main/resources/descriptions/.
// Each lookup returns the raw JSON object (read it with Json.str / Json.num), or an empty map if unknown.
// Ids are forgiving: "POTION.BLOCK_POTION", "block_potion" and "BLOCK_POTION" all find the same entry.
public final class GameData {
    private static final String DIR = "/descriptions/";

    // A keyword or game term ("EXHAUST", "Retain", "Channel", "Replay"...) from keywords.json, then
    // glossary.json. Empty map if neither has it.
    public static synchronized Map<String, Object> term(String idOrName) {
        if (terms == null) {
            terms = load("keywords.json");
            load("glossary.json").forEach(terms::putIfAbsent);
            termsByName = byName(terms);
        }
        Map<String, Object> hit = find(terms, termsByName, idOrName, idOrName, "");
        // "Evoked" -> Evoke, "Channeled" -> Channel, "Channels" -> Channel
        for (String end : new String[] { "d", "ed", "s" }) {
            if (!hit.isEmpty() || idOrName == null || !idOrName.endsWith(end)) continue;
            hit = find(terms, termsByName, null, idOrName.substring(0, idOrName.length() - end.length()), "");
        }
        return hit;
    }

    // Orbs by id ("DARK_ORB") or, failing that, by name ("Dark").
    public static synchronized Map<String, Object> orb(String id, String name) {
        if (orbs == null) { orbs = load("orbs.json"); orbsByName = byName(orbs); }
        return find(orbs, orbsByName, id, name, "");
    }
    private static Map<String, Map<String, Object>> cards, monsters, powers, potions, afflictions, orbs;
    private static Map<String, Map<String, Object>> cardsByName, monstersByName, powersByName, orbsByName;
    private static Map<String, Map<String, Object>> terms, termsByName;
    private static java.util.Set<String> startingCards, startingRelics;

    private GameData() { }

    public static synchronized Map<String, Object> card(String id, String name) {
        if (cards == null) { cards = load("cards.json"); cardsByName = byName(cards); }
        return find(cards, cardsByName, id, name, "");
    }

    public static synchronized Map<String, Object> monster(String id, String name) {
        if (monsters == null) { monsters = load("monsters.json"); monstersByName = byName(monsters); }
        return find(monsters, monstersByName, id, name, "");
    }

    // The game names powers like STRENGTH_POWER, powers.json just STRENGTH: both work.
    public static synchronized Map<String, Object> power(String id, String name) {
        if (powers == null) { powers = load("powers.json"); powersByName = byName(powers); }
        return find(powers, powersByName, id, name, "_POWER");
    }

    public static synchronized Map<String, Object> potion(String id) {
        if (potions == null) potions = load("potions.json");
        return find(potions, Map.of(), id, null, "");
    }

    public static synchronized Map<String, Object> affliction(String id) {
        if (afflictions == null) afflictions = load("afflictions.json");
        return find(afflictions, Map.of(), id, null, "");
    }

        // Cards in any character's starting deck (from characters.json), as ids like STRIKE_SILENT.
    public static synchronized java.util.Set<String> startingCards() {
        if (startingCards == null) loadStarters();
        return startingCards;
    }

    // Every character's starting relic (from characters.json), as ids like BURNING_BLOOD.
    public static synchronized java.util.Set<String> startingRelics() {
        if (startingRelics == null) loadStarters();
        return startingRelics;
    }

    // characters.json writes names like "StrikeSilent"; the game's ids are STRIKE_SILENT.
    private static void loadStarters() {
        startingCards = new java.util.HashSet<>();
        startingRelics = new java.util.HashSet<>();
        for (Map<String, Object> c : load("characters.json").values()) {
            for (Object o : Json.list(c.get("starting_deck"))) startingCards.add(snake(String.valueOf(o)));
            for (Object o : Json.list(c.get("starting_relics"))) startingRelics.add(snake(String.valueOf(o)));
        }
    }

    private static String snake(String pascal) {
        return pascal.replaceAll("(?<=[a-z0-9])(?=[A-Z])", "_").toUpperCase(Locale.ROOT);
    }

    //"CHARACTER.IRONCLAD" -> "IRONCLAD"
    public static String bareId(String id) {
        if (id == null) return "";
        return id.substring(id.indexOf('.') + 1).trim().toUpperCase(Locale.ROOT);
    }

    // File name (no folder, no extension) of the picture for an entry: the name in its image_url
    // ("/static/images/monsters/orb_head.webp" -> "orb_head"), else the id in lower case.
    public static String imageName(Map<String, Object> entry, String fallbackId) {
        String url = Json.str(entry, "image_url", "");
        if (!url.isEmpty()) {
            String file = url.substring(url.lastIndexOf('/') + 1);
            int dot = file.lastIndexOf('.');
            return dot > 0 ? file.substring(0, dot) : file;
        }
        return bareId(fallbackId).toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> find(Map<String, Map<String, Object>> byId, Map<String, Map<String, Object>> byName,
            String id, String name, String suffix) {
        String key = bareId(id);
        if (key.endsWith("+")) key = key.substring(0, key.length() - 1);      // upgraded card
        Map<String, Object> hit = byId.get(key);
        if (hit == null && !suffix.isEmpty() && key.endsWith(suffix)) {
            hit = byId.get(key.substring(0, key.length() - suffix.length()));
        }
        if (hit == null && name != null) hit = byName.get(nameKey(name));
        return hit == null ? Map.of() : hit;
    }

    private static Map<String, Map<String, Object>> byName(Map<String, Map<String, Object>> byId) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Map<String, Object> e : byId.values()) out.putIfAbsent(nameKey(Json.str(e, "name", "")), e);
        return out;
    }

    private static String nameKey(String name) {
        String n = name.endsWith("+") ? name.substring(0, name.length() - 1) : name;
        return n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static Map<String, Map<String, Object>> load(String file) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        try (InputStream in = GameData.class.getResourceAsStream(DIR + file)) {
            if (in == null) {
                System.err.println("[GameData] missing " + DIR + file);
                return out;
            }
            for (Object o : Json.list(Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)))) {
                Map<String, Object> e = Json.map(o);
                String id = Json.str(e, "id", "");
                if (!id.isEmpty()) out.put(id.toUpperCase(Locale.ROOT), e);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return out;
    }
}
