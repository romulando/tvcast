package br.tvcast.receiver;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Tela cheia da TV: um WebView que carrega a página /tv do servidor local e toca o player do YouTube. */
public class MainActivity extends Activity {
    static Item pending;

    WebView web;
    boolean ready, fallback, visible;

    /**
     * Modo alternativo (m.youtube.com, para vídeos que bloqueiam o player incorporado):
     * põe o vídeo em tela cheia por cima da página, dá play sozinho e informa o estado ao app.
     * O controle remoto age direto no <video> (ver cmd()).
     */
    private static final String FALLBACK_JS =
            "(function(){if(window.__tvc)return;window.__tvc=1;"
            + "function css(){if(document.getElementById('__tvcss'))return;var st=document.createElement('style');st.id='__tvcss';"
            + "st.textContent='html,body{overflow:hidden!important;background:#000!important}"
            + ".tvc-full{position:fixed!important;top:0!important;left:0!important;width:100vw!important;height:100vh!important;"
            + "max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;transform:none!important;"
            + "z-index:2147483646!important;background:#000!important}"
            + "video.tvc-full{object-fit:contain!important;z-index:2147483647!important}"
            + "ytm-mobile-topbar-renderer,ytm-pivot-bar-renderer,.mobile-topbar-header,ytm-companion-slot,.ytp-unmute{display:none!important}';"
            + "(document.head||document.documentElement).appendChild(st);}"
            + "function full(v){var p=v.parentElement;while(p&&p!==document.body&&p!==document.documentElement){"
            + "p.style.transform='none';p=p.parentElement;}v.classList.add('tvc-full');"
            + "var pl=document.querySelector('#movie_player,.html5-video-player');if(pl)pl.classList.add('tvc-full');}"
            + "var started=false,endSent=false,clicks=0;"
            + "setInterval(function(){if(!window.Android)return;css();var v=document.querySelector('video');"
            + "if(!v){var b=document.querySelector('.ytp-large-play-button,.ytm-autonav-play-button,button.ytp-play-button');"
            + "if(b&&clicks++<5)b.click();return;}"
            + "full(v);var ad=!!document.querySelector('.ad-showing,.ad-interrupting');"
            + "if(!started){if(v.paused){try{var pr=v.play();if(pr&&pr.catch)pr.catch(function(){});}catch(e){}}if(!v.paused)started=true;}"
            + "var m=location.href.match(/[?&]v=([A-Za-z0-9_-]{11})/);"
            + "Android.onState(JSON.stringify({state:ad?'buffering':(v.paused?'paused':'playing'),time:ad?0:v.currentTime,dur:ad?0:(v.duration||0),"
            + "title:document.title.replace(/ - YouTube$/,''),id:m?m[1]:''}));"
            + "if(v.ended&&!ad&&!endSent){endSent=true;Android.onEnded();}},1000);})();";

    /**
     * "Modo leve": faz o YouTube achar que o aparelho não toca VP8/VP9/AV1, então ele entrega H.264,
     * que essas TV Box decodificam no chip de vídeo (hardware). Precisa rodar antes do player.
     */
    static final String H264_JS =
            "(function(){if(window.__tvh)return;window.__tvh=1;var bad=/vp0?8|vp0?9|av01/i;"
            + "try{var M=window.MediaSource;if(M&&M.isTypeSupported){var o=M.isTypeSupported;"
            + "M.isTypeSupported=function(t){return bad.test(t)?false:o.call(M,t);};}}catch(e){}"
            + "try{var P=HTMLMediaElement.prototype,c=P.canPlayType;"
            + "P.canPlayType=function(t){return bad.test(t)?'':c.call(this,t);};}catch(e){}"
            + "try{var mc=navigator.mediaCapabilities;if(mc&&mc.decodingInfo){var d=mc.decodingInfo.bind(mc);"
            + "mc.decodingInfo=function(cfg){var ct=(cfg&&cfg.video&&cfg.video.contentType)||'';"
            + "if(bad.test(ct))return Promise.resolve({supported:false,smooth:false,powerEfficient:false});return d(cfg);};}}catch(e){}"
            + "})();";

