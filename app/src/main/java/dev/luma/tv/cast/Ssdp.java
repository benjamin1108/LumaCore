package dev.luma.tv.cast;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** SSDP discovery (UPnP Device Architecture 1.0) for one renderer on one network interface. */
final class Ssdp implements Closeable {
    static final String GROUP = "239.255.255.250";
    static final int PORT = 1900;
    private static final int MAX_AGE = 1800;

    /** The interface and IPv4 address that phones on the home network can reach. */
    static final class Link {
        final NetworkInterface nif;
        final Inet4Address address;

        Link(NetworkInterface nif, Inet4Address address) {
            this.nif = nif;
            this.address = address;
        }
    }

    static Link pick() {
        Link best = null;
        int bestScore = -1;
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual() || !nif.supportsMulticast()) continue;
                String name = nif.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet")
                        || name.startsWith("dummy") || name.startsWith("p2p")) continue;
                for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    int score = (a.isSiteLocalAddress() ? 4 : 0)
                            + (name.startsWith("eth") ? 2 : name.startsWith("wlan") ? 1 : 0);
                    if (score > bestScore) {
                        bestScore = score;
                        best = new Link(nif, (Inet4Address) a);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return best;
    }

    private final Link link;
    private final String uuid, location;
    private final List<String> targets = new ArrayList<>();
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(1);
    private final Random random = new Random();
    private final MulticastSocket listen, notify;
    private final DatagramSocket unicast;
    private final InetSocketAddress group;
    private final Thread receiver;
    private volatile boolean closed;

    Ssdp(Link link, String uuid, String location) throws IOException {
        this.link = link;
        this.uuid = uuid;
        this.location = location;
        targets.add("upnp:rootdevice");
        targets.add("uuid:" + uuid);
        targets.add(UpnpRenderer.DEVICE);
        Collections.addAll(targets, UpnpRenderer.SERVICES);
        group = new InetSocketAddress(InetAddress.getByName(GROUP), PORT);

        MulticastSocket in = new MulticastSocket(null);
        in.setReuseAddress(true);
        in.bind(new InetSocketAddress(PORT));
        in.joinGroup(group, link.nif);
        listen = in;

        MulticastSocket out = new MulticastSocket(new InetSocketAddress(link.address, 0));
        out.setNetworkInterface(link.nif);
        out.setTimeToLive(4);
        out.setLoopbackMode(false);
        notify = out;

        unicast = new DatagramSocket(new InetSocketAddress(link.address, 0));

        receiver = new Thread(this::receive, "luma-ssdp");
        receiver.setDaemon(true);
        receiver.start();
        // Announce a few times at start (UDP is lossy), then refresh well before max-age expires.
        timers.schedule(() -> announce("ssdp:alive"), 100, TimeUnit.MILLISECONDS);
        timers.schedule(() -> announce("ssdp:alive"), 1500, TimeUnit.MILLISECONDS);
        timers.scheduleWithFixedDelay(() -> announce("ssdp:alive"), 30, 60, TimeUnit.SECONDS);
    }

    boolean isBoundTo(Link candidate) {
        return link.address.equals(candidate.address) && link.nif.equals(candidate.nif);
    }

    private String usn(String target) {
        return target.startsWith("uuid:") ? target : "uuid:" + uuid + "::" + target;
    }

    private void announce(String nts) {
        for (String target : targets) {
            StringBuilder s = new StringBuilder("NOTIFY * HTTP/1.1\r\n")
                    .append("HOST: ").append(GROUP).append(':').append(PORT).append("\r\n")
                    .append("NT: ").append(target).append("\r\n")
                    .append("NTS: ").append(nts).append("\r\n")
                    .append("USN: ").append(usn(target)).append("\r\n");
            if ("ssdp:alive".equals(nts)) {
                s.append("CACHE-CONTROL: max-age=").append(MAX_AGE).append("\r\n")
                        .append("LOCATION: ").append(location).append("\r\n")
                        .append("SERVER: ").append(UpnpRenderer.SERVER).append("\r\n");
            }
            s.append("\r\n");
            byte[] data = s.toString().getBytes(StandardCharsets.UTF_8);
            try {
                notify.send(new DatagramPacket(data, data.length, group));
            } catch (IOException ignored) {
            }
        }
    }

    private void receive() {
        byte[] buffer = new byte[4096];
        while (!closed) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                listen.receive(packet);
            } catch (IOException e) {
                if (closed) return;
                continue;
            }
            String message = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8);
            if (!message.regionMatches(true, 0, "M-SEARCH", 0, 8)) continue;
            if (!MiniHttp.localPeer(packet.getAddress())) continue;
            String st = null, man = null;
            int mx = 1;
            for (String line : message.split("\r?\n")) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().toUpperCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if ("ST".equals(key)) st = value;
                else if ("MAN".equals(key)) man = value;
                else if ("MX".equals(key)) {
                    try {
                        mx = Integer.parseInt(value);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (st == null || man == null || !man.contains("ssdp:discover")) continue;
            List<String> matches = new ArrayList<>();
            if ("ssdp:all".equals(st)) matches.addAll(targets);
            else {
                for (String target : targets) {
                    if (target.equalsIgnoreCase(st)) matches.add(target);
                    else if (target.startsWith("urn:") && st.startsWith("urn:")) {
                        // Accept a search for an older or equal version of our device/service type.
                        int a = target.lastIndexOf(':'), b = st.lastIndexOf(':');
                        if (a > 0 && b > 0 && target.substring(0, a).equalsIgnoreCase(st.substring(0, b))) {
                            try {
                                if (Integer.parseInt(st.substring(b + 1)) <= 1) matches.add(target);
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                }
            }
            if (matches.isEmpty()) continue;
            SocketAddress to = packet.getSocketAddress();
            int delay = random.nextInt(Math.max(1, Math.min(Math.max(mx, 1), 3)) * 300);
            try {
                timers.schedule(() -> respond(to, matches), delay, TimeUnit.MILLISECONDS);
            } catch (RuntimeException shutDown) {
                return;
            }
        }
    }

    private void respond(SocketAddress to, List<String> matches) {
        for (String target : matches) {
            String s = "HTTP/1.1 200 OK\r\n"
                    + "CACHE-CONTROL: max-age=" + MAX_AGE + "\r\n"
                    + "DATE: " + UpnpRenderer.date() + "\r\n"
                    + "EXT:\r\n"
                    + "LOCATION: " + location + "\r\n"
                    + "SERVER: " + UpnpRenderer.SERVER + "\r\n"
                    + "ST: " + target + "\r\n"
                    + "USN: " + usn(target) + "\r\n"
                    + "Content-Length: 0\r\n\r\n";
            byte[] data = s.getBytes(StandardCharsets.UTF_8);
            try {
                unicast.send(new DatagramPacket(data, data.length, to));
            } catch (IOException ignored) {
            }
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        timers.shutdownNow();
        announce("ssdp:byebye");
        try {
            listen.leaveGroup(group, link.nif);
        } catch (IOException ignored) {
        }
        listen.close();
        notify.close();
        unicast.close();
    }
}
