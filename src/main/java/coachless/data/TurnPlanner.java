package coachless.data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Works out what this turn can do with the cards in hand, the energy and stars you have:
// incoming damage, the most damage you can deal, the most block you can get, how much block you need,
// and the best "safe" turn (take no damage, then deal as much damage as possible), with the order to play.
//
// What a card does comes from cards.json (damage, block, hits, upgrades) and the card's own text, so the
// live numbers count. Counted:
// - your Strength, Dexterity, Weak and Frail, and the enemies' Vulnerable, the way the game does
// - cards that debuff enemies: Weak (they hit 25% softer), Vulnerable (they take 50% more),
//   Strength loss (each hit is weaker), Poison (ticks at the start of their turn, so it can kill them
//   before they attack), Doom (kills at the END of their turn, so they still attack this turn)
// - killing an enemy: it doesn't get to attack, so its damage is taken off what's incoming
// - cards that give energy or stars right away (Regent cards can't spend more stars than you have)
// - X-cost cards use the energy that's left; X-star cards (Stardust) use the stars that are left
// - Replay (Glam and other enchantments): the card is played again for free
// - Slow on an enemy: every card played makes your attacks hit it 10% harder this turn, so non-attacks
//   go first and the biggest attack last
// - orbs (Defect): Channel (a full row evokes the oldest orb first), Evoke cards, Focus, and every orb's
//   end-of-turn passive (Lightning / Glass damage and Frost block happen before the enemies act)
// - allies like the Necrobinder's Osty: enemy damage goes to your block, then Osty's block and HP,
//   and only what's left hits you
// - co-op cards that give something to a teammate (Believe in You, Lift...) don't count as yours
// TeamPlanner uses the same cards and the same Turn to work out what the whole team can do.
// Not counted: card draw, discard/exhaust effects, random orbs, Plasma energy, powers that trigger
// "whenever" something happens, and anything that happens "next turn".
public final class TurnPlanner {
    // One card played, in order. target: the enemy it hits (null for non-attacks).
    // handIndex: where the card is in your hand (0 = leftmost, -1 = not a card, like the orbs at end of turn).
    // note: extra effects like "2 Weak on Axebot", "kills Axebot", "Channel Frost".
    public record Step(String card, String target, int damage, int block, int handIndex, String note) { }

    // A way to play this turn. target = the enemy the damage is focused on.
    // incoming: enemy damage still coming after this plan (debuffs and kills taken into account).
    // kills: enemies that die before they act. doomed: enemies Doom kills at the end of their turn.
    // worth: damage plus random damage plus the HP that Doom will take off, used to compare plans.
    // randomDamage: damage that lands on a random enemy (Lightning, Sword Boomerang...). It isn't counted on
    // any one enemy or toward kills, since you can't choose where it goes.
    public record Plan(int damage, int block, String target, List<Step> steps, int incoming, List<String> kills,
                       List<String> doomed, int worth, int randomDamage) {
        public static final Plan NONE = new Plan(0, 0, null, List.of(), 0, List.of(), List.of(), 0, 0);
    }

    // incoming / blockNeeded: before you play anything. blockNeeded = block still needed so YOU take nothing
    // (Osty's HP and block already taken off). maxDamageOn: the most damage you can deal to each enemy, in
    // the same order as CombatState.enemies. allyShield: how much Osty can soak up (his HP + block).
    public record Result(int incoming, int blockNeeded, Plan maxDamage, Plan maxBlock, Plan safe,
                         boolean safePossible, List<Plan> maxDamageOn, int allyShield, int blockHeld) {
        // Damage that gets past your block if you play this plan
        private int pastBlock(Plan p) { return Math.max(0, p.incoming() - blockHeld - p.block()); }

        // How much of that Osty takes (he's hit first)
        public int allyTakes(Plan p) { return Math.min(allyShield, pastBlock(p)); }

        // What's left for you after Osty
        public int youTake(Plan p) { return pastBlock(p) - allyTakes(p); }
    }

    private static final int MAX_CARDS = 12;   // 2^12 combinations is still instant
    private static final int MAX_ORB_SLOTS = 10;

    // What one card does. Debuffs: single = on the target, all = on every enemy.
    // channel: orbs it channels ("FROST", ...), channelX: an orb type channeled X times (Tempest).
    // evokeNext: times it evokes the next orb (-1 = X times). evokeAll: times it evokes every orb.
    record Move(CombatState.Card card, int index, int cost, boolean xCost, int starCost, boolean starX,
                        int damage, int hits, boolean allEnemies, boolean hitsPerOrb, int block, int strength,
                        int dexterity, int focus, int energy, int starGain, Debuffs single, Debuffs all,
                        boolean doomFromDamage, boolean doomKills, List<String> channel, String channelX,
                        int evokeNext, int evokeAll, int plays, boolean randomTarget) {
        boolean attacks() { return damage > 0; }
        boolean debuffs() { return !single.none() || !all.none(); }
        boolean gives() { return energy > 0 || starGain > 0; }
        boolean orbs() { return !channel.isEmpty() || channelX != null || evokeNext != 0 || evokeAll > 0; }
    }

    record Debuffs(int vulnerable, int weak, int strengthDown, int poison, int doom) {
        static final Debuffs NONE = new Debuffs(0, 0, 0, 0, 0);
        boolean none() { return vulnerable == 0 && weak == 0 && strengthDown == 0 && poison == 0 && doom == 0; }
    }

