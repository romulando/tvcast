package br.tvcast.receiver;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Servidor HTTP mínimo: serve a página do celular, a página da TV e a API de controle. */
final class CastServer extends Thread {
    static final int FIRST_PORT = 8080;

    private ServerSocket socket;
    int port = FIRST_PORT;
    private String phoneHtml, tvHtml;

    CastServer() {
        super("CastServer");
        setDaemon(true);
        for (int p = FIRST_PORT; p < FIRST_PORT + 10; p++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(p));
                socket = s;
                port = p;
                break;
            } catch (IOException ignored) { }
        }
    }

    @Override
    public void run() {
        if (socket == null) return;
        while (true) {
            try {
                final Socket c = socket.accept();
                new Thread(() -> handle(c), "CastClient").start();
            } catch (IOException e) {
                if (socket.isClosed()) return;
            }
        }
    }

    private void handle(Socket c) {
        try {
            c.setSoTimeout(10000);
            BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
            String line = in.readLine();
            if (line == null) { c.close(); return; }
            Map<String, String> headers = new HashMap<>();
            String h;
            while ((h = in.readLine()) != null && !h.isEmpty()) {
                int i = h.indexOf(':');
                if (i > 0) headers.put(h.substring(0, i).trim().toLowerCase(Locale.ROOT), h.substring(i + 1).trim());
            }

            String[] parts = line.split(" ");
            String method = parts[0];
            String target = parts.length > 1 ? parts[1] : "/";
            String path = target, query = "";
            int qi = target.indexOf('?');
            if (qi >= 0) { path = target.substring(0, qi); query = target.substring(qi + 1); }
            Map<String, String> q = parseQuery(query);

            OutputStream out = c.getOutputStream();
            if (path.startsWith("/dial")) {
                // DIAL: o app do YouTube procurando/abrindo a "TV" (corpo pequeno, form-urlencoded)
                int len = 0;
                try { len = Integer.parseInt(headers.containsKey("content-length") ? headers.get("content-length") : "0"); } catch (NumberFormatException ignored) { }
                if (len > 4096) { send(out, 413, "text/plain", "", null); out.flush(); return; }
                char[] body = new char[len];
                int got = 0;
                while (got < len) { int k = in.read(body, got, len - got); if (k < 0) break; got += k; }
                Dial.Response r = Hub.dial == null ? null
                        : Hub.dial.handle(method, path, new String(body, 0, got), headers.get("host"));
                if (r == null) send(out, 404, "text/plain", "404", null);
                else send(out, r.code, r.type, r.body, r.headers);
            } else {
                route(path, q, out);
            }
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try { c.close(); } catch (IOException ignored) { }
        }
    }

    private void route(String path, Map<String, String> q, OutputStream out) throws IOException {
        switch (path) {
            case "/":
            case "/index.html":
                if (phoneHtml == null) phoneHtml = asset("phone.html");
                send(out, 200, "text/html", phoneHtml);
                return;
            case "/tv":
                if (tvHtml == null) tvHtml = asset("tv.html");
                send(out, 200, "text/html", tvHtml.replace("{{URL}}", Hub.baseUrl()));
                return;
            case "/api/status":
                send(out, 200, "application/json", Hub.status);
                return;
            case "/api/play":
                apiPlay(q, out);
                return;
            case "/api/cmd":
                apiCmd(q, out);
                return;
            default:
                send(out, 404, "text/plain", "404");
        }
    }

    private void apiPlay(Map<String, String> q, OutputStream out) throws IOException {
        final Item it = Item.parse(q.get("u"));
        JSONObject r = new JSONObject();
        try {
            if (it == null) {
                r.put("ok", false);
                r.put("msg", "Não encontrei um link do YouTube nesse texto.");
            } else {
                it.title = fetchTitle(it);
                final boolean queue = "queue".equals(q.get("mode"));
                Hub.main.post(() -> { if (queue) Hub.enqueue(it); else Hub.playNow(it); });
                r.put("ok", true);
                r.put("item", it.toJson());
            }
        } catch (JSONException ignored) { }
        send(out, 200, "application/json", r.toString());
    }

    private void apiCmd(Map<String, String> q, OutputStream out) throws IOException {
        final String c = q.get("c") == null ? "" : q.get("c");
        double n = 0;
        try { if (q.get("n") != null) n = Double.parseDouble(q.get("n")); } catch (NumberFormatException ignored) { }
        final double num = n;
        switch (c) {
            case "volup": case "voldown": case "mute":
                Hub.volume(c); break;
            case "codec":
                final boolean on = !"auto".equals(q.get("q"));
                Hub.main.post(() -> Hub.setH264(on));
                break;
            case "quality":
                final String level = q.get("q") == null ? "" : q.get("q");
                Hub.main.post(() -> Hub.setQuality(level));
                break;
            case "next": Hub.main.post(Hub::next); break;
            case "stop": Hub.main.post(() -> Hub.stop("")); break;
            case "clear": Hub.main.post(Hub::clearQueue); break;
            case "remove": Hub.main.post(() -> Hub.removeQueued((int) num)); break;
            case "playq": Hub.main.post(() -> Hub.playQueued((int) num)); break;
            case "toggle": case "pause": case "resume": case "seek": case "seekto":
                Hub.main.post(() -> Hub.cmd(c, num)); break;
            default:
                send(out, 400, "application/json", "{\"ok\":false}");
                return;
        }
        send(out, 200, "application/json", "{\"ok\":true}");
    }

    /** Busca o título pelo oEmbed do YouTube (sem chave de API). */
    private static String fetchTitle(Item it) {
        HttpURLConnection con = null;
        try {
            URL u = new URL("https://www.youtube.com/oembed?format=json&url="
                    + URLEncoder.encode(it.watchUrl(), "UTF-8"));
            con = (HttpURLConnection) u.openConnection();
            con.setConnectTimeout(4000);
            con.setReadTimeout(4000);
            if (con.getResponseCode() != 200) return null;
            return new JSONObject(readAll(con.getInputStream())).optString("title", null);
        } catch (Exception e) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> m = new HashMap<>();
        if (query.isEmpty()) return m;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            try {
                if (i < 0) m.put(URLDecoder.decode(kv, "UTF-8"), "");
                else m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"),
                        URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Exception ignored) { }
        }
        return m;
    }

    private static String asset(String name) throws IOException {
        try (InputStream is = Hub.app.getAssets().open(name)) {
            return readAll(is);
        }
    }

    private static String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    private static void send(OutputStream out, int code, String type, String body) throws IOException {
        send(out, code, type, body, null);
    }

    private static void send(OutputStream out, int code, String type, String body, Map<String, String> extra) throws IOException {
        byte[] b = body.getBytes("UTF-8");
        String reason;
        switch (code) {
            case 200: reason = "OK"; break;
            case 201: reason = "Created"; break;
            case 204: reason = "No Content"; break;
            case 404: reason = "Not Found"; break;
            case 405: reason = "Method Not Allowed"; break;
            case 413: reason = "Payload Too Large"; break;
            default: reason = "Bad Request";
        }
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
        if (code != 204) head.append("Content-Type: ").append(type).append("; charset=utf-8\r\n");
        head.append("Content-Length: ").append(b.length).append("\r\n").append("Cache-Control: no-store\r\n");
        boolean cors = false;
        if (extra != null) {
            for (Map.Entry<String, String> e : extra.entrySet()) {
                head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                if (e.getKey().equalsIgnoreCase("Access-Control-Allow-Origin")) cors = true;
            }
        }
        if (!cors) head.append("Access-Control-Allow-Origin: *\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes("UTF-8"));
        out.write(b);
    }
}