    /**
     * Roda DENTRO do player do YouTube (iframe do embed, ou página m.youtube.com no modo alternativo).
     * Usa a API interna do #movie_player para ler as qualidades disponíveis e aplicar a escolhida no
     * celular (Android.getQuality): a maior disponível que não passe da preferência.
     */
    static final String QUALITY_JS =
            "(function(){if(window.__tvq)return;window.__tvq=1;"
            + "var ORDER=['hd2160','hd1440','hd1080','hd720','large','medium','small','tiny'];"
            + "var lastWant='',lastVid='',lastApply=0;"
            + "function pick(lv,want){var wi=ORDER.indexOf(want);if(wi<0)wi=0;"
            + "for(var i=wi;i<ORDER.length;i++){if(lv.indexOf(ORDER[i])>=0)return ORDER[i];}"
            + "for(var j=ORDER.length-1;j>=0;j--){if(lv.indexOf(ORDER[j])>=0)return ORDER[j];}return '';}"
            + "setInterval(function(){var p=document.getElementById('movie_player'),A=window.Android;"
            + "if(!p||!A||!p.getAvailableQualityLevels)return;"
            + "try{var lv=p.getAvailableQualityLevels()||[];var cur=p.getPlaybackQuality?p.getPlaybackQuality():'';"
            + "var d=p.getVideoData?p.getVideoData():null;var vid=(d&&d.video_id)||'';"
            + "A.onQualities(JSON.stringify({levels:lv,current:cur}));if(!lv.length)return;"
            + "var want=A.getQuality(),now=Date.now();var target=want==='auto'?'auto':pick(lv,want);if(!target)return;"
            + "var changed=want!==lastWant||vid!==lastVid;"
            + "if(changed||(want!=='auto'&&cur!==target&&now-lastApply>10000)){lastWant=want;lastVid=vid;lastApply=now;"
            + "if(p.setPlaybackQualityRange)p.setPlaybackQualityRange(target,target);"
            + "if(want!=='auto'&&p.setPlaybackQuality)p.setPlaybackQuality(target);}"
            + "}catch(e){}},1500);})();";

