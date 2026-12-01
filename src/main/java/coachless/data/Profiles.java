package coachless.data;

import javax.swing.Timer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.prefs.Preferences;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// Finds the game's profiles (normal and modded) and remembers which ones the stats should use.
// Every stats section (Compare, Monsters, Cards, Relics, live card rewards) reads the same selection.
// Live Run and Map don't use this. Everything here runs on the Swing thread and only reads the game's files.
public final class Profiles {
    // SELECTED = the ticked ones, ALL = every profile with data, CURRENT = the one the game saved last
    public enum Mode { SELECTED, ALL, CURRENT }

    // key: the folder relative to the game's user-data folder, like "steam/<id>/modded/profile1".
    // The modified times are 0 when the file/folder doesn't exist; a change in them means new data.
    public record Profile(String key, String label, boolean modded, Path saves, boolean hasData,
                          long progressModified, long historyModified) {
        public Path progress() { return saves.resolve("progress.save"); }

        public Path history() { return saves.resolve("history"); }
    }

    private record Loaded(long modified, ProgressSave save) { }

    private static final int CHECK_EVERY_MS = 2000;
    private static final String PREF_MODE = "profileMode";
    private static final String PREF_CHOSEN = "profilesChosen";

    private static final Preferences prefs = Preferences.userNodeForPackage(Profiles.class);
    private static final List<Runnable> listeners = new ArrayList<>();
    private static final Map<Path, Loaded> loaded = new HashMap<>();
    private static final Set<String> chosen = new LinkedHashSet<>();
    private static Mode mode;                  // null until the first selection has been made
    private static List<Profile> all = List.of();
    private static List<ProgressSave> progressSaves = List.of();

    static {
        try {
            mode = Mode.valueOf(prefs.get(PREF_MODE, ""));
        } catch (IllegalArgumentException firstStart) {
            mode = null;
        }
        for (String key : prefs.get(PREF_CHOSEN, "").split("\n")) if (!key.isBlank()) chosen.add(key);
        update();
        Timer timer = new Timer(CHECK_EVERY_MS, e -> { if (update()) fire(); });
        timer.setCoalesce(true);
        timer.start();
    }

    private Profiles() { }

    // Every profile that exists, including ones with no data yet.
    public static List<Profile> all() { return all; }

    // The profiles the stats use right now. Profiles with no data are left out.
    public static List<Profile> active() {
        if (mode() == Mode.CURRENT) {
            Profile current = current();
            return current == null ? List.of() : List.of(current);
        }
        return all.stream().filter(p -> p.hasData() && (mode() == Mode.ALL || chosen.contains(p.key()))).toList();
    }

    // The progress.save of every active profile. Stays the same list object until the data changes.
    public static List<ProgressSave> progressSaves() { return progressSaves; }

    public static Mode mode() { return mode == null ? Mode.SELECTED : mode; }

    public static void setMode(Mode newMode) {
        mode = newMode;
        selectionChanged();
    }

    // Ticks or unticks one profile. Coming from ALL or CURRENT, it starts from the profiles those were showing.
    public static void setChosen(Profile p, boolean on) {
        if (mode() != Mode.SELECTED) {
            List<Profile> showing = active();
            chosen.clear();
            for (Profile a : showing) chosen.add(a.key());
        }
        mode = Mode.SELECTED;
        if (on) chosen.add(p.key());
        else chosen.remove(p.key());
        selectionChanged();
    }

    // "Profile 1 + Modded profile 1", or "" when nothing is active.
    public static String describe() {
        return active().stream().map(Profile::label).collect(Collectors.joining(" + "));
    }

    // The account folder names (your Steam id).
    public static Set<String> accountIds() {
        return all.stream().map(p -> p.key().split("/")[1]).collect(Collectors.toSet());
    }

    // Called when the selection or any profile's data changes.
    public static void addListener(Runnable r) { listeners.add(r); }

    // ---- internals -----------------------------------------------------------

    private static void selectionChanged() {
        saveSelection();
        update();
        fire();
    }

