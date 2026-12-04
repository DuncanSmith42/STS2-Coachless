package coachless.data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

// Co-op: the most damage the whole team can deal to each enemy this turn, and whether that kills it.
// It uses everyone's cards, energy and powers, with the same rules as TurnPlanner (the players share the same
// enemies, so one player's Vulnerable helps everyone), plus the co-op cards:
// - Believe in You and Energy Surge: energy for other players
// - Coordinate: Strength for another player
// - Flanking and Knockdown: more attack damage from everyone EXCEPT the player who used them
// - Tag Team: the next attack by another player is played one extra time
// - Gang Up: more damage for each attack the other players have made on that enemy
// Flanking, Knockdown and Tag Team that are already on an enemy count too.
//
// Every result comes from playing the cards out one by one, so there's always an order behind the number. When
// a rule isn't certain, the lower number is used, so LETHAL isn't shown because of a guess:
// - the same effect from two players doesn't stack (the bigger one counts), and Tag Team repeats one attack once
// - Flanking and Knockdown only boost attacks aimed at that enemy or at all enemies, not orbs or random hits
// - if it isn't known who used an effect that's already on the enemy, it's ignored
// - Gang Up doesn't count attacks from before now (unless your own card's text already includes them)
// - players who are down, have ended their turn, or whose cards couldn't be read don't play anything
// There are too many combinations to try them all, so a better plan can be missed.
public final class TeamPlanner {
    // One card, in order. player: who plays it. target: the enemy or teammate it's used on (null = neither).
    public record Step(String player, boolean me, int handIndex, String card, String target, int damage, String note) { }

    // The best turn found against one enemy. lethal: the enemy's HP reaches 0 before the enemies act.
    public record Plan(int damage, boolean lethal, List<Step> steps) {
        static final Plan NONE = new Plan(0, false, List.of());
    }

    private static final int MAX_CARDS = 10;         // per player with 2 players (2^10 combinations each)
    private static final int MAX_CARDS_BIG = 8;      // per player with 3 or 4 players
    private static final int MAX_STARTS = 24;        // ways of handing out energy and Strength to try
    private static final int MAX_ROUNDS = 4;         // times each player's cards are improved

    // What a co-op card does for the others. Amounts are 0 when it doesn't do that.
    // energy / strength: for one teammate. energyAll: for every player, including whoever plays it.
    // knockdown: the damage multiplier. gangUp: extra damage per attack by another player.
    private record Help(int energy, int energyAll, int strength, boolean flanking, int knockdown, boolean tagTeam,
                        int gangUp) {
        static final Help NONE = new Help(0, 0, 0, false, 0, false, 0);
        boolean gift() { return energy > 0 || energyAll > 0 || strength > 0; }
        boolean needsAlly() { return energy > 0 || strength > 0; }
    }

    // A card someone could play. player: their place in the team. gift: its place in the gifts list, or -1.
    private record Option(int player, TurnPlanner.Move move, Help help, int gift) { }

    private final List<CombatState.Member> team;
    private final List<List<Option>> cards = new ArrayList<>();   // for each player, the cards that aren't gifts
    private final List<Option> gifts = new ArrayList<>();         // cards that give energy or Strength

    private TeamPlanner(CombatState s) {
        team = s.players;
        boolean slowed = s.enemies.stream().anyMatch(e -> TurnPlanner.has(e.powers(), "SLOW"));
        int limit = team.size() > 2 ? MAX_CARDS_BIG : MAX_CARDS;
        for (int p = 0; p < team.size(); p++) {
            List<Option> mine = new ArrayList<>();
            CombatState.Member member = team.get(p);
            List<CombatState.Card> hand = member.canPlay() ? member.state().hand : List.of();
            for (int i = 0; i < hand.size(); i++) {
                CombatState.Card card = hand.get(i);
                TurnPlanner.Move move = TurnPlanner.move(card, i, member.state(), true);
                if (move == null) continue;   // can't be played
                Help help = help(card);
                if (help.gift()) gifts.add(new Option(p, move, help, gifts.size()));
                else if (slowed || helpsDamage(move, help)) mine.add(new Option(p, move, help, -1));
            }
            // too many cards: keep the ones most likely to matter
            mine.sort(Comparator.comparingInt((Option o) -> -value(o)));
            cards.add(new ArrayList<>(mine.subList(0, Math.min(limit, mine.size()))));
        }
    }

    // One Plan per enemy, in the same order as CombatState.enemies. Can take a moment, so don't call it on the
    // Swing thread. Stops early if its thread is interrupted (then the result shouldn't be used).
    public static List<Plan> plan(CombatState s) {
        List<Plan> plans = new ArrayList<>();
        if (!s.coop()) return plans;
        TeamPlanner planner = new TeamPlanner(s);
        for (int enemy = 0; enemy < s.enemies.size(); enemy++) plans.add(planner.bestAgainst(enemy));
        return plans;
    }