    private TurnPlanner() { }

    public static Result plan(CombatState s) {
        int incoming = 0;
        for (CombatState.Enemy e : s.enemies) {
            for (CombatState.Intent i : e.intents()) incoming += i.total();
        }
        int shield = 0;   // Osty: hit after your block, before you
        for (CombatState.Ally a : s.allies) if (a.alive()) shield += Math.max(0, a.hp()) + Math.max(0, a.block());
        int needed = Math.max(0, incoming - s.block - shield);

        List<Move> moves = new ArrayList<>();
        for (int i = 0; i < s.hand.size(); i++) {
            Move m = move(s.hand.get(i), i, s, false);
            if (m != null && moves.size() < MAX_CARDS) moves.add(m);
        }

        Plan bestDamage = Plan.NONE, bestBlock = Plan.NONE, bestSafe = null, leastHurt = null;
        Plan[] onEnemy = new Plan[s.enemies.size()];
        java.util.Arrays.fill(onEnemy, Plan.NONE);
        int n = moves.size();
        for (int mask = 0; mask < (1 << n); mask++) {
            List<Move> picked = new ArrayList<>();
            for (int i = 0; i < n; i++) if ((mask & (1 << i)) != 0) picked.add(moves.get(i));
            List<Plan> perEnemy = evaluate(picked, s);
            if (perEnemy == null) continue;   // not enough energy or stars
            for (int e = 0; e < perEnemy.size(); e++) {
                Plan q = perEnemy.get(e);
                if (e < onEnemy.length && better(q.damage(), -q.steps().size(), onEnemy[e].damage(),
                        -onEnemy[e].steps().size())) onEnemy[e] = q;
                if (better(q.worth(), q.block(), bestDamage.worth(), bestDamage.block())) bestDamage = q;
                if (better(q.block(), -q.steps().size(), bestBlock.block(), -bestBlock.steps().size())) bestBlock = q;

                int hurt = Math.max(0, q.incoming() - s.block - shield - q.block());   // what reaches you
                if (hurt == 0 && (bestSafe == null || better(q.worth(), q.block(), bestSafe.worth(), bestSafe.block()))) {
                    bestSafe = q;
                }
                int leastSoFar = leastHurt == null ? Integer.MAX_VALUE
                        : Math.max(0, leastHurt.incoming() - s.block - shield - leastHurt.block());
                if (hurt < leastSoFar || (hurt == leastSoFar && leastHurt != null
                        && better(q.worth(), -q.steps().size(), leastHurt.worth(), -leastHurt.steps().size()))) {
                    leastHurt = q;
                }
            }
        }
        boolean safe = bestSafe != null;
        Plan fallback = leastHurt != null ? leastHurt : new Plan(0, 0, null, List.of(), incoming, List.of(), List.of(), 0, 0);
        if (bestDamage == Plan.NONE) bestDamage = fallback;
        if (bestBlock == Plan.NONE) bestBlock = fallback;
        for (int e = 0; e < onEnemy.length; e++) if (onEnemy[e] == Plan.NONE) onEnemy[e] = fallback;
        return new Result(incoming, needed, bestDamage, bestBlock, safe ? bestSafe : fallback, safe,
                List.of(onEnemy), shield, s.block);
    }

    private static boolean better(int a1, int a2, int b1, int b2) {
        return a1 > b1 || (a1 == b1 && a2 > b2);
    }

    // Plays these cards in the best order, once aimed at each enemy (one Plan per enemy, same order as
    // CombatState.enemies), or null if there isn't enough energy or stars.
    // Order: cards that give energy / stars, then setup (Strength, Dexterity, Focus, debuffs, channeling),
    // then attacks (those that apply Vulnerable first), then block, and X cards last with what's left.
    private static List<Plan> evaluate(List<Move> cards, CombatState s) {
        int fixedCost = 0, gain = 0, xCards = 0, starsSpent = 0, starGain = 0, starX = 0;
        for (Move m : cards) {
            if (m.xCost()) xCards++;
            else fixedCost += m.cost();
            if (m.starX()) starX++;
            else starsSpent += m.starCost();
            gain += m.energy() * m.plays();
            starGain += m.starGain() * m.plays();
        }
        if (xCards > 1 || starX > 1) return null;
        int leftover = s.energy + gain - fixedCost;
        if (leftover < 0) return null;
        int starsLeft = Math.max(0, s.stars) + starGain - starsSpent;
        if (starsLeft < 0) return null;   // not enough stars (Regent)

        List<Move> order = new ArrayList<>(cards);
        boolean perOrb = cards.stream().anyMatch(m -> m.attacks() && m.hitsPerOrb());
        boolean slowed = s.enemies.stream().anyMatch(e -> has(e.powers(), "SLOW"));
        order.sort((a, b) -> {
            int byRank = Integer.compare(rank(a, perOrb, slowed), rank(b, perOrb, slowed));
            if (byRank != 0 || !slowed || !a.attacks() || !b.attacks()) return byRank;   // stable: keeps hand order
            return Integer.compare(a.damage() * a.hits(), b.damage() * b.hits());   // Slow: biggest hit last
        });

        List<Plan> plans = new ArrayList<>();
        if (s.enemies.isEmpty()) {
            plans.add(new Turn(s, -1, leftover, starsLeft).play(order));
        } else {
            for (int focus = 0; focus < s.enemies.size(); focus++) {
                plans.add(new Turn(s, focus, leftover, starsLeft).play(order));
            }
        }
        return plans;
    }

