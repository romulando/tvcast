package br.tvcast.receiver;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Um vídeo (ou playlist) do YouTube enviado pelo celular. */
final class Item {
    private static final Pattern ID = Pattern.compile(
            "(?:[?&]v=|youtu\\.be/|/shorts/|/live/|/embed/|/v/)([A-Za-z0-9_-]{11})");
    private static final Pattern BARE_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final Pattern LIST = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)");
    private static final Pattern TIME = Pattern.compile("[?&#](?:t|start)=([0-9hms]+)");
    private static final Pattern HMS = Pattern.compile("(\\d+)([hms]?)");

    String id;      // pode ser null quando é só uma playlist
    String list;    // pode ser null
    String title;
    int start;
    boolean triedFallback;
    boolean fromCast; // veio do botão Transmitir do app do YouTube

    /** Aceita link do YouTube (youtu.be, watch, shorts, live, music...), texto com link dentro, ou só o ID. */
    static Item parse(String text) {
        if (text == null) return null;
        text = text.trim();
        if (text.isEmpty()) return null;

        Item it = new Item();
        Matcher m = ID.matcher(text);
        if (m.find()) it.id = m.group(1);
        else if (BARE_ID.matcher(text).matches()) it.id = text;

        Matcher l = LIST.matcher(text);
        if (l.find()) {
            String list = l.group(1);
            // "RD..." são mixes automáticos, que o player incorporado não toca bem
            if (!list.startsWith("RD") || it.id == null) it.list = list;
        }
        if (it.id != null) it.list = null; // com vídeo definido, toca o vídeo (a fila cuida do resto)
        if (it.id == null && it.list == null) return null;

        Matcher t = TIME.matcher(text);
        if (t.find()) it.start = parseTime(t.group(1));
        return it;
    }

    private static int parseTime(String s) {
        int total = 0;
        Matcher m = HMS.matcher(s);
        while (m.find()) {
            int n;
            try { n = Integer.parseInt(m.group(1)); } catch (NumberFormatException e) { return 0; }
            String u = m.group(2);
            if ("h".equals(u)) total += n * 3600;
            else if ("m".equals(u)) total += n * 60;
            else total += n;
        }
        return total;
    }

    String watchUrl() {
        return id != null
                ? "https://www.youtube.com/watch?v=" + id
                : "https://www.youtube.com/playlist?list=" + list;
    }

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id == null ? "" : id);
            o.put("list", list == null ? "" : list);
            o.put("title", title == null ? "" : title);
            o.put("start", start);
        } catch (JSONException ignored) { }
        return o;
    }
}
