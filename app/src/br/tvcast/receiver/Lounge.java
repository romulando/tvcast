package br.tvcast.receiver;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Receptor da "YouTube Lounge API": o canal que o app do YouTube usa para controlar Smart TVs.
 * Protocolo não oficial; implementação nossa, baseada no projeto aberto yt-cast-receiver (MIT).
 *
 * Java puro (sem android.*), para poder ser testado no PC.
 */
final class Lounge {
    interface Log { void d(String msg); }

    static final int IDLE = -1, PLAYING = 1, PAUSED = 2, LOADING = 3, STOPPED = 4;

    private static final String API = "https://www.youtube.com/api/lounge";
    private static final Pattern MSG_FALLBACK = Pattern.compile("\\[(\\d+),\\[\"(.+?)\"(?:,(.*?))?\\]\\]");
    private static final Random RND = new Random();

    private final String screenName;
    private final Store store;
    private final CastControl ctl;
    private final Log log;
    private final ExecutorService out = Executors.newSingleThreadExecutor();
    private final String cpn;

    private volatile boolean running;
    private String screenId, deviceId;
    private volatile String loungeToken;
    private long tokenRefreshAt;

    // estado do canal (protegido por "this")
    private String sid, gsid;
    private int rid, aid, ofs;

    private volatile String tvCode = "";
    private final Set<String> remotes = new HashSet<>();

    // último estado enviado ao YouTube
    private String sentVideo = "";
    private int sentState = Integer.MIN_VALUE;
    private double sentTime;
    private long sentAt;
    private Boolean sentPrev, sentNext;

    // estado atual do player (atualizado pelo Hub)
    private volatile Status status = new Status();

    static final class Status {
        String videoId = "", listId = "";
        int state = IDLE, index = 0;
        double time, duration;
        boolean hasPrev, hasNext;
    }

    Lounge(String screenName, Store store, CastControl ctl, Log log) {
        this.screenName = screenName;
        this.store = store;
        this.ctl = ctl;
        this.log = log;
        this.cpn = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    String tvCode() { return tvCode; }

    void start() {
        if (running) return;
        running = true;
        Thread main = new Thread(this::mainLoop, "Lounge");
        main.setDaemon(true);
        main.start();
        Thread code = new Thread(this::codeLoop, "LoungeCode");
        code.setDaemon(true);
        code.start();
    }

    void stop() { running = false; }

    // ------------------------------------------------------------------ sessão

    private void mainLoop() {
        int fails = 0;
        while (running) {
            try {
                ensureScreen();
                if (loungeToken == null || System.currentTimeMillis() > tokenRefreshAt) refreshToken();
                bind();
                fails = 0;
                while (running && System.currentTimeMillis() < tokenRefreshAt) poll();
            } catch (HttpError e) {
                log.d("lounge: HTTP " + e.code + " " + e.where);
                if (e.code == 400 || e.code == 401 || e.code == 403 || e.code == 404 || e.code == 410) loungeToken = null;
                sleep(backoff(++fails));
            } catch (Exception e) {
                log.d("lounge: " + e);
                sleep(backoff(++fails));
            }
            synchronized (this) { sid = null; gsid = null; }
        }
    }

    private static long backoff(int fails) {
        return fails <= 1 ? 2000 : fails == 2 ? 5000 : fails == 3 ? 15000 : 30000;
    }

    private void ensureScreen() throws IOException {
        if (deviceId == null) {
            deviceId = store.get("lounge.deviceId", null);
            if (deviceId == null) { deviceId = UUID.randomUUID().toString(); store.put("lounge.deviceId", deviceId); }
        }
        if (screenId == null) {
            screenId = store.get("lounge.screenId", null);
            if (screenId == null) {
                screenId = http("GET", API + "/pairing/generate_screen_id", null, 15000, "screen_id").trim();
                store.put("lounge.screenId", screenId);
                log.d("lounge: novo screenId");
            }
        }
    }

    private void refreshToken() throws IOException {
        String body = http("POST", API + "/pairing/get_lounge_token_batch", "screen_ids=" + enc(screenId), 15000, "token");
        try {
            JSONObject s = new JSONObject(body).getJSONArray("screens").getJSONObject(0);
            loungeToken = s.getString("loungeToken");
            long refresh = s.optLong("refreshIntervalInMillis", 0);
            if (refresh <= 0) refresh = 1123200000L;
            tokenRefreshAt = System.currentTimeMillis() + Math.min(refresh, 24L * 3600 * 1000);
            log.d("lounge: token ok");
        } catch (JSONException e) {
            throw new IOException("token: resposta inesperada");
        }
    }

    private Map<String, String> common() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("device", "LOUNGE_SCREEN");
        p.put("id", deviceId);
        p.put("obfuscatedGaiaId", "");
        p.put("name", screenName);
        p.put("app", "ytcr");
        p.put("theme", "cl");
        p.put("capabilities", "dsp,mic,dpa,ntb");
        p.put("cst", "m");
        p.put("mdxVersion", "2");
        p.put("loungeIdToken", loungeToken);
        p.put("VER", "8");
        p.put("v", "2");
        p.put("zx", zx());
        p.put("t", "1");
        return p;
    }