    // Order: energy / stars, setup and channeling, then anything random (Sword Boomerang, evoking Lightning)
    // so you see where it landed before choosing targets, then attacks (Vulnerable first), attacks that count
    // your orbs (Barrage), block, X cards last. Evoking waits until after Barrage when Barrage needs the orbs.
    // Against a Slowed enemy every card played makes later attacks hit 10% harder, so all non-attacks go
    // first and the attacks go smallest to biggest.
    private static int rank(Move m, boolean perOrbAttack, boolean slowed) {
        if (m.xCost() || m.starX()) return 9;
        if (slowed && !m.attacks() && m.evokeNext() == 0 && m.evokeAll() == 0) return m.gives() ? 0 : 1;
        boolean evokes = m.evokeNext() != 0 || m.evokeAll() > 0;
        if (evokes) return perOrbAttack ? 7 : 2;
        if (m.gives() && !m.attacks()) return 0;
        if (!m.attacks() && (m.strength() > 0 || m.dexterity() > 0 || m.focus() > 0 || m.debuffs())) return 1;
        if (!m.attacks() && (!m.channel().isEmpty() || m.channelX() != null)) return 1;
        if (m.attacks() && m.randomTarget()) return 2;
        if (m.attacks() && m.hitsPerOrb()) return 5;
        if (m.attacks() && (m.single().vulnerable() > 0 || m.all().vulnerable() > 0)) return 3;
        if (m.attacks()) return 4;
        return 6;
    }

    // ---- playing out one turn ----------------------------------------------

    // One orb during the simulation. passive / evoke are without Focus (Plasma ignores Focus).
    static final class Orb {
        final String type;
        int passive, evoke;

        Orb(String type, int passive, int evoke) {
            this.type = type;
            this.passive = passive;
            this.evoke = evoke;
        }
    }

    // Plays the cards in order with single-target cards on enemy "focus" (-1 = no enemies).
    // Damage counts what focus takes. Tracks every enemy so debuffs, AoE, orbs and kills change what's incoming.
    static final class Turn {
        final CombatState s;
        final int focus, n;
        int xEnergy, xStars;          // what X cards spend
        double teamMultiplier = 1;    // co-op: extra attack damage to focus from Flanking / Knockdown
        int extraDamage;              // co-op: added to the next card's damage (Gang Up)
        final int[] hp, block, strengthDown, poison, doom;
        final int[] slow;   // Slow: cards played this turn (each = +10% attack damage taken), -1 = no Slow
        final boolean[] vulnerable, weakened, dead;
        final List<Orb> orbs = new ArrayList<>();
        final int orbSlots;
        int strength, dexterity, focusPower, damage, gainedBlock, randomDamage;
        final boolean weak, frail;
        final List<String> kills = new ArrayList<>();

        Turn(CombatState s, int focus, int xEnergy, int xStars) {
            this(s, focus, xEnergy, xStars, null);
        }

        // team: a teammate's Turn to share enemies with, so damage, debuffs and kills from one player count
        // for the others. null = start from the enemies as they are now.
        Turn(CombatState s, int focus, int xEnergy, int xStars, Turn team) {
            this.s = s;
            this.focus = focus;
            this.xEnergy = xEnergy;
            this.xStars = xStars;
            n = s.enemies.size();
            hp = team != null ? team.hp : new int[n];
            block = team != null ? team.block : new int[n];
            strengthDown = team != null ? team.strengthDown : new int[n];
            poison = team != null ? team.poison : new int[n];
            doom = team != null ? team.doom : new int[n];
            slow = team != null ? team.slow : new int[n];
            vulnerable = team != null ? team.vulnerable : new boolean[n];
            weakened = team != null ? team.weakened : new boolean[n];
            dead = team != null ? team.dead : new boolean[n];
            for (int e = 0; e < n && team == null; e++) {
                CombatState.Enemy en = s.enemies.get(e);
                hp[e] = en.hp();
                block[e] = en.block();
                poison[e] = amount(en.powers(), "POISON");
                doom[e] = amount(en.powers(), "DOOM");
                vulnerable[e] = amount(en.powers(), "VULNERABLE") > 0;
                slow[e] = has(en.powers(), "SLOW") ? Math.max(0, amount(en.powers(), "SLOW")) : -1;
                weakened[e] = amount(en.powers(), "WEAK") > 0;
            }
            strength = amount(s.powers, "STRENGTH");
            dexterity = amount(s.powers, "DEXTERITY");
            focusPower = amount(s.powers, "FOCUS");
            weak = amount(s.powers, "WEAK") > 0;
            frail = amount(s.powers, "FRAIL") > 0;
            orbSlots = Math.min(MAX_ORB_SLOTS, Math.max(s.orbSlots, s.orbs.size()));
            for (CombatState.Orb o : s.orbs) {
                // the live numbers already include Focus: take it back off so Focus changes work
                String type = orbType(o.id(), o.name());
                int f = type.equals("PLASMA") ? 0 : focusPower;
                orbs.add(new Orb(type, o.passive() - f, o.evoke() - f));
            }
        }

