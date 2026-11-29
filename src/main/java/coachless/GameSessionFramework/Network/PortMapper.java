package coachless.GameSessionFramework.Network;

import org.bitlet.weupnp.GatewayDevice;
import org.bitlet.weupnp.GatewayDiscover;
import org.bitlet.weupnp.PortMappingEntry;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import java.util.regex.Pattern;


public class PortMapper {

    public enum Status {
        MAPPED,       // the router forwarded the port
        NO_UPNP,      // no router answered (UPnP is off or unsupported)
        REFUSED,      // a router answered but refused to forward the port
        PORT_IN_USE,  // the router already forwards this port to a different device
        CGNAT,        // the provider shares one public address between customers, so forwarding can't work
        ERROR         // something else went wrong
    }

    // publicIp may be null (we couldn't work it out, or it would be misleading)
    public record Result(Status status, String publicIp, int port, String message) {
        public boolean ok() {
            return status == Status.MAPPED;
        }

        // "1.2.3.4:5555", or null if there is no usable public address
        public String publicAddress() {
            return publicIp == null ? null : publicIp + ":" + port;
        }
    }

    
    public interface Router {
        String localAddress();                                 // this computer's address on the router's network
        String externalIp() throws Exception;                  // the router's address on the internet side
        String forwardedTo(int port) throws Exception;         // who this TCP port is already forwarded to, or null
        boolean forward(int port, String toAddress, String description) throws Exception;
        void removeForward(int port) throws Exception;
    }

    public interface RouterFinder {
        Router find() throws Exception;                        // null when no router answers
    }

    private static final String DESCRIPTION = "STS Coachless";

    private final RouterFinder finder;
    private final Supplier<String> publicIpLookup;

    // These three are only touched while holding "this"
    private Router mappedRouter;
    private int mappedPort = -1;
    private boolean closed;
    private Thread shutdownHook;

    public PortMapper() {
        this(PortMapper::findWithWeupnp, PortMapper::lookupPublicIp);
    }

    public PortMapper(RouterFinder finder, Supplier<String> publicIpLookup) {
        this.finder = finder;
        this.publicIpLookup = publicIpLookup;
    }

    // Blocks while it searches for the router
    public Result open(int port) {
        Router router;
        try {
            router = finder.find();
        } catch (Exception e) {
            return withFallbackIp(Status.ERROR, port,
                    "Automatic port forwarding failed while looking for your router (" + describe(e) + "). "
                            + manualHelp(port));
        }
        if (router == null) {
            return withFallbackIp(Status.NO_UPNP, port,
                    "Couldn't find a router that supports automatic port forwarding (UPnP). It may be turned "
                            + "off in your router's settings, or this network doesn't allow it. " + manualHelp(port));
        }

        String local = router.localAddress();
        if (local == null || local.isBlank()) {
            return withFallbackIp(Status.ERROR, port,
                    "Found your router, but couldn't tell which of this computer's network addresses it uses. "
                            + manualHelp(port));
        }

        String external;
        try {
            external = router.externalIp();
        } catch (Exception e) {
            return withFallbackIp(Status.ERROR, port,
                    "Found your router, but it wouldn't tell us its public address (" + describe(e) + "). "
                            + manualHelp(port));
        }
        external = external == null ? "" : external.trim();

        // A router whose "public" address is itself a private/shared one sits behind the provider's own NAT.
        // Forwarding on this router can't help, so don't open anything.
        if (isPrivateOrShared(external)) {
            return new Result(Status.CGNAT, null, port,
                    "Your internet provider shares one public address between many customers (CGNAT; your "
                            + "router's address is " + external + "), so friends outside your network can't reach "
                            + "you directly, no matter what the router does. Use a tool like Tailscale or a "
                            + "tunnel service such as playit.gg, or ask your provider for a public IP address.");
        }

        try {
            String current = null;
            try {
                current = router.forwardedTo(port);
            } catch (Exception ignored) {
                // some routers can't answer this question; just try to add the forward
            }
            if (current != null && !current.isBlank() && !current.equals(local)) {
                return withFallbackIp(Status.PORT_IN_USE, port,
                        "Port " + port + " is already forwarded to another device on your network (" + current
                                + "). Choose a different port in the Host port box and try again.");
            }
            if (current == null || current.isBlank()) {
                if (!router.forward(port, local, DESCRIPTION)) {
                    return withFallbackIp(Status.REFUSED, port,
                            "Your router refused to open port " + port + ". " + manualHelp(port));
                }
            }
        } catch (Exception e) {
            return withFallbackIp(Status.ERROR, port,
                    "Your router didn't accept the port forwarding request (" + describe(e) + "). "
                            + manualHelp(port));
        }

        // Remember it so close() can undo it. If close() was already called while we were busy, undo it now.
        boolean cancelled;
        synchronized (this) {
            cancelled = closed;
            if (!cancelled) {
                mappedRouter = router;
                mappedPort = port;
                registerShutdownHook();
            }
        }
        if (cancelled) {
            try {
                router.removeForward(port);
            } catch (Exception ignored) {
            }
            return new Result(Status.ERROR, null, port, "Hosting stopped before the port was opened.");
        }

        String publicIp = isUsableIp(external) ? external : null;
        if (publicIp == null) {
            publicIp = publicIpLookup.get();   // router didn't know its own address; ask an outside service
        }
        String message = publicIp != null
                ? "Port " + port + " is open on your router. Friends anywhere can join with this address."
                : "Port " + port + " is open on your router, but we couldn't work out your public address. "
                        + "Look it up at checkip.amazonaws.com and share that with your friends.";
        return new Result(Status.MAPPED, publicIp, port, message);
    }

