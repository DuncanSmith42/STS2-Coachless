// Reads the current run/combat from the game and turns it into plain dictionaries/lists
// that System.Text.Json can serialize.
//
// Fields the reference mod reads directly are accessed directly here. Fields that are less
// certain (block, powers, text) are read by name through Reflect, so if a game update renames
// one, that value becomes null instead of the whole mod failing to load.

using System;
using System.Collections.Generic;
using System.Linq;
using MegaCrit.Sts2.Core.Combat;
using MegaCrit.Sts2.Core.Context;
using MegaCrit.Sts2.Core.Entities.Cards;
using MegaCrit.Sts2.Core.Entities.Creatures;
using MegaCrit.Sts2.Core.Entities.Players;
using MegaCrit.Sts2.Core.Models;
using MegaCrit.Sts2.Core.MonsterMoves.Intents;
using MegaCrit.Sts2.Core.Platform;
using MegaCrit.Sts2.Core.Runs;

namespace CoachlessLive;

internal static class CombatSnapshot
{
    internal const int FormatVersion = 1;

    public static Dictionary<string, object?> Capture()
    {
        var root = new Dictionary<string, object?> { ["version"] = FormatVersion };

        RunManager run = RunManager.Instance;
        RunState? runState = run.IsInProgress ? run.DebugOnlyGetState() : null;
        Player? player = runState == null ? null : LocalContext.GetMe(runState);
        if (runState == null || player == null)
        {
            root["in_run"] = false;
            root["in_combat"] = false;
            return root;
        }

        CombatManager combatManager = CombatManager.Instance;
        CombatState? combatState = combatManager.DebugOnlyGetState();
        PlayerCombatState? playerCombat = player.PlayerCombatState;
        bool inCombat = playerCombat != null && combatState != null && combatManager.IsInProgress;

        root["in_run"] = true;
        root["in_combat"] = inCombat;
        root["seed"] = runState.Rng.StringSeed;
        root["player"] = PlayerInfo(player, playerCombat);
        root["rewards"] = RewardsSnapshot.Capture();   // null unless the reward screen is open

        if (runState.Players.Count > 1)
        {
            root["players"] = PlayersInfo(run, runState, player, combatManager, inCombat ? combatState : null);
        }

        if (!inCombat || playerCombat == null || combatState == null) return root;

        root["turn"] = playerCombat.TurnNumber;
        root["phase"] = playerCombat.Phase.ToString();
        root["enemy_turn"] = combatManager.IsEnemyTurnStarted;
        AddPiles(root, playerCombat, mine: true);
        root["enemies"] = ((CombatState)combatState).Enemies.Select(e => EnemyInfo(e, player)).ToList();
        return root;
    }

    private static void AddPiles(Dictionary<string, object?> info, PlayerCombatState combat, bool mine)
    {
        info["hand"] = combat.Hand.Cards.Select(c => CardInfo(c, inHand: true, mine)).ToList();
        // Sorted by name so the app shows what's in the draw pile without revealing draw order.
        info["draw_pile"] = combat.DrawPile.Cards.Select(c => CardInfo(c, inHand: false, mine))
            .OrderBy(c => c["name"] as string, StringComparer.OrdinalIgnoreCase).ToList();
        info["discard_pile"] = combat.DiscardPile.Cards.Select(c => CardInfo(c, inHand: false, mine)).ToList();
        info["exhaust_pile"] = combat.ExhaustPile.Cards.Select(c => CardInfo(c, inHand: false, mine)).ToList();
    }