    private static final Pattern EMBED = Pattern.compile("^https://www\\.youtube(-nocookie)?\\.com/embed/");
    private static final Pattern WATCH = Pattern.compile("^https://(m|www)\\.youtube\\.com/watch");
    private String userAgent;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Hub.init(this);
        Hub.startService(this);

        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        if (Build.VERSION.SDK_INT >= 21) s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        userAgent = s.getUserAgentString();
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                // links abertos de dentro do player continuam no próprio WebView
                return !(url.startsWith("http://") || url.startsWith("https://"));
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (fallback && url != null && url.contains("youtube.com/watch")) {
                    // reforço: se a injeção no HTML não pegou, injeta depois de carregar
                    v.evaluateJavascript(FALLBACK_JS + QUALITY_JS, null);
                    v.requestFocus();
                }
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                if (!"GET".equalsIgnoreCase(req.getMethod())) return null;
                String url = req.getUrl().toString();
                String h264 = Hub.h264 ? H264_JS : "";
                if (EMBED.matcher(url).find()) {
                    return fetchAndInject(url, req.getRequestHeaders(), h264 + QUALITY_JS);
                }
                if (fallback && req.isForMainFrame() && WATCH.matcher(url).find()) {
                    return fetchAndInject(url, req.getRequestHeaders(), h264 + QUALITY_JS + FALLBACK_JS);
                }
                return null;
            }
        });
        setContentView(web);
        Hub.activity = this;
        loadTv();
    }

    private void loadTv() {
        ready = false;
        fallback = false;
        web.loadUrl(Hub.tvUrl());
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        hideSystemUi();
        Updater.onResume(this);
        if (ready && !fallback && pending != null) {
            Item p = pending;
            pending = null;
            play(p);
        }
    }

    @Override
    protected void onPause() {
        visible = false;
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
    }

    @Override
    protected void onDestroy() {
        if (Hub.activity == this) {
            Hub.activity = null;
            Hub.current = null;
            Hub.rebuild();
        }
        web.destroy();
        super.onDestroy();
    }

    private void hideSystemUi() {
        web.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    // ---------- chamadas do Hub ----------

    void play(Item it) {
        if (!ready || fallback) {
            pending = it;
            if (fallback) loadTv();
            return;
        }
        js("tvPlay(" + q(it.id) + "," + q(it.list) + "," + it.start + "," + q(it.title) + ")");
    }

    void goIdle(String msg) {
        if (fallback) { pending = null; loadTv(); return; }
        js("tvIdle(" + q(msg) + ")");
    }

    void cmd(String c, double n) {
        js("(function(c,n){if(window.tvCmd){tvCmd(c,n);return;}var v=document.querySelector('video');if(!v)return;"
                + "var P=function(){try{var r=v.play();if(r&&r.catch)r.catch(function(){});}catch(e){}};if(c=='toggle'){if(v.paused)P();else v.pause();}else if(c=='pause'){v.pause();}"
                + "else if(c=='resume'){P();}else if(c=='seek'){v.currentTime=Math.max(0,v.currentTime+n);}"
                + "else if(c=='seekto'){v.currentTime=n;}})(" + q(c) + "," + n + ")");
    }

    /** Mensagem rápida na tela (só na página da TV; no modo alternativo é ignorada). */
    void osd(String text) {
        js("window.tvOsd&&tvOsd(" + q(text) + ")");
    }

    void openFallback(Item it) {
        fallback = true;
        ready = false;
        String url = "https://m.youtube.com/watch?v=" + it.id + (it.start > 0 ? "&t=" + it.start + "s" : "");
        Hub.LOG.d("modo alternativo: " + url);
        web.loadUrl(url);
        web.requestFocus();
    }

    /** Recarrega a tela e o player (ex.: trocou o Modo leve), continuando do mesmo ponto. */
    void reloadPlayer(Item it) {
        pending = it;
        loadTv();
    }

    /**
     * Baixa um HTML do YouTube (player incorporado ou página do modo alternativo) e injeta scripts
     * no início do <head>, antes dos scripts do YouTube. Qualquer falha devolve null, e o WebView
     * carrega a página normalmente (só sem os ajustes). Roda numa thread de rede do WebView.
     */
    private WebResourceResponse fetchAndInject(String url, Map<String, String> reqHeaders, String scripts) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(8000);
            con.setReadTimeout(8000);
            con.setInstanceFollowRedirects(true);
            if (reqHeaders != null) {
                for (Map.Entry<String, String> h : reqHeaders.entrySet()) con.setRequestProperty(h.getKey(), h.getValue());
            }
            if (userAgent != null) con.setRequestProperty("User-Agent", userAgent);
            con.setRequestProperty("Accept-Encoding", "identity");
            CookieManager cm = CookieManager.getInstance();
            String cookie = cm.getCookie(url);
            if (cookie != null) con.setRequestProperty("Cookie", cookie);

            if (con.getResponseCode() != 200) return null;
            String type = con.getContentType();
            if (type == null || !type.contains("text/html")) return null;

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream is = con.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            }
            String html = bos.toString("UTF-8");

            Map<String, String> headers = new HashMap<>();
            for (Map.Entry<String, List<String>> h : con.getHeaderFields().entrySet()) {
                String k = h.getKey();
                if (k == null || h.getValue() == null) continue;
                String lk = k.toLowerCase(Locale.ROOT);
                if (lk.equals("set-cookie")) {
                    for (String c : h.getValue()) cm.setCookie(url, c);
                    continue;
                }
                if (lk.startsWith("content-security-policy") || lk.equals("content-length")
                        || lk.equals("content-encoding") || lk.equals("transfer-encoding")
                        || lk.equals("content-type")) continue;
                headers.put(k, join(h.getValue()));
            }

            String tag = "<script>" + scripts + "</script>";
            int head = html.indexOf("<head");
            int end = head >= 0 ? html.indexOf('>', head) : -1;
            html = end >= 0 ? html.substring(0, end + 1) + tag + html.substring(end + 1) : tag + html;

            return new WebResourceResponse("text/html", "utf-8", 200, "OK", headers,
                    new ByteArrayInputStream(html.getBytes("UTF-8")));
        } catch (Exception e) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String join(List<String> values) {
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(v);
        }
        return sb.toString();
    }

    private void js(String code) {
        web.evaluateJavascript(code, null);
    }

    private static String q(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    // ---------- controle remoto ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        boolean playing = Hub.current != null;
        String action = null;
        double n = 0;
        int step = e.getRepeatCount() > 2 ? 30 : 10;

        switch (k) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_SPACE:
                action = "toggle"; break;
            case KeyEvent.KEYCODE_MEDIA_PLAY: action = "resume"; break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE: action = "pause"; break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                action = "seek"; n = -step; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                action = "seek"; n = step; break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                action = "next"; break;
            case KeyEvent.KEYCODE_MEDIA_STOP:
            case KeyEvent.KEYCODE_BACK:
                action = "stop"; break;
            default:
                break;
        }
        if (action == null || !playing) return super.dispatchKeyEvent(e);
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if ("next".equals(action)) { if (e.getRepeatCount() == 0) Hub.next(); }
            else if ("stop".equals(action)) { if (e.getRepeatCount() == 0) Hub.stop(""); }
            else if ("seek".equals(action) || e.getRepeatCount() == 0) cmd(action, n);
        }
        return true;
    }

    // ---------- ponte JavaScript -> Java ----------

    final class Bridge {
        @JavascriptInterface
        public void onReady() {
            Hub.main.post(() -> {
                ready = true;
                Item p = pending;
                pending = null;
                if (p != null) play(p);
            });
        }

        @JavascriptInterface
        public void onState(String json) {
            Hub.main.post(() -> Hub.onTvState(json));
        }

        @JavascriptInterface
        public void onEnded() {
            Hub.main.post(Hub::next);
        }

        @JavascriptInterface
        public void onError(int code) {
            Hub.main.post(() -> Hub.onError(code));
        }

        @JavascriptInterface
        public String getAddr() {
            return Hub.baseUrl();
        }

        @JavascriptInterface
        public String getTvCode() {
            return Hub.tvCode;
        }

        @JavascriptInterface
        public String getQuality() {
            return Hub.quality;
        }

        @JavascriptInterface
        public void onQualities(String json) {
            Hub.main.post(() -> Hub.onQualities(json));
        }
    }
}