    // ---- choosing the cards --------------------------------------------------

    private Plan bestAgainst(int enemy) {
        Plan best = Plan.NONE;
        for (int[] giftTo : giftChoices()) {
            // improving the players in a different order can find a different plan
            for (boolean reversed : new boolean[] { false, true }) {
                if (Thread.currentThread().isInterrupted()) return best;
                Plan p = improve(enemy, giftTo, reversed);
                if (p != null && better(p, best)) best = p;
            }
        }
        return best;
    }

    // Start with nobody playing anything but the chosen gifts. Then, one player at a time, switch to the cards
    // that work best with what everyone else is doing, until nothing gets better.
    private Plan improve(int enemy, int[] giftTo, boolean reversed) {
        int[] chosen = new int[team.size()];   // per player: bit i = play their card i
        Plan best = play(enemy, chosen, giftTo);
        for (int round = 0; round < MAX_ROUNDS; round++) {
            boolean improved = false;
            for (int turn = 0; turn < team.size(); turn++) {
                int p = reversed ? team.size() - 1 - turn : turn;
                int keep = chosen[p];
                for (int mask = 0; mask < (1 << cards.get(p).size()); mask++) {
                    chosen[p] = mask;
                    Plan plan = play(enemy, chosen, giftTo);
                    if (plan != null && (best == null || better(plan, best))) {
                        best = plan;
                        keep = mask;
                        improved = true;
                    }
                }
                chosen[p] = keep;
            }
            if (!improved) break;
        }
        return best;
    }

    // Killing the enemy is best, then more damage (unless it's dead anyway), then fewer cards.
    private static boolean better(Plan a, Plan b) {
        if (a.lethal() != b.lethal()) return a.lethal();
        if (!a.lethal() && a.damage() != b.damage()) return a.damage() > b.damage();
        return a.steps().size() < b.steps().size();
    }

    // Every way to use the gift cards: for each, -1 = not played, else the player who gets it (for Energy Surge,
    // whoever plays it). Gifts have to be decided first: alone they deal no damage, so improving one player
    // at a time would never pick them.
    private List<int[]> giftChoices() {
        List<int[]> choices = new ArrayList<>();
        int[] none = new int[gifts.size()];
        java.util.Arrays.fill(none, -1);
        choices.add(none);
        for (Option gift : gifts) {
            for (int[] before : List.copyOf(choices)) {
                for (int to = 0; to < team.size() && choices.size() < MAX_STARTS; to++) {
                    boolean allowed = gift.help().needsAlly() ? to != gift.player() && team.get(to).canPlay()
                            : to == gift.player();
                    if (!allowed) continue;
                    int[] next = before.clone();
                    next[gift.gift()] = to;
                    choices.add(next);
                }
            }
        }
        return choices;
    }

    // ---- playing the cards ---------------------------------------------------

    // Plays the chosen cards in a sensible order, or null if someone can't pay for theirs.
    private Plan play(int enemy, int[] chosen, int[] giftTo) {
        List<Option> left = new ArrayList<>();
        for (Option g : gifts) if (giftTo[g.gift()] >= 0) left.add(g);
        for (int p = 0; p < cards.size(); p++) {
            for (int i = 0; i < cards.get(p).size(); i++) if ((chosen[p] & (1 << i)) != 0) left.add(cards.get(p).get(i));
        }
        boolean slowed = TurnPlanner.has(team.get(0).state().enemies.get(enemy).powers(), "SLOW");
        left.sort(Comparator.comparingInt((Option o) -> rank(o, slowed))
                .thenComparingInt(o -> slowed ? hitSize(o) : -hitSize(o)));   // Slow: biggest attack last

        Fight fight = new Fight(enemy);
        List<Step> steps = new ArrayList<>();
        while (!left.isEmpty()) {
            Option next = null;   // the first one that can be paid for (a gift may pay for the others)
            for (Option o : left) {
                if (fight.canPay(o)) {
                    next = o;
                    break;
                }
            }
            if (next == null) return null;
            left.remove(next);
            steps.add(fight.play(next, next.gift() < 0 ? -1 : giftTo[next.gift()]));
        }
        fight.endOfTurnOrbs(steps);
        return new Plan(fight.damage(), fight.turns.get(0).dead[enemy], steps);
    }

