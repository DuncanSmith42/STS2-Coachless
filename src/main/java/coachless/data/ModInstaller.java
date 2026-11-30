package coachless.data;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Installs the bundled CoachlessLive into the game's mods folder, so the player never copies files by hand.
 * The mod files ship inside this app, in src/main/resources/mod/ (CoachlessLive.json and CoachlessLive.dll).
 */
public final class ModInstaller {
    public enum Status { NO_BUNDLED_FILES, GAME_NOT_FOUND, NOT_INSTALLED, OUTDATED, INSTALLED }

    public static final String MOD_NAME = "CoachlessLive";
    private static final String[] FILES = { MOD_NAME + ".json", MOD_NAME + ".dll" };
    private static final String GAME_FOLDER = "Slay the Spire 2";

    private final Preferences prefs = Preferences.userNodeForPackage(ModInstaller.class);
    private Path gameDir;

    public ModInstaller() {
        String saved = prefs.get("gameDir", "");
        if (!saved.isEmpty() && looksLikeGame(Path.of(saved))) gameDir = Path.of(saved);
        if (gameDir == null) gameDir = detect();
    }

    /** For tests: use this game folder. */
    public ModInstaller(Path gameDir) { this.gameDir = gameDir; }

    public Path gameDir() { return gameDir; }

    /** The player picked the game folder by hand (when we couldn't find it). Returns false if it doesn't look right. */
    public boolean setGameDir(Path dir) {
        if (!looksLikeGame(dir)) return false;
        gameDir = dir;
        prefs.put("gameDir", dir.toString());
        return true;
    }

    public Status status() {
        String bundled = bundledVersion();
        if (bundled == null) return Status.NO_BUNDLED_FILES;
        if (gameDir == null) return Status.GAME_NOT_FOUND;
        Path installedJson = modDir().resolve(FILES[0]);
        if (!Files.isRegularFile(installedJson) || !Files.isRegularFile(modDir().resolve(FILES[1]))) {
            return Status.NOT_INSTALLED;
        }
        return bundled.equals(versionIn(readQuietly(installedJson))) ? Status.INSTALLED : Status.OUTDATED;
    }

    /** Copies the bundled mod into <game>/mods/CoachlessLive/ (replacing an older copy). */
    public void install() throws IOException {
        if (gameDir == null) throw new IOException("Game folder not found");
        Path dir = modDir();
        Files.createDirectories(dir);
        for (String f : FILES) {
            try (InputStream in = ModInstaller.class.getResourceAsStream("/mod/" + f)) {
                if (in == null) throw new IOException("This build doesn't include " + f);
                Files.copy(in, dir.resolve(f), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private Path modDir() { return gameDir.resolve("mods").resolve(MOD_NAME); }

    // ---- finding the game ------------------------------------------------

    private static boolean looksLikeGame(Path dir) {
        return dir != null && Files.isDirectory(dir);
    }

    /** Looks in the usual Steam places, including extra library folders listed in libraryfolders.vdf. */
    static Path detect() {
        List<Path> steamRoots = new ArrayList<>();
        String home = System.getProperty("user.home", "");
        for (String env : new String[] { "ProgramFiles(x86)", "ProgramFiles" }) {
            String v = System.getenv(env);
            if (v != null) steamRoots.add(Path.of(v, "Steam"));
        }
        steamRoots.add(Path.of(home, ".steam", "steam"));
        steamRoots.add(Path.of(home, ".local", "share", "Steam"));
        steamRoots.add(Path.of(home, "Library", "Application Support", "Steam"));

        List<Path> libraries = new ArrayList<>(steamRoots);
        for (Path root : steamRoots) {
            Path vdf = root.resolve("steamapps").resolve("libraryfolders.vdf");
            if (!Files.isRegularFile(vdf)) continue;
            Matcher m = Pattern.compile("\"path\"\\s+\"([^\"]+)\"").matcher(readQuietly(vdf));
            while (m.find()) libraries.add(Path.of(m.group(1).replace("\\\\", "\\")));
        }
        for (Path lib : libraries) {
            Path game = lib.resolve("steamapps").resolve("common").resolve(GAME_FOLDER);
            if (Files.isDirectory(game)) return game;
        }
        return null;
    }

    // ---- versions --------------------------------------------------------

    private static String bundledVersion() {
        try (InputStream in = ModInstaller.class.getResourceAsStream("/mod/" + FILES[0])) {
            if (in == null || ModInstaller.class.getResource("/mod/" + FILES[1]) == null) return null;
            return versionIn(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }

    private static String versionIn(String manifestJson) {
        Matcher m = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]*)\"").matcher(manifestJson);
        return m.find() ? m.group(1) : "";
    }

    private static String readQuietly(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            return "";
        }
    }
}
