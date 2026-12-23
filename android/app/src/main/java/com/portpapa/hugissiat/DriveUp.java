package com.portpapa.hugissiat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 영상처럼 큰 파일을 드라이브에 올린다 (0.9.30~).
 * - 인터넷이 끊기면 드라이브가 어디까지 받았는지 물어보고, 그 다음부터 이어서 보낸다
 * - 앱이 꺼졌다 켜져도 일주일 안이면 이어서 보낸다 (올리던 주소는 UpMem이 기억한다)
 * - 한 시간이 지나 구글 연결이 만료되면 새로 받아서 계속한다
 * 안드로이드 부품을 쓰지 않아서 PC에서 따로 시험할 수 있다.
 */
final class DriveUp {
    /** 올릴 파일: 크기를 알고, 중간부터 읽을 수 있다 */
    interface Src { long size(); InputStream open(long from) throws IOException; }
    /** 구글 연결: 지금 쓰는 것과 새로 받기(사용자가 다시 허락해야 하면 null, 인터넷 문제면 IOException) */
    interface Auth { String now(); String renew(String old) throws IOException; }
    /** 올리던 주소를 기억하는 곳 */
    interface Mem { String get(String key); void put(String key, String url); void drop(String key); }
    interface Prog { void on(long sent); }
    /** 폰이 지금 쓰는 인터넷 연결의 이름표. 끊겨 있으면 "" */
    interface Net { String net(); }
    /** 멈추기와 기다리기. check는 계속해도 되는지, rest는 끊긴 뒤 다시 해 보기 전에 잠깐 쉬기 */
    interface Gate extends Net { void check() throws Fail; void rest(int miss) throws Fail; }

    /** 못 올린 까닭 */
    static final String STOP = "stop", WAIT = "wait", AUTH = "auth", FULL = "full", GONE = "gone", NET = "net", HTTP = "http";

    static final class Fail extends IOException {
        final String why;
        Fail(String why, String msg) { super(msg); this.why = why; }
    }
    /** 잠깐 쉬었다가 다시 해 볼 일 */
    private static final class Again extends IOException { Again(String m) { super(m); } }
    private static final class Res { int code; String body = "", loc = ""; long next = 0; }

    private final String api;
    private final Auth auth;
    private final Mem mem;
    private final Gate gate;
    /** 한 바이트도 못 나아간 채 이만큼 잇달아 실패하면 그만둔다 */
    int maxMiss = 8;
    /** 이만큼 동안 한 바이트도 못 보내면 연결을 끊고 다시 잇는다 (신호가 사라져도 폰은 한참 모를 수 있다) */
    long stallMs = 60_000;
    /** 그 사이 폰의 인터넷이 끊겼거나 다른 연결로 바뀌었으면 이만큼만 기다린다 */
    long movedMs = 4_000;

    DriveUp(String api, Auth auth, Mem mem, Gate gate) { this.api = api; this.auth = auth; this.mem = mem; this.gate = gate; }

