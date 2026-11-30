package coachless.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// Works out what this turn can do with the cards in hand and the energy left:
// incoming damage, the most damage you can deal, the most block you can get, how much block you need,
// and the best "safe" turn (enough block to take no damage, then as much damage as possible).
//
// Card numbers come from cards.json (damage, block, hits, upgrade bonus, Strength / Dexterity /
// Vulnerable they apply, energy they give). Your Strength, Dexterity, Weak and Frail and the enemies'
// Vulnerable are applied the way the game does. Not counted: card draw, discard/exhaust effects, poison,
// orbs and other special card text, and debuffs that weaken the enemy's attack.
public final class TurnPlanner {
    // One card played, in order. target is the enemy it hits (null for non-attacks).
    public record Step(String card, String target, int damage, int block) { }

    // A way to play this turn. target = the enemy the damage is focused on.
    public record Plan(int damage, int block, String target, List<Step> steps) {
        public static final Plan NONE = new Plan(0, 0, null, List.of());
    }

    // maxDamageOn: the most damage you can deal to each enemy, in the same order as CombatState.enemies
    public record Result(int incoming, int blockNeeded, Plan maxDamage, Plan maxBlock, Plan safe,
                         boolean safePossible, List<Plan> maxDamageOn) { }

    private static final int MAX_CARDS = 12;   // 2^12 combinations is still instant

    // What one card does, read from cards.json and the live card.
    private record Move(CombatState.Card card, int cost, boolean xCost, int damage, int hits, boolean allEnemies,
                        int block, int strength, int dexterity, int vulnerable, int energy) {
        boolean attacks() { return damage > 0; }
        boolean setup() { return strength > 0 || dexterity > 0 || vulnerable > 0; }
    }

    private TurnPlanner() { }

    public static Result plan(CombatState s) {
        int incoming = 0;
        for (CombatState.Enemy e : s.enemies) {
            for (CombatState.Intent i : e.intents()) incoming += i.total();
        }
        int needed = Math.max(0, incoming - s.block);

        List<Move> moves = new ArrayList<>();
        for (CombatState.Card c : s.hand) {
            Move m = move(c);
            if (m != null && moves.size() < MAX_CARDS) moves.add(m);
        }

        Plan bestDamage = Plan.NONE, bestBlock = Plan.NONE, bestSafe = null, mostBlock = Plan.NONE;
        Plan[] onEnemy = new Plan[s.enemies.size()];
        java.util.Arrays.fill(onEnemy, Plan.NONE);
        int n = moves.size();
        for (int mask = 0; mask < (1 << n); mask++) {
            List<Move> picked = new ArrayList<>();
            for (int i = 0; i < n; i++) if ((mask & (1 << i)) != 0) picked.add(moves.get(i));
            List<Plan> perEnemy = evaluate(picked, s);
            if (perEnemy == null) continue;   // not enough energy
            Plan p = perEnemy.get(0);
            for (int e = 0; e < perEnemy.size(); e++) {
                Plan q = perEnemy.get(e);
                if (better(q.damage(), q.block(), p.damage(), p.block())) p = q;
                if (e < onEnemy.length && better(q.damage(), -q.steps().size(), onEnemy[e].damage(),
                        -onEnemy[e].steps().size())) onEnemy[e] = q;
            }
            if (better(p.damage(), p.block(), bestDamage.damage(), bestDamage.block())) bestDamage = p;
            if (better(p.block(), -p.steps().size(), bestBlock.block(), -bestBlock.steps().size())) bestBlock = p;
            if (p.block() >= needed && (bestSafe == null
                    || better(p.damage(), p.block(), bestSafe.damage(), bestSafe.block()))) bestSafe = p;
            if (better(p.block(), p.damage(), mostBlock.block(), mostBlock.damage())) mostBlock = p;
        }
        boolean safe = bestSafe != null;
        return new Result(incoming, needed, bestDamage, bestBlock, safe ? bestSafe : mostBlock, safe,
                List.of(onEnemy));
    }

    private static boolean better(int a1, int a2, int b1, int b2) {
        return a1 > b1 || (a1 == b1 && a2 > b2);
    }

    // Plays these cards in the best order, once aimed at each enemy (one Plan per enemy, same order as
    // CombatState.enemies), or null if there isn't enough energy.
    // Order: energy cards, then Strength / Dexterity / Vulnerable setup, then attacks (those that apply
    // Vulnerable first), then block, and an X-cost card last with whatever energy is left.
    private static List<Plan> evaluate(List<Move> cards, CombatState s) {
        int fixedCost = 0, gain = 0, xCards = 0;
        for (Move m : cards) {
            if (m.xCost()) xCards++;
            else fixedCost += m.cost();
            gain += m.energy();
        }
        if (xCards > 1) return null;
        int leftover = s.energy + gain - fixedCost;
        if (leftover < 0) return null;

        List<Move> order = new ArrayList<>(cards);
        order.sort((a, b) -> Integer.compare(rank(a), rank(b)));

        List<Plan> plans = new ArrayList<>();
        List<CombatState.Enemy> targets = s.enemies.isEmpty() ? java.util.Collections.singletonList(null) : s.enemies;
        for (CombatState.Enemy focus : targets) plans.add(play(order, s, focus, leftover));
        return plans;
    }

