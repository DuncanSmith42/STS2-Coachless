package coachless.data;

import java.util.Map;


//Find relic from relics.json: what it's called, what it does, how rare it is, and its picture.
public record RelicInfo(String id, String name, String description, String rarity, 
    String imageUrl, Map<String, String> imageVariants, Map<String, String> nameVariants) {

    //Fallback for a relic that isn't in relics.json: shows the id as a readable name.
    public static RelicInfo unknown(String id) {
        StringBuilder sb = new StringBuilder();
        for (String w : id.toLowerCase().split("_")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return new RelicInfo(id, sb.toString(), "No description found for this relic.", "",
            "/images/relics/" + id.toLowerCase() + ".png", Map.of(), Map.of());
    }

    //"CHARACTER.IRONCLAD" -> "Ironclad" (how relics.json names the character in its variants). 
    private static String characterKey(String characterId) {
        if (characterId == null || characterId.isEmpty()) return "";
        String c = characterId.substring(characterId.indexOf('.') + 1).toLowerCase();
        return c.isEmpty() ? "" : Character.toUpperCase(c.charAt(0)) + c.substring(1);
    }

    //Some relics have a different name per character
    public String nameFor(String characterId) {
        return nameVariants.getOrDefault(characterKey(characterId), name);
    }

    //Some relics have a different picture per character
    public String imageFor(String characterId) {
        return imageVariants.getOrDefault(characterKey(characterId), imageUrl);
    }

    // "Uncommon Relic" -> "Uncommon".
    public String rarityShort() {
        return rarity.replaceAll("\\s*Relic$", "");
    }
}