        Plan play(List<Move> order) {
            List<Step> steps = new ArrayList<>();
            for (Move m : order) {
                int damageBefore = damage, blockBefore = gainedBlock, randomBefore = randomDamage;
                List<String> notes = new ArrayList<>();
                for (int r = 0; r < m.plays(); r++) playOnce(m, notes);   // Replay plays it again
                if (m.plays() > 1) notes.add(0, "plays " + m.plays() + "x");
                if (randomDamage > randomBefore) notes.add("random target: check where it hit before going on");

                String target = !m.attacks() ? null : m.randomTarget() ? "random enemies"
                        : m.allEnemies() ? "all enemies" : focus < 0 ? null : s.enemies.get(focus).name();
                steps.add(new Step(m.card().name(), target, damage - damageBefore + randomDamage - randomBefore,
                        gainedBlock - blockBefore, m.index(), String.join(", ", notes)));
            }

            // end of your turn: every orb's passive, left to right
            if (!orbs.isEmpty()) {
                int damageBefore = damage, blockBefore = gainedBlock, randomBefore = randomDamage;
                List<String> notes = new ArrayList<>();
                for (Orb o : orbs) passive(o, notes);
                steps.add(new Step("Orbs at end of turn", null, damage - damageBefore + randomDamage - randomBefore,
                        gainedBlock - blockBefore, -1, String.join(", ", notes)));
            }

            // start of the enemies' turn: Poison ticks before they act
            for (int e = 0; e < n; e++) {
                if (!dead[e] && poison[e] > 0 && hp[e] <= poison[e]) {
                    dead[e] = true;
                    kills.add(s.enemies.get(e).name() + " (poison)");
                }
            }

            boolean youVulnerable = amount(s.powers, "VULNERABLE") > 0;
            int incoming = 0;
            List<String> doomed = new ArrayList<>();
            int doomWorth = 0;
            for (int e = 0; e < n; e++) {
                if (dead[e]) continue;
                CombatState.Enemy en = s.enemies.get(e);
                boolean wasWeak = amount(en.powers(), "WEAK") > 0;
                for (CombatState.Intent i : en.intents()) {
                    incoming += hitDamage(i.damage(), wasWeak, weakened[e], strengthDown[e], youVulnerable) * Math.max(1, i.hits());
                }
                // Doom checks at the END of their turn: they still attack, then die
                int hpAfterPoison = hp[e] - poison[e];
                if (doom[e] > 0 && hpAfterPoison <= doom[e]) {
                    doomed.add(en.name());
                    doomWorth += Math.max(0, hpAfterPoison);
                }
            }
            return new Plan(damage, gainedBlock, focus < 0 ? null : s.enemies.get(focus).name(), steps, incoming,
                    kills, doomed, damage + randomDamage + doomWorth, randomDamage);
        }

        // One play of a card: damage, block, buffs, debuffs, orbs.
        void playOnce(Move m, List<String> notes) {
            int dealtToFocus = 0;
            if (m.attacks() && m.randomTarget()) {
                int hits = m.xCost() ? xEnergy * Math.max(1, m.hits())
                        : m.starX() ? xStars * Math.max(1, m.hits()) : m.hits();
                for (int h = 0; h < hits; h++) {
                    double perHit = m.damage() + strength;
                    if (weak) perHit *= 0.75;
                    randomHit(perHit, true, notes);
                }
            } else if (m.attacks()) {
                int hits = m.xCost() ? xEnergy * Math.max(1, m.hits())
                        : m.starX() ? xStars * Math.max(1, m.hits())
                        : m.hitsPerOrb() ? orbs.size() : m.hits();
                for (int e = 0; e < n; e++) {
                    if (dead[e] || (!m.allEnemies() && e != focus)) continue;
                    double perHit = m.damage() + extraDamage + strength;
                    if (weak) perHit *= 0.75;
                    if (vulnerable[e]) perHit *= 1.5;
                    if (slow[e] > 0) perHit *= 1 + 0.1 * slow[e];
                    if (e == focus) perHit *= teamMultiplier;
                    int total = Math.max(0, (int) Math.floor(perHit)) * hits;
                    if (e == focus) dealtToFocus = total;
                    int lost = hit(e, total, notes);
                    if (m.doomFromDamage() && lost > 0 && !dead[e]) {   // Blight Strike
                        doom[e] += lost;
                        notes.add(lost + " Doom on " + s.enemies.get(e).name());
                    }
                }
                if (n == 0) dealtToFocus = Math.max(0, (int) Math.floor((m.damage() + strength) * (weak ? 0.75 : 1))) * hits;
                damage += dealtToFocus;
            }
            if (m.block() > 0) {
                double b = m.block() + dexterity;
                if (frail) b *= 0.75;
                int times = m.xCost() ? xEnergy : 1;
                gainedBlock += Math.max(0, (int) Math.floor(b)) * times;
            }
            strength += m.strength();
            dexterity += m.dexterity();
            focusPower += m.focus();

            // debuffs land after the card's own hit (so its Vulnerable doesn't boost itself)
            boolean focusAlive = focus < 0 || !dead[focus];
            for (int e = 0; e < n; e++) {
                if (dead[e]) continue;
                Debuffs d = e == focus ? add(m.single(), m.all()) : m.all();
                if (d.none()) continue;
                if (d.vulnerable() > 0) vulnerable[e] = true;
                if (d.weak() > 0) weakened[e] = true;
                strengthDown[e] += d.strengthDown();
                poison[e] += d.poison();
                doom[e] += d.doom();
            }
            String debuffText = debuffText(m, focus >= 0 ? s.enemies.get(focus).name() : null, focusAlive);
            if (!debuffText.isEmpty()) notes.add(debuffText);
            if (m.doomKills()) {
                // End of Days: enemies with at least as much Doom as HP die right away
                for (int e = 0; e < n; e++) {
                    if (!dead[e] && doom[e] >= hp[e]) kill(e, "", notes);
                }
            }

            // orbs: evoke first (Dualcast...), then channel
            int evokes = m.evokeNext() < 0 ? xEnergy : m.evokeNext();
            for (int i = 0; i < evokes && !orbs.isEmpty(); i++) evoke(orbs.get(0), notes);
            if (evokes > 0 && !orbs.isEmpty()) orbs.remove(0);
            for (int t = 0; t < m.evokeAll(); t++) for (Orb o : new ArrayList<>(orbs)) evoke(o, notes);
            if (m.evokeAll() > 0) orbs.clear();
            for (String type : m.channel()) channel(type, notes);
            if (m.channelX() != null) for (int i = 0; i < xEnergy; i++) channel(m.channelX(), notes);

            if (m.energy() > 0) notes.add("+" + m.energy() + " energy");
            if (m.starGain() > 0) notes.add("+" + m.starGain() + (m.starGain() == 1 ? " star" : " stars"));
            if (m.focus() > 0) notes.add("+" + m.focus() + " Focus");
            // Slow counts every card played (after it resolves), so later attacks hit harder
            for (int e = 0; e < n; e++) if (slow[e] >= 0) slow[e]++;
        }

