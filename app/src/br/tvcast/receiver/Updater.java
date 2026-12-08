package br.tvcast.receiver;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Atualização automática: ao abrir o app, consulta a última release no GitHub e, se for mais nova,
 * baixa o APK e abre a tela de instalação do Android (o usuário só confirma "Instalar").
 * Nunca interrompe um vídeo: se algo estiver tocando, espera parar.
 */
final class Updater {
    static final String REPO = "romulando/tvcast";
    static final String FILE = "TVCast-update.apk";
    private static final long MIN_INTERVAL = 30 * 60 * 1000L;

    private static volatile boolean checking;
    private static File pendingApk;
    private static String pendingTag;
    private static boolean askedPermission;

    private Updater() { }

    /** Chamado no onResume da tela principal. */
    static void onResume(Activity a) {
        if (pendingApk != null) { tryInstall(a); return; }
        SharedPreferences p = a.getSharedPreferences("tvcast", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (checking || now - p.getLong("update.lastCheck", 0) < MIN_INTERVAL) return;
        p.edit().putLong("update.lastCheck", now).apply();
        checking = true;
        final Context app = a.getApplicationContext();
        new Thread(() -> {
            try { check(app); } catch (Exception e) { Hub.LOG.d("update: " + e); } finally { checking = false; }
        }, "Updater").start();
    }

    /** Chamado quando o vídeo para (Hub.stop): instala o que ficou pendente. */
    static void onIdle() {
        if (pendingApk != null && Hub.activity != null) tryInstall(Hub.activity);
    }

    private static void check(Context ctx) throws Exception {
        String current = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        JSONObject rel = new JSONObject(get("https://api.github.com/repos/" + REPO + "/releases/latest"));
        String tag = rel.optString("tag_name", "");
        if (compare(tag, current) <= 0) { Hub.LOG.d("update: em dia (" + current + ")"); return; }

        String url = null;
        JSONArray assets = rel.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject as = assets.getJSONObject(i);
            if (as.optString("name").toLowerCase().endsWith(".apk")) { url = as.optString("browser_download_url"); break; }
        }
        if (url == null) return;

        osd("Baixando atualização " + tag + "…");
        File f = new File(dir(ctx), FILE);
        download(url, f);
        Hub.main.post(() -> {
            pendingApk = f;
            pendingTag = tag;
            if (Hub.activity != null) tryInstall(Hub.activity);
        });
    }

    private static void tryInstall(Activity a) {
        if (pendingApk == null || !pendingApk.exists()) { pendingApk = null; return; }
        if (Hub.current != null) return; // não interrompe o vídeo; tenta de novo quando parar
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            if (askedPermission) return;
            askedPermission = true;
            osd("Permita que o TV Cast instale atualizações e volte para o app");
            try {
                a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + a.getPackageName())));
            } catch (Exception ignored) { }
            return;
        }
        Uri uri = Build.VERSION.SDK_INT >= 24
                ? Uri.parse("content://" + UpdateProvider.AUTHORITY + "/" + FILE)
                : Uri.fromFile(pendingApk);
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uri, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            osd("Nova versão " + pendingTag + ": confirme \"Instalar\"");
            a.startActivity(i);
            pendingApk = null;
        } catch (Exception e) {
            Hub.LOG.d("update: instalador falhou: " + e);
        }
    }

    static File dir(Context ctx) {
        File d;
        if (Build.VERSION.SDK_INT >= 24 || ctx.getExternalCacheDir() == null) d = new File(ctx.getCacheDir(), "update");
        else d = new File(ctx.getExternalCacheDir(), "update");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static void osd(String text) {
        Hub.main.post(() -> { if (Hub.activity != null) Hub.activity.osd(text); });
    }

    /** "v1.10" > "v1.9"; ignora o "v" e compara número a número. */
    static int compare(String a, String b) {
        String[] x = a.replaceAll("^[vV]", "").split("\\."), y = b.replaceAll("^[vV]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? num(x[i]) : 0, yi = i < y.length ? num(y[i]) : 0;
            if (xi != yi) return xi < yi ? -1 : 1;
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*$", "")); } catch (Exception e) { return 0; }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(15000);
        con.setReadTimeout(30000);
        con.setInstanceFollowRedirects(true);
        con.setRequestProperty("User-Agent", "TVCast-Updater");
        con.setRequestProperty("Accept", "application/vnd.github+json, */*");
        return con;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection con = open(url);
        try {
            if (con.getResponseCode() != 200) throw new Exception("HTTP " + con.getResponseCode());
            try (InputStream is = con.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                return bos.toString("UTF-8");
            }
        } finally {
            con.disconnect();
        }
    }

    private static void download(String url, File dest) throws Exception {
        // o GitHub redireciona para outro host; seguimos manualmente por garantia
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection con = open(url);
            con.setInstanceFollowRedirects(false);
            try {
                int code = con.getResponseCode();
                if (code >= 300 && code < 400) { url = con.getHeaderField("Location"); continue; }
                if (code != 200) throw new Exception("download HTTP " + code);
                File tmp = new File(dest.getPath() + ".part");
                try (InputStream is = con.getInputStream(); OutputStream os = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                }
                if (dest.exists()) //noinspection ResultOfMethodCallIgnored
                    dest.delete();
                if (!tmp.renameTo(dest)) throw new Exception("rename falhou");
                //noinspection ResultOfMethodCallIgnored
                dest.setReadable(true, false);
                return;
            } finally {
                con.disconnect();
            }
        }
        throw new Exception("muitos redirecionamentos");
    }
}
