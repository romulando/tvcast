package br.tvcast.receiver;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Estado central do app. Tudo que muda estado roda na thread principal (via {@link #main});
 * o servidor HTTP só lê {@link #status}, que é uma string imutável.
 */
final class Hub {
    static final Handler main = new Handler(Looper.getMainLooper());
    static final String SCREEN_NAME = "TV Cast";

    static Context app;
    static CastServer server;
    static MainActivity activity;
    static Lounge lounge;
    static Dial dial;

    static Item current;
    static final ArrayList<Item> queue = new ArrayList<>();
    static JSONObject lastTv = new JSONObject();
    static String message = "";
    static volatile String status = "{}";

    /** Níveis do player do YouTube, do maior para o menor. */
    static final String[] QUALITIES = { "auto", "hd2160", "hd1440", "hd1080", "hd720", "large", "medium", "small" };
    private static final String PREFS = "tvcast";
    /** Preferência de qualidade (lida pelo script injetado no player, de qualquer thread). */
    static volatile String quality = "hd720";
    /** Modo leve: força H.264 (decodificado por hardware nas TV Box). Lido de qualquer thread. */
    static volatile boolean h264 = true;
    static int lastError;
    static JSONArray qualityLevels = new JSONArray();
    static String curQuality = "";

    // lista vinda do app do YouTube (botão Transmitir)
    static final ArrayList<String> castIds = new ArrayList<>();
    static int castIndex = -1;
    static String castList = "";
    static volatile String tvCode = "";
    static String castSender = "";

    static final Lounge.Log LOG = msg -> android.util.Log.d("TVCast", msg);

    private Hub() { }

    static synchronized void init(Context c) {
        if (app == null) {
            app = c.getApplicationContext();
            // chave nova: 720p passa a ser o padrão também para quem já usava a v1.2
            quality = prefs().getString("quality.v2", "hd720");
            h264 = prefs().getBoolean("h264", true);
        }
        if (server == null) {
            server = new CastServer();
            server.start();
        }
        if (lounge == null) {
            Store store = new Store() {
                @Override public String get(String k, String def) { return prefs().getString(k, def); }
                @Override public void put(String k, String v) { prefs().edit().putString(k, v).apply(); }
            };
            lounge = new Lounge(SCREEN_NAME, store, CONTROL, LOG);
            lounge.start();
            dial = new Dial(SCREEN_NAME, store, server.port, lounge, LOG);
            dial.start();
        }
    }

    private static SharedPreferences prefs() {
        return app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void startService(Context c) {
        Intent i = new Intent(c, CastService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Exception ignored) { }
    }

    static String baseUrl() {
        return "http://" + localIp() + ":" + (server == null ? CastServer.FIRST_PORT : server.port);
    }

    static String tvUrl() {
        return "http://127.0.0.1:" + server.port + "/tv";
    }

    static String localIp() {
        String ip = Dial.localIp();
        return ip != null ? ip : "IP-DA-TV-BOX";
    }

    // ---------- ações (thread principal) ----------

    static void playNow(Item it) {
        if (!it.fromCast) { castIds.clear(); castIndex = -1; castList = ""; }
        lastError = 0;
        current = it;
        message = "";
        lastTv = new JSONObject();
        qualityLevels = new JSONArray();
        curQuality = "";
        if (activity != null) activity.play(it);
        else MainActivity.pending = it;
        bringToFront();
        rebuild();
        reportCast();
    }

    static void enqueue(Item it) {
        if (current == null) playNow(it);
        else { queue.add(it); rebuild(); reportCast(); }
    }

    static void next() {
        if (current != null && current.fromCast && castIndex >= 0 && castIndex + 1 < castIds.size()) {
            castIndex++;
            playNow(castItem(castIds.get(castIndex), 0));
            return;
        }
        if (!queue.isEmpty()) playNow(queue.remove(0));
        else stop("");
    }

    static void previous() {
        if (current != null && current.fromCast && castIndex > 0) {
            castIndex--;
            playNow(castItem(castIds.get(castIndex), 0));
        } else {
            cmd("seekto", 0);
        }
    }

    static void stop(String msg) {
        current = null;
        lastTv = new JSONObject();
        message = msg == null ? "" : msg;
        MainActivity.pending = null;
        if (activity != null) activity.goIdle(message);
        rebuild();
        reportCast();
        Updater.onIdle();
    }

    static void cmd(String c, double n) {
        if (activity != null && current != null) activity.cmd(c, n);
    }

    static void playQueued(int i) {
        if (i >= 0 && i < queue.size()) playNow(queue.remove(i));
    }

    static void removeQueued(int i) {
        if (i >= 0 && i < queue.size()) queue.remove(i);
        rebuild();
    }

    static void clearQueue() {
        queue.clear();
        rebuild();
    }

    static void setQuality(String q) {
        for (String ok : QUALITIES) {
            if (ok.equals(q)) {
                quality = q;
                prefs().edit().putString("quality.v2", q).apply();
                break;
            }
        }
        rebuild();
    }

    /** Liga/desliga o Modo leve (H.264) e recarrega o player para valer na hora. */
    static void setH264(boolean on) {
        if (on == h264) return;
        h264 = on;
        prefs().edit().putBoolean("h264", on).apply();
        if (activity != null) {
            Item it = current;
            if (it != null) it.start = (int) lastTv.optDouble("time", it.start);
            activity.reloadPlayer(it);
        }
        rebuild();
    }

    /** Vem do script injetado no player: {levels:[...], current:"hd1080"}. */
    static void onQualities(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray lv = o.optJSONArray("levels");
            qualityLevels = lv != null ? lv : new JSONArray();
            curQuality = o.optString("current", "");
        } catch (JSONException ignored) { }
        rebuild();
    }

    private static AudioManager audio() {
        return (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
    }

    static void volume(String c) {
        AudioManager am = audio();
        if (am == null) return;
        int flags = AudioManager.FLAG_SHOW_UI;
        if ("volup".equals(c)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, flags);
        else if ("voldown".equals(c)) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, flags);
        else if ("mute".equals(c)) setMuted(am, !isMuted(am));
        if (lounge != null) lounge.reportVolume();
    }

    private static boolean isMuted(AudioManager am) {
        if (Build.VERSION.SDK_INT >= 23) return am.isStreamMute(AudioManager.STREAM_MUSIC);
        return am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0;
    }

    @SuppressWarnings("deprecation")
    private static void setMuted(AudioManager am, boolean mute) {
        if (Build.VERSION.SDK_INT >= 23) {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI);
        } else {
            am.setStreamMute(AudioManager.STREAM_MUSIC, mute);
        }
    }

    // ---------- eventos vindos da página da TV ----------

    static void onTvState(String json) {
        try { lastTv = new JSONObject(json); } catch (JSONException ignored) { }
        rebuild();
        reportCast();
    }

    static void onError(int code) {
        Item it = current;
        if (it == null) return;
        lastError = code;
        LOG.d("erro do player " + code + " no vídeo " + it.id);
        boolean blocked = code != 2 && code != 100; // 101/150/152/153 = embed bloqueado; 5 = player HTML5
        if (blocked && it.id != null && !it.triedFallback && activity != null) {
            it.triedFallback = true;
            message = (code == 101 || code == 150
                    ? "Este vídeo não permite o player incorporado"
                    : "O player incorporado falhou") + " (erro " + code + "); abrindo pelo site do YouTube…";
            activity.openFallback(it);
            rebuild();
            return;
        }
        String msg = code == 100 ? "Vídeo não encontrado ou privado."
                : code == 2 ? "Link inválido."
                : "Não foi possível reproduzir este vídeo (erro " + code + ").";
        boolean hasNext = !queue.isEmpty() || (it.fromCast && castIndex + 1 < castIds.size());
        if (hasNext) { next(); message = msg; rebuild(); }
        else stop(msg);
    }

    static void bringToFront() {
        if (activity != null && activity.visible) return;
        try {
            Intent i = new Intent(app, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            app.startActivity(i);
        } catch (Exception ignored) { }
    }

    // ---------- app do YouTube (Lounge) ----------

    private static Item castItem(String videoId, double start) {
        Item it = new Item();
        it.id = videoId;
        it.start = (int) start;
        it.fromCast = true;
        return it;
    }

    /** Estado atual -> app do YouTube (a classe Lounge decide se precisa enviar). */
    static void reportCast() {
        if (lounge == null) return;
        Lounge.Status s = new Lounge.Status();
        Item it = current;
        if (it != null) {
            String st = lastTv.optString("state", "loading");
            s.state = "playing".equals(st) ? Lounge.PLAYING
                    : "paused".equals(st) ? Lounge.PAUSED
                    : "ended".equals(st) ? Lounge.STOPPED
                    : Lounge.LOADING;
            String id = lastTv.optString("id", "");
            s.videoId = !id.isEmpty() ? id : (it.id != null ? it.id : "");
            s.time = lastTv.optDouble("time", 0);
            s.duration = lastTv.optDouble("dur", 0);
            if (it.fromCast) {
                s.listId = castList;
                s.index = Math.max(castIndex, 0);
            }
            s.hasPrev = it.fromCast && castIndex > 0;
            s.hasNext = (it.fromCast && castIndex + 1 < castIds.size()) || !queue.isEmpty();
        }
        lounge.report(s);
    }

    static final CastControl CONTROL = new CastControl() {
        @Override
        public void castPlay(String videoId, double start, String listId, List<String> ids, int index) {
            main.post(() -> {
                castIds.clear();
                castIds.addAll(ids);
                castList = listId == null ? "" : listId;
                castIndex = index >= 0 && index < ids.size() && ids.get(index).equals(videoId) ? index : ids.indexOf(videoId);
                if (current != null && current.fromCast && videoId.equals(current.id)) {
                    // mesmo vídeo (ex.: celular reconectou): só ajusta o tempo
                    if (start > 1) cmd("seekto", start);
                    rebuild();
                    reportCast();
                    return;
                }
                playNow(castItem(videoId, start));
            });
        }

        @Override
        public void castUpdatePlaylist(String listId, List<String> ids, int index) {
            main.post(() -> {
                castIds.clear();
                castIds.addAll(ids);
                castList = listId == null ? "" : listId;
                if (current != null && current.fromCast) {
                    int i = current.id != null ? ids.indexOf(current.id) : -1;
                    castIndex = i >= 0 ? i : index;
                }
                rebuild();
                reportCast();
            });
        }

        @Override public void castPause() { main.post(() -> cmd("pause", 0)); }

        @Override public void castResume() { main.post(() -> cmd("resume", 0)); }

        @Override public void castSeek(double sec) { main.post(() -> cmd("seekto", sec)); }

        @Override public void castStop() { main.post(() -> stop("")); }

        @Override public void castNext() { main.post(Hub::next); }

        @Override public void castPrevious() { main.post(Hub::previous); }

        @Override
        public void castSetVolume(int volume, boolean muted) {
            AudioManager am = audio();
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(volume / 100f * max), AudioManager.FLAG_SHOW_UI);
            if (muted != isMuted(am)) setMuted(am, muted);
        }

        @Override
        public int castGetVolume() {
            AudioManager am = audio();
            if (am == null) return 50;
            int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            return Math.round(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max);
        }

        @Override
        public boolean castIsMuted() {
            AudioManager am = audio();
            return am != null && isMuted(am);
        }

        @Override
        public void castSenderConnected(String name) {
            main.post(() -> {
                castSender = name;
                if (activity != null) activity.osd("📱 " + name + " conectado");
                rebuild();
            });
        }

        @Override
        public void castCodeChanged(String code) {
            tvCode = code;
            main.post(Hub::rebuild);
        }
    };

    static void rebuild() {
        try {
            JSONObject o = new JSONObject();
            JSONObject tv = lastTv;
            boolean active = current != null;
            o.put("active", active);
            o.put("state", active ? tv.optString("state", "loading") : "idle");
            o.put("time", tv.optDouble("time", 0));
            o.put("dur", tv.optDouble("dur", 0));
            String title = "", id = "";
            if (active) {
                title = tv.optString("title", "");
                if (title.isEmpty() && current.title != null) title = current.title;
                id = tv.optString("id", "");
                if (id.isEmpty() && current.id != null) id = current.id;
            }
            o.put("title", title);
            o.put("id", id);
            JSONArray q = new JSONArray();
            for (Item i : queue) q.put(i.toJson());
            o.put("queue", q);
            o.put("msg", message);
            o.put("fallback", activity != null && activity.fallback);
            o.put("quality", quality);
            o.put("qualities", active ? qualityLevels : new JSONArray());
            o.put("curQuality", active ? curQuality : "");
            o.put("tvCode", tvCode);
            o.put("castSender", castSender);
            o.put("fromCast", active && current.fromCast);
            o.put("h264", h264);
            o.put("lastError", active ? lastError : 0);
            status = o.toString();
        } catch (JSONException ignored) { }
    }
}
