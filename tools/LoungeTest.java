package br.tvcast.receiver;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Teste no PC do receptor do botão "Transmitir" (Lounge + DIAL), sem TV Box.
 * Usa as MESMAS classes do app; o "player" aqui é falso e só imprime os comandos.
 *
 *   bash tools/run-test.sh
 *
 * No celular: YouTube -> Transmitir -> "TV Cast (PC)", ou Configurações -> Assistir na TV -> código.
 */
public class LoungeTest {
    static final SimpleDateFormat T = new SimpleDateFormat("HH:mm:ss");

    static void log(String m) { System.out.println(T.format(new Date()) + "  " + m); }

    // player falso
    static String videoId = "";
    static int state = Lounge.IDLE;
    static double time, duration = 300;
    static final List<String> ids = new ArrayList<>();
    static int index = -1;
    static String listId = "";
    static int volume = 50;
    static boolean muted;
    static Lounge lounge;

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        File storeFile = new File(args.length > 1 ? args[1] : "tvcast-test.properties");
        Properties props = new Properties();
        if (storeFile.exists()) try (InputStream is = new FileInputStream(storeFile)) { props.load(is); }

        Store store = new Store() {
            @Override public synchronized String get(String k, String def) { return props.getProperty(k, def); }
            @Override public synchronized void put(String k, String v) {
                props.setProperty(k, v);
                try (OutputStream os = new FileOutputStream(storeFile)) { props.store(os, "TV Cast teste"); } catch (Exception ignored) { }
            }
        };

        CastControl ctl = new CastControl() {
            @Override public synchronized void castPlay(String v, double start, String list, List<String> l, int i) {
                log(">>> TOCAR " + v + " a partir de " + (int) start + "s (lista com " + l.size() + ", índice " + i + ")");
                videoId = v; time = start; state = Lounge.PLAYING; ids.clear(); ids.addAll(l); index = i; listId = list;
            }
            @Override public synchronized void castUpdatePlaylist(String list, List<String> l, int i) {
                log(">>> fila atualizada: " + l.size() + " vídeos");
                ids.clear(); ids.addAll(l); listId = list; if (ids.indexOf(videoId) >= 0) index = ids.indexOf(videoId);
            }
            @Override public synchronized void castPause() { log(">>> PAUSAR"); if (state == Lounge.PLAYING) state = Lounge.PAUSED; }
            @Override public synchronized void castResume() { log(">>> CONTINUAR"); if (!videoId.isEmpty()) state = Lounge.PLAYING; }
            @Override public synchronized void castSeek(double s) { log(">>> PULAR para " + (int) s + "s"); time = s; }
            @Override public synchronized void castStop() { log(">>> PARAR"); videoId = ""; state = Lounge.IDLE; time = 0; }
            @Override public synchronized void castNext() { log(">>> PRÓXIMO"); go(index + 1); }
            @Override public synchronized void castPrevious() { log(">>> ANTERIOR"); go(index - 1); }
            @Override public synchronized void castSetVolume(int v, boolean m) { log(">>> VOLUME " + v + (m ? " (mudo)" : "")); volume = v; muted = m; }
            @Override public int castGetVolume() { return volume; }
            @Override public boolean castIsMuted() { return muted; }
            @Override public void castSenderConnected(String name) { log(">>> CELULAR CONECTADO: " + name); }
            @Override public void castCodeChanged(String code) { log("=== CÓDIGO DE TV: " + code + " ==="); }

            void go(int i) {
                if (i >= 0 && i < ids.size()) { index = i; videoId = ids.get(i); time = 0; state = Lounge.PLAYING; }
                else { videoId = ""; state = Lounge.IDLE; }
            }
        };

        lounge = new Lounge("TV Cast (PC)", store, ctl, LoungeTest::log);
        lounge.start();
        Dial dial = new Dial("TV Cast (PC)", store, port, lounge, LoungeTest::log);
        dial.start();

        HttpServer http = HttpServer.create(new InetSocketAddress(port), 0);
        http.createContext("/dial", ex -> serve(dial, ex));
        http.start();
        log("HTTP DIAL na porta " + port + " | IP " + Dial.localIp() + " | Ctrl+C para sair");

        // relógio do player falso: informa o estado ao YouTube a cada segundo
        while (true) {
            Thread.sleep(1000);
            Lounge.Status s = new Lounge.Status();
            synchronized (ctl) {
                if (state == Lounge.PLAYING) {
                    time += 1;
                    if (time >= duration) { log("(fim do vídeo)"); ctl.castNext(); }
                }
                s.videoId = videoId;
                s.state = videoId.isEmpty() ? Lounge.IDLE : state;
                s.time = time;
                s.duration = videoId.isEmpty() ? 0 : duration;
                s.listId = listId;
                s.index = Math.max(index, 0);
                s.hasPrev = index > 0;
                s.hasNext = index >= 0 && index + 1 < ids.size();
            }
            lounge.report(s);
        }
    }

    static void serve(Dial dial, HttpExchange ex) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = ex.getRequestBody()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            Dial.Response r = dial.handle(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                    bos.toString("UTF-8"), ex.getRequestHeaders().getFirst("Host"));
            for (Map.Entry<String, String> h : r.headers.entrySet()) ex.getResponseHeaders().set(h.getKey(), h.getValue());
            byte[] b = r.body.getBytes("UTF-8");
            if (r.code != 204) ex.getResponseHeaders().set("Content-Type", r.type + "; charset=utf-8");
            ex.sendResponseHeaders(r.code, r.code == 204 || b.length == 0 ? -1 : b.length);
            if (b.length > 0 && r.code != 204) try (OutputStream os = ex.getResponseBody()) { os.write(b); }
            ex.close();
        } catch (Exception e) {
            log("erro HTTP: " + e);
        }
    }
}
