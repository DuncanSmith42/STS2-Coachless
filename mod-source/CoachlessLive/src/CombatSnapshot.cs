// Reads the current run/combat from the game and turns it into plain dictionaries/lists
// that System.Text.Json can serialize.
// Fields the reference mod reads directly are accessed directly here. Fields that are less
// certain (block, powers, text) are read by name through Reflect, so if a game update renames
// one, that value becomes null instead of the whole mod failing to load.

using System;
using System.Collections.Generic;
using System.Linq;
using MegaCrit.Sts2.Core.Combat;
using MegaCrit.Sts2.Core.Context;
using MegaCrit.Sts2.Core.Entities.Creatures;
using MegaCrit.Sts2.Core.Entities.Players;
using MegaCrit.Sts2.Core.Models;
using MegaCrit.Sts2.Core.MonsterMoves.Intents;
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

        if (!inCombat || playerCombat == null || combatState == null) return root;

        root["turn"] = playerCombat.TurnNumber;
        root["phase"] = playerCombat.Phase.ToString();
        root["enemy_turn"] = combatManager.IsEnemyTurnStarted;
        root["hand"] = playerCombat.Hand.Cards.Select(c => CardInfo(c, inHand: true)).ToList();
        // Sorted by name so the app shows what's in the draw pile without revealing draw order.
        root["draw_pile"] = playerCombat.DrawPile.Cards.Select(c => CardInfo(c, inHand: false))
            .OrderBy(c => c["name"] as string, StringComparer.OrdinalIgnoreCase).ToList();
        root["discard_pile"] = playerCombat.DiscardPile.Cards.Select(c => CardInfo(c, inHand: false)).ToList();
        root["exhaust_pile"] = playerCombat.ExhaustPile.Cards.Select(c => CardInfo(c, inHand: false)).ToList();
        root["enemies"] = ((CombatState)combatState).Enemies.Select(e => EnemyInfo(e, player)).ToList();
        return root;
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
        };
    }

    internal static Dictionary<string, object?> CardInfo(CardModel card, bool inHand)
    {
        var info = new Dictionary<string, object?>
        {
            ["id"] = card.Id.Entry,
            ["name"] = Reflect.Text(card, "Title"),
            ["cost"] = SafeCost(card),
            ["upgraded"] = card.IsUpgraded,
            ["type"] = Reflect.Text(card, "Type"),
            ["description"] = Reflect.FillVars(Reflect.Text(card, "DynamicDescription") ?? Reflect.Text(card, "Description"), card),
        };
        if (inHand) info["playable"] = SafeCanPlay(card);
        return info;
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
            result.Add(new Dictionary<string, object?>
            {
                ["id"] = Reflect.Id(power),
                ["name"] = Reflect.Text(power, "Title") ?? Reflect.Text(power, "Name"),
                ["amount"] = Reflect.Int(power, "Amount"),
            });
        }
        return result;
    }

    private static int? SafeCost(CardModel card)
    {
        try { return card.EnergyCost.GetResolved(); }
        catch (Exception) { return null; }
    }

    private static bool? SafeCanPlay(CardModel card)
    {
        try { return card.CanPlay(); }
        catch (Exception) { return null; }
    }
}
