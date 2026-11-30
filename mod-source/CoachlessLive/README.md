# CoachlessLive

A small, read-only Slay the Spire 2 mod. While you play, it writes the current run and combat
state to `coachless_live.json` (about 4 times a second, only when something changed) so the
STS Coachless app can show it.

## Files

| File | What it is |
|---|---|
| `src/ModEntry.cs` | Mod entry point: hooks the game's frame loop, writes the JSON file |
| `src/CombatSnapshot.cs` | Reads player, hand, piles, enemies and intents from the game |
| `src/Reflect.cs` | Helpers that read a field by name and return null if it doesn't exist |
| `CoachlessLive.csproj` | Build project |
| `CoachlessLive.json` | Mod manifest the game reads |
| `java/LiveCombatWatcher.java` | Java class for STS Coachless that watches the file |
| `THIRD_PARTY_NOTICES.md` | Credit + MIT license for the reference mod. Keep this. |

## 1. Build (Windows, PowerShell)

Needs the **.NET 9 SDK** (`winget install Microsoft.DotNet.SDK.9`).

Find the folder in your game install that contains `sts2.dll` (in Steam: right-click the game >
Manage > Browse local files, then look for something like `data_sts2_windows_x86_64`). Then:

```powershell
cd CoachlessLive
dotnet build -c Release -p:STS2GameDataDir="C:\Program Files (x86)\Steam\steamapps\common\Slay the Spire 2\data_sts2_windows_x86_64"
```

The output is `bin\Release\net9.0\CoachlessLive.dll`.

## 2. Install

Copy **`CoachlessLive.dll`** and **`CoachlessLive.json`** into `<game folder>\mods\CoachlessLive\`.
If the game doesn't list it, try putting both files directly in `<game folder>\mods\`.
Launch the game and accept the mod prompt (the game may ask you to restart).

## 3. Test

1. Check the game log for `[CoachlessLive] loaded, writing live state to ...`. That line
   tells you exactly where the file is (expected: `%APPDATA%\SlayTheSpire2\coachless_live.json`).
   The log is usually in `%APPDATA%\SlayTheSpire2\logs\`.
2. On the main menu the file should say `{"version":1,"in_run":false,"in_combat":false}`.
3. Start a fight and open the file, or run the watcher:
   `java java\LiveCombatWatcher.java "%APPDATA%\SlayTheSpire2\coachless_live.json"`
4. Play a card, end your turn, and check that hand, energy, piles and enemy HP update.

## Output format (version 1)

```json
{
  "version": 1, "in_run": true, "in_combat": true, "seed": "...",
  "turn": 2, "phase": "Play", "enemy_turn": false,
  "player": {
    "character": "IRONCLAD", "hp": 70, "max_hp": 80, "block": 5, "energy": 2, "gold": 99,
    "deck_count": 12,
    "powers":  [{"id": "...", "name": "Strength", "amount": 2}],
    "relics":  [{"id": "...", "name": "...", "counter": null}],
    "potions": [{"slot": 0, "id": "...", "name": "...", "description": "..."}],
    "potion_slots": 3
  },
  "hand":         [{"id": "...", "name": "Strike", "cost": 1, "upgraded": false, "type": "Attack",
                    "description": "...", "playable": true}],
  "draw_pile":    [ ...same card fields, no "playable"; sorted by name to hide draw order... ],
  "discard_pile": [ ... ],
  "exhaust_pile": [ ... ],
  "enemies": [{
    "combat_id": 1, "id": "...", "name": "...", "hp": 30, "max_hp": 44, "block": 0, "alive": true,
    "powers": [ ... ],
    "intents": [{"type": "Attack", "damage": 6, "hits": 2}, {"type": "Defend"}]
  }]
}
```

Outside combat, only `version`, `in_run`, `in_combat`, `seed` and `player` are filled in.
If reading the game fails for a moment, the file holds `{"version":1,"error":"..."}` until the
next good read. Ignore those in the app.

Intent `damage` is **per hit** (total = damage x hits).

## What to report back when testing

- Did the mod load (log line)? Any `[CoachlessLive] snapshot failed: ...` errors?
- Paste one combat JSON. Fields showing `null` (most likely: `block`, `powers`, `name`,
  `description`, `type`, relic `counter`) mean the game uses a different property name there.
- Do intents match what's on screen, including multi-hit attacks?