        // Damage to one enemy: block first, then HP. Returns the HP it lost.
        int hit(int e, int amount, List<String> notes) {
            if (e < 0 || dead[e] || amount <= 0) return 0;
            int soaked = Math.min(block[e], amount);
            block[e] -= soaked;
            int lost = Math.min(Math.max(0, hp[e]), amount - soaked);
            hp[e] -= amount - soaked;
            if (hp[e] <= 0) kill(e, "", notes);
            return lost;
        }

        void kill(int e, String how, List<String> notes) {
            if (dead[e]) return;
            dead[e] = true;
            String name = s.enemies.get(e).name();
            kills.add(name + how);
            notes.add("kills " + name);
        }

        int aliveCount() {
            int count = 0;
            for (int e = 0; e < n; e++) if (!dead[e]) count++;
            return count;
        }

        // Damage to a random enemy. With one enemy left it's certain; with more it goes to randomDamage and
        // isn't put on any enemy (so the plan never counts on it for a kill).
        void randomHit(double amount, boolean vulnerableCounts, List<String> notes) {
            int alive = -1, count = 0;
            for (int e = 0; e < n; e++) if (!dead[e]) { alive = e; count++; }
            if (count == 0) return;
            if (count == 1) {
                int total = Math.max(0, (int) Math.floor(amount * (vulnerableCounts && vulnerable[alive] ? 1.5 : 1)));
                if (alive == focus) damage += total;
                else randomDamage += total;
                hit(alive, total, notes);
                return;
            }
            randomDamage += Math.max(0, (int) Math.floor(amount));
        }

        int lowestHpEnemy() {
            int best = -1;
            for (int e = 0; e < n; e++) if (!dead[e] && (best < 0 || hp[e] < hp[best])) best = e;
            return best;
        }

        int value(Orb o, boolean evoking) {
            int base = evoking ? o.evoke : o.passive;
            return Math.max(0, base + (o.type.equals("PLASMA") ? 0 : focusPower));
        }

        void orbDamage(int e, int amount, List<String> notes) {
            if (e < 0) return;
            if (e == focus) damage += amount;
            hit(e, amount, notes);
        }

        void evoke(Orb o, List<String> notes) {
            int v = value(o, true);
            switch (o.type) {
                case "LIGHTNING" -> {
                    String where = aliveCount() > 1 ? " dmg (random)" : " dmg";
                    randomHit(v, false, notes);
                    notes.add("Lightning evoke " + v + where);
                }
                case "DARK" -> { orbDamage(lowestHpEnemy(), v, notes); notes.add("Dark evoke " + v + " dmg"); }
                case "GLASS" -> {
                    for (int e = 0; e < n; e++) if (!dead[e]) orbDamage(e, v, notes);
                    notes.add("Glass evoke " + v + " dmg to all");
                }
                case "FROST" -> { gainedBlock += v; notes.add("Frost evoke " + v + " block"); }
                case "PLASMA" -> notes.add("Plasma evoke +" + v + " energy (not used in the plan)");
                default -> { }
            }
        }

        void passive(Orb o, List<String> notes) {
            int v = value(o, false);
            switch (o.type) {
                case "LIGHTNING" -> {
                    String where = aliveCount() > 1 ? " dmg (random)" : " dmg";
                    randomHit(v, false, notes);
                    notes.add("Lightning " + v + where);
                }
                case "GLASS" -> {
                    for (int e = 0; e < n; e++) if (!dead[e]) orbDamage(e, v, notes);
                    notes.add("Glass " + v + " dmg to all");
                    o.passive = Math.max(0, o.passive - 1);
                }
                case "FROST" -> { gainedBlock += v; notes.add("Frost " + v + " block"); }
                case "DARK" -> o.evoke += v;   // Dark grows; it hits when evoked
                default -> { }
            }
        }