    // Energy first, then Strength and debuffs, attacks that help later attacks, the other attacks, Gang Up and
    // last the X cards, which use the energy or stars that are left.
    private static int rank(Option o, boolean slowed) {
        TurnPlanner.Move m = o.move();
        if (m.xCost() || m.starX()) return 9;
        if (o.help().energy() > 0 || o.help().energyAll() > 0 || (m.gives() && !m.attacks())) return 0;
        if (!m.attacks()) return 1;
        if (o.help().gangUp() > 0) return 8;
        if (slowed) return 5;   // every attack by size
        if (o.help().knockdown() > 0) return 2;
        if (m.single().vulnerable() > 0 || m.all().vulnerable() > 0) return 3;
        if (o.help().tagTeam()) return 4;   // right before the biggest attack
        return 5;
    }

    private static int hitSize(Option o) {
        return o.move().damage() * o.move().hits() * o.move().plays();
    }

    private static boolean helpsDamage(TurnPlanner.Move m, Help help) {
        return help != Help.NONE || m.attacks() || m.strength() > 0 || m.focus() > 0 || m.debuffs() || m.gives()
                || m.orbs() || m.doomKills();
    }

    // Only used to choose which cards to keep when someone has too many
    private static int value(Option o) {
        return (o.help() != Help.NONE ? 1000 : 0) + (o.move().attacks() ? hitSize(o) : 15);
    }

    // The fight while a plan is being played out
    private final class Fight {
        final int enemy;
        final List<TurnPlanner.Turn> turns = new ArrayList<>();   // one per player, all sharing the same enemies
        final int[] energy, stars;
        final boolean[] flanking, tagTeam;   // by player: they used it on this enemy
        final int[] knockdown;               // by player: the multiplier they put on this enemy (0 = none)
        final int[] attacks;                 // by player: attack cards they've played on this enemy

        Fight(int enemy) {
            this.enemy = enemy;
            int size = team.size();
            energy = new int[size];
            stars = new int[size];
            flanking = new boolean[size];
            tagTeam = new boolean[size];
            knockdown = new int[size];
            attacks = new int[size];
            for (int p = 0; p < size; p++) {
                CombatState s = team.get(p).state();
                turns.add(new TurnPlanner.Turn(s, enemy, 0, 0, p == 0 ? null : turns.get(0)));
                energy[p] = s.energy;
                stars[p] = Math.max(0, s.stars);
            }
            for (CombatState.Power power : team.get(0).state().enemies.get(enemy).powers()) {
                int from = playerWithId(power.from());
                if (from < 0) continue;
                String id = GameData.bareId(power.id());
                if (id.endsWith("_POWER")) id = id.substring(0, id.length() - "_POWER".length());
                switch (id) {
                    case "FLANKING" -> flanking[from] = true;
                    case "KNOCKDOWN" -> knockdown[from] = Math.max(knockdown[from], power.amount());
                    case "TAG_TEAM" -> tagTeam[from] = true;
                    default -> { }
                }
            }
        }

        boolean canPay(Option o) {
            return energy[o.player()] >= o.move().cost() && stars[o.player()] >= o.move().starCost();
        }

        Step play(Option o, int giftTo) {
            int p = o.player();
            TurnPlanner.Move m = o.move();
            TurnPlanner.Turn turn = turns.get(p);
            boolean onEnemy = m.attacks() && !m.randomTarget();
            boolean aimed = onEnemy && !m.allEnemies();
            List<String> notes = new ArrayList<>();
            int before = damage();

            energy[p] -= m.cost();
            stars[p] -= m.starCost();
            turn.xEnergy = energy[p];
            turn.xStars = stars[p];
            if (m.xCost()) energy[p] = 0;
            if (m.starX()) stars[p] = 0;

            int plays = m.plays();
            if (aimed && usedByOthers(tagTeam, p)) {
                plays++;
                java.util.Arrays.fill(tagTeam, false);
                notes.add("extra play from Tag Team");
            }
            turn.extraDamage = o.help().gangUp() * attacksByOthers(p);
            if (turn.extraDamage > 0) notes.add("+" + turn.extraDamage + " from teammates' attacks");
            turn.teamMultiplier = multiplierFor(p);
            if (onEnemy && turn.teamMultiplier > 1) notes.add("x" + (int) turn.teamMultiplier + " from a teammate");
            for (int i = 0; i < plays; i++) turn.playOnce(m, notes);
            turn.extraDamage = 0;
            turn.teamMultiplier = 1;

            if (plays > 1) notes.add(0, "plays " + plays + "x");
            if (aimed) attacks[p]++;

            // Energy Surge's own text also says "gain energy", so for that one only energyAll counts
            if (o.help().energyAll() == 0) energy[p] += m.energy() * m.plays();
            stars[p] += m.starGain() * m.plays();
            String target = aimed ? enemyName() : onEnemy ? "all enemies" : m.attacks() ? "random enemies" : null;
            target = help(o, giftTo, target, notes);
            return new Step(team.get(p).name(), team.get(p).me(), m.index(), m.card().name(), target,
                    damage() - before, String.join(", ", new java.util.LinkedHashSet<>(notes)));
        }

