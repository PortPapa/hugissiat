package com.portpapa.hugissiat;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import androidx.core.content.FileProvider;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.AuthorizationResult;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import java.net.URLEncoder;
import androidx.webkit.WebViewAssetLoader;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.util.Base64;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;

import android.Manifest;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 후기씨앗: 페이지(assets/index.html)를 WebView로 띄우고,
 * 네이버 조회·공유 받기·복사·공유·파일 저장만 앱이 맡는다.
 */
public class MainActivity extends Activity {
    /** 화면(액티비티)이 살아 있는지: 와이파이 예약 작업이 알림을 띄울지 정할 때 쓴다 */
    static volatile boolean alive = false;
    /** 사용자가 지금 앱을 보고 있는지 */
    private static volatile boolean front = false;
    private volatile boolean destroyed = false;
    /** 지금 떠 있는 화면. 올리는 중에 화면이 닫혔다 다시 열리면 하던 작업의 소식을 새 화면에 전한다 (0.9.30~) */
    private static volatile MainActivity cur = null;
    private android.net.ConnectivityManager.NetworkCallback netCb = null;

    /** 화면이 닫힌 뒤에도 업로드는 돌 수 있으므로, 웹 화면에 알릴 때는 살아 있는지 먼저 본다 */
    private void runJs(String js) {
        final MainActivity a = destroyed ? cur : this;
        if (a == null || a.destroyed) return;
        a.runOnUiThread(() -> { if (a.destroyed || a.web == null) return; try { a.web.evaluateJavascript(js, null); } catch (Exception ignored) {} });
    }

