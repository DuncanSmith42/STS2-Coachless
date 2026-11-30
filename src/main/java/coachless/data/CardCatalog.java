package coachless.data;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

// Loads cards.json once and looks up a card's category by id.
// The category is the "rarity" field in cards.json (e.g. "Basic", "Curse", "Status", "Common").
public final class CardCatalog {
    private CardCatalog() {}

    private static final String CARDS_FILE = "/descriptions/cards.json";

    private static Map<String, String> categoryById;   // null until the first lookup

    // Accepts a save file id ("CARD.BASH") or a plain one ("BASH").
    // Returns "" if cards.json doesn't list the card.
    public static String category(String id) {
        load();
        String plainId = id.substring(id.indexOf('.') + 1);
        return categoryById.getOrDefault(plainId, "");
    }

    // False if cards.json couldn't be found or read, so the UI can say so.
    public static boolean isLoaded() {
        load();
        return !categoryById.isEmpty();
    }

    private static void load() {
        if (categoryById != null) return;   // already tried
        categoryById = new HashMap<>();
        try (InputStream in = CardCatalog.class.getResourceAsStream(CARDS_FILE)) {
            if (in == null) return;
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (Object o : Json.list(Json.parse(text))) {
                Map<String, Object> card = Json.map(o);
                String id = Json.str(card, "id", "");
                if (id.isEmpty()) continue;
                categoryById.put(id, Json.str(card, "rarity", ""));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