    private static String deviceInfo() {
        return "{\"year\":0,\"os\":\"Android\",\"osVersion\":\"\",\"chipset\":\"\",\"clientName\":\"TVHTML5\","
                + "\"dialAdditionalDataSupportLevel\":\"unsupported\",\"mdxDialServerType\":\"MDX_DIAL_SERVER_TYPE_UNKNOWN\","
                + "\"brand\":\"Generic\",\"model\":\"TV Cast\"}";
    }

    private void bind() throws IOException {
        Map<String, String> p;
        synchronized (this) {
            rid = 41000 + RND.nextInt(9000);
            aid = 3;
            ofs = 0;
            sid = null;
            gsid = null;
            p = common();
            p.put("deviceInfo", deviceInfo());
            p.put("RID", String.valueOf(rid++));
            p.put("CVER", "1");
        }
        String body = http("POST", API + "/bc/bind?" + query(p), "count=0", 20000, "bind");
        List<Object[]> msgs = parseChunks(body);
        for (Object[] m : msgs) handle(m);
        synchronized (this) {
            if (sid == null || gsid == null) throw new IOException("bind sem SID");
        }
        log.d("lounge: conectado ao YouTube (" + screenName + ")");
        sendNowPlaying();
    }

    /** Uma requisição long-poll; volta quando o servidor fecha a conexão. */
    private void poll() throws IOException {
        Map<String, String> p;
        synchronized (this) {
            if (sid == null) throw new IOException("sem sessão");
            p = common();
            p.put("RID", "rpc");
            p.put("SID", sid);
            p.put("CI", "0");
            p.put("AID", String.valueOf(aid));
            p.put("gsessionid", gsid);
            p.put("TYPE", "xmlhttp");
        }
        HttpURLConnection con = open("GET", API + "/bc/bind?" + query(p), 120000);
        try {
            int code = con.getResponseCode();
            if (code >= 300) throw new HttpError(code, "poll");
            try (Reader r = new BufferedReader(new InputStreamReader(con.getInputStream(), "UTF-8"))) {
                readChunks(r);
            }
        } finally {
            con.disconnect();
        }
    }

    // ------------------------------------------------------------------ leitura das mensagens

    /** Formato browser-channel: "<tamanho>\n<array JSON>" repetido. */
    private void readChunks(Reader r) throws IOException {
        StringBuilder len = new StringBuilder();
        int c;
        while (running && (c = r.read()) != -1) {
            if (c == '\n') {
                String s = len.toString().trim();
                len.setLength(0);
                if (s.isEmpty()) continue;
                int n;
                try { n = Integer.parseInt(s); } catch (NumberFormatException e) { continue; }
                char[] buf = new char[n];
                int got = 0;
                while (got < n) {
                    int k = r.read(buf, got, n - got);
                    if (k < 0) return;
                    got += k;
                }
                for (Object[] m : parseChunks(new String(buf))) handle(m);
            } else {
                len.append((char) c);
            }
        }
    }

    /** Converte um bloco em mensagens {aid, nome, args(JSONArray)}. Aceita com ou sem prefixo de tamanho. */
    private List<Object[]> parseChunks(String text) {
        List<Object[]> out = new ArrayList<>();
        String t = text.trim();
        // remove prefixos de tamanho, se houver ("123\n[[...]]")
        int i = 0;
        while (i < t.length()) {
            int nl = t.indexOf('\n', i);
            String head = nl < 0 ? "" : t.substring(i, nl).trim();
            if (nl > 0 && head.matches("\\d+")) {
                int n = Integer.parseInt(head);
                int end = Math.min(t.length(), nl + 1 + n);
                parseArray(t.substring(nl + 1, end), out);
                i = end;
                while (i < t.length() && Character.isWhitespace(t.charAt(i))) i++;
            } else {
                parseArray(t.substring(i), out);
                break;
            }
        }
        return out;
    }