        // A full row evokes the oldest orb to make room
        void channel(String type, List<String> notes) {
            if (orbSlots <= 0) return;
            if (orbs.size() >= orbSlots) evoke(orbs.remove(0), notes);
            int[] base = baseValues(type);
            orbs.add(new Orb(type, base[0], base[1]));
            notes.add("Channel " + pretty(type));
        }
    }

    // One enemy hit after our debuffs. The mod's number already has the enemy's Strength / Weak and your
    // Vulnerable in it, so work back to the raw number first, then apply the new situation.
    private static int hitDamage(int shown, boolean wasWeak, boolean weakNow, int strengthDown, boolean youVulnerable) {
        if (shown <= 0) return 0;
        if (wasWeak == weakNow && strengthDown == 0) return shown;
        double vuln = youVulnerable ? 1.5 : 1;
        double raw = shown / ((wasWeak ? 0.75 : 1) * vuln);
        double now = Math.max(0, raw - strengthDown) * (weakNow ? 0.75 : 1) * vuln;
        return (int) Math.floor(now + 1e-6);
    }

    private static Debuffs add(Debuffs a, Debuffs b) {
        return new Debuffs(a.vulnerable() + b.vulnerable(), a.weak() + b.weak(), a.strengthDown() + b.strengthDown(),
                a.poison() + b.poison(), a.doom() + b.doom());
    }

    // "2 Weak on Axebot", "1 Vulnerable on all enemies"
    private static String debuffText(Move m, String focusName, boolean focusAlive) {
        List<String> parts = new ArrayList<>();
        if (focusAlive) describe(parts, m.single(), focusName == null ? "the enemy" : focusName);
        describe(parts, m.all(), "all enemies");
        return String.join(", ", parts);
    }

    private static void describe(List<String> out, Debuffs d, String who) {
        List<String> what = new ArrayList<>();
        if (d.weak() > 0) what.add(d.weak() + " Weak");
        if (d.vulnerable() > 0) what.add(d.vulnerable() + " Vulnerable");
        if (d.strengthDown() > 0) what.add("-" + d.strengthDown() + " Strength");
        if (d.poison() > 0) what.add(d.poison() + " Poison");
        if (d.doom() > 0) what.add(d.doom() + " Doom");
        if (!what.isEmpty()) out.add(String.join(" + ", what) + " on " + who);
    }

    // ---- orbs ----------------------------------------------------------------

    private static final Map<String, int[]> ORB_BASE = new HashMap<>();

    // Passive / evoke of a freshly channeled orb (without Focus), from orbs.json.
    private static synchronized int[] baseValues(String type) {
        return ORB_BASE.computeIfAbsent(type, t -> {
            if (t.equals("PLASMA")) return new int[] { 1, 2 };
            Matcher m = Pattern.compile("\\[blue\\](\\d+)\\[/blue\\]").matcher(Json.str(GameData.orb(t + "_ORB", null), "description", ""));
            int passive = m.find() ? Integer.parseInt(m.group(1)) : 0;
            int evoke = m.find() ? Integer.parseInt(m.group(1)) : passive;
            if (t.equals("DARK")) evoke = passive;   // Dark: "increase by 6", evoke starts at 6
            return new int[] { passive, evoke };
        });
    }

    // "LIGHTNING_ORB" / "Lightning" -> "LIGHTNING"
    private static String orbType(String id, String name) {
        String t = GameData.bareId(id);
        if (t.endsWith("_ORB")) t = t.substring(0, t.length() - 4);
        return t.isEmpty() ? name.toUpperCase(Locale.ROOT) : t;
    }

    private static String pretty(String type) {
        return type.charAt(0) + type.substring(1).toLowerCase(Locale.ROOT);
    }

    // ---- reading a card ----------------------------------------------------

    private static final Pattern APPLY = Pattern.compile("(?i)apply (\\d+) (weak|vulnerable|poison|doom)");
    private static final Pattern LOSE_STRENGTH = Pattern.compile("(?i)lose[s]? (\\d+) strength");
    private static final Pattern GAIN_ENERGY = Pattern.compile("(?i)gain \\[energy:(\\d+)\\]");
    private static final Pattern GAIN_STARS = Pattern.compile("(?i)gain (?:(\\d+) )?\\[star:(\\d+)\\]");
    private static final Pattern GAIN_FOCUS = Pattern.compile("(?i)gain (\\d+) focus");
    private static final Pattern CHANNEL = Pattern.compile("(?i)channel (\\d+|x) (lightning|frost|dark|plasma|glass)");
    private static final Pattern EVOKE_NEXT = Pattern.compile("(?i)evoke your (?:leftmost|rightmost|next) orb(?: (twice|(\\d+) times|x times))?");
    private static final Pattern EVOKE_ALL = Pattern.compile("(?i)evoke all (?:of )?your orbs( twice)?");
    private static final Pattern TIMES = Pattern.compile("(?i)(\\d+) times");
    private static final Pattern LIVE_DAMAGE = Pattern.compile("(?i)deal (\\d+) damage");
    private static final Pattern LIVE_BLOCK = Pattern.compile("(?i)gain (\\d+) block");