    // Co-op: everyone in the run, in the game's order. Every player's game simulates the whole fight, so the
    // other players' cards and rewards are already here and nothing is sent over the network.
    // Your own entry only says who you are: your cards are in the main part of the file.
    private static List<Dictionary<string, object?>> PlayersInfo(RunManager run, RunState runState, Player me,
        CombatManager combatManager, CombatState? combatState)
    {
        Dictionary<ulong, List<Dictionary<string, object?>>> rewards = RewardsSnapshot.CaptureTeammates(run, me);
        var result = new List<Dictionary<string, object?>>();
        foreach (Player p in runState.Players)
        {
            bool isMe = p.NetId == me.NetId;
            var info = new Dictionary<string, object?>
            {
                ["net_id"] = p.NetId.ToString(),   // text: too long for a JSON number to keep exactly
                ["name"] = PlayerName(run, p.NetId),
                ["me"] = isMe,
            };
            result.Add(info);
            try
            {
                info["alive"] = p.Creature.IsAlive;
                info["ended_turn"] = combatState != null && combatManager.IsPlayerReadyToEndTurn(p);
                if (isMe) continue;
                info["player"] = PlayerInfo(p, combatState == null ? null : p.PlayerCombatState);
                info["rewards"] = rewards.GetValueOrDefault(p.NetId);
                if (combatState == null || p.PlayerCombatState is not { } combat) continue;
                AddPiles(info, combat, mine: false);
                // What each enemy's attack does to this player (their own Vulnerable and so on), by combat_id
                info["intents"] = combatState.Enemies.Select(e => new Dictionary<string, object?>
                {
                    ["combat_id"] = e.CombatId,
                    ["intents"] = Intents(e, p),
                }).ToList();
                info["complete"] = true;
            }
            catch (Exception)
            {
                // Can't read this teammate right now. Keep everyone else; without "complete" the app knows
                // not to use this player's cards.
            }
        }
        return result;
    }

    private static readonly Dictionary<ulong, string> Names = new();

    // Their Steam name. Kept once found, so it isn't looked up 4 times a second.
    private static string? PlayerName(RunManager run, ulong netId)
    {
        if (Names.TryGetValue(netId, out string? known)) return known;
        try
        {
            string name = PlatformUtil.GetPlayerNameRaw(run.NetService.Platform, netId);
            if (string.IsNullOrWhiteSpace(name)) return null;
            Names[netId] = name;
            return name;
        }
        catch (Exception)
        {
            return null;
        }
    }

    private static Dictionary<string, object?> PlayerInfo(Player player, PlayerCombatState? combat)
    {
        Creature creature = player.Creature;
        return new Dictionary<string, object?>
        {
            ["character"] = player.Character.Id.Entry,
            ["hp"] = creature.CurrentHp,
            ["max_hp"] = creature.MaxHp,
            ["block"] = Reflect.Int(creature, "Block"),
            ["energy"] = combat?.Energy,
            ["gold"] = player.Gold,
            ["deck_count"] = player.Deck.Cards.Count(),
            ["powers"] = Powers(creature),
            ["relics"] = player.Relics.Select(r => new Dictionary<string, object?>
            {
                ["id"] = r.Id.Entry,
                ["name"] = Reflect.Text(r, "Title"),
                ["counter"] = Reflect.Value(r, "ShowCounter") is false
                    ? null
                    : Reflect.Int(r, "DisplayAmount") ?? Reflect.Int(r, "Counter"),
            }).ToList(),
            ["potions"] = player.Potions.Select(p => new Dictionary<string, object?>
            {
                ["slot"] = player.GetPotionSlotIndex(p),
                ["id"] = p.Id.Entry,
                ["name"] = Reflect.Text(p, "Title"),
                ["description"] = Reflect.Text(p, "DynamicDescription"),
            }).ToList(),
            ["potion_slots"] = player.PotionSlots.Count,
            // Regent's stars, Defect's orbs and Necrobinder's Osty (only during a fight)
            ["stars"] = combat == null ? null : Reflect.Int(combat, "Stars"),
            ["orb_slots"] = Reflect.Int(Reflect.Value(combat, "OrbQueue"), "Capacity"),
            ["orbs"] = Orbs(combat),
            ["pets"] = Pets(player, combat),
        };
    }

