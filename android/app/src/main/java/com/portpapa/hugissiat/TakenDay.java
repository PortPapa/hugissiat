package com.portpapa.hugissiat;

import java.util.Calendar;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 사진 찍은 날을 2025-09-14 꼴로 읽는다. 없는 날짜(0000:00:00, 1904년 등)와 앞날은 모르는 것(null)으로 본다 */
final class TakenDay {
    private TakenDay() {}

    private static final Pattern EXIF = Pattern.compile("^\\s*(\\d{4})[:\\-/.](\\d{2})[:\\-/.](\\d{2}).*", Pattern.DOTALL);
    private static final Pattern VIDEO = Pattern.compile("^(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2}).*");
    /** IMG_20250914_121314, Screenshot_2025-09-14-12-13-14, 20250914121314 처럼 이름에 날짜가 들어간 것 */
    private static final Pattern NAME = Pattern.compile("(?<!\\d)(20\\d{2})([-_.]?)(0[1-9]|1[0-2])\\2(0[1-9]|[12]\\d|3[01])(?=\\D|$|\\d{6}(?!\\d)|\\d{9}(?!\\d))");
    /** 카카오톡 등이 저장하는 1694659200000.jpg (밀리초) */
    private static final Pattern MILLIS = Pattern.compile("(?<!\\d)(1\\d{12})(?!\\d)");

    static String exif(String s) {
        if (s == null) return null;
        Matcher m = EXIF.matcher(s);
        return m.matches() ? day(num(m.group(1)), num(m.group(2)), num(m.group(3))) : null;
    }

    /** 영상의 날짜는 세계 표준시로 적혀 있어서 폰의 시간대로 바꾼다: 20250914T031522.000Z */
    static String video(String s, TimeZone tz) {
        if (s == null) return null;
        Matcher m = VIDEO.matcher(s.trim());
        if (!m.matches()) return exif(s);
        if (num(m.group(1)) < 2000) return null;
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(num(m.group(1)), num(m.group(2)) - 1, num(m.group(3)), num(m.group(4)), num(m.group(5)), num(m.group(6)));
        return millis(c.getTimeInMillis(), tz);
    }

    static String name(String s, TimeZone tz) {
        if (s == null) return null;
        Matcher m = NAME.matcher(s);
        while (m.find()) {
            String d = day(num(m.group(1)), num(m.group(3)), num(m.group(4)));
            if (d != null) return d;
        }
        m = MILLIS.matcher(s);
        return m.find() ? millis(Long.parseLong(m.group(1)), tz) : null;
    }

    static String millis(long t, TimeZone tz) {
        if (t <= 0) return null;
        Calendar c = Calendar.getInstance(tz);
        c.setTimeInMillis(t);
        return day(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    private static int num(String s) { return Integer.parseInt(s); }

    /** 실제 있는 날이고 2000년부터 내일까지일 때만 */
    private static String day(int y, int m, int d) {
        if (y < 2000 || m < 1 || m > 12 || d < 1) return null;
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(y, m - 1, 1);
        if (d > c.getActualMaximum(Calendar.DAY_OF_MONTH)) return null;
        c.set(Calendar.DAY_OF_MONTH, d);
        if (c.getTimeInMillis() > System.currentTimeMillis() + 86_400_000L) return null;
        return String.format(java.util.Locale.ROOT, "%04d-%02d-%02d", y, m, d);
    }
}
