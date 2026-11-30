import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.function.Consumer;

/**
 * Watches coachless_live.json (written by the CoachlessLive mod) and calls the listener with the
 * file's JSON text every time it changes. Parse the text with Gson/Jackson in the listener.
 *
 * Usage:
 *   Path file = LiveCombatWatcher.defaultPath();
 *   LiveCombatWatcher w = new LiveCombatWatcher(file, json -> Platform.runLater(() -> ui.update(json)));
 *   w.start();
 *   ...
 *   w.stop();
 */
public class LiveCombatWatcher {
    private final Path file;
    private final Consumer<String> listener;
    private volatile boolean running;
    private Thread thread;
    private String lastJson;

    public LiveCombatWatcher(Path file, Consumer<String> listener) {
        this.file = file;
        this.listener = listener;
    }

    /** %APPDATA%\SlayTheSpire2\coachless_live.json - check the game log for the real path if this is wrong. */
    public static Path defaultPath() {
        return Paths.get(System.getenv("APPDATA"), "SlayTheSpire2", "coachless_live.json");
    }

    public void start() {
        running = true;
        thread = new Thread(this::run, "live-combat-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void run() {
        Path dir = file.getParent();
        readAndNotify(); // pick up whatever is already there
        while (running) {
            try (WatchService watcher = FileSystems.getDefault().newWatchService()) {
                Files.createDirectories(dir);
                dir.register(watcher, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
                while (running) {
                    WatchKey key = watcher.take();
                    boolean ours = false;
                    for (WatchEvent<?> event : key.pollEvents()) {
                        Object name = event.context();
                        if (name != null && name.toString().equals(file.getFileName().toString())) ours = true;
                    }
                    key.reset();
                    if (ours) readAndNotify();
                }
            } catch (InterruptedException e) {
                return;
            } catch (IOException e) {
                sleepQuietly(1000); // folder missing or temporarily unavailable; try again
            }
        }
    }

    private void readAndNotify() {
        // The mod swaps the file in atomically, but Windows can still briefly lock it; retry a few times.
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                if (!Files.exists(file)) return;
                String json = Files.readString(file, StandardCharsets.UTF_8);
                if (!json.equals(lastJson)) {
                    lastJson = json;
                    listener.accept(json);
                }
                return;
            } catch (IOException e) {
                sleepQuietly(20);
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** Quick manual test: java LiveCombatWatcher.java  (prints each update) */
    public static void main(String[] args) throws Exception {
        Path path = args.length > 0 ? Paths.get(args[0]) : defaultPath();
        System.out.println("Watching " + path);
        new LiveCombatWatcher(path, System.out::println).start();
        Thread.currentThread().join();
    }
}