    // keepAll: also return cards that do nothing this class counts, for TeamPlanner (Flanking, Coordinate...).
    static Move move(CombatState.Card c, int index, CombatState s, boolean keepAll) {
        Map<String, Object> info = GameData.card(c.id(), c.name());
        int starCost = 0;
        boolean starX = Boolean.TRUE.equals(info.get("is_x_star_cost")) || "X".equals(c.starCost());
        if (!starX) {
            try {
                starCost = !c.starCost().isEmpty() ? Integer.parseInt(c.starCost()) : Math.max(0, num(info, "star_cost"));
            } catch (NumberFormatException e) {
                starCost = 0;
            }
        }
        // the game marks star cards unplayable when you're short on stars, but a star card played
        // earlier this turn can fix that, so keep them and let the star count decide
        boolean shortOnStars = starCost > Math.max(0, s.stars);
        boolean couldBePaidFor = keepAll && c.onlyNeedsEnergyOrStars();   // TeamPlanner checks who can pay
        if (!c.playable() && !couldBePaidFor && (keepAll || !shortOnStars)) return null;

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
        String target = Json.str(info, "target", "");
        boolean onSelf = target.equals("Self") || target.equals("None");
        if (c.raw() != null) {
            // a teammate's card: the exact numbers, before their Strength, Weak, Dexterity and Frail
            if (damage > 0 && c.raw().damage() >= 0) damage = c.raw().damage();
            if (block > 0 && c.raw().block() >= 0) block = c.raw().block();
        }

        int strength = 0, dexterity = 0, focus = 0;
        int[] single = new int[5], all = new int[5];   // vulnerable, weak, strength down, poison, doom
        int energy = 0, starGain = 0, evokeNext = 0, evokeAll = 0;
        boolean doomFromDamage = false, doomKills = false, hitsPerOrb = false;
        List<String> channel = new ArrayList<>();
        String channelX = null;
        boolean randomTarget = target.equals("RandomEnemy");
        boolean oneEnemy = s.enemies.size() <= 1;
        int[] ignored = new int[5];
        int enemiesAlive = s.enemies.size();

        // 1) the card's text (the live one from the mod has upgrades and other changes in it)
        String text = !c.description().isEmpty() ? c.description()
                : Json.str(info, c.upgraded() && !Json.str(info, "upgrade_description", "").isEmpty()
                        ? "upgrade_description" : "description", "");
        for (String line : clean(text).split("\n")) {
            String l = line.trim();
            String lower = l.toLowerCase(Locale.ROOT);
            if (lower.contains("for each") && lower.contains("orb") && lower.startsWith("deal")) hitsPerOrb = true;   // Barrage
            // skip things that don't happen right now
            if (lower.startsWith("next turn") || lower.startsWith("if ") || lower.startsWith("at the")
                    || lower.startsWith("whenever")) continue;
            Matcher m = CHANNEL.matcher(l);
            while (m.find()) {
                String type = m.group(2).toUpperCase(Locale.ROOT);
                if (m.group(1).equalsIgnoreCase("x")) {
                    channelX = type;
                } else {
                    int count = Integer.parseInt(m.group(1)) * (lower.contains("for each enemy") ? enemiesAlive : 1);
                    for (int i = 0; i < count; i++) channel.add(type);
                }
            }
            m = EVOKE_NEXT.matcher(l);
            if (m.find()) {
                if (m.group(1) == null) evokeNext = 1;
                else if (m.group(1).equalsIgnoreCase("twice")) evokeNext = 2;
                else if (m.group(2) != null) evokeNext = Integer.parseInt(m.group(2));
                else evokeNext = -1;   // X times
            }
            m = EVOKE_ALL.matcher(l);
            if (m.find()) evokeAll = m.group(1) == null ? 1 : 2;
            if (lower.contains("for each")) continue;   // "for each ..." amounts we can't work out
            if (lower.contains("doom equal to damage")) doomFromDamage = true;
            if (lower.startsWith("kill enemies with") && lower.contains("doom")) doomKills = true;

            if (lower.startsWith("deal") && lower.contains("random enem")) randomTarget = true;
            // debuffs on a random enemy can't be planned around (unless there's only one enemy)
            int[] into = lower.contains("random enem") ? (oneEnemy ? single : ignored)
                    : lower.contains("all enemies") ? all : single;
            int times = 1;
            Matcher t = TIMES.matcher(l);
            if (t.find()) times = Integer.parseInt(t.group(1));   // Bouncing Flask: "... 3 times"
            m = APPLY.matcher(l);
            while (m.find()) {
                int amt = Integer.parseInt(m.group(1)) * times;
                switch (m.group(2).toLowerCase(Locale.ROOT)) {
                    case "vulnerable" -> into[0] += amt;
                    case "weak" -> into[1] += amt;
                    case "poison" -> into[3] += amt;
                    default -> into[4] += amt;
                }
            }
            m = LOSE_STRENGTH.matcher(l);
            if (m.find() && lower.contains("enem")) into[2] += Integer.parseInt(m.group(1));
            m = GAIN_ENERGY.matcher(l);
            while (m.find()) energy += Integer.parseInt(m.group(1));
            m = GAIN_STARS.matcher(l);
            while (m.find()) starGain += Integer.parseInt(m.group(2)) * (m.group(1) == null ? 1 : Integer.parseInt(m.group(1)));
            m = GAIN_FOCUS.matcher(l);
            if (m.find()) focus += Integer.parseInt(m.group(1));
        }

        // The live text has this card's real numbers (enchantments like Nimble or Sharp, temporary changes),
        // already with your Strength / Weak or Dexterity / Frail in them. Work out how far they are from the
        // cards.json number and move the base by that much, so buffs gained mid-turn still add on top.
        if (!c.description().isEmpty() && c.raw() == null) {
            String live = clean(c.description());
            Matcher dm = LIVE_DAMAGE.matcher(live);
            if (damage > 0 && dm.find()) {
                double mult = amount(s.powers, "WEAK") > 0 ? 0.75 : 1;
                int expected = (int) Math.floor((damage + amount(s.powers, "STRENGTH")) * mult);
                damage += (int) Math.round((Integer.parseInt(dm.group(1)) - expected) / mult);
            }
            Matcher bm = LIVE_BLOCK.matcher(live);
            if (block > 0 && bm.find()) {
                double mult = amount(s.powers, "FRAIL") > 0 ? 0.75 : 1;
                int expected = (int) Math.floor((block + amount(s.powers, "DEXTERITY")) * mult);
                block += (int) Math.round((Integer.parseInt(bm.group(1)) - expected) / mult);
            }
        }

        // 2) cards.json for whatever the live text didn't say (older mods wrote "Gain 2." for "Gain 2 stars")
        if (starGain == 0 && !c.description().isEmpty()) {
            for (String line : Json.str(info, "description", "").split("\n")) {
                String lower = line.trim().toLowerCase(Locale.ROOT);
                if (lower.startsWith("next turn") || lower.startsWith("if ")) continue;
                Matcher m = GAIN_STARS.matcher(line);
                while (m.find()) starGain += Integer.parseInt(m.group(2)) * (m.group(1) == null ? 1 : Integer.parseInt(m.group(1)));
            }
        }
        if (energy == 0) energy = num(info, "energy_gain") + (num(info, "energy_gain") > 0 ? bonus(up, "energy") : 0);
        for (Object o : Json.list(info.get("powers_applied"))) {
            Map<String, Object> p = Json.map(o);
            String power = Json.str(p, "power", "").toUpperCase(Locale.ROOT);
            int amt = num(p, "amount");
            int[] into = target.equals("AllEnemies") ? all : single;
            if (power.equals("STRENGTH") && onSelf) strength = amt + bonus(up, "strengthpower") + bonus(up, "strength");
            if (power.equals("DEXTERITY") && onSelf) dexterity = amt + bonus(up, "dexteritypower") + bonus(up, "dexterity");
            if (power.equals("FOCUS") && onSelf && focus == 0) focus = amt + bonus(up, "focuspower") + bonus(up, "focus");
            if (onSelf || (target.equals("RandomEnemy") && !oneEnemy)) continue;
            if (power.equals("VULNERABLE") && single[0] + all[0] == 0) into[0] = amt + bonus(up, "vulnerable");
            if (power.equals("WEAK") && single[1] + all[1] == 0) into[1] = amt + bonus(up, "weak");
            if (power.equals("POISON") && single[3] + all[3] == 0) into[3] = amt + bonus(up, "poison");
            if (power.equals("DOOM") && single[4] + all[4] == 0) into[4] = amt + bonus(up, "doom");
        }
        if (single[2] + all[2] == 0) {
            Object sl = Json.map(info.get("vars")).get("StrengthLoss");
            if (sl instanceof Number v) (target.equals("AllEnemies") ? all : single)[2] = v.intValue() + bonus(up, "strengthloss");
        }

        // co-op cards whose energy or block goes to another player, not to you
        switch (GameData.bareId(c.id())) {
            case "BELIEVE_IN_YOU" -> energy = 0;
            case "LIFT" -> block = 0;
            default -> { }
        }

        Debuffs one = new Debuffs(single[0], single[1], single[2], single[3], single[4]);
        Debuffs every = new Debuffs(all[0], all[1], all[2], all[3], all[4]);
        boolean doesOrbs = !channel.isEmpty() || channelX != null || evokeNext != 0 || evokeAll > 0;
        if (!keepAll && damage <= 0 && block <= 0 && strength <= 0 && dexterity <= 0 && focus <= 0 && energy <= 0 && starGain <= 0
                && one.none() && every.none() && !doesOrbs && !doomKills) return null;
        return new Move(c, index, cost, x, starCost, starX, Math.max(0, damage), hits, target.equals("AllEnemies"),
                hitsPerOrb, Math.max(0, block), strength, dexterity, focus, energy, starGain, one, every,
                doomFromDamage, doomKills, channel, channelX, evokeNext, evokeAll, c.plays(), randomTarget);
    }

    // Drops the colour tags ("[gold]Weak[/gold]" -> "Weak") but keeps [energy:1] / [star:2]
    private static String clean(String text) {
        return text.replaceAll("\\[/?(gold|blue|red|green|purple|orange|aqua|pink)\\]", "");
    }

    static int num(Map<String, Object> m, String key) {
        return m.get(key) instanceof Number n ? n.intValue() : 0;
    }

    // "+3" -> 3 from the card's upgrade list; 0 if missing
    static int bonus(Map<String, Object> upgrade, String key) {
        Object v = upgrade.get(key);
        if (!(v instanceof String str) || !str.startsWith("+")) return 0;
        try {
            return Integer.parseInt(str.substring(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean has(List<CombatState.Power> powers, String key) {
        for (CombatState.Power p : powers) {
            String id = GameData.bareId(p.id());
            if (id.endsWith("_POWER")) id = id.substring(0, id.length() - 6);
            if (id.equals(key) || p.name().equalsIgnoreCase(key)) return true;
        }
        return false;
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