    private void parseArray(String json, List<Object[]> out) {
        try {
            JSONArray arr = new JSONArray(json.trim());
            for (int i = 0; i < arr.length(); i++) {
                JSONArray e = arr.getJSONArray(i);
                out.add(new Object[]{ e.getInt(0), e.getJSONArray(1) });
            }
        } catch (JSONException ex) {
            Matcher m = MSG_FALLBACK.matcher(json.replace("\n", ""));
            while (m.find()) {
                try {
                    JSONArray a = new JSONArray("[\"" + m.group(2) + "\"" + (m.group(3) != null ? "," + m.group(3) : "") + "]");
                    out.add(new Object[]{ Integer.parseInt(m.group(1)), a });
                } catch (JSONException ignored) { }
            }
        }
    }

    private void handle(Object[] m) {
        int id = (Integer) m[0];
        JSONArray a = (JSONArray) m[1];
        synchronized (this) { if (id > aid) aid = id; }
        String name = a.optString(0, "");
        JSONObject p = a.optJSONObject(1);
        if (p == null) p = new JSONObject();
        switch (name) {
            case "c":
                synchronized (this) { sid = a.optString(1, null); }
                break;
            case "S":
                synchronized (this) { gsid = a.optString(1, null); }
                break;
            case "noop":
                break;
            case "loungeStatus":
                onLoungeStatus(p);
                break;
            case "remoteConnected":
                log.d("lounge: conectado " + p.optString("name"));
                senderConnected(p.optString("name", "Celular"));
                break;
            case "remoteDisconnected":
                log.d("lounge: desconectado " + p.optString("name"));
                break;
            case "getNowPlaying":
                sendNowPlaying();
                break;
            case "setPlaylist": {
                List<String> ids = splitIds(p.optString("videoIds", ""));
                String vid = p.optString("videoId", "");
                int idx = parseInt(p.optString("currentIndex", "0"), 0);
                if (vid.isEmpty() && idx >= 0 && idx < ids.size()) vid = ids.get(idx);
                double t = parseDouble(p.optString("currentTime", "0"));
                log.d("lounge: setPlaylist videoId=" + vid + " t=" + t + " (" + ids.size() + " na lista)");
                if (!vid.isEmpty()) ctl.castPlay(vid, t, p.optString("listId", ""), ids, Math.max(idx, 0));
                break;
            }
            case "updatePlaylist": {
                List<String> ids = splitIds(p.optString("videoIds", ""));
                log.d("lounge: updatePlaylist (" + ids.size() + " na lista)");
                ctl.castUpdatePlaylist(p.optString("listId", ""), ids, parseInt(p.optString("currentIndex", "-1"), -1));
                break;
            }
            case "play": log.d("lounge: play"); ctl.castResume(); break;
            case "pause": log.d("lounge: pause"); ctl.castPause(); break;
            case "seekTo": {
                double t = parseDouble(p.optString("newTime", "0"));
                log.d("lounge: seekTo " + t);
                ctl.castSeek(t);
                break;
            }
            case "stopVideo": log.d("lounge: stop"); ctl.castStop(); break;
            case "next": log.d("lounge: next"); ctl.castNext(); break;
            case "previous": log.d("lounge: previous"); ctl.castPrevious(); break;
            case "setVolume": {
                int vol = parseInt(p.optString("volume", "-1"), -1);
                boolean muted = "true".equals(p.optString("muted", "false"));
                log.d("lounge: setVolume " + vol + (muted ? " (mudo)" : ""));
                if (vol >= 0) ctl.castSetVolume(vol, muted);
                sendVolume();
                break;
            }
            case "getVolume":
                sendVolume();
                break;
            case "setAutoplayMode":
                send(msg("onAutoplayModeChanged", "autoplayMode", "UNSUPPORTED"));
                break;
            default:
                log.d("lounge: (ignorado) " + name);
        }
    }

    private String lastSender = "";
    private long lastSenderAt;

    /** O YouTube avisa a conexão duas vezes (loungeStatus + remoteConnected): avisa a TV só uma. */
    private void senderConnected(String name) {
        long now = System.currentTimeMillis();
        boolean dup = name.equals(lastSender) && now - lastSenderAt < 5000;
        lastSender = name;
        lastSenderAt = now;
        if (dup) return;
        ctl.castSenderConnected(name);
        sendFullState();
    }