    // Channeled orbs, first one = the next to be evoked. passive/evoke include Focus.
    private static List<Dictionary<string, object?>> Orbs(PlayerCombatState? combat)
    {
        var result = new List<Dictionary<string, object?>>();
        if (Reflect.Value(Reflect.Value(combat, "OrbQueue"), "Orbs") is not System.Collections.IEnumerable orbs) return result;
        foreach (object? orb in orbs)
        {
            if (orb == null) continue;
            result.Add(new Dictionary<string, object?>
            {
                ["id"] = Reflect.Id(orb),
                ["name"] = Reflect.Text(orb, "Title"),
                ["passive"] = Reflect.Value(orb, "PassiveVal"),
                ["evoke"] = Reflect.Value(orb, "EvokeVal"),
            });
        }
        return result;
    }

    // Allies on your side, like the Necrobinder's Osty.
    private static List<Dictionary<string, object?>> Pets(Player player, PlayerCombatState? combat)
    {
        var creatures = new List<Creature>();
        if (Reflect.Value(combat, "Pets") is System.Collections.IEnumerable pets)
        {
            foreach (object? p in pets) if (p is Creature c) creatures.Add(c);
        }
        // Osty can be missing from Pets while he's down, so add him from the player too
        if (combat != null && Reflect.Value(player, "Osty") is Creature osty && !creatures.Contains(osty)) creatures.Add(osty);

        return creatures.Select(c => new Dictionary<string, object?>
        {
            ["id"] = Reflect.Id(Reflect.Value(c, "Monster")),
            ["name"] = c.Name,
            ["hp"] = c.CurrentHp,
            ["max_hp"] = c.MaxHp,
            ["block"] = Reflect.Int(c, "Block"),
            ["alive"] = c.IsAlive,
            ["powers"] = Powers(c),
        }).ToList();
    }

    // mine: your own cards. The game only keeps the numbers shown on a card (PreviewValue, with Strength and so
    // on in them) up to date for cards on your screen, so teammates' cards use the numbers before those
    // effects ("raw") and the app works the effects out itself.
    internal static Dictionary<string, object?> CardInfo(CardModel card, bool inHand, bool mine = true)
    {
        var info = new Dictionary<string, object?>
        {
            ["id"] = card.Id.Entry,
            ["name"] = Reflect.Text(card, "Title"),
            ["cost"] = SafeCost(card),
            ["upgraded"] = card.IsUpgraded,
            ["type"] = Reflect.Text(card, "Type"),
            ["description"] = Reflect.FillVars(Reflect.Text(card, "DynamicDescription") ?? Reflect.Text(card, "Description"), card, mine),
        };
        if (!mine)
        {
            info["raw"] = true;
            info["raw_damage"] = Reflect.RawVar(card, "Damage");
            info["raw_block"] = Reflect.RawVar(card, "Block");
        }
        if (inHand)
        {
            info["playable"] = SafeCanPlay(card, out string? blocked);
            if (blocked != null) info["blocked"] = blocked;
        }
        // Regent cards that cost stars: a number, or "X" for cards like Stardust
        if (card.HasStarCostX) info["star_cost"] = "X";
        else if (card.CanonicalStarCost >= 0) info["star_cost"] = SafeStarCost(card);
        // Replay (Glam and other enchantments, or "replay this turn" effects), keywords, enchantment, affliction
        int replay = SafeReplay(card);
        if (replay > 0) info["replay"] = replay;
        List<string> keywords = Keywords(card);
        if (keywords.Count > 0) info["keywords"] = keywords;
        if (ModelInfo(card.Enchantment) is { } enchantment) info["enchantment"] = enchantment;
        if (ModelInfo(card.Affliction) is { } affliction) info["affliction"] = affliction;
        return info;
    }

    private static int SafeReplay(CardModel card)
    {
        try { return card.GetEnchantedReplayCount() + card.ExtraReplayThisTurn; }
        catch (Exception) { return Reflect.Int(card, "BaseReplayCount") ?? 0; }
    }

