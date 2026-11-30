package coachless.data;

import javax.swing.Timer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Watches coachless_live.json, the file the CoachlessLive game mod keeps up to date during a fight.
 * It always lives in the game's user-data folder, so the player never has to pick a folder.
 * Listeners run on the Swing thread.
 */
public final class CombatWatcher {
    /**
     * Mods of file version 2+ rewrite the file every ~2 s while the game runs. If it goes quiet for this
     * long, the game was closed, so the last fight is no longer shown.
     */
    private static final long STALE_MS = 10000;

    /** Where the mod writes: the game's user-data folder (Windows: %APPDATA%\SlayTheSpire2). */
    public static Path defaultFile() {
        String appData = System.getenv("APPDATA");
        if (appData != null) return Path.of(appData, "SlayTheSpire2", "coachless_live.json");
        String home = System.getProperty("user.home", "");
        if (System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            return Path.of(home, "Library", "Application Support", "SlayTheSpire2", "coachless_live.json");
        }
        return Path.of(home, ".local", "share", "SlayTheSpire2", "coachless_live.json");
    }

    private final Path file;
    private final List<Runnable> listeners = new ArrayList<>();
    private CombatState state;          // last good read
    private String lastText;
    private long lastModified = Long.MIN_VALUE;
    private boolean wasFresh;

    public CombatWatcher() { this(defaultFile()); }

    public CombatWatcher(Path file) {
        this.file = file;
        Timer timer = new Timer(500, e -> poll());
        timer.setCoalesce(true);
        timer.start();
        poll();
    }

    public Path file() { return file; }

    public void addListener(Runnable r) { listeners.add(r); }

    /** The current fight, or null when there is none (no file, not in combat, or the game has been closed). */
    public CombatState current() {
        return state != null && state.inCombat && !stale() ? state : null;
    }

    /** True if the file exists and (when the mod sends heartbeats) the game is still running with the mod. */
    public boolean modIsReporting() { return state != null && !stale(); }

    /** The latest snapshot while the reward screen is open (its rewards list is filled in), else null. */
    public CombatState rewardScreen() {
        return state != null && !state.rewards.isEmpty() && !stale() ? state : null;
    }

    private boolean stale() { return state.version >= 2 && !isFresh(); }

    private boolean isFresh() {
        try {
            return System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < STALE_MS;
        } catch (IOException e) {
            return false;
        }
    }

    private void poll() {
        boolean changed = false;
        try {
            long m = Files.getLastModifiedTime(file).toMillis();
            if (m != lastModified) {
                lastModified = m;
                try {
                    String text = Files.readString(file);
                    CombatState parsed = CombatState.parse(text);
                    // an "error" snapshot means the game was mid-transition: keep the last good state
                    if (parsed.error == null && !text.equals(lastText)) {
                        state = parsed;
                        lastText = text;
                        changed = true;
                    }
                } catch (Exception partialWrite) {
                    // the mod was mid-write: keep the last good state and try again next tick
                    lastModified = Long.MIN_VALUE;
                }
            }
        } catch (IOException noFile) {
            if (state != null) { state = null; lastText = null; changed = true; }
        }
        boolean fresh = state != null && !stale();
        if (fresh != wasFresh) { wasFresh = fresh; changed = true; }
        if (changed) for (Runnable r : new ArrayList<>(listeners)) r.run();
    }
}
