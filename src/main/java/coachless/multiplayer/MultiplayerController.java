package coachless.multiplayer;

import coachless.GameSessionFramework.Network.HostServer;
import coachless.GameSessionFramework.Network.JoinClient;
import coachless.GameSessionFramework.Network.PortMapper;
import coachless.GameSessionFramework.Player;
import coachless.GameSessionFramework.session.GameCodeGenerator;
import coachless.GameSessionFramework.session.GameSession;

import javax.swing.SwingUtilities;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class MultiplayerController {

    public interface Listener {
        void onStatusChanged(String status);

        // Names 
        void onPlayersChanged(List<String> playerNames);

        // what you need to join
        void onHosting(String code, String address, int port);

        // the connection to the host was lost
        void onDisconnected(String reason);

        // Anything else
        void onMessageReceived(String message);

        // The host shared the current run (the host's save file text). Joined players only.
        void onRunReceived(String json);

        // Host only: the result of asking the router to open the port (may arrive a few seconds
        // after onHosting, because finding the router takes a moment). Optional to handle.
        default void onPortMapping(PortMapper.Result result) {
        }
    }

    private final Listener listener;
    private volatile HostServer hostServer;
    private volatile JoinClient joinClient;
    private volatile PortMapper portMapper;
    private final java.util.function.Supplier<PortMapper> mapperFactory;

    public MultiplayerController(Listener listener) {
        this(listener, PortMapper::new);
    }

    // The second argument lets tests supply a fake router instead of the real network
    public MultiplayerController(Listener listener, java.util.function.Supplier<PortMapper> mapperFactory) {
        this.listener = listener;
        this.mapperFactory = mapperFactory;
    }

    // Starts hosting
    public void hostGame(String playerName, int port) throws IOException {
        if (isInSession()) {
            throw new IllegalStateException("Already in a multiplayer session.");
        }

        String code = new GameCodeGenerator().generateCode();
        Player host = new Player(UUID.randomUUID().toString(), clean(playerName));
        GameSession session = new GameSession(code, host);

        HostServer server = new HostServer(session, port, new HostServer.Listener() {
            @Override
            public void onPlayersChanged(List<Player> players) {
                notifyPlayers(names(players));
            }

            @Override
            public void onEvent(String message) {
                notifyStatus(message);
            }
        });
        server.start(); // throws if the port is taken

        hostServer = server;
        notifyPlayers(names(session.getPlayers()));
        notifyHosting(code, findLocalAddress(), server.getPort());
        notifyStatus("Hosting - waiting for players");
        openPortInBackground(server, server.getPort());
    }

    // Finding the router takes up to a few seconds, so it runs on its own thread and the lobby is
    // usable straight away (friends on the same network can already join).
    private void openPortInBackground(HostServer server, int port) {
        PortMapper mapper = mapperFactory.get();
        portMapper = mapper;
        Thread t = new Thread(() -> {
            PortMapper.Result result = mapper.open(port);
            if (hostServer == server) {   // ignore the answer if hosting already stopped
                SwingUtilities.invokeLater(() -> listener.onPortMapping(result));
            }
        }, "port-mapper-open");
        t.setDaemon(true);
        t.start();
    }


    public void joinGame(String hostAddress, int port, String code, String playerName) throws IOException {
        if (isInSession()) {
            throw new IllegalStateException("Already in a multiplayer session.");
        }
        notifyStatus("Connecting to host...");
        joinClient = JoinClient.connect(hostAddress, port, code.trim(), clean(playerName),
                this::handleClientMessage, this::handleClientDisconnected);
        notifyStatus("Connected to session");
    }

    public void leaveSession() {
        HostServer server = hostServer;
        JoinClient client = joinClient;
        PortMapper mapper = portMapper;
        hostServer = null;
        joinClient = null;
        portMapper = null;
        if (server != null) {
            server.stop();
        }
        if (mapper != null) {
            // talks to the router, which can be slow, so keep it off the Swing thread
            Thread t = new Thread(mapper::close, "port-mapper-close");
            t.setDaemon(false);   // let the removal finish even if the app is closing
            t.start();
        }
        if (client != null) {
            client.close();
        }
        notifyPlayers(List.of());
        notifyStatus("Not connected");
    }

    public boolean isHosting() {
        return hostServer != null;
    }

    public boolean isConnected() {
        return joinClient != null;
    }

    public boolean isInSession() {
        return hostServer != null || joinClient != null;
    }

    // on JoinClient's listener thread
    private void handleClientMessage(String message) {
        if (message.startsWith("LOBBY ")) {
            notifyPlayers(Arrays.asList(message.substring(6).split(",")));
        } else if (message.startsWith("RUN ")) {
            handleRunMessage(message.substring(4));
        } else {
            notifyMessage(message);
        }
    }

    // when the connection dropped 
    private void handleClientDisconnected(String reason) {
        joinClient = null;
        notifyPlayers(List.of());
        notifyStatus("Disconnected: " + reason);
        SwingUtilities.invokeLater(() -> listener.onDisconnected(reason));
    }

    private static List<String> names(List<Player> players) {
        return players.stream().map(Player::name).toList();
    }

    // keep commas out of names
    private static String clean(String name) {
        return name.trim().replace(",", "");
    }

    private static String findLocalAddress() {
        // ask the OS which of this computer's addresses it would use
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(InetAddress.getByName("8.8.8.8"), 53);
            InetAddress addr = socket.getLocalAddress();
            if (addr instanceof Inet4Address && !addr.isAnyLocalAddress() && !addr.isLoopbackAddress()) {
                return addr.getHostAddress();
            }
        } catch (Exception ignored) {
            // no route to the internet (e.g. a LAN with no internet): use the scan below
        }
        // Fallback: first private IPv4 address on an adapter that is up
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        return "127.0.0.1";
    }

    // Host only: sends the run (the host's current_run_mp.save text) to every joined player.
    // Players who join later get the latest one automatically.
    public void shareRun(String runJson) {
        HostServer server = hostServer;
        if (server == null) {
            return;
        }
        try {
            server.publishState("RUN " + pack(runJson));
        } catch (IOException e) {
            notifyStatus("Could not share the run: " + e.getMessage());
        }
    }

    // Client side: unpack a RUN message and hand the JSON to the UI
    private void handleRunMessage(String packed) {
        try {
            String json = unpack(packed);
            SwingUtilities.invokeLater(() -> listener.onRunReceived(json));
        } catch (IOException | IllegalArgumentException e) {
            notifyStatus("Received a run update that could not be read");
        }
    }

    // gzip-compressed and Base64-encoded into a single line.
    private static String pack(String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(bytes)) {
            gz.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private static final int MAX_RUN_BYTES = 8 * 1024 * 1024; // refuse absurdly large updates

    private static String unpack(String packed) throws IOException {
        byte[] compressed = Base64.getDecoder().decode(packed.trim());
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            byte[] data = gz.readNBytes(MAX_RUN_BYTES + 1);
            if (data.length > MAX_RUN_BYTES) {
                throw new IOException("run data too large");
            }
            return new String(data, StandardCharsets.UTF_8);
        }
    }

    private void notifyStatus(String status) {
        SwingUtilities.invokeLater(() -> listener.onStatusChanged(status));
    }

    private void notifyPlayers(List<String> names) {
        List<String> snapshot = List.copyOf(names);
        SwingUtilities.invokeLater(() -> listener.onPlayersChanged(snapshot));
    }

    private void notifyHosting(String code, String address, int port) {
        SwingUtilities.invokeLater(() -> listener.onHosting(code, address, port));
    }

    private void notifyMessage(String message) {
        SwingUtilities.invokeLater(() -> listener.onMessageReceived(message));
    }
}