    private static int rank(Move m) {
        if (m.xCost()) return 9;
        if (m.energy() > 0 && !m.attacks()) return 0;
        if (m.setup() && !m.attacks()) return 1;
        if (m.attacks() && m.vulnerable() > 0) return 2;
        if (m.attacks()) return 3;
        return 4;
    }

    // Plays the cards in order, all single-target attacks on "focus". Damage counts what focus takes.
    private static Plan play(List<Move> order, CombatState s, CombatState.Enemy focus, int xEnergy) {
        int strength = amount(s.powers, "STRENGTH");
        int dexterity = amount(s.powers, "DEXTERITY");
        boolean weak = amount(s.powers, "WEAK") > 0;
        boolean frail = amount(s.powers, "FRAIL") > 0;
        boolean vulnerable = focus != null && amount(focus.powers(), "VULNERABLE") > 0;

        int damage = 0, block = 0;
        List<Step> steps = new ArrayList<>();
        for (Move m : order) {
            int dealt = 0, gained = 0;
            if (m.attacks()) {
                int hits = m.xCost() ? xEnergy * Math.max(1, m.hits()) : m.hits();
                double perHit = m.damage() + strength;
                if (weak) perHit *= 0.75;
                if (vulnerable) perHit *= 1.5;
                dealt = Math.max(0, (int) Math.floor(perHit)) * hits;
                damage += dealt;
            }
            if (m.block() > 0) {
                double b = m.block() + dexterity;
                if (frail) b *= 0.75;
                int times = m.xCost() ? xEnergy : 1;
                gained = Math.max(0, (int) Math.floor(b)) * times;
                block += gained;
            }
            strength += m.strength();
            dexterity += m.dexterity();
            if (m.vulnerable() > 0) vulnerable = true;   // the card's own hit lands first, then Vulnerable
            String target = m.attacks() ? (m.allEnemies() ? "all enemies" : focus == null ? null : focus.name()) : null;
            steps.add(new Step(m.card().name(), target, dealt, gained));
        }
        return new Plan(damage, block, focus == null ? null : focus.name(), steps);
    }

    // ---- reading a card ----------------------------------------------------

    private static Move move(CombatState.Card c) {
        if (!c.playable()) return null;
        Map<String, Object> info = GameData.card(c.id(), c.name());
        boolean x = Boolean.TRUE.equals(info.get("is_x_cost")) || "X".equals(c.cost());
        int cost;
        if (x) {
            cost = 0;
        } else {
            try {
                cost = Integer.parseInt(c.cost());
            } catch (NumberFormatException e) {
                return null;   // unplayable card (no cost)
            }
        }
        Map<String, Object> up = c.upgraded() ? Json.map(info.get("upgrade")) : Map.of();
        int damage = num(info, "damage") + bonus(up, "damage");
        int hits = Math.max(1, num(info, "hit_count"));
        int block = num(info, "block") + bonus(up, "block");
        int energy = num(info, "energy_gain") + (num(info, "energy_gain") > 0 ? bonus(up, "energy") : 0);
        String target = Json.str(info, "target", "");
        boolean onSelf = target.equals("Self") || target.equals("None");

        int strength = 0, dexterity = 0, vulnerable = 0;
        for (Object o : Json.list(info.get("powers_applied"))) {
            Map<String, Object> p = Json.map(o);
            String power = Json.str(p, "power", "").toUpperCase(Locale.ROOT);
            int amt = num(p, "amount");
            if (power.equals("STRENGTH") && onSelf) strength = amt + bonus(up, "strengthpower") + bonus(up, "strength");
            if (power.equals("DEXTERITY") && onSelf) dexterity = amt + bonus(up, "dexteritypower") + bonus(up, "dexterity");
            if (power.equals("VULNERABLE") && !onSelf) vulnerable = amt + bonus(up, "vulnerable");
        }
        if (damage <= 0 && block <= 0 && strength <= 0 && dexterity <= 0 && vulnerable <= 0 && energy <= 0) return null;
        return new Move(c, cost, x, Math.max(0, damage), hits, target.equals("AllEnemies"), Math.max(0, block),
                strength, dexterity, vulnerable, energy);
    }

    private static int num(Map<String, Object> m, String key) {
        return m.get(key) instanceof Number n ? n.intValue() : 0;
    }

    // "+3" -> 3 from the card's upgrade list; 0 if missing
    private static int bonus(Map<String, Object> upgrade, String key) {
        Object v = upgrade.get(key);
        if (!(v instanceof String str) || !str.startsWith("+")) return 0;
        try {
            return Integer.parseInt(str.substring(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int amount(List<CombatState.Power> powers, String key) {
        for (CombatState.Power p : powers) {
            String id = GameData.bareId(p.id());
            if (id.endsWith("_POWER")) id = id.substring(0, id.length() - 6);
            if (id.equals(key) || p.name().equalsIgnoreCase(key)) return p.amount();
        }
        return 0;
    }
}
