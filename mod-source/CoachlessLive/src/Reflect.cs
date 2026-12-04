// Small helpers for reading a public property by name. Returns null instead of throwing,
// so one renamed field in a game update doesn't break the whole snapshot.

using System;
using System.Globalization;
using System.Reflection;
using System.Text.RegularExpressions;

namespace CoachlessLive;

internal static class Reflect
{
    public static object? Value(object? host, string property)
    {
        try
        {
            return host?.GetType().GetProperty(property, BindingFlags.Instance | BindingFlags.Public)
                ?.GetValue(host);
        }
        catch (Exception)
        {
            return null;
        }
    }

    /// <summary>Reads a private field by name (null if it doesn't exist).</summary>
    public static object? Field(object? host, string field)
    {
        try
        {
            return host?.GetType().GetField(field, BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public)
                ?.GetValue(host);
        }
        catch (Exception)
        {
            return null;
        }
    }

    public static int? Int(object? host, string property) => Value(host, property) switch
    {
        int v => v,
        short v => v,
        byte v => v,
        long v when v is >= int.MinValue and <= int.MaxValue => (int)v,
        decimal v => (int)v,
        _ => null,
    };

    private static readonly Regex Placeholder = new(@"\{(\w+)(?::([^{}]*))?\}", RegexOptions.Compiled);

    /// <summary>
    /// Card text comes back as a template like "Deal {Damage:diff()} damage." This fills each
    /// {Name...} from the model's DynamicVars. "{Cards:plural:card|cards}" picks the right word.
    /// Placeholders it can't resolve are left as they are.
    /// preview: use the numbers shown on screen (with Strength and so on), else the ones before those effects.
    /// </summary>
    public static string? FillVars(string? text, object? model, bool preview = true)
    {
        if (text == null || text.IndexOf('{') < 0) return text;
        object? vars = Value(model, "DynamicVars");
        if (vars == null) return text;
        return Placeholder.Replace(text, match =>
        {
            decimal? value = VarValue(vars, match.Groups[1].Value, preview);
            if (value == null) return match.Value;
            string format = match.Groups[2].Value;
            if (format.StartsWith("plural:", StringComparison.Ordinal))
            {
                string[] forms = format.Substring("plural:".Length).Split('|');
                return value == 1 || forms.Length < 2 ? forms[0] : forms[1];
            }
            return value.Value.ToString("0.##", CultureInfo.InvariantCulture);
        });
    }

    /// <summary>
    /// A card number such as "Damage" with its upgrade and enchantment, but before Strength, Weak and so on.
    /// Null if the card doesn't have that number.
    /// </summary>
    public static int? RawVar(object? model, string key)
    {
        object? vars = Value(model, "DynamicVars");
        return vars == null ? null : (int?)VarValue(vars, key, preview: false);
    }

    private static readonly string[] ShownValues = { "PreviewValue", "IntValue", "BaseValue" };
    private static readonly string[] RawValues = { "EnchantedValue", "BaseValue" };

    private static decimal? VarValue(object vars, string key, bool preview)
    {
        object? variable;
        try
        {
            variable = vars.GetType().GetProperty("Item")?.GetValue(vars, new object[] { key });
        }
        catch (Exception)
        {
            return null; // the card has no variable with that name
        }
        // PreviewValue (if the game has it) should include Strength/Dexterity etc.
        foreach (string name in preview ? ShownValues : RawValues)
        {
            switch (Value(variable, name))
            {
                case int v: return v;
                case long v: return v;
                case decimal v: return v;
                case float v: return (decimal)v;
                case double v: return (decimal)v;
            }
        }
        return null;
    }

    /// <summary>
    /// Reads display text. The game stores most text as localized-string objects, so this
    /// tries the object's GetFormattedText()/GetText() when the property isn't a plain string.
    /// </summary>
    public static string? Text(object? host, string property) => AsText(Value(host, property));

    public static string? AsText(object? value)
    {
        switch (value)
        {
            case null: return null;
            case string s: return s;
            case Enum e: return e.ToString();
        }
        foreach (string method in new[] { "GetFormattedText", "GetText" })
        {
            try
            {
                MethodInfo? m = value.GetType().GetMethod(method, BindingFlags.Instance | BindingFlags.Public,
                    null, Type.EmptyTypes, null);
                if (m?.Invoke(value, null) is string text) return text;
            }
            catch (Exception)
            {
                // Try the next option.
            }
        }
        return null;
    }

    /// <summary>
    /// Game models use an Id property that is either a string or a ModelId with an Entry string.
    /// </summary>
    public static string? Id(object? model)
    {
        object? id = Value(model, "Id");
        return id switch
        {
            string s => s,
            null => Text(model, "Name"),
            _ => Value(id, "Entry") as string ?? id.ToString(),
        };
    }
}