        // The co-op part of a card, after its own effect. Returns who it was used on.
        private String help(Option o, int giftTo, String target, List<String> notes) {
            Help h = o.help();
            int p = o.player(), plays = o.move().plays();
            if (h.energyAll() > 0) {
                notes.removeIf(note -> note.endsWith(" energy"));   // the same energy, from the card's own text
                for (int i = 0; i < energy.length; i++) energy[i] += h.energyAll() * plays;
                notes.add("+" + h.energyAll() * plays + " energy for everyone");
                return "everyone";
            }
            if (h.needsAlly() && giftTo >= 0) {
                energy[giftTo] += h.energy() * plays;
                turns.get(giftTo).strength += h.strength() * plays;
                notes.add(h.energy() > 0 ? "+" + h.energy() * plays + " energy" : "+" + h.strength() * plays + " Strength");
                return team.get(giftTo).name();
            }
            if (h.flanking()) {
                flanking[p] = true;
                notes.add("teammates' attacks deal x2");
                return enemyName();
            }
            if (h.knockdown() > 0) {
                knockdown[p] = Math.max(knockdown[p], h.knockdown());
                notes.add("teammates' attacks deal x" + h.knockdown());
            }
            if (h.tagTeam()) {
                tagTeam[p] = true;
                notes.add("a teammate's next attack plays again");
            }
            return target;
        }

        // End of turn, after everyone's cards: each player's orbs (players who have ended their turn too)
        void endOfTurnOrbs(List<Step> steps) {
            for (int p = 0; p < turns.size(); p++) {
                CombatState.Member member = team.get(p);
                if (!member.alive() || !member.complete()) continue;
                List<String> notes = new ArrayList<>();
                int before = damage();
                for (TurnPlanner.Orb orb : turns.get(p).orbs) turns.get(p).passive(orb, notes);
                if (damage() > before) {
                    steps.add(new Step(member.name(), member.me(), -1, "Orbs at end of turn", enemyName(),
                            damage() - before, String.join(", ", notes)));
                }
            }
        }

        int damage() {
            int total = 0;
            for (TurnPlanner.Turn t : turns) total += t.damage;
            return total;
        }

        // Flanking and Knockdown never help the player who used them
        private double multiplierFor(int player) {
            int biggest = 1;
            for (int p = 0; p < knockdown.length; p++) if (p != player) biggest = Math.max(biggest, knockdown[p]);
            return biggest * (usedByOthers(flanking, player) ? 2 : 1);
        }

        private int attacksByOthers(int player) {
            int total = 0;
            for (int p = 0; p < attacks.length; p++) if (p != player) total += attacks[p];
            return total;
        }

        private String enemyName() { return team.get(0).state().enemies.get(enemy).name(); }
    }

    private static boolean usedByOthers(boolean[] used, int player) {
        for (int p = 0; p < used.length; p++) if (p != player && used[p]) return true;
        return false;
    }

    private int playerWithId(String netId) {
        for (int p = 0; p < team.size(); p++) if (!netId.isEmpty() && team.get(p).netId().equals(netId)) return p;
        return -1;
    }

    // The co-op cards, with their numbers (and upgrades) from cards.json
    private static Help help(CombatState.Card card) {
        Map<String, Object> info = GameData.card(card.id(), card.name());
        Map<String, Object> vars = Json.map(info.get("vars"));
        Map<String, Object> up = card.upgraded() ? Json.map(info.get("upgrade")) : Map.of();
        return switch (GameData.bareId(card.id())) {
            case "BELIEVE_IN_YOU" -> new Help(amount(vars, "Energy", up, "energy"), 0, 0, false, 0, false, 0);
            case "ENERGY_SURGE" -> new Help(0, amount(vars, "Energy", up, "energy"), 0, false, 0, false, 0);
            case "COORDINATE" -> new Help(0, 0, amount(vars, "Strength", up, "strength"), false, 0, false, 0);
            case "FLANKING" -> new Help(0, 0, 0, true, 0, false, 0);
            case "KNOCKDOWN" -> new Help(0, 0, 0, false, amount(vars, "Knockdown", up, "knockdownpower"), false, 0);
            case "TAG_TEAM" -> new Help(0, 0, 0, false, 0, true, 0);
            case "GANG_UP" -> new Help(0, 0, 0, false, 0, false, amount(vars, "ExtraDamage", up, "extradamage"));
            default -> Help.NONE;
        };
    }

    private static int amount(Map<String, Object> vars, String name, Map<String, Object> upgrade, String upgradeName) {
        return TurnPlanner.num(vars, name) + TurnPlanner.bonus(upgrade, upgradeName);
    }
}