    private static void saveSelection() {
        prefs.put(PREF_MODE, mode.name());
        prefs.put(PREF_CHOSEN, String.join("\n", chosen));
    }

    private static void fire() {
        for (Runnable r : new ArrayList<>(listeners)) r.run();
    }

    private static boolean update() {
        List<Profile> found = scan();
        boolean changed = !found.equals(all);
        all = found;
        if (mode == null) chooseFirstTime();
        return loadSaves() | changed;
    }

    // The game doesn't say which profile is open, so this is the one it saved last.
    private static Profile current() {
        return all.stream().filter(Profile::hasData)
                .max(Comparator.comparingLong(Profile::progressModified).thenComparingLong(Profile::historyModified))
                .orElse(null);
    }

    // First start: the current profile plus the normal/modded profile with the same number.
    private static void chooseFirstTime() {
        Profile current = current();
        if (current == null) return;
        String[] parts = current.key().split("/");
        String account = parts[0] + "/" + parts[1];
        String name = parts[parts.length - 1];
        chosen.clear();
        chosen.add(account + "/" + name);
        chosen.add(account + "/modded/" + name);
        mode = Mode.SELECTED;
        saveSelection();
    }

    private static boolean loadSaves() {
        List<ProgressSave> saves = new ArrayList<>();
        for (Profile p : active()) {
            if (p.progressModified() == 0) continue;
            Loaded l = loaded.get(p.progress());
            if (l == null || l.modified() != p.progressModified()) {
                try {
                    l = new Loaded(p.progressModified(), ProgressSave.parse(Files.readString(p.progress())));
                    loaded.put(p.progress(), l);
                } catch (Exception e) {
                    // half-written: keep the old numbers and try again at the next check
                }
            }
            if (l != null) saves.add(l.save());
        }
        if (saves.equals(progressSaves)) return false;
        progressSaves = List.copyOf(saves);
        return true;
    }

    // Profiles are in <user data>/<platform>/<account>/profileN and .../<account>/modded/profileN
    private static List<Profile> scan() {
        Path base = CombatWatcher.defaultFile().getParent();
        List<Path> found = new ArrayList<>();
        Set<Path> accounts = new LinkedHashSet<>();
        for (Path platform : folders(base)) {
            for (Path account : folders(platform)) {
                for (Path parent : List.of(account, account.resolve("modded"))) {
                    for (Path dir : folders(parent)) {
                        if (!dir.getFileName().toString().matches("profile\\d{1,4}")) continue;
                        found.add(dir);
                        accounts.add(account);
                    }
                }
            }
        }
        List<Profile> out = new ArrayList<>();
        for (Path dir : found) {
            String key = base.relativize(dir).toString().replace('\\', '/');
            String[] parts = key.split("/");
            boolean modded = parts.length == 4;
            String label = (modded ? "Modded profile " : "Profile ")
                    + dir.getFileName().toString().substring("profile".length());
            if (accounts.size() > 1) {   // more than one account on this PC: show which one
                label += " (..." + parts[1].substring(Math.max(0, parts[1].length() - 4)) + ")";
            }
            Path saves = dir.resolve("saves");
            long progress = modified(saves.resolve("progress.save"));
            out.add(new Profile(key, label, modded, saves, progress != 0 || hasRuns(saves.resolve("history")),
                    progress, modified(saves.resolve("history"))));
        }
        return List.copyOf(out);
    }

    private static List<Path> folders(Path parent) {
        if (parent == null || !Files.isDirectory(parent)) return List.of();
        try (Stream<Path> files = Files.list(parent)) {
            return files.filter(Files::isDirectory).sorted().toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }

    private static boolean hasRuns(Path history) {
        if (!Files.isDirectory(history)) return false;
        try (Stream<Path> files = Files.list(history)) {
            return files.anyMatch(f -> f.getFileName().toString().endsWith(".run"));
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    private static long modified(Path p) {
        try {
            return Files.getLastModifiedTime(p).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }
}