    /* ---------- 와이파이에서만 올리기 ---------- */
    private boolean wifiOnly() { return appPrefs().getBoolean("wifiOnly", false); }
    /** 지금 올려도 되는지: 설정이 꺼져 있거나, 데이터 요금이 안 드는 연결(와이파이)이면 true */
    private boolean netOk() {
        if (!wifiOnly()) return true;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network nw = cm.getActiveNetwork(); if (nw == null) return false;
            android.net.NetworkCapabilities nc = cm.getNetworkCapabilities(nw);
            return nc != null && (nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED));
        } catch (Exception e) { return true; }
    }
    /** 인터넷에 붙어 있는지 */
    private boolean online() { return !netNow().isEmpty(); }
    /** 지금 붙어 있는 연결: 없으면 "", 있으면 그 번호, 인터넷이 정말 되는 것까지 폰이 확인했으면 번호 뒤에 + */
    private String netNow() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
            if (nc == null || !nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return "";
            return n + (nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? "+" : "");
        } catch (Exception e) { return "?"; }
    }
    /** 지금 연결의 이름표(인터넷이 되는지는 빼고). 없으면 "" */
    private String netId() { String n = netNow(); return n.endsWith("+") ? n.substring(0, n.length() - 1) : n; }
    /** 인터넷이 오래 끊겨서 올리기를 그만뒀는지. 다시 연결되면 화면에 알려 이어서 한다 (0.9.30~) */
    private static volatile boolean netWait = false;
    private void wifiWaitAdd(String rid) {
        java.util.Set<String> s = new java.util.HashSet<>(appPrefs().getStringSet("wifiRids", new java.util.HashSet<>()));
        s.add(rid == null || rid.isEmpty() ? "?" : rid);
        appPrefs().edit().putStringSet("wifiRids", s).putInt("wifiWait", s.size()).apply();
        WifiJob.schedule(this);
    }
    private void wifiWaitDone(String rid) {
        java.util.Set<String> s = new java.util.HashSet<>(appPrefs().getStringSet("wifiRids", new java.util.HashSet<>()));
        if (!s.remove(rid) && !s.remove("?")) return;
        appPrefs().edit().putStringSet("wifiRids", s).putInt("wifiWait", s.size()).apply();
        if (s.isEmpty()) WifiJob.cancel(this);
    }
    private void wifiWaitClear() { appPrefs().edit().remove("wifiRids").putInt("wifiWait", 0).apply(); WifiJob.cancel(this); }
    /** 와이파이에 붙으면 웹 화면에 알려서 미뤄 둔 저장을 이어서 하게 한다 */
    private void watchNet() {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            netCb = new android.net.ConnectivityManager.NetworkCallback() {
                private boolean was = false;
                @Override public void onCapabilitiesChanged(android.net.Network n, android.net.NetworkCapabilities nc) {
                    boolean un = nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) || nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED);
                    if (un && !was && wifiOnly() && appPrefs().getInt("wifiWait", 0) > 0) runJs("window.chdNetOk&&window.chdNetOk()");
                    else if (netWait && nc.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) && netOk()) { netWait = false; runJs("window.chdNetOk&&window.chdNetOk()"); }
                    was = un;
                }
                @Override public void onLost(android.net.Network n) { was = false; }
            };
            cm.registerDefaultNetworkCallback(netCb);
        } catch (Exception ignored) { netCb = null; }
    }

    /** 화면은 GitHub Pages에서 불러와서 앱을 다시 안 깔아도 자동 반영된다. 인터넷이 안 되면 앱에 넣어둔 화면으로 연다. */
    private static final String REMOTE = "https://portpapa.github.io/hugissiat/";
    private static final String HOME = "https://appassets.androidplatform.net/assets/index.html";
    private volatile boolean trusted = false;  // 지금 열린 페이지가 우리 페이지일 때만 브리지 허용
    private boolean fellBack = false;

    private static boolean ours(Uri u) {
        if (u == null || !"https".equals(u.getScheme())) return false;
        String h = u.getHost(), p = u.getPath() == null ? "" : u.getPath();
        return "appassets.androidplatform.net".equals(h)
                || ("portpapa.github.io".equals(h) && p.startsWith("/hugissiat"));
    }

    /* ---------- 빠른 시작: 화면 파일 보관 ---------- */
    private volatile boolean pageServedCache = false;
    private volatile long pageFetchAt = 0;
    private File pageFile() { return new File(getFilesDir(), "page/index.html"); }
    private WebResourceResponse cachedPage(WebResourceRequest req) {
        try {
            if (!req.isForMainFrame() || !"GET".equals(req.getMethod())) return null;
            Uri u = req.getUrl();
            if (!"portpapa.github.io".equals(u.getHost())) return null;
            String p = u.getPath() == null ? "" : u.getPath();
            if (!("/hugissiat/".equals(p) || "/hugissiat".equals(p) || "/hugissiat/index.html".equals(p))) return null;
            if (u.getQuery() != null && u.getQuery().contains("fresh")) { refreshPage(false); return null; }
            File f = pageFile();
            refreshPage(f.isFile());
            if (!f.isFile() || f.length() < 10000) return null;
            pageServedCache = true;
            WebResourceResponse r = new WebResourceResponse("text/html", "utf-8", new FileInputStream(f));
            java.util.HashMap<String, String> h = new java.util.HashMap<>(); h.put("Cache-Control", "no-store");
            r.setResponseHeaders(h);
            return r;
        } catch (Throwable e) { return null; }
    }
    /** 최신 화면을 받아 보관한다. 지금 보관본을 띄웠는데 새 버전이 오면 화면에 알려 준다 (한가할 때 다시 그린다) */
    private void refreshPage(boolean notify) {
        long now = System.currentTimeMillis();
        if (now - pageFetchAt < 60_000) return;
        pageFetchAt = now;
        pool.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(REMOTE + "?t=" + now).openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(20000); c.setUseCaches(false);
                c.setRequestProperty("Cache-Control", "no-cache");
                if (c.getResponseCode() != 200) return;
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) { byte[] b = new byte[65536]; int n; while ((n = in.read(b)) > 0) bo.write(b, 0, n); }
                byte[] body = bo.toByteArray();
                String head = new String(body, 0, Math.min(body.length, 4000), StandardCharsets.UTF_8);
                if (body.length < 10000 || !head.toLowerCase(java.util.Locale.ROOT).contains("<html")) return;
                File f = pageFile(); f.getParentFile().mkdirs();
                boolean same = false;
                if (f.isFile() && f.length() == body.length) { byte[] old = java.nio.file.Files.readAllBytes(f.toPath()); same = Arrays.equals(old, body); }
                if (same) return;
                File tmp = new File(f.getParentFile(), "index.part");
                try (OutputStream os = new FileOutputStream(tmp)) { os.write(body); }
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f); }
                if (notify && pageServedCache) runOnUiThread(() -> web.evaluateJavascript("window.chdNewVersion&&window.chdNewVersion()", null));
            } catch (Throwable ignored) {}
        });
    }

    private void fallback() {
        if (fellBack) return;
        fellBack = true;
        web.loadUrl(HOME);
    }
    private static final String UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36";
    private static final int MAX_BODY = 4 * 1024 * 1024;

    private WebView web;
    /** 웹 화면이 다 뜨면 true → 로딩 화면을 내린다 */
    private volatile boolean ready = false;
    private String incoming = "";
    private String pendingPlan = "";
    private String pendingAction = "";
    private int incomingPhotos = 0;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    /** 드라이브 저장은 한 줄로 차례차례 (화면은 바로 다음 기록을 쓸 수 있게).
     *  화면이 닫혔다 다시 열려도 줄은 앱에 하나라서 같은 영상을 두 번 올리지 않는다 (0.9.30~) */
    private static final ExecutorService upq = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.ConcurrentLinkedQueue<Over> upLine = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** 줄 서 있는 저장의 수. 그 사이 앱에서 지운 기록의 것은 하지 않을 것이라 세지 않는다 */
    private static int upWaiting() { int n = 0; for (Over o : upLine) if (!o.gone()) n++; return n; }
    private static volatile String upRid = "", upName = "";
    /** 줄 서 있거나 올리는 중인 기록 → 작업 내용. 다시 열린 화면이 같은 작업을 또 보내면 넣지 않는다 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> upJobs = new java.util.concurrent.ConcurrentHashMap<>();
    /** 올리기 멈추기(0.9.28~): 이 번호가 바뀌면 그 전에 시작했거나 줄 서 있던 업로드는 모두 멈춘다. 알림의 멈추기 버튼도 이 번호를 올린다 */
    static final java.util.concurrent.atomic.AtomicInteger UP_GEN = new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile int upGenRun = 0;
    static void stopUploads() { UP_GEN.incrementAndGet(); }
    /** 앱에서 지운 기록 → 지운 때. 그 전에 맡긴 저장은 하지 않는다.
     *  그냥 두면 줄 서 있던 저장이 빈 폴더를 보고, 드라이브의 사진·영상을 '앱에서 뺀 것'으로 알고 휴지통으로 보낸다 (0.9.30~) */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> dropped = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile long droppedAll = 0;
    /** t0에 시작한 일의 기록을 그 뒤에 지웠는지. 같은 가게를 다시 기록해 새로 맡긴 저장은 지운 때보다 나중이라 그대로 한다 */
    private static boolean isDropped(String key, long t0) {
        Long t = dropped.get(safeKey(key));
        long at = Math.max(droppedAll, t == null ? 0 : t);
        return at > 0 && t0 <= at;
    }
    /** 올리는 중이거나 줄 서 있는 저장이 있는지 */
    static boolean uploading() { return upWaiting() > 0 || !upJobs.isEmpty(); }
    private static final String UP_CH = "upload";
    private static final int UP_NOTI = 7301;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        alive = true; destroyed = false; cur = this;
        watchNet();
        // 앱이 멈추면 원인을 파일로 남겨두고, 다음에 열 때 "오류 보내기"를 물어본다
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((th, ex) -> {
            try (java.io.PrintWriter pw = new java.io.PrintWriter(new FileOutputStream(new File(getFilesDir(), "crash.txt")))) {
                pw.println(new java.util.Date() + " / " + Build.MODEL + " / Android " + Build.VERSION.RELEASE);
                ex.printStackTrace(pw);
            } catch (Exception ignored) {}
            if (prev != null) prev.uncaughtException(th, ex);
        });
        FrameLayout root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        // 앱처럼 보이게: 웹뷰 스크롤바·끝 당김 효과 숨김
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(root);

        // 로딩 화면: 웹 화면이 다 뜰 때까지(최대 5초) 첫 그림을 미룬다 → 시스템 스플래시가 그대로 보임
        final View content = findViewById(android.R.id.content);
        content.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (!ready) return false;
                content.getViewTreeObserver().removeOnPreDrawListener(this);
                getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFFFEFAF3));
                return true;
            }
        });
        new Handler(Looper.getMainLooper()).postDelayed(() -> { ready = true; content.invalidate(); }, 5000);

        // Android 15+ 는 화면 끝까지 그려지므로 상태바·내비바·키보드 만큼 여백을 준다
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .addPathHandler("/thumbs/", path -> serveLocal(path, true))
                .addPathHandler("/photo/", path -> serveLocal(path, false))
                .addPathHandler("/guide/", path -> serveGuide(path))
                .build();
        pool.execute(this::shrinkStoredPhotos);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // 화면(index.html)은 폰에 보관해 둔 것으로 바로 띄우고 새 버전은 뒤에서 받는다 (cachedPage).
        // 글꼴·그림 같은 나머지 파일은 보통 캐시를 쓴다
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        // 화면 전체가 두 손가락으로 커지지 않게 한다. 확대는 화면(웹)이 직접 하는 가이드 그림·사진 크게 보기에서만
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                WebResourceResponse pg = cachedPage(req);
                if (pg != null) return pg;
                return loader.shouldInterceptRequest(req.getUrl());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                trusted = ours(Uri.parse(url));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                trusted = ours(Uri.parse(url));
                if (!ready) view.postDelayed(() -> { ready = true; findViewById(android.R.id.content).invalidate(); }, 150);
                if (hasWindowFocus()) checkClipboard();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, android.webkit.WebResourceError err) {
                if (req.isForMainFrame()) fallback();
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest req, WebResourceResponse res) {
                if (req.isForMainFrame() && res.getStatusCode() >= 400) fallback();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (ours(u)) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) {
                    // 네이버 지도 앱이 없으면 웹 지도로
                    if ("nmap".equals(u.getScheme())) {
                        String q = u.getQueryParameter("name");
                        if (q == null) q = u.getQueryParameter("query");
                        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://map.naver.com/p/search/" + Uri.encode(q == null ? "" : q)))); } catch (Exception ignored) {}
                    }
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "ChdNative");

        handleIntent(getIntent());
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        if (web.getUrl() == null) web.loadUrl(REMOTE);

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleBack);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        if (!pendingAction.isEmpty()) {
            String a = pendingAction;
            pendingAction = "";
            incoming = "";
            web.evaluateJavascript("window.chdAction&&window.chdAction(" + JSONObject.quote(a) + ")", null);
            return;
        }
        if (!pendingPlan.isEmpty()) {
            String p = pendingPlan;
            pendingPlan = "";
            incoming = "";
            web.evaluateJavascript("window.chdOpenPlan&&window.chdOpenPlan(" + JSONObject.quote(p) + ")", null);
            return;
        }
        if (incomingPhotos > 0) {
            int n = incomingPhotos;
            web.evaluateJavascript("window.chdIncomingPhotos&&window.chdIncomingPhotos(" + n + ")", null);
            return;
        }
        if (!incoming.isEmpty()) {
            String t = incoming;
            incoming = "";
            web.evaluateJavascript("window.chdIncoming&&window.chdIncoming(" + JSONObject.quote(t) + ")", null);
        }
    }

    /** 다른 앱에서 공유받은 사진을 임시 폴더로 복사해 둔다 (권한이 잠깐만 유지되므로 바로 복사) */
    private File incomingDir() {
        File d = new File(getCacheDir(), "incoming");
        d.mkdirs();
        return d;
    }

    private int copyIncoming(ArrayList<Uri> us) {
        File d = incomingDir();
        File[] old = d.listFiles();
        if (old != null) for (File f : old) f.delete();
        final int[] n = {0, 0};
        java.util.HashMap<String, String> days = new java.util.HashMap<>();
        grabAll(us, d, false, (g, i) -> {
            if (g != null) { n[0]++; if (isVideo(g.f)) n[1]++; if (g.day != null) days.put(g.f.getName(), g.day); }
            importProg("", i + 1, us.size(), n[0], n[1], true, i + 1 == us.size());
        });
        saveTaken(d, days);
        return n[0];
    }

    /* ---------- 사진·영상 들여오기(0.9.30~): 사진은 복사해서 줄이고, 영상은 복사하지 않고 갤러리 원본에 연결한다 ---------- */
    /** 들여온 것 하나. 아직 번호를 붙이기 전이다. link가 있으면 f는 미리보기 그림 */
    private static final class Got { final File f; final String day; final Links.L link; Got(File f, String day, Links.L link) { this.f = f; this.day = day; this.link = link; } }
    private interface GotOne { void on(Got g, int i); }

    /** 셋씩 같이 들여오되 결과는 고른 순서대로 하나씩 넘긴다(못 읽은 것은 null) */
    private void grabAll(java.util.List<Uri> us, File dir, boolean link, GotOne cb) {
        final java.util.concurrent.atomic.AtomicInteger room = new java.util.concurrent.atomic.AtomicInteger(link ? linkRoom(us.size()) : 0);
        ExecutorService px = Executors.newFixedThreadPool(3);
        try {
            java.util.List<java.util.concurrent.Future<Got>> fs = new ArrayList<>();
            for (int i = 0; i < us.size(); i++) { final Uri u = us.get(i); final String nm = String.format(java.util.Locale.ROOT, link ? ".in-%03d" : "%03d", i); fs.add(px.submit(() -> grab(u, dir, nm, room))); }
            for (int i = 0; i < fs.size(); i++) {
                Got g = null;
                try { g = fs.get(i).get(); } catch (InterruptedException e) { px.shutdownNow(); return; } catch (Exception ignored) {}
                cb.on(g, i);
            }
        } finally { px.shutdown(); }
    }

    private Got grab(Uri u, File dir, String nm, java.util.concurrent.atomic.AtomicInteger room) {
        ContentResolver cr = getContentResolver();
        File out = new File(dir, nm + "." + extOf(cr, u));
        if (isVideo(out) && room.getAndDecrement() > 0) {
            Got g = linkVideo(u, out);
            if (g != null) return g;
            room.incrementAndGet();
        }
        try (InputStream in = cr.openInputStream(u); OutputStream os = new FileOutputStream(out)) {
            byte[] b = new byte[262144];
            int k;
            while ((k = in.read(b)) > 0) os.write(b, 0, k);
        } catch (Exception e) { out.delete(); return null; }
        String day = takenDay(out, u);
        return new Got(shrinkPhoto(out, true), day, null);
    }

    /** 영상을 갤러리 원본에 연결한다: 앱에는 미리보기 그림만 두고, 원본을 계속 읽을 권한을 받아 둔다. 안 되는 폰이면 null(예전처럼 복사) */
    private Got linkVideo(Uri u, File out) {
        try { getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception e) { return null; }
        long size = uriSize(u);
        Bitmap b = size > 0 ? uriFrame(u, 640) : null;
        try {
            if (size <= 0) throw new Exception("크기를 모름");
            if (b == null) { b = Bitmap.createBitmap(640, 360, Bitmap.Config.RGB_565); b.eraseColor(0xFF3A3A36); }
            try (OutputStream os = new FileOutputStream(out)) { b.compress(Bitmap.CompressFormat.JPEG, 78, os); }
            b.recycle();
            return new Got(out, takenDay(null, u), new Links.L(out.length(), size, false, u.toString()));
        } catch (Throwable e) { out.delete(); unlink(java.util.Collections.singleton(u.toString())); return null; }
    }

    /** 고른 것을 기록에 넣는다. 번호는 고른 순서대로, 다 읽은 뒤에 붙인다(그 사이 순서를 바꾸거나 빼도 섞이지 않게) */
    private void importPicked(String key, java.util.List<Uri> us) {
        synchronized (importLock) { // 연달아 두 번 골라도 차례로
            final long since = System.currentTimeMillis();
            final File dir = photoDirOf(key);
            File[] junk = dir.listFiles(f -> f.getName().startsWith(".in-"));
            if (junk != null) for (File f : junk) f.delete();
            final int[] n = {0, 0};
            grabAll(us, dir, true, (g, i) -> {
                if (g != null && photoPut(key, dir, g, since)) { n[0]++; if (g.link != null) n[1]++; }
                importProg(key, i + 1, us.size(), n[0], n[1], false, i + 1 == us.size());
            });
        }
        final MainActivity a = destroyed ? cur : this;
        if (a != null && key.equals(a.photoKey)) a.pushPhotos();
    }
    /** 들여온 것에 다음 번호를 붙여 기록에 넣는다. since: 들여오기 시작한 때(그 뒤에 기록을 지웠으면 넣지 않는다) */
    private boolean photoPut(String key, File dir, Got g, long since) {
        synchronized (photoLock) {
            if (isDropped(key, since)) { g.f.delete(); if (g.link != null) unlink(java.util.Collections.singleton(g.link.uri)); return false; }
            String nn = String.format(java.util.Locale.ROOT, "%02d.%s", nextPhotoNoOf(key), g.f.getName().replaceAll("^.*\\.", ""));
            boolean ok = true;
            if (g.link != null) ok = Links.put(dir, nn, g.link); else Links.drop(dir, nn); // 번호는 다시 쓰이므로 예전 연결이 남지 않게
            if (!ok || !g.f.renameTo(new File(dir, nn))) { g.f.delete(); Links.drop(dir, nn); if (g.link != null) unlink(java.util.Collections.singleton(g.link.uri)); return false; }
            putTaken(dir, nn, g.day);
            return true;
        }
    }
    private long impT = 0;
    /** 들여오는 진행을 화면에 알린다. vids: 연결한 영상 수(공유로 받은 것이면 영상 수) */
    private void importProg(String key, int i, int n, int ok, int vids, boolean share, boolean end) {
        long now = System.currentTimeMillis();
        if (!end && now - impT < 200) return;
        impT = now;
        try {
            JSONObject o = new JSONObject();
            o.put("key", key); o.put("i", i); o.put("n", n); o.put("ok", ok); o.put("vids", vids); o.put("fail", i - ok);
            if (share) o.put("share", true);
            if (end) o.put("end", true);
            runJs("window.chdImport&&window.chdImport(" + JSONObject.quote(o.toString()) + ")");
        } catch (Exception ignored) {}
    }

    /* ---------- 갤러리 원본에 연결한 영상 (장부는 Links) ---------- */
    private static final Object photoLock = new Object(); // 화면이 다시 열려도 올리던 쪽과 새 화면이 같은 잠금을 쓰게 앱에 하나만 둔다
    /** 안드로이드는 앱마다 원본 권한을 512개까지만 기억하고, 넘으면 오래된 것부터 말없이 지운다. 그 전에 멈춘다 */
    private static final int LINK_MAX = 480;
    private File photosRoot() { return new File(getFilesDir(), "photos"); }

    /** 영상을 몇 개 더 연결할 수 있는지. 모자라면 드라이브에 이미 올라간 영상부터 놓아준다(미리보기만 남고 크게 볼 땐 드라이브에서) */
    private int linkRoom(int want) {
        int left;
        try { left = LINK_MAX - getContentResolver().getPersistedUriPermissions().size(); } catch (Exception e) { return 0; }
        if (left >= want) return left;
        try { // 들여오다 말아서 아무 기록도 안 쓰는 권한부터
            java.util.HashSet<String> used = new java.util.HashSet<>();
            for (String x : Links.uris(photosRoot())) used.add(x.replaceFirst("^content://\\d+@", "content://"));
            for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions())
                if (!used.contains(p.getUri().toString().replaceFirst("^content://\\d+@", "content://"))) { getContentResolver().releasePersistableUriPermission(p.getUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION); left++; }
        } catch (Exception ignored) {}
        if (left >= want) return left;
        File[] ks = photosRoot().listFiles(File::isDirectory);
        if (ks != null) {
            Arrays.sort(ks, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (File k : ks) for (java.util.Map.Entry<String, Links.L> e : Links.read(k).entrySet()) if (e.getValue().up) { linkToFreed(k, e.getKey()); if (++left >= want) return left; }
        }
        return Math.max(0, left);
    }
    /** 드라이브에 올라간 연결 영상을 '정리한 사진'과 같은 모습으로 바꾼다 */
    private void linkToFreed(File dir, String name) {
        synchronized (photoLock) {
            Links.L l = Links.drop(dir, name);
            if (l == null) return;
            File f = new File(dir, name);
            if (f.isFile() && f.length() == l.stub) { java.util.HashMap<String, Long> fr = freedOf(dir); fr.put(name, f.length()); saveFreed(dir, fr); }
            unlink(java.util.Collections.singleton(l.uri));
        }
    }
    /** 다른 기록에서도 안 쓰는 원본이면 읽기 권한을 돌려준다 */
    private void unlink(java.util.Collection<String> uris) {
        if (uris.isEmpty()) return;
        java.util.HashSet<String> used = Links.uris(photosRoot());
        for (String u : uris) if (!used.contains(u)) try { getContentResolver().releasePersistableUriPermission(Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
    }
    private static java.util.ArrayList<String> urisOf(File dir) { java.util.ArrayList<String> a = new java.util.ArrayList<>(); for (Links.L l : Links.read(dir).values()) a.add(l.uri); return a; }

    /** 갤러리 원본의 크기. 지워졌거나 못 읽으면 -1 */
    private long uriSize(Uri u) {
        try (android.os.ParcelFileDescriptor p = getContentResolver().openFileDescriptor(u, "r")) { return p == null ? -1 : p.getStatSize(); } catch (Exception e) { return -1; }
    }
    /** 갤러리 영상의 장면 하나를 max px 이하 그림으로. 못 만들면 null */
    private Bitmap uriFrame(Uri u, int max) {
        Bitmap b = null;
        for (int k = 0; k < 2 && b == null; k++) {
            if ((k == 0) == (max <= 640)) { // 작은 그림은 사진첩이 만들어 둔 것이 빠르고, 큰 그림은 영상에서 직접 뽑아야 또렷하다
                try { b = getContentResolver().loadThumbnail(u, new android.util.Size(max, max), null); } catch (Throwable ignored) {}
            } else {
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                try { r.setDataSource(this, u); b = r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, max, max); } catch (Throwable ignored) {} finally { try { r.release(); } catch (Throwable ignored) {} }
            }
        }
        if (b == null) return null;
        float sc = Math.min(1f, max / (float) Math.max(b.getWidth(), b.getHeight()));
        if (sc >= 1f) return b;
        Bitmap b2 = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * sc)), Math.max(1, Math.round(b.getHeight() * sc)), true);
        if (b2 != b) b.recycle();
        return b2;
    }
    /** 연결한 영상을 크게 볼 때의 그림. 원본이 없으면 작은 미리보기 */
    private String linkBig(File f, Links.L l) {
        File dir = new File(getCacheDir(), "vthumb");
        dir.mkdirs();
        File c = new File(dir, Integer.toHexString((l.uri + "|" + l.size).hashCode()) + "_1280.jpg");
        try {
            if (c.length() == 0) {
                Bitmap b = uriFrame(Uri.parse(l.uri), 1280);
                if (b == null) return imageData(f, 1280, 85);
                try (OutputStream os = new FileOutputStream(c)) { b.compress(Bitmap.CompressFormat.JPEG, 85, os); }
                b.recycle();
            }
            return "data:image/jpeg;base64," + Base64.encodeToString(readAll(c), Base64.NO_WRAP);
        } catch (Throwable e) { c.delete(); return imageData(f, 1280, 85); }
    }
    /** 이름은 영상인데 속은 그림: 정리했거나 갤러리 원본에 연결한 영상의 미리보기. 이것을 영상으로 올리거나 보내면 안 된다 */
    private static boolean stubVideo(File f) {
        if (!isVideo(f)) return false;
        try (InputStream in = new FileInputStream(f)) { return in.read() == 0xFF && in.read() == 0xD8; } catch (Exception e) { return false; }
    }

    /** 사진·영상 확장자: MIME으로 정하고, 모르면 영상은 mp4, 사진은 jpg */
    private static String extOf(ContentResolver cr, Uri u) {
        String mime = null;
        try { mime = cr.getType(u); } catch (Exception ignored) {}
        String ext = mime == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
        if (ext == null || ext.isEmpty()) ext = mime != null && mime.startsWith("video/") ? "mp4" : "jpg";
        ext = ext.toLowerCase(java.util.Locale.ROOT);
        return "jpeg".equals(ext) ? "jpg" : ext;
    }

    private static final java.util.regex.Pattern VIDEO_RE = java.util.regex.Pattern.compile(".*\\.(mp4|mov|3gp|3g2|webm|mkv|m4v|avi)$", java.util.regex.Pattern.CASE_INSENSITIVE);
    static boolean isVideo(File f) { return VIDEO_RE.matcher(f.getName()).matches(); }

    /** 영상 첫 장면을 max px 이하 JPEG data URL로. 한 번 만든 건 캐시(vthumb)에 둔다 */
    private String videoData(File f, int max, int quality) {
        File dir = new File(getCacheDir(), "vthumb");
        dir.mkdirs();
        File c = new File(dir, Integer.toHexString((f.getAbsolutePath() + "|" + f.length() + "|" + f.lastModified()).hashCode()) + "_" + max + ".jpg");
        try {
            if (!c.exists() || c.length() == 0) {
                Bitmap b = null;
                try { b = ThumbnailUtils.createVideoThumbnail(f, new android.util.Size(max, max), null); } catch (Throwable ignored) {}
                if (b == null) {
                    MediaMetadataRetriever r = new MediaMetadataRetriever();
                    try { r.setDataSource(f.getAbsolutePath()); b = r.getFrameAtTime(0); } catch (Throwable ignored) {} finally { try { r.release(); } catch (Throwable ignored) {} }
                }
                if (b == null) return "";
                float sc = Math.min(1f, max / (float) Math.max(b.getWidth(), b.getHeight()));
                if (sc < 1f) {
                    Bitmap b2 = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * sc)), Math.max(1, Math.round(b.getHeight() * sc)), true);
                    if (b2 != b) b.recycle();
                    b = b2;
                }
                try (OutputStream os = new FileOutputStream(c)) { b.compress(Bitmap.CompressFormat.JPEG, quality, os); }
                b.recycle();
            }
            return "data:image/jpeg;base64," + Base64.encodeToString(readAll(c), Base64.NO_WRAP);
        } catch (Throwable e) {
            c.delete();
            return "";
        }
    }

    private int nextPhotoNoOf(String key) {
        int max = 0;
        for (File f : photoFilesOf(key)) {
            try { max = Math.max(max, Integer.parseInt(f.getName().replaceAll("\\..*$", ""))); } catch (Exception ignored) {}
        }
        return max + 1;
    }

    /* ---------- 백업·복원: 드라이브 '후기씨앗 백업' 폴더 ---------- */
    private String driveChild(String token, String parent, String name, boolean folder) throws Exception {
        return driveFind(token, name, parent, folder);
    }

    private java.util.HashSet<String> driveNames(String token, String parent) throws Exception {
        java.util.HashSet<String> s = new java.util.HashSet<>();
        String page = null;
        do {
            String q = URLEncoder.encode("'" + parent + "' in parents and trashed = false", "UTF-8");
            JSONObject r = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(name)&spaces=drive&q=" + q
                    + (page != null ? "&pageToken=" + URLEncoder.encode(page, "UTF-8") : ""), null, null);
            JSONArray a = r.optJSONArray("files");
            if (a != null) for (int i = 0; i < a.length(); i++) s.add(a.getJSONObject(i).optString("name"));
            page = r.optString("nextPageToken", null);
            if (page != null && page.isEmpty()) page = null;
        } while (page != null);
        return s;
    }

    private JSONArray driveList(String token, String parent, boolean folders) throws Exception {
        String q = URLEncoder.encode("'" + parent + "' in parents and trashed = false" + (folders ? " and mimeType = 'application/vnd.google-apps.folder'" : ""), "UTF-8");
        JSONObject r = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=files(id,name)&spaces=drive&q=" + q, null, null);
        JSONArray a = r.optJSONArray("files");
        return a == null ? new JSONArray() : a;
    }

    private byte[] driveDownload(String token, String id) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(api() + "/drive/v3/files/" + id + "?alt=media").openConnection();
        c.setRequestProperty("Authorization", "Bearer " + tokOf(token));
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        if (c.getResponseCode() >= 400) throw new Exception("HTTP " + c.getResponseCode());
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    private void backupEvent(JSONObject o) {
        String js = "window.chdBackup&&window.chdBackup(" + JSONObject.quote(o.toString()) + ")";
        runJs(js);
    }

    private void driveBackupRun(String token, JSONObject job) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "backup");
            final boolean sil = job.optBoolean("silent", false);
            String data0 = job.optString("data", "");
            if (sil && data0.length() < 20) throw new Exception("empty");
            byte[] data = (data0.isEmpty() ? "{}" : data0).getBytes(StandardCharsets.UTF_8);
            File base0 = new File(getFilesDir(), "photos");
            File[] keys0 = base0.listFiles(File::isDirectory);
            long tot = data.length;
            int cnt = 0;
            // 영상은 기록 폴더에만 올리고 백업에는 넣지 않는다 (드라이브 용량 두 배 방지)
            if (keys0 != null) for (File k : keys0) { File[] fs0 = k.listFiles(f -> f.isFile() && !f.getName().startsWith(".") && !isVideo(f)); if (fs0 != null) for (File f : fs0) { tot += f.length(); cnt++; } }
            final long allB = tot;
            final int pn = cnt;
            final long[] done = {0};
            int idx = 0;
            driveProg("backup", sil, "prep", 0, pn, 0, allB, true);
            String root = driveFolder(token, "후기씨앗 백업", "root");
            String id = driveFind(token, "backup.json", root, false);
            if (id != null) driveCall(token, "PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + id + "?uploadType=media", "application/json; charset=UTF-8", data);
            else driveCreate(token, root, "backup.json", "application/json; charset=UTF-8", data);
            done[0] += data.length;
            int up = 0;
            File base = new File(getFilesDir(), "photos");
            File[] keys = base.listFiles(File::isDirectory);
            if (keys != null && keys.length > 0) {
                String pr = driveFolder(token, "photos", root);
                for (File k : keys) {
                    File[] fs = k.listFiles(f -> f.isFile() && !f.getName().startsWith(".") && !isVideo(f));
                    if (fs == null || fs.length == 0) continue;
                    String kf = driveFolder(token, k.getName(), pr);
                    java.util.HashSet<String> have = driveNames(token, kf);
                    for (File f : fs) {
                        idx++;
                        final int ix = idx;
                        driveProg("backup", sil, "photo", ix, pn, done[0], allB, true);
                        if (have.contains(f.getName())) { done[0] += f.length(); continue; }
                        String ext = f.getName().replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
                        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                        final long b0 = done[0];
                        driveCreate(token, kf, f.getName(), mime == null ? "image/jpeg" : mime, readAll(f), n -> driveProg("backup", sil, "photo", ix, pn, b0 + n, allB, false));
                        done[0] += f.length();
                        up++;
                    }
                }
            }
            o.put("ok", true);
            o.put("photos", up);
            o.put("at", System.currentTimeMillis());
        } catch (Exception e) {
            try { o.put("ok", false); o.put("error", "백업하지 못했어요"); } catch (Exception ignored) {}
        }
        backupEvent(o);
    }

    private void driveRestoreRun(String token) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "restore");
            String root = driveFind(token, "후기씨앗 백업", "root", true);
            if (root == null) throw new Exception("none");
            String id = driveFind(token, "backup.json", root, false);
            if (id == null) throw new Exception("none");
            driveProg("restore", false, "prep", 0, 0, 0, 1, true);
            String data = new String(driveDownload(token, id), StandardCharsets.UTF_8);
            int down = 0;
            String pr = driveFind(token, "photos", root, true);
            if (pr != null) {
                java.util.ArrayList<Object[]> todo = new java.util.ArrayList<>();
                JSONArray ks = driveList(token, pr, true);
                for (int i = 0; i < ks.length(); i++) {
                    JSONObject k = ks.getJSONObject(i);
                    File dir = photoDirOf(k.getString("name"));
                    JSONArray fs = driveList(token, k.getString("id"), false);
                    for (int j = 0; j < fs.length(); j++) {
                        JSONObject f = fs.getJSONObject(j);
                        String nm = f.getString("name");
                        if (nm.contains("/") || nm.contains("..")) continue;
                        File out = new File(dir, nm);
                        if (!out.exists()) todo.add(new Object[]{out, f.getString("id")});
                    }
                }
                int n = todo.size();
                for (int i = 0; i < n; i++) {
                    driveProg("restore", false, "photo", i + 1, n, i, n, true);
                    Object[] t = todo.get(i);
                    File dst = (File) t[0], tmp = new File(dst.getPath() + ".part");
                    try {
                        byte[] bytes = driveDownload(token, (String) t[1]);
                        try (OutputStream os = new FileOutputStream(tmp)) { os.write(bytes); }
                        if (tmp.renameTo(dst)) down++; else tmp.delete();
                    } catch (Throwable pe) { tmp.delete(); }
                }
            }
            o.put("ok", true);
            o.put("data", data);
            o.put("photos", down);
        } catch (Exception e) {
            try { o.put("ok", false); o.put("error", "none".equals(e.getMessage()) ? "드라이브에 백업이 없어요" : "복원하지 못했어요"); } catch (Exception ignored) {}
        }
        backupEvent(o);
    }

    /** 앱이 화면에 올라올 때마다(포커스) 클립보드의 네이버 지도 링크를 확인한다 */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) web.postDelayed(this::checkClipboard, 200);
    }

    private void checkClipboard() {
        if (web != null) web.evaluateJavascript("window.chdFocus&&window.chdFocus()", null);
    }

    private void handleIntent(Intent intent) {
        if (intent != null && intent.getStringExtra("action") != null) {
            pendingAction = intent.getStringExtra("action");
            intent.removeExtra("action");
            return;
        }
        if (intent != null && intent.getStringExtra("plan") != null) {
            pendingPlan = intent.getStringExtra("plan");
            intent.removeExtra("plan");
            return;
        }
        String type = intent == null ? null : intent.getType();
        boolean media = type != null && (type.startsWith("image/") || type.startsWith("video/") || "*/*".equals(type));
        if (intent != null && media
                && (Intent.ACTION_SEND.equals(intent.getAction()) || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))) {
            ArrayList<Uri> us = new ArrayList<>();
            if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                ArrayList<Uri> l = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (l != null) us.addAll(l);
            } else {
                Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                if (u != null) us.add(u);
            }
            // 사진·영상이 많으면 복사가 오래 걸려 화면이 멈추므로 따로 돌린다. 다 받은 뒤 화면에 알린다.
            if (us.isEmpty() && "*/*".equals(type)) {
                CharSequence t0 = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (t0 != null) incoming = t0.toString();
                return;
            }
            intent.setAction(null);
            incomingPhotos = 0;
            if (us.isEmpty()) return;
            if (us.size() >= 10) Toast.makeText(this, "사진·영상 " + us.size() + "개를 받는 중이에요", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                int n = copyIncoming(us);
                runOnUiThread(() -> {
                    incomingPhotos = n;
                    if (n > 0 && web != null)
                        web.evaluateJavascript("window.chdBooted&&window.chdIncomingPhotos&&window.chdIncomingPhotos(" + n + ")", null);
                });
            }).start();
            return;
        }
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            CharSequence t = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (t != null) incoming = t.toString();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleBack();
    }

    /* ---------- 사진: 고른 사진을 캐시에 01.jpg, 02.jpg…로 복사해 두고 보내기 때 같이 보낸다 ---------- */
    private static final int REQ_PICK = 41, REQ_GUIDE = 42;
    private volatile String guideKey = "_", pickKey = null;
    private static final Object importLock = new Object();

    /* ---------- 캠페인 가이드: PDF·캡처·텍스트 파일. 드라이브 저장 때 '가이드' 폴더로 ---------- */
    private File guideDirOf(String key) {
        File d = new File(getFilesDir(), "guides/" + safeKey(key));
        d.mkdirs();
        return d;
    }
    private File[] guideFilesOf(String key) {
        File[] fs = guideDirOf(key).listFiles(f -> f.isFile() && !f.getName().startsWith("."));
        if (fs == null) return new File[0];
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        return fs;
    }
    private String guidesJson(String key) {
        JSONArray a = new JSONArray();
        for (File f : guideFilesOf(key)) {
            try {
                String n = f.getName(), ext = n.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
                JSONObject o = new JSONObject();
                o.put("name", n);
                o.put("size", f.length());
                o.put("kind", ext.equals("pdf") ? "pdf" : ext.matches("jpe?g|png|webp|heic|gif") ? "img" : "file");
                if (ext.matches("jpe?g|png|webp|heic|gif")) { o.put("thumb", imageData(f, 160, 65)); o.put("full", guideUrl(key, f)); }
                a.put(o);
            } catch (Exception ignored) {}
        }
        return a.toString();
    }
    /** 가이드 그림을 화면에서 크게 볼 때 쓰는 주소 */
    private String guideUrl(String key, File f) {
        try { return LOCAL + "/guide/" + safeKey(key) + "/" + URLEncoder.encode(f.getName(), "UTF-8").replace("+", "%20") + "?v=" + f.length(); } catch (Exception e) { return ""; }
    }
    /** /guide/KEY/NAME 은 넣어 둔 캠페인 가이드 그림 원본(크게 보기용). 웹뷰가 못 읽는 HEIC는 JPEG로 바꿔 준다 */
    private WebResourceResponse serveGuide(String path) {
        try {
            String[] p = path.split("/", 2);
            if (p.length < 2) return null;
            String name = java.net.URLDecoder.decode(p[1], "UTF-8");
            if (name.contains("/") || name.contains("..")) return null;
            File src = new File(new File(getFilesDir(), "guides/" + safeKey(p[0])), name);
            if (!src.isFile()) return null;
            String ext = name.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
            if (!ext.matches("jpe?g|png|webp|heic|heif|gif")) return null;
            WebResourceResponse r;
            if (ext.matches("heic|heif")) {
                String du = imageData(src, 4096, 90);
                int c = du.indexOf(',');
                if (c < 0) return null;
                r = new WebResourceResponse("image/jpeg", null, new java.io.ByteArrayInputStream(Base64.decode(du.substring(c + 1), Base64.DEFAULT)));
            } else {
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                r = new WebResourceResponse(mime == null ? "image/jpeg" : mime, null, new FileInputStream(src));
            }
            java.util.HashMap<String, String> h = new java.util.HashMap<>(); h.put("Cache-Control", "max-age=31536000");
            r.setResponseHeaders(h);
            return r;
        } catch (Throwable e) { return null; }
    }
    private void pushGuides(String key) {
        String js = "window.chdGuides&&window.chdGuides(" + JSONObject.quote(key) + "," + JSONObject.quote(guidesJson(key)) + ")";
        runJs(js);
    }
    private String displayName(Uri u) {
        try (android.database.Cursor c = getContentResolver().query(u, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return null;
    }

    /** 가게(플레이스 ID)마다 사진 폴더를 따로 둔다: files/photos/<key>/ */
    private volatile String photoKey = "_";

    private static String safeKey(String k) {
        if (k == null) return "_";
        String s = k.replaceAll("[^0-9A-Za-z_-]", "");
        return s.isEmpty() ? "_" : s;
    }

    private File photoDirOf(String key) {
        File d = photoPath(key);
        d.mkdirs();
        return d;
    }
    /** 읽기만 할 때: 지운 기록의 빈 폴더를 다시 만들지 않는다 */
    private File photoPath(String key) { return new File(getFilesDir(), "photos/" + safeKey(key)); }

    private File photoDir() {
        return photoDirOf(photoKey);
    }

    private File[] photoFiles() {
        return photoFilesOf(photoKey);
    }

    private File[] photoFilesOf(String key) {
        File[] fs = photoPath(key).listFiles(f -> f.isFile() && !f.getName().startsWith("."));
        if (fs == null) return new File[0];
        Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
        return fs;
    }


    private String thumbOf(File f) {
        return isVideo(f) ? videoData(f, 240, 70) : imageData(f, 240, 70);
    }

    /** 사진을 max px 이하로 줄여 data URL로 (크게 보기용은 1600) */
    private String imageData(File f, int max, int quality) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int s = 1;
            while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= max) s *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = s;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (b == null) return "";
            int rot = 0;
            try {
                int ori = new ExifInterface(f.getAbsolutePath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                rot = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
            } catch (Exception ignored) {}
            if (rot != 0) {
                Matrix m = new Matrix();
                m.postRotate(rot);
                b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, quality, out);
            return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /* ---------- 사진은 가볍게: 썸네일은 파일로 한 번만 만들어 두고, 화면은 일반 이미지 주소로 불러온다 ---------- */
    static final String LOCAL = "https://appassets.androidplatform.net";
    private String thumbUrl(String key, File f) {
        try { return LOCAL + "/thumbs/" + safeKey(key) + "/" + URLEncoder.encode(f.getName(), "UTF-8").replace("+", "%20") + "?v=" + f.length(); } catch (Exception e) { return ""; }
    }
    private String photoUrl(String key, File f) {
        try { return LOCAL + "/photo/" + safeKey(key) + "/" + URLEncoder.encode(f.getName(), "UTF-8").replace("+", "%20") + "?v=" + f.length(); } catch (Exception e) { return ""; }
    }
    private final Object thumbLock = new Object();
    /** /thumbs/KEY/NAME 은 320px 썸네일(없으면 만들어 저장), /photo/KEY/NAME 은 보관 중인 사진 */
    private WebResourceResponse serveLocal(String path, boolean thumb) {
        try {
            String[] p = path.split("/", 2);
            if (p.length < 2) return null;
            String name = java.net.URLDecoder.decode(p[1], "UTF-8");
            if (name.contains("/") || name.contains("..")) return null;
            File src = new File(photoPath(p[0]), name);
            if (!src.isFile()) return null;
            if (!thumb) {
                String ext = name.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                return new WebResourceResponse(mime == null ? "application/octet-stream" : mime, null, new FileInputStream(src));
            }
            File dir = new File(getFilesDir(), "thumbs/" + safeKey(p[0]));
            File tf = new File(dir, name + "-" + src.length() + ".jpg");
            if (!tf.isFile()) {
                synchronized (thumbLock) {
                    if (!tf.isFile()) {
                        dir.mkdirs();
                        String du = (isVideo(src) && !stubVideo(src)) ? videoData(src, 320, 72) : imageData(src, 320, 72);
                        int c = du.indexOf(',');
                        if (c < 0) return null;
                        File tmp = new File(dir, tf.getName() + ".part");
                        try (OutputStream os = new FileOutputStream(tmp)) { os.write(Base64.decode(du.substring(c + 1), Base64.DEFAULT)); }
                        File[] old = dir.listFiles(x -> x.getName().startsWith(name + "-") && !x.getName().endsWith(".part"));
                        if (old != null) for (File o : old) o.delete();
                        tmp.renameTo(tf);
                    }
                }
            }
            WebResourceResponse r = new WebResourceResponse("image/jpeg", null, new FileInputStream(tf));
            java.util.HashMap<String, String> h = new java.util.HashMap<>(); h.put("Cache-Control", "max-age=31536000");
            r.setResponseHeaders(h);
            return r;
        } catch (Throwable e) { return null; }
    }
    /** 들여온 사진을 2048px JPEG로 줄여 보관 (블로그와 드라이브엔 이 크기면 충분). 영상과 작은 사진은 그대로 */
    private File shrinkPhoto(File f, boolean allowRename) {
        try {
            if (isVideo(f)) return f;
            String ext = f.getName().replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
            boolean jpg = ext.equals("jpg") || ext.equals("jpeg");
            if (!jpg && !allowRename) return f;
            BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (o.outWidth <= 0) return f;
            if (Math.max(o.outWidth, o.outHeight) <= UP_MAX && (jpg || f.length() < 400_000) && f.length() < 1_600_000) return f;
            Object[] r = upPhoto(f);
            if (r == null) return f;
            byte[] data = (byte[]) r[0];
            if (data.length >= f.length() && jpg) return f;
            File out = new File(f.getParentFile(), jpg ? f.getName() : f.getName().replaceAll("\\.[^.]+$", "") + ".jpg");
            File tmp = new File(f.getParentFile(), "." + out.getName() + ".part");
            try (OutputStream os = new FileOutputStream(tmp)) { os.write(data); }
            if (!jpg) f.delete();
            if (tmp.renameTo(out)) return out;
            tmp.delete();
        } catch (Throwable ignored) {}
        return f;
    }
    /** 예전에 원본 그대로 받아 둔 큰 사진을 한 번 줄여 둔다 (JPEG만, 이름 그대로) */
    private void shrinkStoredPhotos() {
        try {
            if (appPrefs().getBoolean("shrunk1", false)) return;
            File[] ks = new File(getFilesDir(), "photos").listFiles(File::isDirectory);
            if (ks != null) for (File k : ks) { File[] fs = k.listFiles(File::isFile); if (fs != null) for (File f : fs) if (f.length() > 1_600_000) shrinkPhoto(f, false); }
            appPrefs().edit().putBoolean("shrunk1", true).apply();
        } catch (Throwable ignored) {}
    }

    /* ---------- 저장 공간 정리: 드라이브에 올라간 사진은 작은 미리보기만 남긴다 (.freed = 이름\t크기) ---------- */
    private java.util.HashMap<String, Long> freedOf(File dir) {
        java.util.HashMap<String, Long> m = new java.util.HashMap<>();
        try { File f = new File(dir, ".freed"); if (!f.isFile()) return m;
            for (String ln : new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) { String[] p = ln.split("\t"); if (p.length == 2) try { m.put(p[0], Long.parseLong(p[1].trim())); } catch (Exception ignored) {} }
        } catch (Exception ignored) {}
        return m;
    }
    private void saveFreed(File dir, java.util.HashMap<String, Long> m) {
        try { StringBuilder b = new StringBuilder(); for (java.util.Map.Entry<String, Long> e : m.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
            File f = new File(dir, ".freed"); if (m.isEmpty()) { f.delete(); return; }
            try (OutputStream os = new FileOutputStream(f)) { os.write(b.toString().getBytes(StandardCharsets.UTF_8)); } } catch (Exception ignored) {}
    }
    private boolean isFreed(File f) { synchronized (photoLock) { Long n = freedOf(f.getParentFile()).get(f.getName()); return n != null && n == f.length(); } }

    /* ---------- 사진 찍은 날(0.9.29~): 들여올 때 사진을 줄이면서 찍은 날 정보가 사라지므로, 줄이기 전에 읽어 적어 둔다 (.taken = 이름\t2025-09-14, 모르면 이름\t-) ---------- */
    private static final Object takenLock = new Object();
    private java.util.HashMap<String, String> takenOf(File dir) {
        java.util.HashMap<String, String> m = new java.util.HashMap<>();
        try { File f = new File(dir, ".taken"); if (!f.isFile()) return m;
            for (String ln : new String(readAll(f), StandardCharsets.UTF_8).split("\n")) { String[] p = ln.split("\t"); if (p.length == 2) m.put(p[0], p[1].trim()); }
        } catch (Exception ignored) {}
        return m;
    }
    private void saveTaken(File dir, java.util.HashMap<String, String> m) {
        try { File f = new File(dir, ".taken"); if (m.isEmpty()) { f.delete(); return; }
            StringBuilder b = new StringBuilder(); for (java.util.Map.Entry<String, String> e : m.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
            File tmp = new File(dir, ".taken.part");
            try (OutputStream os = new FileOutputStream(tmp)) { os.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(f)) tmp.delete(); } catch (Exception ignored) {}
    }
    /** 같은 번호를 다시 쓸 수 있으므로 날짜를 몰라도(null) 꼭 적어서 예전 사진의 날짜가 남지 않게 한다 */
    private void putTaken(File dir, String name, String day) {
        synchronized (takenLock) { java.util.HashMap<String, String> m = takenOf(dir); m.put(name, day == null ? "-" : day); saveTaken(dir, m); }
    }
    private void dropTaken(File dir, String name) {
        synchronized (takenLock) { java.util.HashMap<String, String> m = takenOf(dir); if (m.remove(name) != null) saveTaken(dir, m); }
    }
    /** 사진·영상 파일 안에 적힌 찍은 날 (없으면 null) */
    private static String fileDay(File f) {
        if (isVideo(f)) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try { r.setDataSource(f.getAbsolutePath()); return TakenDay.video(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), java.util.TimeZone.getDefault()); }
            catch (Throwable e) { return null; } finally { try { r.release(); } catch (Throwable ignored) {} }
        }
        try {
            ExifInterface x = new ExifInterface(f.getAbsolutePath());
            String d = TakenDay.exif(x.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            return d != null ? d : TakenDay.exif(x.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED));
        } catch (Throwable e) { return null; }
    }
    /** 갤러리 영상 안에 적힌 찍은 날 (없으면 null) */
    private String uriDay(Uri u) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try { r.setDataSource(this, u); return TakenDay.video(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE), java.util.TimeZone.getDefault()); }
        catch (Throwable e) { return null; } finally { try { r.release(); } catch (Throwable ignored) {} }
    }
    /** 고른 사진의 찍은 날: 사진 안에 적힌 날 → 파일 이름의 날 → 사진첩이 알려 주는 날 */
    private String takenDay(File f, Uri u) {
        String d = f == null ? uriDay(u) : fileDay(f);
        if (d == null && u != null) d = TakenDay.name(displayName(u), java.util.TimeZone.getDefault());
        if (d == null && u != null) try (android.database.Cursor c = getContentResolver().query(u, new String[]{MediaStore.MediaColumns.DATE_TAKEN}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) d = TakenDay.millis(c.getLong(0), java.util.TimeZone.getDefault());
        } catch (Throwable ignored) {}
        return d;
    }

    private String photosJson() {
        JSONArray a = new JSONArray();
        final java.util.HashMap<String, Long> fr = freedOf(photoPath(photoKey));
        final java.util.HashMap<String, Links.L> lk = Links.read(photoPath(photoKey));
        for (File f : photoFiles()) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("thumb", thumbUrl(photoKey, f));
                if (isVideo(f)) o.put("video", true);
                if (fr.containsKey(f.getName()) && fr.get(f.getName()) == f.length()) o.put("freed", true);
                Links.L l = lk.get(f.getName());
                if (l != null && l.stub == f.length()) { o.put("link", true); o.put("size", l.size); if (l.up) o.put("up", true); } // 갤러리 원본에 연결한 영상
                a.put(o);
            } catch (Exception ignored) {}
        }
        return a.toString();
    }

    private void pushPhotos() {
        pool.execute(() -> {
            if (destroyed) return; // 새 화면은 다른 기록을 보고 있을 수 있다
            String js = "window.chdPhotos&&window.chdPhotos(" + JSONObject.quote(photosJson()) + ")";
            runJs(js);
        });
    }

    /* ---------- 구글 드라이브: 후기씨앗/2026년 11월/06 가게이름/ 에 MD + 사진 저장 ---------- */
    private static final int REQ_DRIVE = 61;
    private static final String DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    private String pendingDriveJob = null;

    private SharedPreferences appPrefs() {
        return getSharedPreferences("chd", 0);
    }

    private void driveCb(boolean ok, JSONObject o) {
        try { o.put("ok", ok); } catch (Exception ignored) {}
        String js = "window.chdDrive&&window.chdDrive(" + JSONObject.quote(o.toString()) + ")";
        runJs(js);
    }

    private void driveFail(String msg) {
        JSONObject o = new JSONObject();
        try { o.put("error", msg); } catch (Exception ignored) {}
        driveCb(false, o);
    }

    /* ---------- 구글 연결은 한 시간이면 만료된다: 만료되면 조용히 새로 받아서 하던 일을 계속한다 (0.9.30~) ---------- */
    private static final Object tokLock = new Object();
    private static volatile String tokNow = "";
    private static final java.util.Set<String> tokOld = java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private static String tokOf(String t) { return tokOld.contains(t) ? tokNow : t; }
    private static AuthorizationRequest authReq() { return AuthorizationRequest.builder().setRequestedScopes(Arrays.asList(new Scope(DRIVE_SCOPE))).build(); }
    /** 만료된 연결을 새것으로. 사용자가 다시 허락해야 하면 null, 인터넷 문제면 IOException */
    private String tokRenew(String old) throws java.io.IOException {
        synchronized (tokLock) {
            if (tokOld.contains(old)) return tokNow; // 같이 올리던 다른 파일이 먼저 받았다
            String t = tokFresh(old);
            if (t == null || t.isEmpty() || t.equals(old)) return null;
            tokOld.add(old);
            tokNow = t;
            return t;
        }
    }
    String tokFresh(String old) throws java.io.IOException {
        final Context c = getApplicationContext();
        try { com.google.android.gms.auth.GoogleAuthUtil.clearToken(c, old); } catch (Throwable ignored) {}
        try {
            AuthorizationResult r = com.google.android.gms.tasks.Tasks.await(Identity.getAuthorizationClient(c).authorize(authReq()), 40, java.util.concurrent.TimeUnit.SECONDS);
            return r.hasResolution() ? null : r.getAccessToken();
        } catch (Exception e) { throw new java.io.IOException("renew " + e.getMessage(), e); }
    }

    void driveAuth(String job) {
        Identity.getAuthorizationClient(this).authorize(authReq())
                .addOnSuccessListener(r -> {
                    if (r.hasResolution() && r.getPendingIntent() != null) {
                        if (job != null && job.contains("\"silent\":true")) return; // 자동 백업은 화면 없이만
                        pendingDriveJob = job;
                        try {
                            startIntentSenderForResult(r.getPendingIntent().getIntentSender(), REQ_DRIVE, null, 0, 0, 0, null);
                        } catch (Exception e) {
                            driveFail("구글 연결 화면을 열 수 없어요");
                        }
                    } else {
                        driveToken(r.getAccessToken(), job);
                    }
                })
                .addOnFailureListener(e -> authFail(job));
    }
    /** 구글 연결부터 안 됐다. 인터넷이 끊긴 것이면 저장을 버리지 않고, 연결되는 대로 이어서 한다 (0.9.30~) */
    void authFail(String job) {
        if (job != null && job.contains("\"silent\":true")) return; // 뒤에서 하던 일은 조용히
        JSONObject o = new JSONObject();
        final boolean off = !online();
        try {
            JSONObject j = job == null ? new JSONObject() : new JSONObject(job);
            if (j.optString("op", "").isEmpty() && !j.optString("rid", "").isEmpty()) { o.put("rid", j.optString("rid")); o.put("name", j.optString("name", "")); o.put("queue", upWaiting()); if (off) netWait = true; }
            o.put("why", DriveUp.NET);
            o.put("error", !off ? "구글 연결에 실패했어요" : o.has("rid") ? "인터넷이 끊겨 있어요. 연결되면 이어서 올려요" : "인터넷이 끊겨 있어요");
        } catch (Exception ignored) {}
        driveCb(false, o);
    }

    void driveToken(String token, String job) {
        if (token == null || token.isEmpty()) { driveFail("구글 연결에 실패했어요"); return; }
        appPrefs().edit().putBoolean("drive", true).apply();
        if (job == null) {
            JSONObject o = new JSONObject();
            try { o.put("connected", true); } catch (Exception ignored) {}
            driveCb(true, o);
            return;
        }
        try {
            JSONObject j = new JSONObject(job);
            String op = j.optString("op", "");
            if ("backup".equals(op)) { pool.execute(() -> driveBackupRun(token, j)); return; }
            if ("restore".equals(op)) { pool.execute(() -> driveRestoreRun(token)); return; }
            if ("inbox".equals(op)) { pool.execute(() -> driveInboxRun(token)); return; }
            if ("sharePub".equals(op)) { pool.execute(() -> driveSharePub(token, j)); return; }
            if ("pick".equals(op)) { final String k = "folder".equals(j.optString("kind")) ? "folder" : "shared"; runOnUiThread(() -> openPicker(token, k)); return; }
            if ("sharedOff".equals(op)) { pool.execute(() -> driveSharedOff(token)); return; }
            if ("trash".equals(op)) { upq.execute(() -> driveTrashRun(token, j)); return; }
            if ("inboxDone".equals(op)) { final String fid = j.optString("id", ""); pool.execute(() -> { try { if (!fid.isEmpty()) driveCall(token, "DELETE", "https://www.googleapis.com/drive/v3/files/" + fid, null, null); } catch (Exception ignored) {} }); return; }
        } catch (Exception ignored) {}
        String ridW = "", nameW = "";
        try { JSONObject jw = new JSONObject(job); ridW = jw.optString("rid", jw.optString("key", "")); nameW = jw.optString("name", ""); } catch (Exception ignored) {}
        final String mark = UP_GEN.get() + "|" + job;
        if (!ridW.isEmpty() && mark.equals(upJobs.get(ridW))) return; // 화면만 다시 열린 것: 그 작업은 이미 올리는 중이다
        if (!netOk()) {
            wifiWaitAdd(ridW);
            JSONObject o = new JSONObject();
            try { o.put("op", "wait"); o.put("rid", ridW); o.put("name", nameW); } catch (Exception ignored) {}
            driveCb(false, o);
            return;
        }
        wifiWaitDone(ridW);
        stoppedDrop(ridW);
        long t0W = 0; try { t0W = new JSONObject(job).optLong("t0", 0); } catch (Exception ignored) {}
        final int gen = UP_GEN.get(); final String ridQ = ridW, nameQ = nameW; final Over w = new Over(gen, ridW, t0W);
        upLine.add(w);
        netWait = false;
        upJobs.put(ridQ, mark);
        upOn = true;
        UploadService.start(getApplicationContext(), nameW);
        upq.execute(() -> {
            upLine.remove(w);
            try { if (w.gone()) driveDropped(); else if (gen != UP_GEN.get()) driveStopped(ridQ, nameQ); else { upGenRun = gen; driveUpload(token, job); } }
            finally { upJobs.remove(ridQ, mark); if (upWaiting() == 0) UploadService.stop(); }
        });
    }

    /** 사용자가 멈춘 업로드: 화면에 알리고, 앱이 꺼져 있어도 다음에 열 때 자동으로 이어 올리지 않게 적어 둔다 */
    private void driveStopped(String rid, String name) {
        try {
            if (rid != null && !rid.isEmpty()) {
                java.util.HashSet<String> s = new java.util.HashSet<>(appPrefs().getStringSet("upStopped", new java.util.HashSet<String>()));
                s.add(rid);
                appPrefs().edit().putStringSet("upStopped", s).apply();
            }
        } catch (Exception ignored) {}
        driveDropped();
        JSONObject o = new JSONObject();
        try { o.put("stopped", true); o.put("rid", rid == null ? "" : rid); o.put("name", name == null ? "" : name); o.put("queue", upWaiting()); } catch (Exception ignored) {}
        driveCb(false, o);
    }
    /** 직접 멈췄거나 앱에서 지운 기록의 저장을 그만둔다. 드라이브에 있는 것은 그대로 두고, 마지막 것이었으면 '올리는 중' 알림도 치운다(앞의 것이 남긴 '저장했어요'는 둔다) */
    private void driveDropped() {
        if (upWaiting() != 0 || !upOn) return;
        UploadService.dropNoti = true;
        try { android.app.NotificationManager nm = upNm(); if (nm != null) nm.cancel(UP_NOTI); } catch (Exception ignored) {}
    }
    /** 다시 저장을 누른 기록은 "멈춘 기록" 목록에서 뺀다 */
    private void stoppedDrop(String rid) {
        try {
            java.util.Set<String> cur = appPrefs().getStringSet("upStopped", null);
            if (cur == null || rid == null || !cur.contains(rid)) return;
            java.util.HashSet<String> s = new java.util.HashSet<>(cur);
            s.remove(rid);
            appPrefs().edit().putStringSet("upStopped", s).apply();
        } catch (Exception ignored) {}
    }

    /** 사진 하나가 드라이브에 올라갔다(또는 이미 있었다): 화면 썸네일에 표시하고, 드라이브 파일 id도 알려 준다(0.9.30~. 다 못 올려도 다음에 이어서 하게) */
    private void upDone(String rid, String name, String id) {
        String js = "window.chdUpDone&&window.chdUpDone(" + JSONObject.quote(rid) + "," + JSONObject.quote(name) + "," + JSONObject.quote(id) + ")";
        runJs(js);
    }

    /* ---------- 업로드 알림: 앱을 나가도 진행 상황이 보이게 ---------- */
    private android.app.NotificationManager upNm() {
        android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.getNotificationChannel(UP_CH) == null)
            nm.createNotificationChannel(new android.app.NotificationChannel(UP_CH, "드라이브 업로드", android.app.NotificationManager.IMPORTANCE_LOW));
        return nm;
    }
    private static volatile boolean upOn = false; // 마지막으로 띄운 알림이 '올리는 중'인지
    private void upNoti(String title, String text, int max, int prog, boolean ongoing) {
        upOn = ongoing;
        try {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) { if (!ongoing) UploadService.dropNoti = true; return; } // 알림을 꺼 둔 폰: 끝날 때 올리는 중 알림도 남기지 않는다
            android.app.NotificationManager nm = upNm(); if (nm == null) return;
            if (!ongoing) { UploadService.dropNoti = front; if (front) { nm.cancel(UP_NOTI); return; } } // 끝난 소식은 앱을 보고 있으면 화면의 카드로, 나가 있으면 알림으로
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 7301, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP), android.app.PendingIntent.FLAG_IMMUTABLE | android.app.PendingIntent.FLAG_UPDATE_CURRENT);
            android.app.Notification.Builder b = new android.app.Notification.Builder(this, UP_CH).setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle(title).setContentText(text).setContentIntent(pi).setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing);
            if (max > 0) b.setProgress(max, prog, false); else if (ongoing) b.setProgress(0, 0, true);
            if (ongoing) b.addAction(new android.app.Notification.Action.Builder((android.graphics.drawable.Icon) null, "멈추기", UploadStopReceiver.pending(this)).build());
            synchronized (UploadService.class) { if (ongoing && UploadService.resting) return; nm.notify(UP_NOTI, b.build()); } // 쉬는 중이라고 알린 뒤에 '올리는 중'으로 덮어쓰지 않는다
        } catch (Exception ignored) {}
    }

    /** 올릴 사진: 긴 변 2048px·JPEG 88로 줄인다(블로그엔 충분, 용량 1/5~1/10). 이미 작으면 원본 */
    private static final int UP_MAX = 2048;
    private Object[] upPhoto(File f) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int w = o.outWidth, h = o.outHeight;
            boolean jpg = f.getName().toLowerCase(java.util.Locale.ROOT).matches(".*\\.(jpe?g)$");
            if (w <= 0 || h <= 0) return new Object[]{readAll(f), f.getName()};
            if (Math.max(w, h) <= UP_MAX && jpg && f.length() < 1_500_000) return new Object[]{readAll(f), f.getName()};
            int ss = 1;
            while (Math.max(w, h) / (ss * 2) >= UP_MAX) ss *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = ss;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            if (b == null) return new Object[]{readAll(f), f.getName()};
            float sc = Math.min(1f, UP_MAX / (float) Math.max(b.getWidth(), b.getHeight()));
            int rot = 0;
            try {
                int ori = new ExifInterface(f.getAbsolutePath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
                rot = ori == 6 ? 90 : ori == 3 ? 180 : ori == 8 ? 270 : 0;
            } catch (Exception ignored) {}
            if (sc < 1f || rot != 0) {
                Matrix m = new Matrix();
                if (sc < 1f) m.postScale(sc, sc);
                if (rot != 0) m.postRotate(rot);
                Bitmap b2 = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
                if (b2 != b) b.recycle();
                b = b2;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 88, out);
            b.recycle();
            return new Object[]{out.toByteArray(), f.getName().replaceAll("\\.[^.]+$", "") + ".jpg"};
        } catch (Throwable e) {
            try { return new Object[]{readAll(f), f.getName()}; } catch (Exception x) { return null; }
        }
    }

    /** 웹(hugissiat.com)에서 추가한 갈 곳: 드라이브 '후기씨앗/웹에서 추가.json'을 읽어 화면에 넘긴다. 화면이 반영한 뒤 inboxDone으로 지운다 */
    private void driveInboxRun(String token) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "inbox");
            String root = driveFind(token, "후기씨앗", "root", true);
            String fid = root == null ? null : driveFind(token, "웹에서 추가.json", root, false);
            String cfg = root == null ? null : driveFind(token, "블로그 폴더.json", root, false);
            // 공유받은 기록: 웹에서 고른 파일(공유받은 기록.json의 sources)을 읽어 온다
            String sh = root == null ? null : driveFind(token, "공유받은 기록.json", root, false);
            if (sh != null) {
                try {
                    JSONObject sc = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + sh + "?alt=media", null, null);
                    JSONArray src = sc.optJSONArray("sources"), out = new JSONArray();
                    if (src != null) for (int i = 0; i < src.length() && i < 5; i++) {
                        JSONObject e = src.optJSONObject(i); if (e == null) continue;
                        JSONObject x = new JSONObject(); x.put("id", e.optString("id")); x.put("label", e.optString("label"));
                        try { x.put("data", driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + e.optString("id") + "?alt=media", null, null)); }
                        catch (Exception ex) { x.put("error", String.valueOf(ex.getMessage()).contains("404") ? "gone" : "fail"); }
                        out.put(x);
                    }
                    o.put("shared", out);
                } catch (Exception ignored) {}
            }
            if (cfg != null) { try { o.put("cfg", driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + cfg + "?alt=media", null, null)); } catch (Exception ignored) {} }
            if (fid != null) {
                JSONObject data = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + fid + "?alt=media", null, null);
                o.put("id", fid);
                o.put("data", data);
            }
            driveCb(true, o);
        } catch (Exception e) {
            driveCb(false, o);
        }
    }

    /* ---------- 앱 안에서 드라이브 파일 고르기 (0.9.23~): 구글 선택 창을 앱 화면 위에 띄운다.
       구글 규칙상 앱은 사용자가 직접 고른 파일만 읽을 수 있어서, 공유받은 "공유 기록.json"은 이 창에서 한 번 골라야 한다 ---------- */
    private static final String PICK_HOST = "hugissiat.com";
    private View pickLayer;
    private WebView pickWeb;
    private String pickToken = "";

    private void openPicker(String token, String kind) {
        if (destroyed) return;
        closePicker();
        pickToken = token;
        final float dp = getResources().getDisplayMetrics().density;
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFFFEFAF3);
        box.setClickable(true);
        FrameLayout bar = new FrameLayout(this);
        android.widget.TextView title = new android.widget.TextView(this);
        title.setText("공유받은 기록 연결");
        title.setTextSize(16);
        title.setTextColor(0xFF26302A);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setGravity(android.view.Gravity.CENTER_VERTICAL);
        title.setPadding((int) (18 * dp), 0, 0, 0);
        android.widget.TextView close = new android.widget.TextView(this);
        close.setText("닫기");
        close.setTextSize(15);
        close.setTextColor(0xFF5F6B62);
        close.setGravity(android.view.Gravity.CENTER);
        close.setPadding((int) (18 * dp), 0, (int) (18 * dp), 0);
        close.setOnClickListener(v -> pickCancel());
        bar.addView(title, new FrameLayout.LayoutParams(-1, -1));
        bar.addView(close, new FrameLayout.LayoutParams(-2, -1, android.view.Gravity.END));
        box.addView(bar, new android.widget.LinearLayout.LayoutParams(-1, (int) (52 * dp)));

        WebView w = new WebView(this);
        WebSettings ws = w.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setSupportMultipleWindows(false);
        try { android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(w, true); } catch (Exception ignored) {}
        w.setWebViewClient(new WebViewClient() {
            private boolean handle(Uri u) {
                if (u == null || !"https".equals(u.getScheme()) || !PICK_HOST.equals(u.getHost())) return false;
                String p = u.getPath() == null ? "" : u.getPath();
                if (!p.startsWith("/pick-done")) return false;
                pickDone(u);
                return true;
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                if (!req.isForMainFrame()) return false; // 구글 선택 창(안쪽 틀)은 그대로 둔다
                Uri u = req.getUrl();
                if (handle(u)) return true;
                String p = u.getPath() == null ? "" : u.getPath();
                boolean pick = "https".equals(u.getScheme()) && PICK_HOST.equals(u.getHost()) && ("/pick".equals(p) || "/pick.html".equals(p));
                return !pick; // 고르기 화면 말고는 이 창에서 열지 않는다
            }
            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
                try { handle(Uri.parse(url)); } catch (Exception ignored) {}
            }
        });
        box.addView(w, new android.widget.LinearLayout.LayoutParams(-1, 0, 1f));
        ((android.view.ViewGroup) web.getParent()).addView(box, new FrameLayout.LayoutParams(-1, -1));
        pickLayer = box;
        pickWeb = w;
        w.loadUrl("https://" + PICK_HOST + "/pick?k=" + kind + "#t=" + Uri.encode(token));
    }

    private void closePicker() {
        final View layer = pickLayer;
        final WebView w = pickWeb;
        pickLayer = null;
        pickWeb = null;
        pickToken = "";
        if (layer == null) return;
        try { ((android.view.ViewGroup) layer.getParent()).removeView(layer); } catch (Exception ignored) {}
        if (w != null) new Handler(Looper.getMainLooper()).post(() -> { try { w.stopLoading(); w.destroy(); } catch (Exception ignored) {} });
    }

    private void pickCancel() {
        if (pickLayer == null) return;
        closePicker();
        JSONObject o = new JSONObject();
        try { o.put("op", "pick"); o.put("cancel", true); } catch (Exception ignored) {}
        driveCb(true, o);
    }

    private void pickDone(Uri u) {
        if (pickLayer == null) return;
        final String token = pickToken;
        final boolean ok = "1".equals(u.getQueryParameter("ok"));
        final String id = u.getQueryParameter("id");
        final boolean viaWeb = "1".equals(u.getQueryParameter("web"));
        if (viaWeb) { // 선택 창이 안 뜨는 폰: 브라우저에서 고르게 한다
            pickCancel();
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://hugissiat.com/settings#shared"))); } catch (Exception ignored) {}
            return;
        }
        if (!ok || id == null || !id.matches("[A-Za-z0-9_-]{10,}")) { pickCancel(); return; }
        closePicker();
        pool.execute(() -> driveSharedLink(token, id));
    }

    /** 후기씨앗/공유받은 기록.json: 내가 보고 있는 공유 기록 파일 목록 (웹 설정과 같은 파일) */
    private void writeSharedCfg(String token, JSONArray sources) throws Exception {
        String root = driveFolder(token, "후기씨앗", "root");
        JSONObject c = new JSONObject();
        c.put("v", 1);
        c.put("sources", sources);
        byte[] b = c.toString().getBytes(StandardCharsets.UTF_8);
        String fid = driveFind(token, "공유받은 기록.json", root, false);
        if (fid != null) driveCall(token, "PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + fid + "?uploadType=media", "application/json; charset=UTF-8", b);
        else driveCreate(token, root, "공유받은 기록.json", "application/json; charset=UTF-8", b);
    }

    /** 고른 "공유 기록.json"을 확인하고 연결한 뒤, 바로 읽어 와 기록 탭에 보여 준다 */
    private void driveSharedLink(String token, String id) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "pick");
            JSONObject d;
            try { d = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + id + "?alt=media&supportsAllDrives=true", null, null); }
            catch (Exception e) { o.put("error", "파일을 읽지 못했어요. 다시 골라 주세요"); driveCb(false, o); return; }
            if (d == null || d.optJSONArray("records") == null) { o.put("error", "후기씨앗 공유 기록 파일이 아니에요"); driveCb(false, o); return; }
            String label = d.optString("label", "");
            JSONObject src = new JSONObject();
            src.put("id", id);
            src.put("label", label);
            src.put("at", System.currentTimeMillis());
            writeSharedCfg(token, new JSONArray().put(src)); // 무료: 1명
            o.put("label", label);
            driveCb(true, o);
            driveInboxRun(token);
        } catch (Exception e) {
            try { o.put("error", "연결하지 못했어요. 잠시 뒤 다시 해 주세요"); } catch (Exception ignored) {}
            driveCb(false, o);
        }
    }

    private void driveSharedOff(String token) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "sharedOff");
            writeSharedCfg(token, new JSONArray());
            driveCb(true, o);
            driveInboxRun(token);
        } catch (Exception e) {
            driveCb(false, o);
        }
    }

    /** 내 기록 공유: 후기씨앗/공유 기록.json 갱신, email이 있으면 후기씨앗 폴더를 보기 권한으로 공유, unshare면 공유 해제 */
    private void driveSharePub(String token, JSONObject j) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "sharePub");
            String root = driveFolder(token, "후기씨앗", "root");
            String data = j.optString("json", "");
            if (!data.isEmpty()) {
                byte[] b = data.getBytes(StandardCharsets.UTF_8);
                String fid = driveFind(token, "공유 기록.json", root, false);
                if (fid != null) driveCall(token, "PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + fid + "?uploadType=media", "application/json; charset=UTF-8", b);
                else fid = driveCreate(token, root, "공유 기록.json", "application/json; charset=UTF-8", b);
                o.put("fileId", fid);
            }
            String email = j.optString("email", "").trim();
            if (!email.isEmpty()) {
                if (j.optBoolean("unshare", false)) {
                    JSONObject ps = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + root + "/permissions?fields=permissions(id,emailAddress,role)", null, null);
                    JSONArray a = ps.optJSONArray("permissions");
                    if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject p = a.getJSONObject(i);
                        if (email.equalsIgnoreCase(p.optString("emailAddress")) && !"owner".equals(p.optString("role"))) driveCall(token, "DELETE", "https://www.googleapis.com/drive/v3/files/" + root + "/permissions/" + p.optString("id"), null, null); }
                    o.put("unshared", email);
                } else {
                    JSONObject p = new JSONObject(); p.put("role", "reader"); p.put("type", "user"); p.put("emailAddress", email);
                    String msg = "후기씨앗 기록을 공유했어요. 후기씨앗 앱의 내 정원 > 저장·공유 > 기록 공유 > 공유받은 기록 연결에서 '공유 기록.json'을 한 번 고르면 기록 탭에서 볼 수 있어요.";
                    driveCall(token, "POST", "https://www.googleapis.com/drive/v3/files/" + root + "/permissions?sendNotificationEmail=true&emailMessage=" + URLEncoder.encode(msg, "UTF-8"), "application/json; charset=UTF-8", p.toString().getBytes(StandardCharsets.UTF_8));
                    o.put("shared", email);
                }
            }
            driveCb(true, o);
        } catch (Exception e) {
            try { o.put("error", String.valueOf(e.getMessage()).contains("HTTP 400") ? "이메일을 확인해 주세요 (구글 계정이어야 해요)" : "공유하지 못했어요"); } catch (Exception ignored) {}
            driveCb(false, o);
        }
    }

    private static String q(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    interface Bytes { void on(long n) throws java.io.IOException; }
    private volatile long progT = 0;
    /** 이번 작업에서 새로 올리지 않아도 됐던 양: 화면이 남은 시간을 잴 때 뺀다 */
    private final java.util.concurrent.atomic.AtomicLong progSkip = new java.util.concurrent.atomic.AtomicLong(0);
    /** 드라이브 작업 진행률을 화면에 알린다 (op: save/backup/restore) */
    private void driveProg(String op, boolean silent, String stage, int i, int n, long done, long total, boolean force) {
        if (silent) return;
        long now = System.currentTimeMillis();
        if (!force && now - progT < 180) return;
        progT = now;
        try {
            JSONObject o = new JSONObject();
            o.put("op", op); o.put("stage", stage); o.put("i", i); o.put("n", n); o.put("done", done); o.put("total", total);
            if ("save".equals(op)) { o.put("rid", upRid); o.put("name", upName); o.put("queue", upWaiting()); o.put("bytes", true); o.put("skip", progSkip.get()); }
            String js = "window.chdProgress&&window.chdProgress(" + JSONObject.quote(o.toString()) + ")";
            runJs(js);
        } catch (Exception ignored) {}
    }

    private JSONObject driveCall(String token, String method, String url, String ctype, byte[] body) throws Exception {
        return driveCall(token, method, url, ctype, body, null);
    }

    /** 드라이브가 거절한 답 */
    private static final class DriveHttp extends Exception { final int code; final String body; DriveHttp(int code, String body) { super("HTTP " + code + " " + body); this.code = code; this.body = body; } }
    /** 구글 주소. 시험할 때만 바꿔 끼운다 */
    String api() { return "https://www.googleapis.com"; }

    /** 연결이 만료됐으면 새로 받아서, 드라이브가 바쁘면 잠깐 쉬었다, 읽기만 하는 요청은 끊겨도 다시 한다 */
    private JSONObject driveCall(String token, String method, String url, String ctype, byte[] body, Bytes cb) throws Exception {
        String t = tokOf(token);
        for (int n = 0; ; n++) {
            try { return driveCall1(t, method, url, ctype, body, cb); }
            catch (DriveHttp e) {
                String nt = e.code == 401 && n < 3 ? tokRenew(t) : null;
                if (nt != null) { t = nt; continue; }
                if (n >= 3 || !DriveUp.busy(e.code, e.body)) throw e;
                Thread.sleep(1000L << n);
            } catch (DriveUp.Fail e) { throw e;
            } catch (java.io.IOException e) {
                if (n >= 2 || !"GET".equals(method)) throw e;
                Thread.sleep(800L << n);
            }
        }
    }

    private JSONObject driveCall1(String token, String method, String url, String ctype, byte[] body, Bytes cb) throws Exception {
        url = url.replace("https://www.googleapis.com", api());
        // 공유받은 폴더가 공유 드라이브에 있어도 되게
        if (url.contains("/drive/v3/files") && !url.contains("supportsAllDrives")) {
            url += (url.contains("?") ? "&" : "?") + "supportsAllDrives=true";
            if (url.contains("files?") && url.contains("q=")) url += "&includeItemsFromAllDrives=true";
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setRequestProperty("Authorization", "Bearer " + token);
        if ("PATCH".equals(method)) {
            c.setRequestMethod("POST");
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        } else {
            c.setRequestMethod(method);
        }
        final DriveUp.Watch w = new DriveUp.Watch(c, this::netId, 60_000, 8_000);
        try { return driveSend(c, w, ctype, body, cb); } finally { w.done(); }
    }

    private JSONObject driveSend(HttpURLConnection c, DriveUp.Watch w, String ctype, byte[] body, Bytes cb) throws Exception {
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", ctype);
            c.setFixedLengthStreamingMode(body.length);
            try (OutputStream os = c.getOutputStream()) {
                int off = 0;
                while (off < body.length) {
                    int len = Math.min(32768, body.length - off);
                    os.write(body, off, len);
                    off += len;
                    w.tick();
                    if (cb != null) cb.on(off);
                }
            }
        }
        w.sent();
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (in != null) {
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            in.close();
        }
        String s = out.toString("UTF-8");
        if (code >= 400) throw new DriveHttp(code, s);
        return s.isEmpty() ? new JSONObject() : new JSONObject(s);
    }

    private String driveFind(String token, String name, String parent, boolean folder) throws Exception {
        String qs = "name = '" + q(name) + "' and '" + parent + "' in parents and trashed = false"
                + (folder ? " and mimeType = 'application/vnd.google-apps.folder'" : "");
        JSONObject r = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files?fields=files(id)&spaces=drive&q="
                + URLEncoder.encode(qs, "UTF-8"), null, null);
        JSONArray a = r.optJSONArray("files");
        return a != null && a.length() > 0 ? a.getJSONObject(0).getString("id") : null;
    }

    private String driveFolder(String token, String name, String parent) throws Exception {
        String id = driveFind(token, name, parent, true);
        return id != null ? id : driveMkdir(token, name, parent);
    }

    /** 이 기록의 폴더를 만든다. 이름이 같은 폴더가 있어도 이 기록이 올린 것이 아니면 쓰지 않고 번호를 붙인다 (0.9.30~).
     *  앱에서 지운 기록('드라이브엔 남겨두기')이나 앱을 새로 깔기 전의 기록이 남긴 폴더인데, 그대로 쓰면 그 글을 덮어쓰고
     *  이름이 같은 사진은 올리지 않고 나머지는 '앱에서 뺀 것'으로 알고 휴지통으로 보낸다 */
    private String driveOwnFolder(String token, String leaf, String parent, JSONObject job, boolean cut) throws Exception {
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        JSONObject known = job.optJSONObject("files");
        if (known != null) for (java.util.Iterator<String> it = known.keys(); it.hasNext(); ) ids.add(known.optString(it.next()));
        for (int i = 1; ; i++) {
            String nm = i == 1 ? leaf : leaf + " (" + i + ")", have = i > 99 ? null : driveFind(token, nm, parent, true);
            if (have == null) return driveMkdir(token, nm, parent);
            java.util.HashMap<String, String> inF = new java.util.HashMap<>();
            driveFiles(token, have, inF);
            java.util.Set<String> in = inF.keySet();
            // 비어 있거나, 이 기록이 올린 파일이 있거나, 0.9.29까지의 앱이 처음 저장하다 끊긴 것(cut)이면 이 기록의 폴더다
            if (in.isEmpty() || !java.util.Collections.disjoint(in, ids) || cut && ids.isEmpty()) return have;
        }
    }
    /** 만든 폴더 이름이 leaf이거나 leaf에 번호를 붙인 것인지 */
    private static boolean sameLeaf(String cur, String leaf) { return cur.equals(leaf) || cur.startsWith(leaf + " (") && cur.substring(leaf.length()).matches(" \\(\\d{1,2}\\)"); }

    private String driveMkdir(String token, String name, String parent) throws Exception {
        JSONObject m = new JSONObject();
        m.put("name", name);
        m.put("mimeType", "application/vnd.google-apps.folder");
        m.put("parents", new JSONArray().put(parent));
        return driveCall(token, "POST", "https://www.googleapis.com/drive/v3/files?fields=id",
                "application/json; charset=UTF-8", m.toString().getBytes(StandardCharsets.UTF_8)).getString("id");
    }

    private String driveCreate(String token, String parent, String name, String mime, byte[] data) throws Exception {
        return driveCreate(token, parent, name, mime, data, null);
    }

    private String driveCreate(String token, String parent, String name, String mime, byte[] data, Bytes cb) throws Exception {
        String bd = "chd" + System.nanoTime();
        JSONObject m = new JSONObject();
        m.put("name", name);
        m.put("parents", new JSONArray().put(parent));
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(("--" + bd + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + m + "\r\n--" + bd
                + "\r\nContent-Type: " + mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        b.write(data);
        b.write(("\r\n--" + bd + "--").getBytes(StandardCharsets.UTF_8));
        byte[] all = b.toByteArray();
        final long head = all.length - data.length;
        return driveCall(token, "POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
                "multipart/related; boundary=" + bd, all, cb == null ? null : n -> cb.on(Math.max(0, Math.min(data.length, n - head)))).optString("id", "");
    }

    /** 폴더 안 파일들: 이름 → id (하위 폴더 제외) */
    private java.util.LinkedHashMap<String, String> driveFiles(String token, String parent) throws Exception { return driveFiles(token, parent, new java.util.HashMap<>()); }
    /** byId에는 id → 이름을 적는다. 순서를 바꿔 이름을 고치다 끊기면 이름이 같은 파일이 둘일 수 있는데, 이름 → id에는 하나만 남는다 */
    private java.util.LinkedHashMap<String, String> driveFiles(String token, String parent, java.util.Map<String, String> byId) throws Exception {
        java.util.LinkedHashMap<String, String> m = new java.util.LinkedHashMap<>();
        String page = null;
        do {
            String q = URLEncoder.encode("'" + parent + "' in parents and trashed = false and mimeType != 'application/vnd.google-apps.folder'", "UTF-8");
            JSONObject r = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files?pageSize=1000&fields=nextPageToken,files(id,name)&spaces=drive&q=" + q
                    + (page != null ? "&pageToken=" + URLEncoder.encode(page, "UTF-8") : ""), null, null);
            JSONArray a = r.optJSONArray("files");
            if (a != null) for (int i = 0; i < a.length(); i++) { JSONObject f = a.getJSONObject(i); m.put(f.optString("name"), f.optString("id")); byId.put(f.optString("id"), f.optString("name")); }
            page = r.optString("nextPageToken", null);
            if (page != null && page.isEmpty()) page = null;
        } while (page != null);
        return m;
    }
    /** 휴지통으로 (30일 안에 드라이브에서 되살릴 수 있음) */
    private void driveTrash(String token, String id) throws Exception {
        driveCall(token, "PATCH", "https://www.googleapis.com/drive/v3/files/" + id + "?fields=id", "application/json; charset=UTF-8", "{\"trashed\":true}".getBytes(StandardCharsets.UTF_8));
    }
    private void driveRename(String token, String id, String name) throws Exception {
        JSONObject m = new JSONObject(); m.put("name", name);
        driveCall(token, "PATCH", "https://www.googleapis.com/drive/v3/files/" + id + "?fields=id", "application/json; charset=UTF-8", m.toString().getBytes(StandardCharsets.UTF_8));
    }
    private static final java.util.regex.Pattern PHOTO_RE = java.util.regex.Pattern.compile("^\\d{4}-\\d{2}-\\d{2} .+ \\d{2,3}( \\(\\d+\\))?\\.(jpe?g|png|heic|heif|webp|gif|mp4|mov|3gp|3g2|webm|mkv|m4v|avi)$", java.util.regex.Pattern.CASE_INSENSITIVE);

    /** 기록 폴더를 휴지통으로 (앱에서 기록을 지울 때 사용자가 고르면) */
    private void driveTrashRun(String token, JSONObject job) {
        JSONObject o = new JSONObject();
        try {
            o.put("op", "trash"); o.put("rid", job.optString("rid", ""));
            String fid = job.optString("folderId", "");
            if (fid.isEmpty()) throw new Exception("no folder");
            driveTrash(token, fid);
            driveCb(true, o);
        } catch (Exception e) { driveCb(false, o); }
    }

    private static byte[] readAll(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    /* ---------- 올리기: 끊기면 기다렸다 이어서, 하나가 안 돼도 나머지는 계속 (0.9.30~) ---------- */
    /** 잇달아 이만큼 실패하면 그만둔다. 쉬는 시간까지 더하면 8분쯤 기다리는 셈 */
    private static final int UP_MISS = 12;
    private static UpMem upMem = null;
    private static synchronized UpMem upMem(Context c) { if (upMem == null) upMem = new UpMem(new File(c.getFilesDir(), "upmem.txt")); return upMem; }

    /** 올리는 동안 화면이 꺼져도 폰이 잠들지 않게 붙잡는다. 10분 동안 아무것도 못 올리면 저절로 풀린다 */
    private static final Object wakeSync = new Object();
    private static android.os.PowerManager.WakeLock wake = null;
    private static long wakeT = 0;
    private void awake(boolean on) {
        synchronized (wakeSync) {
            try {
                if (wake == null) { wake = ((android.os.PowerManager) getSystemService(Context.POWER_SERVICE)).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "hugissiat:upload"); wake.setReferenceCounted(false); }
                long now = android.os.SystemClock.elapsedRealtime();
                if (on) { if (!wake.isHeld() || now - wakeT > 60_000) { wakeT = now; wake.acquire(10 * 60_000L); } }
                else if (wake.isHeld()) wake.release();
            } catch (Exception ignored) {}
        }
    }

    /** 하루 시간이 끝나 쉴 때(UploadService.onTimeout): 폰을 깨워 두던 것을 놓는다 */
    static void letGo() { synchronized (wakeSync) { try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception ignored) {} } }

    /** 하던 저장을 그만둬야 하는지: 사용자가 멈췄거나(gen), 맡긴 뒤에 그 기록을 앱에서 지웠다(t0) */
    private static final class Over {
        final int gen; final String key; final long t0;
        Over(int gen, String key, long t0) { this.gen = gen; this.key = key; this.t0 = t0; }
        boolean gone() { return isDropped(key, t0); }
        void check() throws DriveUp.Fail { if (gen != UP_GEN.get() || gone()) throw new DriveUp.Fail(DriveUp.STOP, "stopped"); }
    }

    /** 마지막으로 해 본 때의 연결과, 그 연결로 잇달아 실패한 수 */
    private static final class Tried { String net = null; int n = 0; }

    /** 올리는 동안의 문지기: 그만둬야 하는지, 지금 연결로 올려도 되는지 본다 */
    private final class UpGate implements DriveUp.Gate {
        final Over over;
        final Runnable idle; // 연결을 기다리는 동안 화면에 알리기
        private volatile long at = 0;
        UpGate(Over over, Runnable idle) { this.over = over; this.idle = idle; }
        private void nap(long ms) throws DriveUp.Fail {
            over.check();
            try { Thread.sleep(ms); } catch (InterruptedException e) { throw new DriveUp.Fail(DriveUp.STOP, "interrupted"); }
        }
        @Override public void check() throws DriveUp.Fail {
            over.check();
            long now = android.os.SystemClock.elapsedRealtime();
            if (now - at < 1500) return;
            // '와이파이에서만 올리기'인데 와이파이가 끊겼으면 3분까지 기다려 보고, 안 돌아오면 다음 와이파이로 미룬다
            for (long end = now + 180_000; !netOk(); ) { if (android.os.SystemClock.elapsedRealtime() > end) throw new DriveUp.Fail(DriveUp.WAIT, "wifi"); idle.run(); nap(1000); }
            at = android.os.SystemClock.elapsedRealtime();
        }
        @Override public String net() { return netId(); }
        private final ThreadLocal<Tried> tried = new ThreadLocal<>();
        /** 2초, 4초, 8초 … 60초. 해 본 뒤로 연결이 달라졌으면(돌아왔거나, 와이파이로 옮겼거나, 이제야 인터넷이 됨) 더 쉬지 않고,
         *  쉬는 시간도 처음부터 다시 센다. 막 붙은 연결은 아직 안 될 때가 많아서 폰이 확인할 때까지 3초만 기다려 준다 */
        @Override public void rest(int miss) throws DriveUp.Fail {
            Tried t = tried.get();
            if (t == null) tried.set(t = new Tried());
            final long t0 = android.os.SystemClock.elapsedRealtime();
            String cur = netNow();
            if (t.net == null) t.net = cur;
            t.n++;
            final long end = t0 + Math.min(60_000L, 1000L << Math.min(6, Math.min(miss, t.n)));
            long seen = 0; // 달라진 연결을 처음 본 때
            while (true) {
                final long now = android.os.SystemClock.elapsedRealtime();
                if (cur.isEmpty()) { seen = 0; idle.run(); }
                else if (!cur.equals(t.net)) {
                    if (seen == 0) seen = now;
                    if (now - t0 >= 1000 && (cur.endsWith("+") || now - seen >= 3000)) break;
                }
                if (now >= end) break;
                nap(400);
                cur = netNow();
            }
            if (!cur.isEmpty() && !cur.equals(t.net)) t.n = 0;
            t.net = cur;
            at = 0;
            check();
        }
    }

    private DriveUp.Src srcOf(File f) {
        final long n = f.length();
        return new DriveUp.Src() {
            @Override public long size() { return n; }
            @Override public InputStream open(long from) throws java.io.IOException { FileInputStream in = new FileInputStream(f); if (from > 0) in.getChannel().position(from); return in; }
        };
    }
    /** 갤러리 원본. 지워졌거나 못 읽으면 gone */
    private DriveUp.Src srcOf(Uri u) throws DriveUp.Fail {
        final long n = uriSize(u);
        if (n <= 0) throw new DriveUp.Fail(DriveUp.GONE, "원본이 없음");
        return new DriveUp.Src() {
            @Override public long size() { return n; }
            @Override public InputStream open(long from) throws java.io.IOException {
                android.os.ParcelFileDescriptor p = getContentResolver().openFileDescriptor(u, "r");
                if (p == null) throw new java.io.FileNotFoundException(u.toString());
                FileInputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(p);
                if (from > 0) in.getChannel().position(from);
                return in;
            }
        };
    }

    /** 사진 하나: 작아서 한 번에 보낸다. 끊기면 다시 하되, 답만 못 받은 것일 수 있으니 이미 올라갔는지부터 본다 */
    private String upSmall(String token, String folder, String name, String mime, byte[] data, DriveUp.Gate gate, Bytes cb) throws Exception {
        for (int miss = 0; ; ) {
            gate.check();
            try {
                if (miss > 0) { String have = driveFind(token, name, folder, false); if (have != null) return have; }
                return driveCreate(token, folder, name, mime, data, cb);
            } catch (DriveUp.Fail e) { throw e;
            } catch (java.io.IOException e) { if (++miss > UP_MISS) throw new DriveUp.Fail(DriveUp.NET, String.valueOf(e.getMessage()));
            } catch (DriveHttp e) { if (!DriveUp.busy(e.code, e.body) || ++miss > UP_MISS) throw e; }
            gate.rest(miss);
        }
    }

    /** 못 올린 까닭 가리기 */
    private static DriveUp.Fail upWhy(Throwable e) {
        if (e instanceof DriveUp.Fail) return (DriveUp.Fail) e;
        if (e instanceof DriveHttp) {
            DriveHttp h = (DriveHttp) e;
            return new DriveUp.Fail(h.code == 401 ? DriveUp.AUTH : DriveUp.full(h.code, h.body) ? DriveUp.FULL : DriveUp.busy(h.code, h.body) ? DriveUp.NET : DriveUp.HTTP, h.getMessage());
        }
        return new DriveUp.Fail(e instanceof java.io.IOException ? DriveUp.NET : DriveUp.HTTP, String.valueOf(e.getMessage()));
    }

    private volatile long upNotiT = 0;
    private void upNotiProg(String who, int i, int n, long done, long total, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - upNotiT < 1000) return;
        upNotiT = now;
        awake(!UploadService.resting);
        upNoti("드라이브에 올리는 중", who + " · 사진/영상 " + i + " / " + n, 1000, (int) (done * 1000 / Math.max(1, total)), true);
    }

    /** 기록 하나를 드라이브와 맞춘다: 폴더(이름·위치), 후기 소스 MD, 사진·영상(새로 올리기·이름 맞추기·빠진 건 휴지통), 가이드 */
    private void driveUpload(String token, String jobJson) {
        for (int k = 0; driveUpload1(token, jobJson, k < 2); k++) {
            awake(!UploadService.resting);
            final int g = upGenRun; // 기다리는 동안 멈추기를 누르면 바로 다시 들어가서 멈춤으로 끝낸다
            for (long end = android.os.SystemClock.elapsedRealtime() + (5000L << k); android.os.SystemClock.elapsedRealtime() < end && g == UP_GEN.get(); )
                try { Thread.sleep(300); } catch (InterruptedException e) { break; }
        }
    }

    /** true: 조금 있다가 처음부터 다시 훑어야 한다(올라간 것은 건너뛴다). retry가 false면 그러지 않고 실패로 알린다 */
    private boolean driveUpload1(String token, String jobJson, boolean retry) {
        final int gen0 = upGenRun; // 이 업로드가 시작할 때의 번호. 달라지면 사용자가 멈춘 것
        String rid = "", name = "";
        Over over = null;
        awake(true);
        try {
            JSONObject job = new JSONObject(jobJson);
            rid = job.optString("rid", job.optString("key", ""));
            name = job.optString("name", "");
            upRid = rid; upName = name;
            final Over ov = over = new Over(gen0, rid, job.optLong("t0", 0));
            ov.check();
            progSkip.set(0);
            if (!netOk()) throw new DriveUp.Fail(DriveUp.WAIT, "wifi"); // 줄 서 있는 사이 와이파이가 끊겼다
            final boolean mirror = job.optBoolean("mirror", false);
            JSONArray path = job.getJSONArray("path");
            byte[] md = job.optString("md", "").getBytes(StandardCharsets.UTF_8);
            // 지금 있는 사진·영상과 그 크기. 진행률은 개수가 아니라 크기로 잰다(영상 하나가 사진 백 장만 하다)
            final File pdir = photoDirOf(job.optString("key", photoKey));
            final File[] photos; final Links.L[] lk; final long[] wt, len0, mod0;
            final long unit = 100_000;
            long sum = unit;
            synchronized (photoLock) {
                photos = photoFilesOf(job.optString("key", photoKey));
                lk = new Links.L[photos.length]; wt = new long[photos.length]; len0 = new long[photos.length]; mod0 = new long[photos.length];
                java.util.HashMap<String, Links.L> lm = Links.read(pdir);
                for (int k = 0; k < photos.length; k++) {
                    Links.L l = lm.get(photos[k].getName());
                    len0[k] = photos[k].length(); mod0[k] = photos[k].lastModified();
                    if (l != null && l.stub == len0[k]) lk[k] = l;
                    wt[k] = Math.max(1, lk[k] != null ? l.size : isVideo(photos[k]) ? photos[k].length() : Math.min(photos[k].length(), 700_000));
                    sum += wt[k];
                }
            }
            ov.check(); // 읽은 뒤에 본다: 지우는 쪽은 표시부터 하고 파일을 지우므로, 여기를 지나면 위에서 읽은 것이 온전하다
            final int pn = photos.length;
            final long allB = sum;
            final String nmShow = name.isEmpty() ? "기록" : name;
            final String ridF = rid;
            driveProg("save", false, "prep", 0, pn, 0, allB, true);
            upNoti("드라이브에 올리는 중", nmShow, 0, 0, true);
            // 1) 폴더: 알고 있는 폴더면 이름·위치만 바꾸고, 없으면 경로대로 찾거나 만든다
            //    base가 있으면 (블로그별 공유 폴더) 그 폴더 아래에 만든다
            String base = job.optString("base", "");
            if (!base.isEmpty()) {
                JSONObject bi = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + base + "?fields=id,trashed,capabilities(canAddChildren)", null, null);
                JSONObject cap = bi.optJSONObject("capabilities");
                if (bi.optBoolean("trashed", false) || (cap != null && !cap.optBoolean("canAddChildren", true))) throw new Exception("공유 폴더에 저장할 권한이 없어요");
            }
            String parent = base.isEmpty() ? "root" : base;
            for (int i = 0; i < path.length() - 1; i++) {
                String nm = path.getString(i).replaceAll("[\\\\/]", "_").trim();
                if (!nm.isEmpty()) parent = driveFolder(token, nm, parent);
            }
            String leaf = path.length() > 0 ? path.getString(path.length() - 1).replaceAll("[\\\\/]", "_").trim() : "기록";
            //    화면이 폴더를 알게 되기 전에 끊긴 것은 앱이 적어 둔 것(upFolder)으로 잇는다
            String folder = null;
            final String fk = "upFolder:" + rid, jobF = job.optString("folderId", ""), madeF = appPrefs().getString(fk, "");
            for (String knownF : new String[]{jobF, madeF}) {
                if (folder != null || knownF.isEmpty()) continue;
                try {
                    JSONObject fi = driveCall(token, "GET", "https://www.googleapis.com/drive/v3/files/" + knownF + "?fields=id,name,parents,trashed", null, null);
                    if (!fi.optBoolean("trashed", false)) {
                        folder = knownF;
                        JSONArray ps = fi.optJSONArray("parents");
                        boolean inParent = false; StringBuilder rm = new StringBuilder();
                        if (ps != null) for (int i = 0; i < ps.length(); i++) { String p = ps.optString(i); if (p.equals(parent)) inParent = true; else { if (rm.length() > 0) rm.append(','); rm.append(p); } }
                        final String cur = fi.optString("name"); final boolean same = sameLeaf(cur, leaf); // 번호를 붙여 만든 폴더는 그 이름을 그대로 둔다
                        if (!same || !inParent) {
                            JSONObject m = new JSONObject(); m.put("name", same ? cur : leaf);
                            String q = "?fields=id" + (inParent ? "" : "&addParents=" + parent + (rm.length() > 0 ? "&removeParents=" + rm : ""));
                            driveCall(token, "PATCH", "https://www.googleapis.com/drive/v3/files/" + folder + q, "application/json; charset=UTF-8", m.toString().getBytes(StandardCharsets.UTF_8));
                        }
                    }
                } catch (java.io.IOException e) { throw e; // 잠깐 끊긴 것을 폴더가 없어진 것으로 알고 새로 만들면 안 된다
                } catch (Exception e) { if (!DriveUp.HTTP.equals(upWhy(e).why)) throw e; folder = null; }
            }
            // 올라간 것이 있는데(part) 폴더를 아무도 모르면 폴더를 적어 두지 않던 예전 앱이 하다 끊긴 것이다
            if (folder == null) folder = driveOwnFolder(token, leaf, parent, job, jobF.isEmpty() && madeF.isEmpty() && job.optInt("part", 0) > 0);
            if (!folder.equals(jobF)) {
                appPrefs().edit().putString(fk, folder).commit();
                if (ov.gone()) appPrefs().edit().remove(fk).apply(); // 그 사이 앱에서 지웠다
            } else if (appPrefs().contains(fk)) appPrefs().edit().remove(fk).apply();
            ov.check();
            final String folderF = folder;
            final java.util.HashMap<String, String> byId = new java.util.HashMap<>();
            final java.util.LinkedHashMap<String, String> list = driveFiles(token, folder, byId);
            // 2) 후기 소스 MD (이름이 바뀌었으면 예전 MD는 휴지통)
            String mdName = job.optString("mdName", "후기 소스.md").replaceAll("[\\\\/:*?\"<>|]", "_");
            ov.check();
            driveProg("save", false, "md", 0, pn, 0, allB, true);
            String mdId = list.get(mdName);
            if (mdId != null) driveCall(token, "PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + mdId + "?uploadType=media", "text/markdown; charset=UTF-8", md);
            else driveCreate(token, folder, mdName, "text/markdown; charset=UTF-8", md);
            if (mirror) for (java.util.Map.Entry<String, String> e : list.entrySet())
                if (e.getKey().toLowerCase(java.util.Locale.ROOT).endsWith(".md") && !e.getKey().equals(mdName)) { try { driveTrash(token, e.getValue()); } catch (Exception ignored) {} }
            // 3) 캠페인 가이드
            String gText = job.optString("guideText", "").trim();
            File[] gFiles = guideFilesOf(job.optString("guideKey", job.optString("key", "")));
            ov.check();
            boolean guideFail = false;
            try {
                String gf = (gText.isEmpty() && gFiles.length == 0) ? null : driveFolder(token, "가이드", folder);
                if (gf == null && mirror) { String old = driveFind(token, "가이드", folder, true); if (old != null) driveTrash(token, old); }
                if (gf != null) {
                    driveProg("save", false, "guide", 0, pn, unit, allB, true);
                    java.util.LinkedHashMap<String, String> gl = driveFiles(token, gf);
                    if (!gText.isEmpty()) {
                        byte[] gt = gText.getBytes(StandardCharsets.UTF_8);
                        String gid = gl.get("가이드.txt");
                        if (gid != null) driveCall(token, "PATCH", "https://www.googleapis.com/upload/drive/v3/files/" + gid + "?uploadType=media", "text/plain; charset=UTF-8", gt);
                        else driveCreate(token, gf, "가이드.txt", "text/plain; charset=UTF-8", gt);
                    }
                    java.util.HashSet<String> keepG = new java.util.HashSet<>();
                    if (!gText.isEmpty()) keepG.add("가이드.txt");
                    for (File g : gFiles) {
                        keepG.add(g.getName());
                        if (gl.containsKey(g.getName())) continue;
                        if (g.length() > 40L * 1024 * 1024) { guideFail = true; continue; }
                        String ext = g.getName().replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
                        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                        driveCreate(token, gf, g.getName(), mime == null ? "application/octet-stream" : mime, readAll(g));
                    }
                    if (mirror) for (java.util.Map.Entry<String, String> e : gl.entrySet()) if (!keepG.contains(e.getKey())) { try { driveTrash(token, e.getValue()); } catch (Exception ignored) {} }
                }
            } catch (Throwable ge) { guideFail = true; }
            // 4) 사진·영상: 알던 파일은 이름만 맞추고, 없는 것만 올린다. 하나가 안 돼도 나머지는 계속 올린다
            final String prefix = job.optString("prefix", "").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
            JSONObject known = job.optJSONObject("files");
            final JSONObject names = job.optJSONObject("names"); // {"01.jpg":"2025-09-14 카시트 01"} (0.9.29~, 키워드 기록)
            final java.util.concurrent.ConcurrentHashMap<String, String> map = new java.util.concurrent.ConcurrentHashMap<>();
            final java.util.HashSet<String> mine = new java.util.HashSet<>(); // 앱이 다른 사진 것으로 알고 있는 파일은 이름이 같아도 쓰지 않는다
            if (known != null) for (File f : photos) { String x = known.optString(f.getName(), ""); if (byId.containsKey(x)) mine.add(x); }
            final long[] part = new long[pn];
            final java.util.concurrent.atomic.AtomicLong doneU = new java.util.concurrent.atomic.AtomicLong(unit);
            final java.util.concurrent.atomic.AtomicInteger fin = new java.util.concurrent.atomic.AtomicInteger(0), added = new java.util.concurrent.atomic.AtomicInteger(0), noId = new java.util.concurrent.atomic.AtomicInteger(0);
            final java.util.concurrent.atomic.AtomicReference<DriveUp.Fail> halt = new java.util.concurrent.atomic.AtomicReference<>(); // 모두 멈춰야 하는 까닭(멈추기, 인터넷, 용량, 연결)
            final java.util.concurrent.ConcurrentHashMap<String, String> bad = new java.util.concurrent.ConcurrentHashMap<>(); // 그 파일만 못 올린 까닭
            ov.check();
            final UpGate gate = new UpGate(ov, () -> driveProg("save", false, "net", Math.min(pn, fin.get() + 1), pn, doneU.get(), allB, false));
            final DriveUp up = new DriveUp(api(), new DriveUp.Auth() {
                @Override public String now() { return tokOf(token); }
                @Override public String renew(String old) throws java.io.IOException { return tokRenew(old); }
            }, upMem(getApplicationContext()), gate);
            up.maxMiss = UP_MISS;
            ExecutorService px = Executors.newFixedThreadPool(3);
            java.util.List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
            for (int k = 0; k < pn; k++) {
                final int idx = k; final File f = photos[k]; final Links.L link = lk[k];
                final boolean vid = isVideo(f);
                final String nm = f.getName();
                final String given = names == null ? "" : names.optString(nm, "").replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                final String stem = !given.isEmpty() ? given : (prefix.isEmpty() ? "" : prefix + " ") + nm.replaceAll("\\.[^.]+$", "");
                final String orig = stem + nm.replaceAll("^.*(\\.[^.]+)$", "$1");
                final String want = vid ? orig : stem + ".jpg";
                final String kid = known != null ? known.optString(nm, "") : "";
                final Bytes prog = v -> {
                    long now;
                    synchronized (part) { long d = v - part[idx]; part[idx] = v; now = doneU.addAndGet(d); }
                    int c = Math.min(pn, fin.get() + 1);
                    driveProg("save", false, "photo", c, pn, now, allB, false);
                    upNotiProg(nmShow, c, pn, now, allB, false);
                };
                fs.add(px.submit(() -> {
                    if (halt.get() != null) return;
                    try {
                        gate.check();
                        String id = null;
                        if (!kid.isEmpty() && byId.containsKey(kid)) { id = kid; if (!want.equals(byId.get(kid))) driveRename(token, kid, want); }
                        if (id == null) for (String w : new String[]{want, orig}) { String x = list.get(w); if (x != null && !mine.contains(x)) { id = x; break; } }
                        if (id != null) progSkip.addAndGet(wt[idx]);
                        else if (isFreed(f)) { progSkip.addAndGet(wt[idx]); noId.incrementAndGet(); } // 정리한 사진: 드라이브에 원본이 없으면 작은 미리보기를 올리지 않는다
                        else if (vid) {
                            // 영상: 줄이지 않고 원본에서 바로 흘려 올린다. 끊기면 드라이브가 받은 데부터 이어서
                            if (link == null && (!f.isFile() || stubVideo(f))) throw new DriveUp.Fail(DriveUp.GONE, "원본이 없음");
                            final Uri u = link == null ? null : Uri.parse(link.uri);
                            String mime = null;
                            if (u != null) try { mime = getContentResolver().getType(u); } catch (Exception ignored) {}
                            if (mime == null) mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(nm.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT));
                            for (int again = 0; id == null; again++) try {
                                DriveUp.Src src = u == null ? srcOf(f) : srcOf(u);
                                final long len = Math.max(1, src.size());
                                id = up.put(folderF, orig, mime == null ? "video/mp4" : mime, src, UpMem.key(folderF, orig, String.valueOf(len), u == null ? "file:" + f.lastModified() : link.uri), n -> { try { prog.on(n * wt[idx] / len); } catch (java.io.IOException ignored) {} });
                            } catch (DriveUp.Fail e) { // 사진첩이 잠깐 답을 못 한 것일 수도 있어서, 원본이 없다고 하기 전에 두 번 더 본다
                                if (!DriveUp.GONE.equals(e.why) || again >= 2 || photoNow(ov, pdir, f, len0[idx], mod0[idx], link) == null) throw e;
                                Thread.sleep(1500);
                            }
                            added.incrementAndGet();
                        } else {
                            Object[] p = upPhoto(f);
                            if (p == null) throw new DriveUp.Fail(f.isFile() ? DriveUp.HTTP : DriveUp.GONE, "사진을 읽지 못했어요");
                            byte[] data = (byte[]) p[0];
                            String ext = String.valueOf(p[1]).replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT);
                            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                            final long len = Math.max(1, data.length);
                            id = upSmall(token, folderF, ext.equals("jpg") ? want : orig, mime == null ? "image/jpeg" : mime, data, gate, n -> { gate.check(); prog.on(n * wt[idx] / len); });
                            added.incrementAndGet();
                        }
                        final String nn = photoNow(ov, pdir, f, len0[idx], mod0[idx], link); // 올리는 사이 순서를 바꿨으면 바뀐 번호로 적는다
                        if (nn == null) { if (id != null && !id.isEmpty()) try { driveTrash(token, id); } catch (Exception ignored) {} } // 그 사이 앱에서 뺐다
                        else if (id != null) {
                            if (!id.isEmpty()) map.put(nn, id); else noId.incrementAndGet();
                            if (link != null) Links.up(pdir, nn);
                            upDone(ridF, nn, id);
                        }
                    } catch (Throwable e) {
                        DriveUp.Fail w = upWhy(e);
                        if (!DriveUp.GONE.equals(w.why) && !DriveUp.HTTP.equals(w.why)) { halt.compareAndSet(null, w); return; }
                        final String nn = photoNow(ov, pdir, f, len0[idx], mod0[idx], link);
                        if (nn != null) bad.put(nn, w.why); // 그 사이 앱에서 뺀 것이면 못 올려도 된다
                    }
                    fin.incrementAndGet();
                    try { prog.on(wt[idx]); } catch (java.io.IOException ignored) {}
                }));
            }
            px.shutdown();
            for (java.util.concurrent.Future<?> fu : fs) { try { fu.get(); } catch (java.util.concurrent.ExecutionException ee) { halt.compareAndSet(null, upWhy(ee.getCause())); } catch (Exception ignored) {} }
            if (halt.get() != null) throw halt.get();
            ov.check();
            JSONArray gone = new JSONArray();
            for (java.util.Map.Entry<String, String> e : bad.entrySet()) if (DriveUp.GONE.equals(e.getValue())) gone.put(e.getKey());
            if (bad.size() > gone.length()) throw new DriveUp.Fail("part", "사진/영상 " + (bad.size() - gone.length()) + "개를 올리지 못했어요. 다시 저장하면 이어서 올려요");
            // 5) 앱에서 뺀 사진은 드라이브에서도 휴지통으로 (후기씨앗이 올린 이름 모양만). 하나라도 짝을 못 찾은 것이 있거나,
            //    화면은 사진이 있다고 했는데(n) 폴더가 비어 있으면 지우지 않는다
            int trashed = 0;
            if (mirror && bad.isEmpty() && noId.get() == 0 && (pn > 0 || job.optInt("n", -1) == 0)) {
                java.util.HashSet<String> keepIds = new java.util.HashSet<>(map.values());
                for (java.util.Map.Entry<String, String> e : list.entrySet())
                    if (!keepIds.contains(e.getValue()) && PHOTO_RE.matcher(e.getKey()).matches()) { try { driveTrash(token, e.getValue()); trashed++; } catch (Exception ignored) {} }
            }
            driveProg("save", false, "done", pn, pn, allB, allB, true);
            JSONObject o = new JSONObject();
            o.put("rid", rid);
            o.put("name", name);
            o.put("folder", folder);
            o.put("url", "https://drive.google.com/drive/folders/" + folder);
            o.put("added", added.get());
            o.put("trashed", trashed);
            o.put("photos", pn);
            o.put("path", path);
            o.put("files", new JSONObject(map));
            o.put("t0", job.optLong("t0", 0));
            o.put("queue", upWaiting());
            if (guideFail) o.put("guideFail", true);
            if (gone.length() > 0) o.put("gone", gone); // 갤러리에서 원본이 지워져 못 올린 영상
            if (upWaiting() == 0) upNoti("드라이브에 저장했어요", nmShow + (added.get() > 0 ? " · 사진/영상 " + added.get() + "개" : "") + (gone.length() > 0 ? " · 원본이 없는 영상 " + gone.length() + "개는 빠졌어요" : ""), 0, 0, false);
            driveCb(true, o);
        } catch (Throwable e) {
            if (over != null && over.gone()) { driveDropped(); return false; }
            if (gen0 != UP_GEN.get()) { driveStopped(rid, name); return false; }
            final DriveUp.Fail w = upWhy(e);
            // 인터넷은 되는데 요청 하나가 끊겼다: 와이파이와 LTE가 바뀌는 사이였거나 드라이브가 잠깐 답이 없던 것
            if (retry && DriveUp.NET.equals(w.why) && online()) return true;
            final String who = name.isEmpty() ? "" : name + " · ";
            JSONObject o = new JSONObject();
            if (DriveUp.WAIT.equals(w.why)) { // 와이파이가 끊겼다: 다시 붙으면 이어서 한다
                wifiWaitAdd(rid);
                upNoti("와이파이를 기다리는 중", who + "연결되면 이어서 올려요", 0, 0, false);
                try { o.put("op", "wait"); o.put("rid", rid); o.put("name", name); } catch (Exception ignored) {}
                driveCb(false, o);
                return false;
            }
            String m = String.valueOf(e.getMessage());
            if (DriveUp.AUTH.equals(w.why)) appPrefs().edit().putBoolean("drive", false).apply();
            if (DriveUp.NET.equals(w.why)) netWait = true;
            String msg = DriveUp.AUTH.equals(w.why) ? "구글 연결이 끊겼어요. 다시 연결해 주세요" : DriveUp.NET.equals(w.why) ? "인터넷이 끊겨서 멈췄어요. 연결되면 이어서 올려요"
                    : DriveUp.FULL.equals(w.why) ? "구글 드라이브 저장 공간이 가득 찼어요. 비운 뒤 다시 저장해 주세요" : "part".equals(w.why) || m.contains("공유 폴더") ? m
                    : (m.contains("HTTP 404") && jobJson.contains("\"base\"")) ? "공유 폴더를 찾을 수 없어요. 웹 설정에서 폴더를 다시 골라 주세요" : "드라이브에 저장하지 못했어요";
            upNoti(DriveUp.NET.equals(w.why) ? "인터넷을 기다리는 중" : "드라이브 저장 실패", who + msg, 0, 0, false);
            try { o.put("error", msg); o.put("why", w.why); o.put("rid", rid); o.put("name", name); o.put("queue", upWaiting()); } catch (Exception ignored) {}
            driveCb(false, o);
        } finally { awake(false); }
        return false;
    }
    /** 올리기 시작한 사진의 지금 이름. 그 사이 순서를 바꿨으면 바뀐 이름, 앱에서 뺐으면 null.
        뺀 번호에 새 사진이 들어왔을 수 있어서 이름만 보지 않고 크기와 고친 때까지 본다 */
    private String photoNow(Over ov, File dir, File f, long len, long mod, Links.L link) {
        synchronized (photoLock) {
            if (ov.gone() || !dir.isDirectory()) return f.getName(); // 기록을 통째로 지운 것이면 드라이브는 건드리지 않는다
            if (f.isFile() && (f.length() == len && f.lastModified() == mod || isFreed(f))) return f.getName();
            if (link != null) for (java.util.Map.Entry<String, Links.L> e : Links.read(dir).entrySet()) if (e.getValue().uri.equals(link.uri)) return e.getKey();
            File[] same = dir.listFiles(x -> x.isFile() && !x.getName().startsWith(".") && x.length() == len && x.lastModified() == mod);
            return same != null && same.length > 0 ? same[0].getName() : null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DRIVE) {
            String job = pendingDriveJob;
            pendingDriveJob = null;
            if (res != RESULT_OK) { driveFail("연결을 취소했어요"); return; }
            try {
                AuthorizationResult r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data);
                driveToken(r.getAccessToken(), job);
            } catch (Exception e) {
                driveFail("구글 연결에 실패했어요");
            }
            return;
        }
        if (req == REQ_GUIDE) {
            final String key = "_".equals(guideKey) ? appPrefs().getString("guideKey", "_") : guideKey;
            if (res != RESULT_OK || data == null) return;
            final ArrayList<Uri> gs = new ArrayList<>();
            if (data.getClipData() != null) for (int i = 0; i < data.getClipData().getItemCount(); i++) gs.add(data.getClipData().getItemAt(i).getUri());
            else if (data.getData() != null) gs.add(data.getData());
            pool.execute(() -> {
                ContentResolver cr = getContentResolver();
                File dir = guideDirOf(key);
                int no = guideFilesOf(key).length + 1;
                for (Uri u : gs) {
                    String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(cr.getType(u));
                    String nm = displayName(u);
                    if (nm == null || nm.trim().isEmpty()) nm = String.format(java.util.Locale.ROOT, "가이드 %02d.%s", no, ext == null ? "bin" : ext);
                    nm = nm.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
                    if (!nm.contains(".") && ext != null) nm = nm + "." + ext;
                    File out = new File(dir, nm);
                    int dot = nm.lastIndexOf('.'); String nb = dot > 0 ? nm.substring(0, dot) : nm, ne = dot > 0 ? nm.substring(dot) : "";
                    for (int k = 2; out.exists(); k++) out = new File(dir, nb + " (" + k + ")" + ne);
                    try (InputStream in = cr.openInputStream(u); OutputStream os = new FileOutputStream(out)) {
                        byte[] b = new byte[65536];
                        int n;
                        while ((n = in.read(b)) > 0) os.write(b, 0, n);
                        no++;
                    } catch (Exception e) { out.delete(); }
                }
                pushGuides(key);
            });
            return;
        }
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        final ArrayList<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        // 고르기 시작한 기록에 넣는다 (불러오는 사이 다른 기록을 열어도 섞이지 않게)
        final String key = pickKey != null ? pickKey : appPrefs().getString("pickKey", photoKey);
        // 진행은 화면(웹)이 보여 준다. 화면이 아직 안 떴으면 예전처럼 짧은 안내만
        web.evaluateJavascript("window.chdImport?(window.chdImport('{\"i\":0,\"n\":" + uris.size() + "}'),1):0", v -> { if (!"1".equals(v)) Toast.makeText(this, "사진·영상 " + uris.size() + "개를 불러오는 중이에요", Toast.LENGTH_SHORT).show(); });
        pool.execute(() -> importPicked(key, uris));
    }

    /** 뒤로가기: 열린 창·질문·탭을 먼저 되돌리고, 홈에서는 2초 안에 한 번 더 눌러야 나간다 (앱은 끄지 않고 뒤로 보냄) */
    private long lastBack = 0;

    private void handleBack() {
        if (pickLayer != null) { pickCancel(); return; }
        web.evaluateJavascript("(window.chdBack&&window.chdBack())?'1':'0'", v -> {
            if ("\"1\"".equals(v)) return;
            long now = System.currentTimeMillis();
            if (now - lastBack < 2000) {
                lastBack = 0;
                moveTaskToBack(true);
            } else {
                lastBack = now;
                Toast.makeText(this, "한 번 더 누르면 나가요", Toast.LENGTH_SHORT).show();
            }
        });
    }

    /* ---------- 말로 남기기: 폰 음성 인식. 말이 끊겨도 5분까지 자동으로 다시 듣는다 ---------- */
    private static final int REQ_MIC = 51, REQ_NOTI = 52;
    private static final long VOICE_MAX = 300_000;
    private long rmsAt = 0;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SpeechRecognizer sr;
    private boolean voiceOn = false;
    private long voiceStart = 0;

    private void voiceEvent(String type, String text) {
        try {
            JSONObject o = new JSONObject();
            o.put("type", type);
            o.put("text", text == null ? "" : text);
            String js = "window.chdVoice&&window.chdVoice(" + JSONObject.quote(o.toString()) + ")";
            runJs(js);
        } catch (Exception ignored) {}
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!voiceOn) return;
            long left = VOICE_MAX - (System.currentTimeMillis() - voiceStart);
            if (left <= 0) { voiceOn = false; if (sr != null) sr.stopListening(); return; }
            voiceEvent("tick", String.valueOf((left + 999) / 1000));
            ui.postDelayed(this, 1000);
        }
    };

    private void beginVoice() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            voiceEvent("error", "이 폰에서는 음성 인식을 쓸 수 없어요. 키보드 마이크를 써주세요.");
            voiceEvent("end", "");
            return;
        }
        if (sr == null) {
            sr = SpeechRecognizer.createSpeechRecognizer(this);
            sr.setRecognitionListener(listener);
        }
        voiceOn = true;
        voiceStart = System.currentTimeMillis();
        listen();
        ui.removeCallbacks(ticker);
        ui.post(ticker);
    }

    private void listen() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L);
        try { sr.startListening(i); } catch (Exception e) { voiceOn = false; voiceEvent("end", ""); }
    }

    private boolean canContinue() {
        return voiceOn && System.currentTimeMillis() - voiceStart < VOICE_MAX;
    }

    private void finishVoice() {
        voiceOn = false;
        ui.removeCallbacks(ticker);
        voiceEvent("end", "");
    }

    private static String first(Bundle b) {
        if (b == null) return "";
        ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (r == null || r.isEmpty()) ? "" : r.get(0);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle p) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {
            long now = System.currentTimeMillis();
            if (now - rmsAt < 90) return;
            rmsAt = now;
            voiceEvent("rms", String.valueOf(v));
        }
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onEvent(int t, Bundle p) {}
        @Override public void onPartialResults(Bundle b) { voiceEvent("partial", first(b)); }
        @Override public void onResults(Bundle b) {
            voiceEvent("final", first(b));
            if (canContinue()) listen(); else finishVoice();
        }
        @Override public void onError(int e) {
            if (canContinue() && (e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)) { listen(); return; }
            if (canContinue() && e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) { ui.postDelayed(MainActivity.this::listen, 400); return; }
            if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) voiceEvent("error", "마이크 권한이 필요해요");
            else if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) voiceEvent("error", "인터넷 연결을 확인해주세요");
            finishVoice();
        }
    };

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req == REQ_MIC) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) beginVoice();
            else { voiceEvent("error", "마이크 권한을 허용하면 말로 남길 수 있어요"); voiceEvent("end", ""); }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        front = true;
        if (UploadService.resting && !upJobs.isEmpty()) UploadService.start(getApplicationContext(), upName); // 하루 시간이 끝나 쉬던 올리기를 다시 붙잡는다
    }

    @Override
    protected void onPause() {
        super.onPause();
        front = false;
        if (voiceOn) { voiceOn = false; if (sr != null) sr.stopListening(); }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (cur == this) cur = null;
        if (cur == null) alive = false;
        try { if (netCb != null) ((android.net.ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Exception ignored) {}
        if (sr != null) { try { sr.destroy(); } catch (Exception ignored) {} }
        pool.shutdownNow();
        // 닫힌 화면의 웹이 남아 있으면, 다시 열린 화면이 적어 둔 기록을 옛 내용으로 덮어쓸 수 있다. 화면과 함께 치운다 (0.9.30~)
        if (web != null) { try { ((android.view.ViewGroup) web.getParent()).removeView(web); } catch (Exception ignored) {} try { web.destroy(); } catch (Exception ignored) {} }
        super.onDestroy();
    }

    private static final String PRODUCT_JS = "(function(){try{var s=window.__PRELOADED_STATE__;var o={};if(s&&s.simpleProductForDetailPage){var p=s.simpleProductForDetailPage.A||s.simpleProductForDetailPage;o.name=p.dispName||p.name;o.brand=(p.naverShoppingSearchInfo&&p.naverShoppingSearchInfo.brandName)||'';o.store=(p.channel&&p.channel.channelName)||'';o.cat=(p.category&&p.category.wholeCategoryName)||'';o.price=p.salePrice||0;o.sale=(p.benefitsView&&p.benefitsView.discountedSalePrice)||0;o.reviews=(p.reviewAmount&&p.reviewAmount.totalReviewCount)||0;o.score=(p.reviewAmount&&p.reviewAmount.averageReviewScore)||0;o.img=[p.representativeImageUrl].concat((p.optionalImageUrls||[]).slice(0,4)).filter(Boolean);o.no=String(p.productNo||p.id||'')}var ld=[].slice.call(document.querySelectorAll('script[type=\"application/ld+json\"]')).map(function(x){try{return JSON.parse(x.textContent)}catch(e){return null}}).filter(function(x){return x&&x['@type']==='Product'})[0];if(ld){o.name=o.name||ld.name;o.brand=o.brand||(ld.brand&&(ld.brand.name||ld.brand))||'';var of=ld.offers&&(ld.offers.price||ld.offers.lowPrice);if(!o.sale&&of)o.sale=Number(of);if(!o.img||!o.img.length)o.img=[].concat(ld.image||[]);if(ld.aggregateRating){o.reviews=o.reviews||Number(ld.aggregateRating.reviewCount||0);o.score=o.score||Number(ld.aggregateRating.ratingValue||0)}o.cat=o.cat||ld.category||''}var og=function(k){var e=document.querySelector('meta[property=\"'+k+'\"]');return e&&e.content};o.name=o.name||og('og:title')||'';if(!o.img||!o.img.length){var im=og('og:image');o.img=im?[im]:[]}if(!o.sale){var t=document.querySelector('.total-price strong,.prod-sale-price .total-price,[class*=final-price]');if(t)o.sale=Number(t.textContent.replace(/[^0-9]/g,''))||0}o.url=location.href;return JSON.stringify(o)}catch(e){return JSON.stringify({error:String(e)})}})()";

    private static boolean shopHost(String url) {
        try {
            String h = new URL(url).getHost().toLowerCase();
            return h.endsWith("smartstore.naver.com") || h.endsWith("brand.naver.com") || h.endsWith("shopping.naver.com")
                    || h.endsWith("coupang.com") || h.equals("coupa.ng");
        } catch (Exception e) {
            return false;
        }
    }

    private void productLoad(final String id, final String url) {
        if (destroyed) return;
        if (!shopHost(url)) {
            JSONObject o = new JSONObject();
            try { o.put("error", "스마트스토어·쿠팡 링크만 가져올 수 있어요"); } catch (Exception ignored) {}
            callback(id, o);
            return;
        }
        final WebView w = new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);
        w.getSettings().setDomStorageEnabled(true);
        w.setAlpha(0f);
        final FrameLayout root = (FrameLayout) web.getParent();
        root.addView(w, new FrameLayout.LayoutParams(2, 2));
        final boolean[] done = {false};
        final int[] tries = {0};
        final Runnable finish = () -> {
            try { root.removeView(w); w.destroy(); } catch (Exception ignored) {}
        };
        final Runnable timeout = () -> {
            if (done[0]) return;
            done[0] = true;
            JSONObject o = new JSONObject();
            try { o.put("error", "제품 정보를 못 가져왔어요"); } catch (Exception ignored) {}
            callback(id, o);
            finish.run();
        };
        ui.postDelayed(timeout, 20000);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String u) {
                v.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (done[0]) return;
                        v.evaluateJavascript(PRODUCT_JS, res -> {
                            if (done[0]) return;
                            try {
                                String js = new JSONArray("[" + res + "]").getString(0);
                                JSONObject o = new JSONObject(js);
                                if (o.optString("name").isEmpty() && tries[0]++ < 3) { v.postDelayed(this, 1500); return; }
                                done[0] = true;
                                ui.removeCallbacks(timeout);
                                callback(id, o);
                                finish.run();
                            } catch (Exception e) {
                                if (tries[0]++ < 3) v.postDelayed(this, 1500);
                            }
                        });
                    }
                }, 1200);
            }
        });
        w.loadUrl(url);
    }

    private static boolean allowedHost(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase();
            return h.equals("naver.me") || h.equals("naver.com") || h.endsWith(".naver.com");
        } catch (Exception e) {
            return false;
        }
    }

    private void callback(String id, JSONObject res) {
        String js = "window.__chdNative(" + JSONObject.quote(id) + "," + JSONObject.quote(res.toString()) + ")";
        runJs(js);
    }

    /** 페이지에서 window.ChdNative 로 부르는 함수들 */
    private class Bridge {
        @JavascriptInterface
        public void httpGet(final String id, final String url) {
            if (!trusted) return;
            pool.execute(() -> {
                JSONObject res = new JSONObject();
                HttpURLConnection c = null;
                try {
                    if (!allowedHost(url)) throw new Exception("네이버 링크만 열 수 있어요");
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setInstanceFollowRedirects(true);
                    c.setConnectTimeout(10000);
                    c.setReadTimeout(15000);
                    c.setRequestProperty("User-Agent", UA);
                    c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9");
                    int code = c.getResponseCode();
                    String finalUrl = c.getURL().toString();
                    if (!allowedHost(finalUrl)) throw new Exception("네이버 밖으로 이동하는 링크예요");
                    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    if (in != null) {
                        byte[] b = new byte[16384];
                        int n;
                        while ((n = in.read(b)) > 0 && buf.size() < MAX_BODY) buf.write(b, 0, n);
                        in.close();
                    }
                    res.put("status", code);
                    res.put("url", finalUrl);
                    res.put("body", buf.toString(StandardCharsets.UTF_8.name()));
                } catch (Exception e) {
                    try { res.put("error", e.getMessage() == null ? "연결에 실패했어요" : e.getMessage()); } catch (Exception ignored) {}
                } finally {
                    if (c != null) c.disconnect();
                }
                callback(id, res);
            });
        }

        @JavascriptInterface
        public void startVoice() {
            if (!trusted) return;
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                beginVoice();
            });
        }

        @JavascriptInterface
        public void stopVoice() {
            runOnUiThread(() -> {
                if (voiceOn) { voiceOn = false; ui.removeCallbacks(ticker); if (sr != null) sr.stopListening(); }
                else voiceEvent("end", "");
            });
        }

        /** 다녀온 뒤 알림 예약. id=가게 번호, at=밀리초 */
        @JavascriptInterface
        public void scheduleReminder(String id, String at, String title, String body) {
            if (!trusted || id == null) return;
            try {
                long t = Long.parseLong(at);
                ReminderReceiver.save(MainActivity.this, id, t, title, body);
                ReminderReceiver.schedule(MainActivity.this, id, t, title, body);
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTI));
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void cancelReminder(String id) {
            if (!trusted || id == null) return;
            ReminderReceiver.remove(MainActivity.this, id);
            ReminderReceiver.cancel(MainActivity.this, id);
        }

        @JavascriptInterface
        public String takeAction() {
            if (!trusted) return "";
            String a = pendingAction;
            pendingAction = "";
            return a;
        }

        /** 갈 곳·작성 중 개수를 저장하고 홈 화면 위젯을 새로 그린다 */
        @JavascriptInterface
        public void syncWidget(String json) {
            if (!trusted || json == null) return;
            getSharedPreferences(Widgets.PREF, 0).edit().putString("data", json).apply();
            Widgets.updateAll(MainActivity.this);
        }

        /** 와이파이에서만 올리기 켜기·끄기 (0.9.26~) */
        @JavascriptInterface
        public void setWifiOnly(boolean on) {
            if (!trusted) return;
            appPrefs().edit().putBoolean("wifiOnly", on).apply();
            if (!on) wifiWaitClear();
        }

        /** 올리는 중인 드라이브 저장을 멈춘다. 줄 서 있던 기록도 같이 멈춘다 (0.9.28~) */
        @JavascriptInterface
        public void driveStop() {
            if (!trusted) return;
            stopUploads();
        }

        /** 멈춘 기록 id 목록(JSON 배열)을 주고 비운다. 앱이 꺼진 사이 알림에서 멈춘 것을 화면이 알 수 있게 (0.9.28~) */
        @JavascriptInterface
        public String takeStopped() {
            if (!trusted) return "[]";
            try {
                java.util.Set<String> s = appPrefs().getStringSet("upStopped", null);
                if (s == null || s.isEmpty()) return "[]";
                appPrefs().edit().remove("upStopped").apply();
                return new JSONArray(s).toString();
            } catch (Exception e) { return "[]"; }
        }

        /** 지금 드라이브에 올려도 되는 연결인지 (0.9.26~) */
        @JavascriptInterface
        public boolean netOk() {
            return MainActivity.this.netOk();
        }

        @JavascriptInterface
        public String version() {
            try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public String takePlan() {
            if (!trusted) return "";
            String p = pendingPlan;
            pendingPlan = "";
            return p;
        }

        @JavascriptInterface
        public String takeIncoming() {
            if (!trusted) return "";
            String t = incoming;
            incoming = "";
            return t;
        }

        @JavascriptInterface
        public void pickPhotos() {
            if (!trusted) return;
            pickKey = photoKey; // 고르는 동안 앱이 다시 켜져도 어느 기록에 넣을지 잊지 않게
            appPrefs().edit().putString("pickKey", photoKey).apply();
            runOnUiThread(() -> {
                Intent i;
                if (Build.VERSION.SDK_INT >= 33) {
                    // 사진과 영상을 함께 보여 준다(타입 지정 없음). 기기가 허용하는 최대치(보통 100개)까지, 고른 순서대로
                    i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                    i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
                    i.putExtra(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER, true);
                } else {
                    i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("*/*");
                    i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try { startActivityForResult(i, REQ_PICK); } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "사진을 고를 수 없어요", Toast.LENGTH_SHORT).show();
                }
            });
        }

        /** 가이드 캡처: 사진 선택기로 여러 장 한 번에 (고른 순서대로) */
        @JavascriptInterface
        public void pickGuideImages(String key) {
            if (!trusted) return;
            guideKey = safeKey(key);
            appPrefs().edit().putString("guideKey", guideKey).apply();
            runOnUiThread(() -> {
                Intent i;
                if (Build.VERSION.SDK_INT >= 33) {
                    i = new Intent(MediaStore.ACTION_PICK_IMAGES);
                    i.setType("image/*");
                    i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
                    i.putExtra(MediaStore.EXTRA_PICK_IMAGES_IN_ORDER, true);
                } else {
                    i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("image/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try { startActivityForResult(i, REQ_GUIDE); } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "캡처를 고를 수 없어요", Toast.LENGTH_SHORT).show();
                }
            });
        }

        /** 영상은 폰의 동영상 앱으로 연다 */
        @JavascriptInterface
        public void openVideo(String name) {
            if (!trusted || name == null || name.contains("/") || name.contains("..")) return;
            final File f = new File(photoDir(), name);
            if (!f.exists()) return;
            final Links.L l = Links.of(f);
            if (l != null && uriSize(Uri.parse(l.uri)) <= 0) { // 갤러리에서 원본을 지웠다
                if (l.up) { linkToFreed(photoDir(), name); pushPhotos(); }
                else runJs("window.chdLost&&window.chdLost(" + JSONObject.quote(photoKey) + "," + JSONObject.quote(name) + ")");
                runOnUiThread(() -> Toast.makeText(MainActivity.this, l.up ? "갤러리에서 지운 영상이에요. 한 번 더 누르면 드라이브에서 열려요" : "갤러리에서 지운 영상이라 열 수 없어요", Toast.LENGTH_LONG).show());
                return;
            }
            runOnUiThread(() -> {
                try {
                    Uri u = l != null ? Uri.parse(l.uri) : FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                    String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT));
                    Intent v = new Intent(Intent.ACTION_VIEW);
                    v.setDataAndType(u, mime == null ? "video/*" : mime);
                    v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(v);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "영상을 열 앱이 없어요", Toast.LENGTH_SHORT).show();
                }
            });
        }

        /** 그 기록의 사진 파일 이름만 (썸네일 없이 가볍게) */
        @JavascriptInterface
        public String photoNames(String key) {
            if (!trusted) return "[]";
            JSONArray a = new JSONArray();
            for (File f : photoFilesOf(key)) a.put(f.getName());
            return a.toString();
        }

        @JavascriptInterface
        public void pickGuide(String key) {
            if (!trusted) return;
            guideKey = safeKey(key);
            appPrefs().edit().putString("guideKey", guideKey).apply();
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/pdf", "image/*", "text/plain"});
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(i, REQ_GUIDE); } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "파일을 고를 수 없어요", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String guideFiles(String key) {
            if (!trusted) return "[]";
            return guidesJson(key);
        }

        @JavascriptInterface
        public void removeGuide(String key, String name) {
            if (!trusted || name == null || name.contains("/") || name.contains("..")) return;
            new File(guideDirOf(key), name).delete();
        }

        /** 넣어 둔 가이드 파일(PDF·텍스트 등)을 다른 앱으로 연다 */
        @JavascriptInterface
        public void openGuide(String key, String name) {
            if (!trusted || name == null || name.contains("/") || name.contains("..")) return;
            final File f = new File(new File(getFilesDir(), "guides/" + safeKey(key)), name);
            if (!f.isFile()) return;
            runOnUiThread(() -> {
                try {
                    Uri u = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".files", f);
                    String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.replaceAll("^.*\\.", "").toLowerCase(java.util.Locale.ROOT));
                    Intent v = new Intent(Intent.ACTION_VIEW);
                    v.setDataAndType(u, mime == null ? "*/*" : mime);
                    v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(v);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "이 파일을 열 앱이 없어요", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String getPhotos() {
            if (!trusted) return "[]";
            return photosJson();
        }

        /** 사진 순서 바꾸기: 받은 이름 순서대로 01, 02…로 다시 이름 붙인다 */
        @JavascriptInterface
        public String reorderPhotos(String json) {
            if (!trusted) return photosJson();
            synchronized (photoLock) { try {
                JSONArray a = new JSONArray(json);
                File d = photoDir();
                java.util.HashMap<String, String> moved = new java.util.HashMap<>();
                java.util.HashMap<String, Long> fr0 = freedOf(d), fr1 = new java.util.HashMap<>();
                java.util.HashMap<String, String> tk0 = takenOf(d), tk1 = new java.util.HashMap<>();
                ArrayList<File> tmp = new ArrayList<>();
                for (int i = 0; i < a.length(); i++) {
                    String n = a.getString(i);
                    if (n.contains("/") || n.contains("..")) continue;
                    File f = new File(d, n);
                    if (!f.exists()) continue;
                    File t = new File(d, ".r" + i + "_" + n);
                    if (f.renameTo(t)) tmp.add(t);
                }
                for (int i = 0; i < tmp.size(); i++) {
                    File t = tmp.get(i);
                    String n = t.getName();
                    String ext = n.substring(n.lastIndexOf('.') + 1);
                    String nn = String.format(java.util.Locale.ROOT, "%02d.%s", i + 1, ext);
                    String on = n.replaceFirst("^\\.r\\d+_", "");
                    if (fr0.containsKey(on)) fr1.put(nn, fr0.get(on));
                    if (tk0.containsKey(on)) tk1.put(nn, tk0.get(on));
                    if (t.renameTo(new File(d, nn))) moved.put(on, nn);
                }
                Links.move(d, moved);
                saveFreed(d, fr1);
                synchronized (takenLock) { saveTaken(d, tk1); }
            } catch (Exception ignored) {} }
            return photosJson();
        }

        @JavascriptInterface
        public String photoFull(String name) {
            if (!trusted || name == null || name.contains("/") || name.contains("..")) return "";
            File f = new File(photoDir(), name);
            if (f.exists() && isFreed(f)) return "freed";
            Links.L l = Links.of(f);
            if (l != null) return linkBig(f, l);
            return f.exists() ? (isVideo(f) ? videoData(f, 1280, 85) : photoUrl(photoKey, f)) : "";
        }

        @JavascriptInterface
        public void removePhoto(String name) {
            if (!trusted || name == null || name.contains("/") || name.contains("..")) return;
            File d = photoDir();
            Links.L l;
            synchronized (photoLock) { new File(d, name).delete(); dropTaken(d, name); l = Links.drop(d, name); }
            if (l != null) unlink(java.util.Collections.singleton(l.uri));
        }

        /** 사진마다 찍은 날: {"01.jpg":"2025-09-14"} (모르는 사진은 빠진다). 예전에 넣은 사진은 파일에 남은 정보로 한 번만 확인한다 */
        @JavascriptInterface
        public String photoDates(String key) {
            JSONObject o = new JSONObject();
            if (!trusted || key == null) return o.toString();
            try {
                File d = photoDirOf(key);
                synchronized (takenLock) {
                    java.util.HashMap<String, String> m = takenOf(d); boolean dirty = false;
                    for (File f : photoFilesOf(key)) {
                        String v = m.get(f.getName());
                        if (v == null) { v = fileDay(f); if (v == null) v = "-"; m.put(f.getName(), v); dirty = true; }
                        if (v.length() == 10) o.put(f.getName(), v);
                    }
                    if (dirty) saveTaken(d, m);
                }
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public void clearPhotos() {
            if (!trusted) return;
            File d = photoDir();
            ArrayList<String> us = urisOf(d);
            synchronized (photoLock) { for (File f : photoFiles()) f.delete(); new File(d, ".links").delete(); }
            synchronized (takenLock) { saveTaken(d, new java.util.HashMap<>()); }
            unlink(us);
        }

        /** 지금 쓰는 가게를 알려주면 그 가게 사진 폴더로 바꾼다 */
        @JavascriptInterface
        public void setPhotoKey(String key) {
            if (!trusted) return;
            photoKey = safeKey(key);
        }

        /** 기록을 지울 때 그 가게 사진도 지운다 */
        @JavascriptInterface
        public void deletePhotos(String key) {
            if (!trusted) return;
            dropped.put(safeKey(key), System.currentTimeMillis()); // 파일보다 먼저: 이 기록의 저장이 줄 서 있거나 올리는 중이면 그만둔다
            if (appPrefs().getStringSet("wifiRids", new java.util.HashSet<>()).contains(key)) wifiWaitDone(key);
            appPrefs().edit().remove("upFolder:" + key).apply(); // 같은 가게를 다시 기록하면 새 폴더에 저장한다
            ArrayList<String> us;
            synchronized (photoLock) {
                File d = photoDirOf(key);
                us = urisOf(d);
                File[] fs = d.listFiles();
                if (fs != null) for (File f : fs) f.delete();
                d.delete();
            }
            unlink(us);
            File g = guideDirOf(key); File[] gs = g.listFiles(); if (gs != null) for (File f : gs) f.delete(); g.delete(); File th = new File(getFilesDir(), "thumbs/" + safeKey(key)); File[] ts = th.listFiles(); if (ts != null) for (File f : ts) f.delete(); th.delete();
        }

        @JavascriptInterface
        public boolean driveLinked() {
            return trusted && appPrefs().getBoolean("drive", false);
        }

        @JavascriptInterface
        public void driveConnect() {
            if (!trusted) return;
            runOnUiThread(() -> driveAuth(null));
        }

        @JavascriptInterface
        public void driveUnlink() {
            if (!trusted) return;
            appPrefs().edit().putBoolean("drive", false).apply();
        }

        /** 제품 링크(스마트스토어·쿠팡): 안 보이는 웹뷰로 상품 페이지를 열어 이름·가격·사진을 읽는다 */
        @JavascriptInterface
        public void loadProduct(final String id, final String url) {
            if (!trusted) return;
            runOnUiThread(() -> productLoad(id, url));
        }

        /** 공유받은 사진 개수 (앱이 처음 열릴 때 확인) */
        @JavascriptInterface
        public int incomingPhotoCount() {
            return trusted ? incomingPhotos : 0;
        }

        /** 공유받은 사진을 그 가게 사진 폴더로 옮긴다 */
        @JavascriptInterface
        public int importShared(String key) {
            if (!trusted) return 0;
            File[] fs = incomingDir().listFiles(f -> f.isFile() && !f.getName().startsWith("."));
            java.util.HashMap<String, String> days = takenOf(incomingDir());
            incomingPhotos = 0;
            if (fs == null) return 0;
            Arrays.sort(fs, (a, b) -> a.getName().compareTo(b.getName()));
            int n = 0;
            File dir = photoDirOf(key);
            for (File f : fs) if (photoPut(key, dir, new Got(f, days.get(f.getName()), null), System.currentTimeMillis())) n++; // 줄이기는 받을 때 이미 끝냈다
            if (safeKey(key).equals(photoKey)) pushPhotos();
            return n;
        }

        @JavascriptInterface
        public void dropShared() {
            if (!trusted) return;
            incomingPhotos = 0;
            File[] fs = incomingDir().listFiles();
            if (fs != null) for (File f : fs) f.delete();
        }

        /** 백업: data = 기록 JSON. silent면 연결 화면 없이 조용히 */
        @JavascriptInterface
        public void driveBackup(String data, boolean silent) {
            if (!trusted) return;
            try {
                JSONObject j = new JSONObject();
                j.put("op", "backup");
                j.put("data", data);
                j.put("silent", silent);
                String job = j.toString();
                runOnUiThread(() -> driveAuth(job));
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void driveRestore() {
            if (!trusted) return;
            runOnUiThread(() -> driveAuth("{\"op\":\"restore\"}"));
        }

        /** 지난번에 앱이 멈췄으면 그 기록을 한 번 돌려주고 지운다 */
        @JavascriptInterface
        public String lastCrash() {
            if (!trusted) return "";
            File f = new File(getFilesDir(), "crash.txt");
            if (!f.exists()) return "";
            try {
                String s = new String(readAll(f), StandardCharsets.UTF_8);
                f.delete();
                return s.length() > 3000 ? s.substring(0, 3000) : s;
            } catch (Exception e) { return ""; }
        }

        /** 모든 데이터 지우기: 사진, 알림, 위젯, 드라이브 연결 */
        @JavascriptInterface
        public void deleteAll() {
            if (!trusted) return;
            droppedAll = System.currentTimeMillis(); // 파일보다 먼저: 줄 서 있거나 올리는 중인 저장을 모두 그만둔다
            stopUploads();
            synchronized (photoLock) {
                for (String dn : new String[]{"photos", "guides", "thumbs"}) {
                    File[] ks = new File(getFilesDir(), dn).listFiles();
                    if (ks != null) for (File k : ks) {
                        File[] fs = k.listFiles();
                        if (fs != null) for (File f : fs) f.delete();
                        k.delete();
                    }
                }
            }
            try {
                JSONObject all = new JSONObject(getSharedPreferences("reminders", 0).getString("all", "{}"));
                java.util.Iterator<String> it = all.keys();
                while (it.hasNext()) ReminderReceiver.cancel(MainActivity.this, it.next());
            } catch (Exception ignored) {}
            getSharedPreferences("reminders", 0).edit().clear().apply();
            getSharedPreferences(Widgets.PREF, 0).edit().clear().apply();
            wifiWaitClear();
            appPrefs().edit().clear().apply();
            upMem(getApplicationContext()).clear();
            try { for (android.content.UriPermission p : getContentResolver().getPersistedUriPermissions()) getContentResolver().releasePersistableUriPermission(p.getUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            Widgets.updateAll(MainActivity.this);
        }

        /** job = {path:[...], mdName, md, key} */
        @JavascriptInterface
        public void driveSave(String job) {
            if (!trusted || job == null) return;
            runOnUiThread(() -> driveAuth(job));
        }

        /** 앱 안에서 드라이브 파일 고르기. kind = shared(공유받은 "공유 기록.json") */
        @JavascriptInterface
        public void drivePick(String kind) {
            if (!trusted) return;
            final String k = "folder".equals(kind) ? "folder" : "shared";
            runOnUiThread(() -> driveAuth("{\"op\":\"pick\",\"kind\":\"" + k + "\"}"));
        }

        /** 사진 이름을 '2026-11-06 가게이름 01.jpg'로 바꿔서 보낸다 */
        @JavascriptInterface
        public void shareAll2(final String name, final String md, final String biz, final String prefix) {
            if (!trusted) return;
            shareFiles(name, md, biz, prefix);
        }

        /** MD 파일 + 고른 사진을 카톡·메일·드라이브 등으로 한 번에 보낸다 */
        @JavascriptInterface
        public void shareAll(final String name, final String md, final String biz) {
            if (!trusted) return;
            shareFiles(name, md, biz, "");
        }

        private void shareFiles(final String name, final String md, final String biz, final String prefix) {
            // 영상까지 복사하면 오래 걸리므로 복사는 뒤에서 하고, 공유 창만 화면에서 연다
            pool.execute(() -> {
                try {
                    File dir = new File(getCacheDir(), "share");
                    dir.mkdirs();
                    File[] old = dir.listFiles(f -> f.isFile() && f.getName().endsWith(".md"));
                    if (old != null) for (File f : old) f.delete();
                    String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_");
                    File mdFile = new File(dir, safe);
                    try (OutputStream os = new FileOutputStream(mdFile)) { os.write(md.getBytes(StandardCharsets.UTF_8)); }
                    String auth = getPackageName() + ".files";
                    ArrayList<Uri> uris = new ArrayList<>();
                    uris.add(FileProvider.getUriForFile(MainActivity.this, auth, mdFile));
                    String pre = prefix == null ? "" : prefix.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
                    File out = new File(dir, "out");
                    out.mkdirs();
                    File[] olds = out.listFiles();
                    if (olds != null) for (File f : olds) f.delete();
                    for (File f : photoFiles()) {
                        File g = f;
                        Links.L l = Links.of(f);
                        if (l != null) { Uri lu = Uri.parse(l.uri); if (uriSize(lu) > 0) uris.add(lu); continue; } // 연결한 영상은 갤러리 원본을 그대로 보낸다
                        if (stubVideo(f)) continue; // 정리한 영상은 앱에 미리보기 그림뿐이다
                        if (!pre.isEmpty()) {
                            g = new File(out, pre + " " + f.getName());
                            try (InputStream in = new FileInputStream(f); OutputStream os = new FileOutputStream(g)) {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                            } catch (Exception e) { g = f; }
                        }
                        uris.add(FileProvider.getUriForFile(MainActivity.this, auth, g));
                    }
                    String subject = "후기씨앗" + (biz == null || biz.isEmpty() ? "" : " - " + biz);
                    Intent send;
                    if (uris.size() == 1) {
                        send = new Intent(Intent.ACTION_SEND);
                        send.setType("text/markdown");
                        send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                    } else {
                        send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                        send.setType("*/*");
                        send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                    }
                    send.putExtra(Intent.EXTRA_SUBJECT, subject);
                    send.putExtra(Intent.EXTRA_TEXT, md);
                    ClipData clip = ClipData.newRawUri(subject, uris.get(0));
                    for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
                    send.setClipData(clip);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    final Intent chooser = Intent.createChooser(send, "기록 보내기");
                    runOnUiThread(() -> {
                        try { startActivity(chooser); } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "보내지 못했어요. 기록 글 복사를 써주세요.", Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "보내지 못했어요. 기록 글 복사를 써주세요.", Toast.LENGTH_LONG).show());
                }
            });
        }

        /** 네이버 지도에서 "링크 복사" 후 앱을 열었을 때를 위해 클립보드를 읽는다 (앱이 앞에 있을 때만 가능) */
        @JavascriptInterface
        public String readClipboard() {
            if (!trusted) return "";
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                ClipData d = cm.getPrimaryClip();
                if (d == null || d.getItemCount() == 0) return "";
                CharSequence t = d.getItemAt(0).coerceToText(MainActivity.this);
                return t == null ? "" : t.toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void copyText(final String text) {
            if (!trusted) return;
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("후기씨앗", text));
            });
        }

        @JavascriptInterface
        public void shareText(final String text) {
            if (!trusted) return;
            runOnUiThread(() -> {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_TEXT, text);
                startActivity(Intent.createChooser(send, "기록 보내기"));
            });
        }

        /** 기록별 사진 용량: {"total":바이트,"files":{"01.jpg":바이트},"freed":["03.jpg"]} */
        @JavascriptInterface
        public String photoSizes(String key) {
            JSONObject o = new JSONObject();
            try { long t = 0; JSONObject fsz = new JSONObject(); JSONArray fd = new JSONArray(); File d = photoDirOf(key); java.util.HashMap<String, Long> fr = freedOf(d); java.util.HashMap<String, Links.L> lk = Links.read(d);
                for (File f : photoFilesOf(key)) { t += f.length(); fsz.put(f.getName(), f.length()); Long n = fr.get(f.getName()); if ((n != null && n == f.length()) || lk.containsKey(f.getName())) fd.put(f.getName()); } // 연결한 영상은 이미 미리보기뿐이라 정리할 것이 없다
                o.put("total", t); o.put("files", fsz); o.put("freed", fd);
            } catch (Exception ignored) {}
            return o.toString();
        }

        /** 저장 공간 정리: 고른 사진(드라이브에 올라간 것)을 640px 미리보기로 바꿔 둔다. 비운 바이트 수를 돌려준다 */
        @JavascriptInterface
        public long freePhotos(String key, String namesJson) {
            if (!trusted || key == null) return 0;
            long saved = 0;
            try {
                File d = photoDirOf(key);
                JSONArray a = new JSONArray(namesJson);
                for (int i = 0; i < a.length(); i++) {
                    String n = a.getString(i); if (n.contains("/") || n.contains("..")) continue;
                    File f = new File(d, n); if (!f.isFile() || isFreed(f) || stubVideo(f)) continue;
                    final long before = f.length(), mod = f.lastModified();
                    String du = isVideo(f) ? videoData(f, 640, 75) : imageData(f, 640, 75);
                    int c = du.indexOf(','); if (c < 0) continue;
                    byte[] small = Base64.decode(du.substring(c + 1), Base64.DEFAULT);
                    if (small.length == 0 || small.length >= before) continue;
                    synchronized (takenLock) { java.util.HashMap<String, String> tk = takenOf(d); if (!tk.containsKey(n)) { String v = fileDay(f); tk.put(n, v == null ? "-" : v); saveTaken(d, tk); } }
                    File tmp = new File(d, "." + n + ".part");
                    try (OutputStream os = new FileOutputStream(tmp)) { os.write(small); }
                    synchronized (photoLock) { // 바꾸기와 적기를 한 번에: 올리는 중인 저장이 크기만 달라진 것을 보고 앱에서 뺀 사진으로 알지 않게
                        if (f.length() != before || f.lastModified() != mod || !tmp.renameTo(f)) { tmp.delete(); continue; }
                        java.util.HashMap<String, Long> fr = freedOf(d); fr.put(n, f.length()); saveFreed(d, fr);
                    }
                    saved += before - f.length();
                }
                if (safeKey(key).equals(photoKey)) pushPhotos();
            } catch (Throwable ignored) {}
            return saved;
        }

        @JavascriptInterface
        public void saveFile(final String name, final String text) {
            if (!trusted) return;
            pool.execute(() -> {
                String msg;
                try {
                    ContentResolver cr = getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                    v.put(MediaStore.Downloads.MIME_TYPE, name.toLowerCase(java.util.Locale.ROOT).endsWith(".csv") ? "text/csv" : "text/markdown");
                    v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/");
                    Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) throw new Exception();
                    try (OutputStream os = cr.openOutputStream(uri)) {
                        os.write(text.getBytes(StandardCharsets.UTF_8));
                    }
                    msg = "다운로드 폴더에 저장했어요: " + name;
                } catch (Exception e) {
                    msg = "저장하지 못했어요. 복사나 공유를 써주세요.";
                }
                final String m = msg;
                runOnUiThread(() -> Toast.makeText(MainActivity.this, m, Toast.LENGTH_LONG).show());
            });
        }
    }
}
