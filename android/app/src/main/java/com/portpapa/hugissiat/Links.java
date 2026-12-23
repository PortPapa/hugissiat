package com.portpapa.hugissiat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 갤러리 원본에 연결한 영상 (0.9.30~).
 * 앱 폴더에는 작은 미리보기 그림만 영상 이름(05.mp4)으로 두고, 보기와 올리기는 갤러리 원본에서 바로 한다.
 * 기록 폴더의 .links 한 줄 = 이름 \t 미리보기 크기 \t 원본 크기 \t 드라이브에 올렸으면 1 \t 원본 주소
 */
final class Links {
    private Links() {}

    static final class L {
        final long stub, size;
        final boolean up;
        final String uri;
        L(long stub, long size, boolean up, String uri) { this.stub = stub; this.size = size; this.up = up; this.uri = uri; }
    }

    static synchronized LinkedHashMap<String, L> read(File dir) {
        LinkedHashMap<String, L> m = new LinkedHashMap<>();
        try {
            File f = new File(dir, ".links");
            if (!f.isFile()) return m;
            for (String ln : new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).split("\n")) {
                String[] p = ln.split("\t");
                if (p.length == 5) try { m.put(p[0], new L(Long.parseLong(p[1]), Long.parseLong(p[2]), "1".equals(p[3]), p[4].trim())); } catch (NumberFormatException ignored) {}
            }
        } catch (Exception ignored) {}
        return m;
    }

    private static boolean write(File dir, Map<String, L> m) {
        File f = new File(dir, ".links");
        try {
            if (m.isEmpty()) { f.delete(); return true; }
            StringBuilder b = new StringBuilder();
            for (Map.Entry<String, L> e : m.entrySet()) { L l = e.getValue(); b.append(e.getKey()).append('\t').append(l.stub).append('\t').append(l.size).append('\t').append(l.up ? 1 : 0).append('\t').append(l.uri).append('\n'); }
            File tmp = new File(dir, ".links.part");
            try (OutputStream os = new FileOutputStream(tmp)) { os.write(b.toString().getBytes(StandardCharsets.UTF_8)); }
            if (tmp.renameTo(f)) return true;
            f.delete();
            if (tmp.renameTo(f)) return true;
            tmp.delete();
        } catch (Exception ignored) {}
        return false;
    }

    /** 이 파일이 연결한 영상의 미리보기면 그 연결. 번호는 다시 쓰이므로 미리보기 크기까지 맞아야 한다 */
    static L of(File f) {
        if (f.getParentFile() == null) return null;
        L l = read(f.getParentFile()).get(f.getName());
        return l != null && l.stub == f.length() ? l : null;
    }

    static synchronized boolean put(File dir, String name, L l) { LinkedHashMap<String, L> m = read(dir); m.put(name, l); return write(dir, m); }

    /** 연결을 지우고 지운 것을 돌려준다 */
    static synchronized L drop(File dir, String name) { LinkedHashMap<String, L> m = read(dir); L l = m.remove(name); if (l != null) write(dir, m); return l; }

    /** 드라이브에 올라갔다고 적는다 */
    static synchronized void up(File dir, String name) {
        LinkedHashMap<String, L> m = read(dir);
        L l = m.get(name);
        if (l == null || l.up) return;
        m.put(name, new L(l.stub, l.size, true, l.uri));
        write(dir, m);
    }

    /** 순서를 바꿔 이름이 달라졌을 때: 옛 이름 → 새 이름. 목록에 없는 이름은 그대로 둔다 */
    static synchronized void move(File dir, Map<String, String> names) {
        LinkedHashMap<String, L> m = read(dir), n = new LinkedHashMap<>();
        if (m.isEmpty()) return;
        for (Map.Entry<String, L> e : m.entrySet()) if (!names.containsKey(e.getKey())) n.put(e.getKey(), e.getValue());
        for (Map.Entry<String, L> e : m.entrySet()) if (names.containsKey(e.getKey())) n.put(names.get(e.getKey()), e.getValue());
        write(dir, n);
    }

    /** 기록들이 쓰고 있는 원본 주소 전부. photos = 기록 폴더들이 있는 곳 */
    static synchronized java.util.HashSet<String> uris(File photos) {
        java.util.HashSet<String> s = new java.util.HashSet<>();
        File[] ks = photos.listFiles(File::isDirectory);
        if (ks != null) for (File k : ks) for (L x : read(k).values()) s.add(x.uri);
        return s;
    }
}