    private static List<string> Keywords(CardModel card)
    {
        try { return card.Keywords.Select(k => k.ToString()).ToList(); }
        catch (Exception) { return new List<string>(); }
    }

    // An enchantment (Glam...) or affliction on a card: id, name, amount and its text
    private static Dictionary<string, object?>? ModelInfo(object? model)
    {
        if (model == null) return null;
        return new Dictionary<string, object?>
        {
            ["id"] = Reflect.Id(model),
            ["name"] = Reflect.Text(model, "Title"),
            ["amount"] = Reflect.Int(model, "Amount"),
            ["description"] = Reflect.FillVars(Reflect.Text(model, "DynamicDescription") ?? Reflect.Text(model, "Description"), model),
        };
    }

    private static Dictionary<string, object?> EnemyInfo(Creature enemy, Player player)
    {
        return new Dictionary<string, object?>
        {
            ["combat_id"] = enemy.CombatId,
            ["id"] = Reflect.Id(Reflect.Value(enemy, "Monster")),
            ["name"] = enemy.Name,
            ["hp"] = enemy.CurrentHp,
            ["max_hp"] = enemy.MaxHp,
            ["block"] = Reflect.Int(enemy, "Block"),
            ["alive"] = enemy.IsAlive,
            ["powers"] = Powers(enemy),
            ["intents"] = Intents(enemy, player),
        };
    }

    private static List<Dictionary<string, object?>> Intents(Creature enemy, Player player)
    {
        var result = new List<Dictionary<string, object?>>();
        IReadOnlyList<AbstractIntent>? intents = enemy.Monster?.NextMove?.Intents;
        if (intents == null) return result;

        foreach (AbstractIntent intent in intents)
        {
            var info = new Dictionary<string, object?> { ["type"] = intent.IntentType.ToString() };
            if (intent is AttackIntent attack)
            {
                try
                {
                    // Damage per hit after the game's modifiers (Strength, Vulnerable, Weak...).
                    info["damage"] = attack.GetSingleDamage(new[] { player.Creature }, enemy);
                    info["hits"] = attack.Repeats;
                }
                catch (Exception)
                {
                    // Not calculable during some transitions; leave damage out.
                }
            }
            result.Add(info);
        }
        return result;
    }

    private static List<Dictionary<string, object?>> Powers(Creature creature)
    {
        var result = new List<Dictionary<string, object?>>();
        if (Reflect.Value(creature, "Powers") is not System.Collections.IEnumerable powers) return result;
        foreach (object? power in powers)
        {
            if (power == null) continue;
            var info = new Dictionary<string, object?>
            {
                ["id"] = Reflect.Id(power),
                ["name"] = Reflect.Text(power, "Title") ?? Reflect.Text(power, "Name"),
                ["amount"] = Reflect.Int(power, "DisplayAmount") ?? Reflect.Int(power, "Amount"),
            };
            // Who put it there: Flanking, Knockdown and Tag Team only help the OTHER players
            if (Reflect.Value(Reflect.Value(power, "Applier"), "Player") is Player from) info["from"] = from.NetId.ToString();
            result.Add(info);
        }
        return result;
    }

    private static int? SafeCost(CardModel card)
    {
        try { return card.EnergyCost.GetResolved(); }
        catch (Exception) { return null; }
    }

    private static int? SafeStarCost(CardModel card)
    {
        try { return card.GetStarCostWithModifiers(); }
        catch (Exception) { return card.CurrentStarCost; }
    }

    // blocked: why it can't be played ("EnergyCostTooHigh"...), null if it can be. A teammate can give you
    // energy, so the app needs to know when that's the only thing missing.
    private static bool? SafeCanPlay(CardModel card, out string? blocked)
    {
        blocked = null;
        try
        {
            if (card.CanPlay(out UnplayableReason reason, out _)) return true;
            blocked = reason.ToString();
            return false;
        }
        catch (Exception)
        {
            return null;
        }
    }
}