    // Removes the forwarding. Safe to call more than once, or without ever having called open().
    public void close() {
        Router router;
        int port;
        synchronized (this) {
            closed = true;
            router = mappedRouter;
            port = mappedPort;
            mappedRouter = null;
            mappedPort = -1;
            unregisterShutdownHook();
        }
        if (router != null && port > 0) {
            try {
                router.removeForward(port);
            } catch (Exception ignored) {
                // router gone or already removed it
            }
        }
    }

    // If the app is closed while hosting, still take the forwarding off the router
    private void registerShutdownHook() {
        if (shutdownHook != null) {
            return;
        }
        shutdownHook = new Thread(this::close, "port-mapper-shutdown");
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        } catch (IllegalStateException e) {
            shutdownHook = null;   // JVM is already shutting down
        }
    }

    private void unregisterShutdownHook() {
        Thread hook = shutdownHook;
        shutdownHook = null;
        if (hook == null || hook == Thread.currentThread()) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // already shutting down; the hook is running anyway
        }
    }

    // When forwarding didn't work, still look up the public address: someone who forwards the port by hand
    // needs it, and it makes the invite text correct.
    private Result withFallbackIp(Status status, int port, String message) {
        return new Result(status, publicIpLookup.get(), port, message);
    }

    private static String manualHelp(int port) {
        return "You can forward TCP port " + port + " to this computer in your router's settings by hand, or "
                + "both of you can use a tool like Tailscale.";
    }

    private static String describe(Exception e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m;
    }

    // ---------------------------------------------------------------- address helpers

    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");

    // Parses "a.b.c.d" into 4 numbers, or null if it isn't an IPv4 address
    private static int[] parseIpv4(String ip) {
        if (ip == null) {
            return null;
        }
        var m = IPV4.matcher(ip.trim());
        if (!m.matches()) {
            return null;
        }
        int[] parts = new int[4];
        for (int i = 0; i < 4; i++) {
            parts[i] = Integer.parseInt(m.group(i + 1));
            if (parts[i] > 255) {
                return null;
            }
        }
        return parts;
    }

    // Private (home network), shared (carrier-grade NAT), loopback and link-local ranges: none reachable from outside
    public static boolean isPrivateOrShared(String ip) {
        int[] p = parseIpv4(ip);
        if (p == null) {
            return false;
        }
        return p[0] == 10
                || (p[0] == 172 && p[1] >= 16 && p[1] <= 31)
                || (p[0] == 192 && p[1] == 168)
                || (p[0] == 100 && p[1] >= 64 && p[1] <= 127)   // 100.64.0.0/10 is reserved for CGNAT
                || (p[0] == 169 && p[1] == 254)
                || p[0] == 127;
    }

    // A real public address: valid IPv4, not 0.0.0.0, not a private/shared range
    private static boolean isUsableIp(String ip) {
        int[] p = parseIpv4(ip);
        return p != null && !(p[0] == 0) && !isPrivateOrShared(ip);
    }

    // Returns the text as an IPv4 address, or null if it isn't one (e.g. an error page came back)
    static String parseIp(String text) {
        int[] p = parseIpv4(text);
        return p == null ? null : text.trim();
    }

    // Asks an outside service for the address the internet sees. Sends one small request to Amazon.
    public static String lookupPublicIp() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://checkip.amazonaws.com").openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line = in.readLine();
                return line == null ? null : parseIp(line);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ---------------------------------------------------------------- the real router (weupnp)

    private static Router findWithWeupnp() throws Exception {
        GatewayDiscover discover = new GatewayDiscover();
        discover.setTimeout(3000);   // how long to wait for routers to answer
        discover.discover();
        GatewayDevice gateway = discover.getValidGateway();
        return gateway == null ? null : new WeupnpRouter(gateway);
    }

    private static final class WeupnpRouter implements Router {
        private final GatewayDevice gateway;

        WeupnpRouter(GatewayDevice gateway) {
            this.gateway = gateway;
        }

        @Override
        public String localAddress() {
            return gateway.getLocalAddress() == null ? null : gateway.getLocalAddress().getHostAddress();
        }

        @Override
        public String externalIp() throws Exception {
            return gateway.getExternalIPAddress();
        }

        @Override
        public String forwardedTo(int port) throws Exception {
            PortMappingEntry entry = new PortMappingEntry();
            return gateway.getSpecificPortMappingEntry(port, "TCP", entry) ? entry.getInternalClient() : null;
        }

        @Override
        public boolean forward(int port, String toAddress, String description) throws Exception {
            return gateway.addPortMapping(port, port, toAddress, "TCP", description);
        }

        @Override
        public void removeForward(int port) throws Exception {
            gateway.deletePortMapping(port, "TCP");
        }
    }
}
