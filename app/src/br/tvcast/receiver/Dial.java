package br.tvcast.receiver;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * DIAL: faz a TV Box aparecer no botão "Transmitir" do app do YouTube na mesma rede.
 * - SSDP (UDP 239.255.255.250:1900) responde às buscas do app;
 * - {@link #handle} responde às requisições HTTP /dial/... (servidas pelo CastServer).
 * Java puro (sem android.*), para poder ser testado no PC.
 */
final class Dial {
    private static final String GROUP = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String[] TYPES = {
            "urn:dial-multiscreen-org:service:dial:1",
            "urn:dial-multiscreen-org:device:dial:1",
            "upnp:rootdevice",
    };

    static final class Response {
        int code = 200;
        String type = "text/plain";
        String body = "";
        final Map<String, String> headers = new LinkedHashMap<>();
    }

    private final String name;
    private final String uuid;
    private final int httpPort;
    private final Lounge lounge;
    private final Lounge.Log log;
    private volatile boolean running;

    Dial(String name, Store store, int httpPort, Lounge lounge, Lounge.Log log) {
        this.name = name;
        String id = store.get("dial.uuid", null);
        if (id == null) { id = UUID.randomUUID().toString(); store.put("dial.uuid", id); }
        this.uuid = id;
        this.httpPort = httpPort;
        this.lounge = lounge;
        this.log = log;
    }

    void start() {
        if (running) return;
        running = true;
        Thread t = new Thread(this::ssdpLoop, "SSDP");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ SSDP

    private void ssdpLoop() {
        while (running) {
            try (MulticastSocket sock = new MulticastSocket(null)) {
                sock.setReuseAddress(true);
                sock.bind(new InetSocketAddress(SSDP_PORT));
                InetAddress group = InetAddress.getByName(GROUP);
                int joined = 0;
                for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                    try {
                        if (!ni.isUp() || ni.isLoopback() || !ni.supportsMulticast() || !hasIpv4(ni)) continue;
                        sock.joinGroup(new InetSocketAddress(group, SSDP_PORT), ni);
                        joined++;
                    } catch (Exception ignored) { }
                }
                if (joined == 0) sock.joinGroup(group);
                log.d("dial: SSDP ativo em " + joined + " interface(s)");
                notifyAlive();
                long lastNotify = System.currentTimeMillis();
                sock.setSoTimeout(60000);

                byte[] buf = new byte[2048];
                while (running) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(p);
                        onPacket(new String(p.getData(), 0, p.getLength(), "UTF-8"), p.getAddress(), p.getPort());
                    } catch (java.net.SocketTimeoutException ignored) { }
                    if (System.currentTimeMillis() - lastNotify > 300000) { notifyAlive(); lastNotify = System.currentTimeMillis(); }
                }
            } catch (Exception e) {
                log.d("dial: SSDP falhou: " + e);
                try { Thread.sleep(10000); } catch (InterruptedException ignored) { }
            }
        }
    }

    private static boolean hasIpv4(NetworkInterface ni) {
        for (InetAddress a : Collections.list(ni.getInetAddresses())) if (a instanceof Inet4Address) return true;
        return false;
    }

    private void onPacket(String msg, InetAddress from, int port) {
        if (!msg.startsWith("M-SEARCH")) return;
        String st = header(msg, "ST");
        if (st == null) return;
        boolean match = st.equals("ssdp:all") || st.equals("uuid:" + uuid);
        for (String t : TYPES) if (t.equals(st)) match = true;
        if (!match) return;
        String ip = localIpFor(from);
        if (ip == null) return;
        if (st.contains("dial")) log.d("dial: busca do " + from.getHostAddress() + " (" + st + ")");
        try (DatagramSocket s = new DatagramSocket()) {
            String[] sts = st.equals("ssdp:all") ? TYPES : new String[]{ st };
            for (String t : sts) {
                String r = "HTTP/1.1 200 OK\r\n"
                        + "CACHE-CONTROL: max-age=1800\r\n"
                        + "EXT:\r\n"
                        + "LOCATION: http://" + ip + ":" + httpPort + "/dial/device-desc.xml\r\n"
                        + "SERVER: Linux/3.14 UPnP/1.1 TVCast/1.0\r\n"
                        + "ST: " + t + "\r\n"
                        + "USN: uuid:" + uuid + "::" + t + "\r\n"
                        + "BOOTID.UPNP.ORG: 7337\r\n"
                        + "CONFIGID.UPNP.ORG: 7337\r\n\r\n";
                byte[] b = r.getBytes("UTF-8");
                s.send(new DatagramPacket(b, b.length, from, port));
            }
        } catch (Exception e) {
            log.d("dial: resposta SSDP falhou: " + e);
        }
    }

    private void notifyAlive() {
        String ip = localIp();
        if (ip == null) return;
        try (DatagramSocket s = new DatagramSocket()) {
            InetAddress group = InetAddress.getByName(GROUP);
            for (String t : TYPES) {
                String r = "NOTIFY * HTTP/1.1\r\n"
                        + "HOST: " + GROUP + ":" + SSDP_PORT + "\r\n"
                        + "CACHE-CONTROL: max-age=1800\r\n"
                        + "LOCATION: http://" + ip + ":" + httpPort + "/dial/device-desc.xml\r\n"
                        + "NT: " + t + "\r\n"
                        + "NTS: ssdp:alive\r\n"
                        + "SERVER: Linux/3.14 UPnP/1.1 TVCast/1.0\r\n"
                        + "USN: uuid:" + uuid + "::" + t + "\r\n"
                        + "BOOTID.UPNP.ORG: 7337\r\n"
                        + "CONFIGID.UPNP.ORG: 7337\r\n\r\n";
                byte[] b = r.getBytes("UTF-8");
                s.send(new DatagramPacket(b, b.length, group, SSDP_PORT));
            }
        } catch (Exception ignored) { }
    }

    private static String header(String msg, String name) {
        for (String line : msg.split("\r?\n")) {
            int i = line.indexOf(':');
            if (i > 0 && line.substring(0, i).trim().equalsIgnoreCase(name)) return line.substring(i + 1).trim();
        }
        return null;
    }

    /** IP local na mesma sub-rede de quem perguntou (importa quando há várias placas de rede). */
    static String localIpFor(InetAddress remote) {
        String any = null;
        try {
            byte[] r = remote.getAddress();
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress a = ia.getAddress();
                    if (!(a instanceof Inet4Address)) continue;
                    if (any == null && a.isSiteLocalAddress()) any = a.getHostAddress();
                    if (r.length == 4 && sameSubnet(a.getAddress(), r, ia.getNetworkPrefixLength())) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return any;
    }

    private static boolean sameSubnet(byte[] a, byte[] b, int prefix) {
        if (prefix <= 0 || prefix > 32) return false;
        int ia = ((a[0] & 255) << 24) | ((a[1] & 255) << 16) | ((a[2] & 255) << 8) | (a[3] & 255);
        int ib = ((b[0] & 255) << 24) | ((b[1] & 255) << 16) | ((b[2] & 255) << 8) | (b[3] & 255);
        int mask = prefix == 32 ? -1 : ~((1 << (32 - prefix)) - 1);
        return (ia & mask) == (ib & mask);
    }

    // ------------------------------------------------------------------ HTTP /dial/...

    /** @param host valor do header Host da requisição (ex.: 192.168.0.15:8080) */
    Response handle(String method, String path, String body, String host) {
        Response r = new Response();
        r.headers.put("Access-Control-Allow-Origin", "*");
        if (host == null || host.isEmpty()) host = localIp() + ":" + httpPort;
        String base = "http://" + host + "/dial";
        log.d("dial: " + method + " " + path);

        if (path.equals("/dial/device-desc.xml")) {
            r.type = "text/xml";
            r.headers.put("Application-URL", base + "/apps/");
            r.body = "<?xml version=\"1.0\"?>\n"
                    + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">\n"
                    + "  <specVersion><major>1</major><minor>0</minor></specVersion>\n"
                    + "  <URLBase>" + base + "</URLBase>\n"
                    + "  <device>\n"
                    + "    <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>\n"
                    + "    <friendlyName>" + xml(name) + "</friendlyName>\n"
                    + "    <manufacturer>Generic</manufacturer>\n"
                    + "    <modelName>TV Cast</modelName>\n"
                    + "    <UDN>uuid:" + uuid + "</UDN>\n"
                    + "    <serviceList><service>\n"
                    + "      <serviceType>urn:dial-multiscreen-org:service:dial:1</serviceType>\n"
                    + "      <serviceId>urn:dial-multiscreen-org:serviceId:dial</serviceId>\n"
                    + "      <controlURL>/dial/notfound</controlURL>\n"
                    + "      <eventSubURL>/dial/notfound</eventSubURL>\n"
                    + "      <SCPDURL>/dial/notfound</SCPDURL>\n"
                    + "    </service></serviceList>\n"
                    + "  </device>\n"
                    + "</root>\n";
            return r;
        }

        String app = path.startsWith("/dial/apps/") ? path.substring("/dial/apps/".length()) : null;
        if (path.equals("/dial/apps") || path.equals("/dial/apps/")) { r.code = 204; return r; }
        if (app == null) { r.code = 404; return r; }

        if (app.equals("YouTube") || app.equals("YouTube/")) {
            if ("GET".equals(method)) {
                r.type = "text/xml";
                r.body = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<service xmlns=\"urn:dial-multiscreen-org:schemas:dial\" dialVer=\"1.7\">\n"
                        + "  <name>YouTube</name>\n"
                        + "  <options allowStop=\"false\"/>\n"
                        + "  <state>running</state>\n"
                        + "  <link rel=\"run\" href=\"run\"/>\n"
                        + "</service>\n";
                return r;
            }
            if ("POST".equals(method)) {
                String code = formValue(body, "pairingCode");
                if (code != null && !code.isEmpty()) lounge.registerPairingCode(code);
                r.code = 201;
                r.headers.put("LOCATION", base + "/apps/YouTube/run");
                return r;
            }
            r.code = 405;
            return r;
        }
        if (app.startsWith("YouTube/")) { r.code = "DELETE".equals(method) ? 405 : 404; return r; }
        r.code = 404;
        return r;
    }

    private static String formValue(String body, String key) {
        if (body == null) return null;
        for (String kv : body.split("&")) {
            int i = kv.indexOf('=');
            if (i < 0) continue;
            try {
                if (URLDecoder.decode(kv.substring(0, i), "UTF-8").equals(key)) return URLDecoder.decode(kv.substring(i + 1), "UTF-8");
            } catch (Exception ignored) { }
        }
        return null;
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Primeiro IPv4 da rede local (Wi-Fi/cabo). */
    static String localIp() {
        String fallback = null;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    if (a.isSiteLocalAddress()) return a.getHostAddress();
                    if (fallback == null) fallback = a.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return fallback;
    }
}