    /** 폴더에 올리고 파일 id를 돌려준다(드라이브가 id를 안 주면 ""). key가 같으면 지난번에 올리던 데부터 이어서 한다 */
    String put(String folder, String name, String mime, Src src, String key, Prog p) throws Fail {
        final long total = src.size();
        if (total <= 0) throw new Fail(GONE, "빈 파일");
        String url = mem.get(key);
        long from = url == null ? 0 : -1; // -1: 어디까지 받았는지 물어봐야 한다
        long best = 0;                    // 드라이브가 받았다고 한 데까지
        int miss = 0, fresh = 0, renew = 0, stuck = 0, zero = 0;
        while (true) {
            gate.check();
            final String tok = auth.now();
            try {
                Res r;
                if (url == null) {
                    r = begin(tok, folder, name, mime, total);
                    if (r.code == 200 && !r.loc.isEmpty()) { url = r.loc; mem.put(key, url); from = 0; continue; }
                    if (r.code == 401) { if (renew >= 3 || auth.renew(tok) == null) throw new Fail(AUTH, "HTTP 401"); renew++; continue; } // 인터넷 때문에 못 받은 것은 세지 않는다
                    if (busy(r)) throw new Again("HTTP " + r.code);
                    throw new Fail(full(r) ? FULL : HTTP, "HTTP " + r.code + " " + r.body); // 폴더가 없거나 권한이 없다
                }
                r = from < 0 ? ask(tok, url, total) : send(tok, url, mime, src, from, total, p);
                if (r.code == 200 || r.code == 201) { mem.drop(key); if (p != null) p.on(total); return idOf(r.body); }
                if (r.code == 308) {
                    if (r.next >= total && ++stuck < 3) throw new Again("마무리를 기다림");
                    if (r.next < total) {
                        if (r.next > best) { best = r.next; miss = 0; renew = 0; } // 조금이라도 나아갔으면 끊긴 횟수를 다시 센다
                        else if (from >= 0) throw new Again("제자리");
                        else if (r.next == 0 && ++zero == 3) { mem.drop(key); url = null; from = 0; continue; } // 세 번이나 한 바이트도 안 들어갔다: 주소부터 새로 받아 까닭을 듣는다
                        from = r.next;
                        if (p != null) p.on(from);
                        continue;
                    }
                } else {
                    if (r.code == 401) { from = -1; if (renew >= 3 || auth.renew(tok) == null) throw new Fail(AUTH, "HTTP 401"); renew++; continue; }
                    if (busy(r)) throw new Again("HTTP " + r.code);
                    if (full(r)) throw new Fail(FULL, "HTTP " + r.code + " " + r.body);
                }
                // 올리던 주소가 끝났다(일주일이 지났거나 드라이브가 버림): 새 주소로 처음부터
                mem.drop(key);
                url = null; from = 0; best = 0; stuck = 0;
                if (++fresh > 3) throw new Fail(HTTP, "HTTP " + r.code + " " + r.body);
            } catch (Fail f) {
                throw f;
            } catch (IOException e) { // 끊겼다: 쉬었다가 어디까지 갔는지부터 물어본다
                from = url == null ? 0 : -1;
                if (++miss > maxMiss) throw new Fail(NET, String.valueOf(e.getMessage()));
                gate.rest(miss);
            }
        }
    }

    /** 바쁘거나(5xx·429) 너무 빨리 보냈다는 답: 쉬었다 다시 하면 된다 */
    static boolean busy(int code, String body) { return code == 429 || code >= 500 || (code == 403 && body.toLowerCase(java.util.Locale.ROOT).contains("ratelimitexceeded")); }
    static boolean full(int code, String body) { return code == 403 && body.contains("storageQuotaExceeded"); }
    private static boolean busy(Res r) { return busy(r.code, r.body); }
    private static boolean full(Res r) { return full(r.code, r.body); }

