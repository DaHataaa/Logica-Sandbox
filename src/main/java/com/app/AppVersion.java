package com.app;

/**
 * Версия приложения. Должна совпадать с pom.xml, README и manifest при релизе.
 */
public final class AppVersion {
    public static final String VERSION = "2.8.11";

    private AppVersion() {
    }

    public static String current() {
        String override = System.getProperty("logica.version");
        if (override != null && parse(override) != null) return normalize(override);
        return VERSION;
    }

    public static String normalize(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    /** Разбирает версию вида "v2.1.4" / "2.1" / "2.1.4-beta" в числовые компоненты. */
    public static int[] parse(String raw) {
        String s = normalize(raw);
        if (s.isEmpty()) return null;
        // отрезаем суффиксы вроде -beta, +build
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '-' || c == '+' || c == ' ') { cut = i; break; }
        }
        s = s.substring(0, cut);
        String[] parts = s.split("\\.");
        if (parts.length == 0 || parts.length > 4) return null;
        int[] res = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) return null;
            int end = 0;
            while (end < p.length() && Character.isDigit(p.charAt(end))) end++;
            if (end == 0) return null;
            try {
                res[i] = Integer.parseInt(p.substring(0, end));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return res;
    }

    /** >0 если a новее b, <0 если старее, 0 если равны/неразбираемы. */
    public static int compare(String a, String b) {
        int[] pa = parse(a);
        int[] pb = parse(b);
        if (pa == null || pb == null) return 0;
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    public static boolean isNewer(String candidate, String current) {
        return compare(candidate, current) > 0;
    }
}
