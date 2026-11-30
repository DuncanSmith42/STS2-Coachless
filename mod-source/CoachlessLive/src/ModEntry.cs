// CoachlessLive - writes the live combat state of Slay the Spire 2 to a JSON file
// so the STS Coachless app can display it.
//
// Which game classes/fields to read was learned from AI-Ascension's sts2-game-mod (MIT).
// See THIRD_PARTY_NOTICES.md.

using System;
using System.IO;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Threading.Tasks;
using Godot;
using MegaCrit.Sts2.Core.Modding;

namespace CoachlessLive;

[ModInitializer(nameof(Initialize))]
public static class ModEntry
{
    internal const string LogPrefix = "[CoachlessLive]";
    private const string FileName = "coachless_live.json";
    private const ulong PollIntervalMs = 250;

    // Relaxed escaping keeps "+" and "'" readable in the file instead of \u002B / \u0027.
    private static readonly JsonSerializerOptions JsonOptions = new() {
        WriteIndented = false,
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
    };
    private static readonly object WriteLock = new();

    private static string _outputPath = "";
    private static ulong _nextPollMs;
    private static volatile string? _lastJson;
    private static bool _loggedError;

    /// <summary>Called by the game's mod loader once when the mod is loaded.</summary>
    public static void Initialize()
    {
        _outputPath = Path.Combine(OS.GetUserDataDir(), FileName);

        if (Engine.GetMainLoop() is not SceneTree tree)
        {
            GD.PrintErr($"{LogPrefix} SceneTree not available; live state disabled");
            return;
        }

        // ProcessFrame fires once per frame on the game's main thread, which is the only
        // thread where it is safe to read game objects.
        tree.ProcessFrame += OnProcessFrame;
        GD.Print($"{LogPrefix} loaded, writing live state to {_outputPath}");
    }

    private static void OnProcessFrame()
    {
        ulong now = Time.GetTicksMsec();
        if (now < _nextPollMs) return;
        _nextPollMs = now + PollIntervalMs;

        string json;
        try
        {
            json = JsonSerializer.Serialize(CombatSnapshot.Capture(), JsonOptions);
            _loggedError = false;
        }
        catch (Exception e)
        {
            // Game objects can be mid-transition (loading a room, ending combat). Report and retry.
            if (!_loggedError) GD.PrintErr($"{LogPrefix} snapshot failed: {e.Message}");
            _loggedError = true;
            json = JsonSerializer.Serialize(new { version = CombatSnapshot.FormatVersion, error = e.Message },
                JsonOptions);
        }

        // Only touch the file when something changed, so the app isn't woken up for nothing.
        if (json == _lastJson) return;
        _lastJson = json;
        Task.Run(() => WriteFile(json));
    }

    // Runs on a background thread so disk I/O never stutters the game.
    private static void WriteFile(string json)
    {
        lock (WriteLock)
        {
            // A newer snapshot was queued while we waited; let that one win.
            if (!ReferenceEquals(json, _lastJson)) return;
            try
            {
                // Write to a temp file then swap it in, so the app never reads a half-written file.
                string temp = _outputPath + ".tmp";
                File.WriteAllText(temp, json);
                File.Move(temp, _outputPath, overwrite: true);
            }
            catch (Exception)
            {
                // e.g. the file was locked by a reader. Forget the last value so the next poll retries.
                _lastJson = null;
            }
        }
    }
}