    private HttpURLConnection open(String url, String method, String tok, int readMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setInstanceFollowRedirects(false); // 308은 옮겨 가라는 뜻이 아니라 '여기까지 받음'
        c.setConnectTimeout(15_000);
        c.setReadTimeout(readMs);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + tok);
        c.setDoOutput(true);
        return c;
    }

    /** 1) 올릴 주소 받기 */
    private Res begin(String tok, String folder, String name, String mime, long total) throws IOException {
        byte[] meta = ("{\"name\":" + quote(name) + ",\"parents\":[" + quote(folder) + "]}").getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = open(api + "/upload/drive/v3/files?uploadType=resumable&supportsAllDrives=true&fields=id", "POST", tok, 30_000);
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        c.setRequestProperty("X-Upload-Content-Type", mime);
        c.setRequestProperty("X-Upload-Content-Length", String.valueOf(total));
        c.setFixedLengthStreamingMode(meta.length);
        Watch w = new Watch(c, gate, stallMs, movedMs);
        try {
            try (OutputStream os = c.getOutputStream()) { os.write(meta); }
            w.sent();
            return read(c);
        } finally { w.done(); }
    }

    /** 2) 어디까지 받았는지 물어보기 */
    private Res ask(String tok, String url, long total) throws IOException {
        HttpURLConnection c = open(url, "PUT", tok, 30_000);
        c.setRequestProperty("Content-Range", "bytes */" + total);
        c.setFixedLengthStreamingMode(0);
        Watch w = new Watch(c, gate, stallMs, movedMs);
        try {
            c.getOutputStream().close();
            w.sent();
            return read(c);
        } finally { w.done(); }
    }

    /** 3) from부터 끝까지 보내기. 메모리에 통째로 올리지 않는다 */
    private Res send(String tok, String url, String mime, Src src, long from, long total, Prog p) throws IOException {
        InputStream in;
        try { in = src.open(from); if (in == null) throw new IOException("null"); }
        catch (Fail f) { throw f; }
        catch (IOException | RuntimeException e) { throw new Fail(GONE, String.valueOf(e)); }
        HttpURLConnection c = null;
        Watch w = null;
        try {
            c = open(url, "PUT", tok, 180_000);
            c.setRequestProperty("Content-Type", mime);
            if (from > 0) c.setRequestProperty("Content-Range", "bytes " + from + "-" + (total - 1) + "/" + total);
            c.setFixedLengthStreamingMode(total - from);
            w = new Watch(c, gate, stallMs, movedMs);
            OutputStream os = c.getOutputStream();
            byte[] b = new byte[65536];
            long off = from;
            while (off < total) {
                gate.check();
                int n;
                try { n = in.read(b, 0, (int) Math.min(b.length, total - off)); }
                catch (IOException | RuntimeException e) { throw new Fail(GONE, String.valueOf(e)); }
                if (n <= 0) throw new Fail(GONE, "원본이 짧아짐 " + off + "/" + total);
                os.write(b, 0, n);
                off += n;
                w.tick();
                if (p != null) p.on(off);
            }
            os.close();
            w.sent();
            return read(c);
        } catch (IOException e) {
            if (c != null) c.disconnect();
            throw e;
        } finally {
            if (w != null) w.done();
            try { in.close(); } catch (Exception ignored) {}
        }
    }

    /** 요청 하나를 지켜보다가, 멈춰 있으면 연결을 끊는다. 그러면 막혀 있던 쓰기와 읽기가 풀리고 다시 할 수 있다.
     *  - 보내는 중에 stallMs 동안 한 바이트도 못 보냈을 때
     *  - 그 사이 폰의 인터넷이 끊겼거나 다른 연결로 바뀌었는데 movedMs 동안 조용할 때. 와이파이와 LTE를 오가거나 비행기 모드를
     *    껐다 켜면, 예전 연결이 오류도 없이 멈춰 있을 때가 많다. 이미 다 보내고 답을 기다리는 중이면 세 배를 기다려 준다 */
    static final class Watch extends Thread {
        private final HttpURLConnection c;
        private final Net net;
        private final String was;
        private final long stallMs, movedMs;
        private volatile long at = System.nanoTime();
        private volatile boolean off = false, sent = false;
        Watch(HttpURLConnection c, Net net, long stallMs, long movedMs) { super("up-watch"); this.c = c; this.net = net; this.stallMs = stallMs; this.movedMs = movedMs; was = net.net(); setDaemon(true); start(); }
        /** 조금 보냈다 */
        void tick() { at = System.nanoTime(); }
        /** 다 보냈다. 답을 기다리는 시간은 재지 않는다 */
        void sent() { tick(); sent = true; }
        void done() { off = true; }
        @Override public void run() {
            while (!off) {
                try { Thread.sleep(Math.max(50, Math.min(1000, Math.min(stallMs, movedMs) / 4))); } catch (InterruptedException e) { return; }
                final long ms = (System.nanoTime() - at) / 1_000_000L;
                if (off) return;
                if (!sent && ms > stallMs || ms > (sent ? movedMs * 3 : movedMs) && !net.net().equals(was)) { off = true; try { c.disconnect(); } catch (Exception ignored) {} }
            }
        }
    }

    private static Res read(HttpURLConnection c) throws IOException {
        Res r = new Res();
        r.code = c.getResponseCode();
        if (r.code <= 0) throw new Again("답이 없음");
        String loc = c.getHeaderField("Location"), range = c.getHeaderField("Range");
        if (loc != null) r.loc = loc;
        if (range != null) { Matcher m = RANGE.matcher(range); if (m.find()) r.next = Long.parseLong(m.group(1)) + 1; }
        try (InputStream in = r.code < 400 ? c.getInputStream() : c.getErrorStream()) {
            if (in != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0 && out.size() < 200_000) out.write(b, 0, n);
                r.body = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        return r;
    }

    private static final Pattern RANGE = Pattern.compile("0-(\\d+)");
    private static final Pattern ID = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");
    private static String idOf(String body) { Matcher m = ID.matcher(body); return m.find() ? m.group(1) : ""; }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 0x20) b.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }
}
