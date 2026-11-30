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


// Installs the bundled CoachlessLive into the game's mods folder, so the player never copies files by hand.
// The mod files ship inside this app, in src/main/resources/mod/ (CoachlessLive.json and CoachlessLive.dll).

public final class ModInstaller {
    public enum Status { NO_BUNDLED_FILES, GAME_NOT_FOUND, NOT_INSTALLED, OUTDATED, INSTALLED }

    public static final String MOD_NAME = "CoachlessLive";
    private static final String[] FILES = { MOD_NAME + ".json", MOD_NAME + ".dll" };
    private static final String GAME_FOLDER = "Slay the Spire 2";

    private final Preferences prefs = Preferences.userNodeForPackage(ModInstaller.class);
    private Path gameDir;
    private Path strayModFolder;

    public ModInstaller() {
        String saved = prefs.get("gameDir", "");
        if (!saved.isEmpty()) {
            Path p = Path.of(saved);
            if (looksLikeGame(p)) {
                gameDir = p;
            } else if (Files.isRegularFile(p.resolve("mods").resolve(MOD_NAME).resolve(FILES[1]))) {
                strayModFolder = p.resolve("mods").resolve(MOD_NAME);
            }
        }
        if (gameDir == null) gameDir = detect();
    }

    // For tests: use this game folder.
    public ModInstaller(Path gameDir) { this.gameDir = gameDir; }

    public Path gameDir() { return gameDir; }


    // The player picked the game folder by hand. Picking a folder inside the game (like mods/) also works:
    // we walk up until we find the game. Returns false if it isn't the game folder.
    public boolean setGameDir(Path picked) {
        Path dir = findGameDir(picked);
        if (dir == null) return false;
        gameDir = dir;
        prefs.put("gameDir", dir.toString());
        return true;
    }

    // Where the mod goes (or went): <game>/mods/CoachlessLive, or null if the game folder isn't known
    public Path modFolder() { return gameDir == null ? null : modDir(); }

    // A copy of the mod left in a folder that isn't the game (from an earlier wrong pick), or null
    public Path strayModFolder() { return strayModFolder; }

    // True if our mod files are in the current game folder. */
    public boolean isInstalledHere() {
        return gameDir != null && Files.isRegularFile(modDir().resolve(FILES[1]));
    }

    // Removes our mod files (and the CoachlessLive folder if that leaves it empty) from the current game folder. 
    public void uninstall() throws IOException {
        if (gameDir == null) return;
        Path dir = modDir();
        for (String f : FILES) Files.deleteIfExists(dir.resolve(f));
        try (var left = Files.list(dir)) {
            if (left.findAny().isEmpty()) Files.delete(dir);
        } catch (NoSuchFileException ignored) {
            // folder was already gone
        }
    }

    public Status status() {
        String bundled = bundledVersion();
        if (bundled == null) return Status.NO_BUNDLED_FILES;
        if (gameDir == null) return Status.GAME_NOT_FOUND;
        Path installedJson = modDir().resolve(FILES[0]);
        if (!Files.isRegularFile(installedJson) || !Files.isRegularFile(modDir().resolve(FILES[1]))) {
            return Status.NOT_INSTALLED;
        }
        if (!bundled.equals(versionIn(readQuietly(installedJson)))) return Status.OUTDATED;
        // same version number but a rebuilt DLL (version not bumped): still counts as an update
        return sameDll(modDir().resolve(FILES[1])) ? Status.INSTALLED : Status.OUTDATED;
    }

    private static byte[] bundledDll;   // read once from resources

    // True if the installed DLL is byte-for-byte the one bundled in the app.
    private static boolean sameDll(Path installed) {
        try {
            if (bundledDll == null) {
                try (InputStream in = ModInstaller.class.getResourceAsStream("/mod/" + FILES[1])) {
                    if (in == null) return true;
                    bundledDll = in.readAllBytes();
                }
            }
            return java.util.Arrays.equals(bundledDll, Files.readAllBytes(installed));
        } catch (IOException e) {
            return true;
        }
    }

    //Copies the bundled mod into <game>/mods/CoachlessLive/ (replacing an older copy).
    public void install() throws IOException {
        if (gameDir == null) throw new IOException("Game folder not found");
        Path dir = modDir();
        Files.createDirectories(dir);
        for (String f : new String[] { FILES[1], FILES[0] }) {
            try (InputStream in = ModInstaller.class.getResourceAsStream("/mod/" + f)) {
                if (in == null) throw new IOException("This build doesn't include " + f);
                Files.copy(in, dir.resolve(f), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private Path modDir() { return gameDir.resolve("mods").resolve(MOD_NAME); }

    // finding the game

    // The game folder holds SlayTheSpire2.exe / .pck / .app or a data_sts2_... folder
    private static boolean looksLikeGame(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        try (var children = Files.list(dir)) {
            return children.map(c -> c.getFileName().toString().toLowerCase())
                    .anyMatch(n -> n.startsWith("slaythespire2") || n.startsWith("data_sts2") || n.equals("sts2.dll"));
        } catch (IOException e) {
            return false;
        }
    }

    // The picked folder, or the closest folder above it, that is the game folder (null if none)
    private static Path findGameDir(Path picked) {
        Path p = picked == null ? null : picked.toAbsolutePath();
        for (int i = 0; p != null && i < 5; i++, p = p.getParent()) {
            if (looksLikeGame(p)) return p;
        }
        return null;
    }

    // Looks in the usual Steam places, including extra library folders listed in libraryfolders.vdf.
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

    // versions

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
