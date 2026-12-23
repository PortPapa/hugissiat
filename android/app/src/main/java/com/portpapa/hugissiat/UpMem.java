package com.portpapa.hugissiat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;

/** 올리다 만 파일의 주소를 적어 둔다. 앱이 꺼져도 다음에 이어서 올리려고. 드라이브는 이 주소를 일주일 동안 받아 준다 */
final class UpMem implements DriveUp.Mem {
    private static final long KEEP = 6L * 86_400_000L;
    private static final int MAX = 300;
    private final File f;
    private final LinkedHashMap<String, String[]> m = new LinkedHashMap<>(); // key → {주소, 적은 때}

    UpMem(File f) {
        this.f = f;
        try {
            if (f.isFile()) for (String ln : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                String[] p = ln.split("\t");
                if (p.length == 3 && System.currentTimeMillis() - Long.parseLong(p[2].trim()) < KEEP) m.put(p[0], new String[]{p[1], p[2].trim()});
            }
        } catch (Exception ignored) {}
    }

    @Override public synchronized String get(String key) {
        String[] v = m.get(key);
        if (v == null) return null;
        if (System.currentTimeMillis() - Long.parseLong(v[1]) > KEEP) { m.remove(key); save(); return null; }
        return v[0];
    }

    @Override public synchronized void put(String key, String url) {
        if (url.indexOf('\t') >= 0 || url.indexOf('\n') >= 0) return;
        m.remove(key);
        m.put(key, new String[]{url, String.valueOf(System.currentTimeMillis())});
        for (Iterator<String> it = m.keySet().iterator(); m.size() > MAX && it.hasNext(); ) { it.next(); it.remove(); }
        save();
    }

    @Override public synchronized void drop(String key) { if (m.remove(key) != null) save(); }

    synchronized void clear() { m.clear(); save(); }

    private void save() {
        try {
            if (m.isEmpty()) { f.delete(); return; }
            StringBuilder b = new StringBuilder();
            for (java.util.Map.Entry<String, String[]> e : m.entrySet()) b.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
            File tmp = new File(f.getPath() + ".part");
            try (OutputStream os = new FileOutputStream(tmp)) { os.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete(); }
        } catch (Exception ignored) {}
    }

    /** 폴더·이름·크기·원본이 모두 같을 때만 이어서 올린다 */
    static String key(String... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-1");
            for (String p : parts) { d.update(p.getBytes(StandardCharsets.UTF_8)); d.update((byte) 0); }
            StringBuilder b = new StringBuilder();
            for (byte x : d.digest()) b.append(String.format(java.util.Locale.ROOT, "%02x", x));
            return b.toString();
        } catch (Exception e) { return String.valueOf(java.util.Arrays.hashCode(parts)); }
    }
}
