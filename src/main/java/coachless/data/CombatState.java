package coachless.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;


// A snapshot of the fight in progress, read from coachless_live.json (written by the CoachlessLive game mod).
// Fields mirror that file: in_run, in_combat, turn, phase, enemy_turn, player { character, hp, block, energy,
// powers... }, hand / draw_pile / discard_pile / exhaust_pile (cards) and enemies { id, name, hp, max_hp,
// block, alive, powers, intents }.

public final class CombatState {
    public record Card(String id, String name, String cost, String description, boolean playable, String type, boolean upgraded) { }
    public record Intent(String type, int damage, int hits) {
        public int total() { return damage * Math.max(1, hits); }
    }
    public record Power(String id, String name, int amount) { }
    public record Enemy(String id, String name, int hp, int maxHp, int block, List<Intent> intents, List<Power> powers, int combatId) { }

    public final int version;            
    public final String error;           
    public final boolean inCombat;
    public final int round;
    public final String phase;
    public final boolean enemyTurn;

    public final String character;    
    public final int hp;
    public final int maxHp;
    public final int energy;
    public final int block;
    public final List<Power> powers;

    public final List<Card> hand;
    public final List<Card> draw;       
    public final List<Card> discard;
    public final List<Card> exhaust;
    public final List<Enemy> enemies;
    
    // One thing on the reward screen. type is Card, Gold, Potion, Relic, SpecialCard, RemoveCard, UpgradeCard...
    // cards: the card choices (Card / SpecialCard); gold: the amount; id/name: the potion or relic;
    // choices: for "pick one of these" linked rewards; taken: already claimed.
    public record Reward(String type, boolean taken, List<Card> cards, int gold, String id, String name,List<Reward> choices) { }
    public final List<Reward> rewards;   // empty unless the reward screen is open

    private CombatState(Map<String, Object> m) {
        version = (int) num(m, "version", 1);
        error = m.get("error") instanceof String s ? s : null;
        inCombat = Boolean.TRUE.equals(m.get("in_combat"));
        round = (int) num(m, "turn", 0);
        phase = Json.str(m, "phase", "");
        enemyTurn = Boolean.TRUE.equals(m.get("enemy_turn"));

        Map<String, Object> player = Json.map(m.get("player"));
        character = Json.str(player, "character", "");
        hp = (int) num(player, "hp", 0);
        maxHp = (int) num(player, "max_hp", 0);
        energy = (int) num(player, "energy", 0);
        block = (int) num(player, "block", 0);
        powers = powers(player.get("powers"));

        hand = cards(m.get("hand"));
        draw = cards(m.get("draw_pile"));
        discard = cards(m.get("discard_pile"));
        exhaust = cards(m.get("exhaust_pile"));

        List<Enemy> foes = new ArrayList<>();
        for (Object o : Json.list(m.get("enemies"))) {
            Map<String, Object> e = Json.map(o);
            if (Boolean.FALSE.equals(e.get("alive"))) continue;
            List<Intent> intents = new ArrayList<>();
            for (Object i : Json.list(e.get("intents"))) {
                Map<String, Object> im = Json.map(i);
                intents.add(new Intent(Json.str(im, "type", "Unknown"), (int) num(im, "damage", 0),
                    (int) num(im, "hits", 1)));
            }
            foes.add(new Enemy(Json.str(e, "id", ""), Json.str(e, "name", "?"), (int) num(e, "hp", 0),
                (int) num(e, "max_hp", 0), (int) num(e, "block", 0), intents, powers(e.get("powers")),
                (int) num(e, "combat_id", foes.size())));
        }
        enemies = foes;
        rewards = rewards(m.get("rewards"));
    }

    /** Throws if the text isn't a JSON object. */
    public static CombatState parse(String json) {
        return new CombatState(Json.map(Json.parse(json)));
    }

    private static List<Reward> rewards(Object list) {
        List<Reward> out = new ArrayList<>();
        for (Object o : Json.list(list)) {
            Map<String, Object> r = Json.map(o);
            out.add(new Reward(Json.str(r, "type", ""), Boolean.TRUE.equals(r.get("taken")), cards(r.get("cards")),
                    (int) num(r, "gold", 0), Json.str(r, "id", ""), Json.str(r, "name", ""), rewards(r.get("choices"))));
        }
        return out;
    }

    private static List<Card> cards(Object list) {
        List<Card> out = new ArrayList<>();
        for (Object o : Json.list(list)) {
            Map<String, Object> c = Json.map(o);
            out.add(new Card(Json.str(c, "id", ""), Json.str(c, "name", "?"), cost(c.get("cost")),
                wholeNumbers(Json.str(c, "description", "")), !Boolean.FALSE.equals(c.get("playable")),
                Json.str(c, "type", ""), Boolean.TRUE.equals(c.get("upgraded"))));
        }
        return out;
    }

    // The game only uses whole numbers and drops the fraction (Frail: 5 Block x 0.75 = 3.75 -> 3).
    private static String wholeNumbers(String text) {
        return text.replaceAll("(\\d+)\\.\\d+", "$1");
    }

    private static List<Power> powers(Object o) {
        List<Power> out = new ArrayList<>();
        for (Object x : Json.list(o)) {
            Map<String, Object> p = Json.map(x);
            out.add(new Power(Json.str(p, "id", ""), Json.str(p, "name", ""), (int) num(p, "amount", 0)));
        }
        return out;
    }

    private static String cost(Object o) {
        if (o instanceof Number n) {
            double d = n.doubleValue();
            if (d < 0) return "";        // negative = unplayable / special; the view checks cards.json for X costs
            return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
        }
        return "";                       // unplayable (curses, statuses) or unknown
    }

    // Works whether the JSON parser gives back Double, Integer or Long
    private static double num(Map<String, Object> m, String key, double fallback) {
        return m.get(key) instanceof Number n ? n.doubleValue() : fallback;
    }
}