    private void onLoungeStatus(JSONObject p) {
        try {
            JSONArray devices = new JSONArray(p.optString("devices", "[]"));
            Set<String> now = new HashSet<>();
            String newName = null;
            for (int i = 0; i < devices.length(); i++) {
                JSONObject d = devices.getJSONObject(i);
                if (!"REMOTE_CONTROL".equals(d.optString("type"))) continue;
                String id = d.optString("id");
                now.add(id);
                if (!remotes.contains(id)) newName = d.optString("name", "Celular");
            }
            remotes.clear();
            remotes.addAll(now);
            if (newName != null) {
                log.d("lounge: celular conectado: " + newName);
                senderConnected(newName);
            }
        } catch (JSONException ignored) { }
    }

    // ------------------------------------------------------------------ envio de estado

    /** Chamado pelo Hub a cada atualização do player (≈1x por segundo). Envia só o necessário. */
    void report(Status s) {
        status = s;
        boolean newVideo = !s.videoId.equals(sentVideo);
        long now = System.currentTimeMillis();
        double expected = sentTime + (sentState == PLAYING ? (now - sentAt) / 1000.0 : 0);
        boolean jumped = Math.abs(s.time - expected) > 3;
        boolean periodic = s.state == PLAYING && now - sentAt > 20000;
        if (newVideo) {
            sendNowPlaying();
        } else if (s.state != sentState || jumped || periodic) {
            sendStateChange();
        }
        if (sentPrev == null || sentPrev != s.hasPrev || sentNext != s.hasNext) {
            sentPrev = s.hasPrev;
            sentNext = s.hasNext;
            send(msg("onHasPreviousNextChanged", "hasPrevious", String.valueOf(s.hasPrev), "hasNext", String.valueOf(s.hasNext)));
        }
    }

    void reportVolume() { sendVolume(); }

    private void sendFullState() {
        Status s = status;
        send(msg("onHasPreviousNextChanged", "hasPrevious", String.valueOf(s.hasPrev), "hasNext", String.valueOf(s.hasNext)));
        sendNowPlaying();
        sendVolume();
    }

    private void markSent(Status s) {
        sentVideo = s.videoId;
        sentState = s.state;
        sentTime = s.time;
        sentAt = System.currentTimeMillis();
    }

    private void sendNowPlaying() {
        Status s = status;
        markSent(s);
        if (s.videoId.isEmpty()) { send(new Object[]{ "nowPlaying", new String[0] }); return; }
        List<String> kv = new ArrayList<>();
        add(kv, "videoId", s.videoId);
        add(kv, "currentTime", num(s.time));
        add(kv, "duration", num(s.duration));
        add(kv, "loadedTime", num(s.duration));
        add(kv, "seekableStartTime", "0");
        add(kv, "seekableEndTime", num(s.duration));
        add(kv, "state", String.valueOf(s.state));
        add(kv, "cpn", cpn);
        if (!s.listId.isEmpty()) {
            add(kv, "listId", s.listId);
            add(kv, "currentIndex", String.valueOf(s.index));
        }
        send(new Object[]{ "nowPlaying", kv.toArray(new String[0]) });
        sendStateChange();
    }

    private void sendStateChange() {
        Status s = status;
        markSent(s);
        send(msg("onStateChange",
                "state", String.valueOf(s.state),
                "currentTime", num(s.time),
                "duration", num(s.duration),
                "loadedTime", num(s.duration),
                "seekableStartTime", "0",
                "seekableEndTime", num(s.duration),
                "cpn", cpn));
    }

    private void sendVolume() {
        send(msg("onVolumeChanged", "volume", String.valueOf(ctl.castGetVolume()), "muted", String.valueOf(ctl.castIsMuted())));
    }

    private static Object[] msg(String name, String... kv) { return new Object[]{ name, kv }; }

    private static void add(List<String> kv, String k, String v) { kv.add(k); kv.add(v); }

