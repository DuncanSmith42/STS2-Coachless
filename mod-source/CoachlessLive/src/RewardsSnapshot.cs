// Reads the reward screen after a fight (card choices, gold, potion, relic) so the app can show them.
// The rewards screen (NRewardsScreen) sits on the game's overlay stack while it's open. Its RewardsSet
// is a private field, so it's read by name through Reflect; everything else is public game API.

using System.Collections;
using System.Collections.Generic;
using System.Linq;
using MegaCrit.Sts2.Core.Models;
using MegaCrit.Sts2.Core.Nodes.Screens;
using MegaCrit.Sts2.Core.Nodes.Screens.Overlays;
using MegaCrit.Sts2.Core.Rewards;

namespace CoachlessLive;

internal static class RewardsSnapshot
{
    /// <summary>The rewards on the open reward screen, or null when no reward screen is open.</summary>
    public static List<Dictionary<string, object?>>? Capture()
    {
        NRewardsScreen? screen = FindRewardsScreen();
        if (screen == null) return null;
        if (Reflect.Field(screen, "_rewardsSet") is not RewardsSet set) return null;
        return set.Rewards.Select(RewardInfo).ToList();
    }

    private static NRewardsScreen? FindRewardsScreen()
    {
        NOverlayStack? stack = NOverlayStack.Instance;
        if (stack == null) return null;
        // the card choice screen opens on top of the rewards screen, so look through the whole stack
        if (Reflect.Field(stack, "_overlays") is not IEnumerable overlays) return null;
        foreach (object? o in overlays)
        {
            if (o is NRewardsScreen s && !s.IsComplete) return s;
        }
        return null;
    }

    // Reward.RewardType is protected in the game, so the kind of reward comes from its class instead.
    private static string TypeName(Reward reward) => reward switch
    {
        SpecialCardReward => "SpecialCard",
        CardReward => "Card",
        GoldReward => "Gold",
        PotionReward => "Potion",
        RelicReward => "Relic",
        CardRemovalReward => "RemoveCard",
        CardUpgradeReward => "UpgradeCard",
        LinkedRewardSet => "Linked",
        _ => reward.GetType().Name,
    };

    private static Dictionary<string, object?> RewardInfo(Reward reward)
    {
        var info = new Dictionary<string, object?>
        {
            ["type"] = TypeName(reward),
            ["taken"] = reward.SuccessfullySelected,
        };
        switch (reward)
        {
            case CardReward card:
                info["cards"] = card.Cards?.Select(c => CombatSnapshot.CardInfo(c, inHand: false)).ToList();
                info["can_reroll"] = card.CanReroll;
                info["can_skip"] = card.CanSkip;
                break;
            case GoldReward gold:
                info["gold"] = gold.Amount;
                break;
            case PotionReward potion:
                info["id"] = potion.Potion?.Id.Entry;
                info["name"] = Reflect.Text(potion.Potion, "Title");
                break;
            case RelicReward relic:
                info["id"] = relic.Relic?.Id.Entry;
                info["name"] = Reflect.Text(relic.Relic, "Title");
                break;
            case SpecialCardReward special:
                if (Reflect.Field(special, "_card") is CardModel c)
                    info["cards"] = new List<Dictionary<string, object?>> { CombatSnapshot.CardInfo(c, inHand: false) };
                break;
            case LinkedRewardSet linked:
                // "pick one of these" rewards
                info["choices"] = linked.Rewards.Select(RewardInfo).ToList();
                break;
        }
        return info;
    }
}