    /** Envia uma mensagem na fila serial; descarta se não houver sessão. */
    private void send(final Object[] m) {
        out.execute(() -> {
            Map<String, String> p;
            String body;
            synchronized (Lounge.this) {
                if (sid == null || gsid == null || loungeToken == null) return;
                p = common();
                p.put("deviceInfo", deviceInfo());
                p.put("SID", sid);
                p.put("RID", String.valueOf(rid++));
                p.put("AID", String.valueOf(aid));
                p.put("gsessionid", gsid);
                String[] kv = (String[]) m[1];
                StringBuilder b = new StringBuilder("count=1&ofs=").append(ofs).append("&req0__sc=").append(enc((String) m[0]));
                for (int i = 0; i + 1 < kv.length; i += 2) b.append("&req0_").append(enc(kv[i])).append('=').append(enc(kv[i + 1]));
                body = b.toString();
                ofs += 1;
            }
            try {
                http("POST", API + "/bc/bind?" + query(p), body, 15000, (String) m[0]);
            } catch (IOException e) {
                log.d("lounge: falha ao enviar " + m[0] + ": " + e.getMessage());
            }
        });
    }

    // ------------------------------------------------------------------ pareamento

    /** "Inserir código de TV" no app do YouTube. Renova a cada 5 minutos. */
    private void codeLoop() {
        while (running) {
            long wait = 30000;
            try {
                if (loungeToken != null && screenId != null) {
                    String body = "access_type=permanent&app=ytcr&lounge_token=" + enc(loungeToken)
                            + "&screen_id=" + enc(screenId) + "&screen_name=" + enc(screenName) + "&device_id=" + enc(deviceId);
                    String code = http("POST", API + "/pairing/get_pairing_code?ctx=pair", body, 15000, "code").trim();
                    if (code.matches("\\d{6,}")) {
                        tvCode = code.replaceAll("(\\d{3})(?=\\d)", "$1 ");
                        ctl.castCodeChanged(tvCode);
                        log.d("lounge: código de TV " + tvCode);
                        wait = 300000;
                    }
                } else {
                    wait = 3000;
                }
            } catch (Exception e) {
                log.d("lounge: código de TV falhou: " + e.getMessage());
            }
            sleep(wait);
        }
    }

    /** Chamado pelo DIAL quando o app do YouTube escolhe esta TV na lista "Transmitir". */
    boolean registerPairingCode(String pairingCode) {
        for (int i = 0; i < 20 && (screenId == null || deviceId == null); i++) sleep(500);
        if (screenId == null) return false;
        String body = "access_type=permanent&app=ytcr&pairing_code=" + enc(pairingCode)
                + "&screen_id=" + enc(screenId) + "&screen_name=" + enc(screenName) + "&device_id=" + enc(deviceId);
        try {
            http("POST", API + "/pairing/register_pairing_code", body, 15000, "register");
            log.d("lounge: pareado via DIAL");
            return true;
        } catch (IOException e) {
            log.d("lounge: register_pairing_code falhou: " + e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------ HTTP

    static final class HttpError extends IOException {
        final int code;
        final String where;

        HttpError(int code, String where) {
            super("HTTP " + code + " em " + where);
            this.code = code;
            this.where = where;
        }
    }

    private static HttpURLConnection open(String method, String url, int readTimeout) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestMethod(method);
        con.setConnectTimeout(15000);
        con.setReadTimeout(readTimeout);
        con.setUseCaches(false);
        con.setRequestProperty("Origin", "https://www.youtube.com");
        return con;
    }

    private static String http(String method, String url, String form, int readTimeout, String where) throws IOException {
        HttpURLConnection con = open(method, url, readTimeout);
        try {
            if (form != null) {
                con.setDoOutput(true);
                con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] b = form.getBytes("UTF-8");
                con.setFixedLengthStreamingMode(b.length);
                try (OutputStream os = con.getOutputStream()) { os.write(b); }
            }
            int code = con.getResponseCode();
            if (code >= 300) throw new HttpError(code, where);
            try (InputStream is = con.getInputStream()) { return readAll(is); }
        } finally {
            con.disconnect();
        }
    }

    private static String readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    private static String query(Map<String, String> p) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : p.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(e.getKey())).append('=').append(enc(e.getValue() == null ? "" : e.getValue()));
        }
        return sb.toString();
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); } catch (Exception e) { return ""; }
    }

    private static String zx() {
        String chars = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append(chars.charAt(RND.nextInt(chars.length())));
        return sb.toString();
    }

    private static String num(double d) {
        return String.format(Locale.US, "%.3f", d);
    }

    private static List<String> splitIds(String s) {
        List<String> ids = new ArrayList<>();
        for (String x : s.split(",")) if (!x.trim().isEmpty()) ids.add(x.trim());
        return ids;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static double parseDouble(String s) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return 0; }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
