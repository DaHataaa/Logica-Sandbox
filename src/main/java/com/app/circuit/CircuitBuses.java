package com.app.circuit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Автоматическое определение шин среди портов схемы.
 * Шина — группа портов одного типа/стороны/направления на одной линии
 * с одинаковым шагом. Ничего вручную нумеровать не нужно.
 */
public final class CircuitBuses {
    public static final class Group {
        public final String name;
        public final List<Port> ports;
        public final int msb;
        public final int lsb;

        Group(String name, List<Port> ports) {
            this.name = name;
            this.ports = ports;
            this.msb = ports.size() - 1;
            this.lsb = 0;
        }
    }

    private CircuitBuses() {
    }

    public static void apply(List<Port> ports, String[][] blocks, int w, int h) {
        if (ports == null) return;
        int n = ports.size();
        String[] oldBus = new String[n];
        String[] oldLabel = new String[n];
        for (int i = 0; i < n; i++) {
            Port p = ports.get(i);
            oldBus[i] = p.noBus ? "" : (p.bus == null ? "" : p.bus.trim());
            oldLabel[i] = p.label == null ? "" : p.label.trim();
            p.bus = "";
            p.bit = -1;
        }

        boolean[] used = new boolean[n];
        List<Group> groups = new ArrayList<>();
        Set<String> taken = new HashSet<>();

        // Горизонтальные линии (слева направо).
        Map<String, List<Integer>> byRow = new HashMap<>();
        for (int i = 0; i < n; i++) {
            Port p = ports.get(i);
            if (p.noBus || !isCandidate(p, blocks, w, h)) continue;
            char dir = dirAt(blocks, p.x, p.y);
            String key = p.y + "|" + p.kind + "|" + p.side + "|" + dir;
            byRow.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> list : byRow.values()) {
            list.sort(Comparator.comparingInt(a -> ports.get(a).x));
            processRow(list, ports, blocks, w, h, used, oldBus, oldLabel, groups, taken);
        }

        // Вертикальные линии (сверху вниз).
        Map<String, List<Integer>> byCol = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (used[i]) continue;
            Port p = ports.get(i);
            if (p.noBus || !isCandidate(p, blocks, w, h)) continue;
            char dir = dirAt(blocks, p.x, p.y);
            String key = p.x + "|" + p.kind + "|" + p.side + "|" + dir;
            byCol.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        for (List<Integer> list : byCol.values()) {
            list.sort(Comparator.comparingInt(a -> ports.get(a).y));
            processColumn(list, ports, blocks, w, h, used, oldBus, oldLabel, groups, taken);
        }

        // Группы сохраняем в портах: имя шины + номер бита (старший бит сверху/слева).
        for (Group g : groups) {
            int width = g.ports.size();
            for (int i = 0; i < width; i++) {
                Port p = g.ports.get(i);
                p.bus = g.name;
                p.bit = width - 1 - i;
                p.label = "";
            }
        }
    }

    private static void processRow(List<Integer> list, List<Port> ports, String[][] blocks, int w, int h,
                                   boolean[] used, String[] oldBus, String[] oldLabel,
                                   List<Group> out, Set<String> taken) {
        if (list.size() < 2) return;
        int start = 0;
        while (start < list.size() - 1) {
            int a = list.get(start);
            int b = list.get(start + 1);
            if (used[a] || used[b]) { start++; continue; }
            int step = ports.get(b).x - ports.get(a).x;
            if (step <= 0) { start++; continue; }
            int end = start + 1;
            while (end + 1 < list.size() && !used[list.get(end + 1)]
                    && ports.get(list.get(end + 1)).x - ports.get(list.get(end)).x == step) {
                end++;
            }
            List<Integer> run = new ArrayList<>();
            for (int k = start; k <= end; k++) run.add(list.get(k));
            tryGroup(run, ports, oldBus, oldLabel, used, out, taken);
            start = end + 1;
        }
    }

    private static void processColumn(List<Integer> list, List<Port> ports, String[][] blocks, int w, int h,
                                      boolean[] used, String[] oldBus, String[] oldLabel,
                                      List<Group> out, Set<String> taken) {
        if (list.size() < 2) return;
        int start = 0;
        while (start < list.size() - 1) {
            int a = list.get(start);
            int b = list.get(start + 1);
            if (used[a] || used[b]) { start++; continue; }
            int step = ports.get(b).y - ports.get(a).y;
            if (step <= 0) { start++; continue; }
            int end = start + 1;
            while (end + 1 < list.size() && !used[list.get(end + 1)]
                    && ports.get(list.get(end + 1)).y - ports.get(list.get(end)).y == step) {
                end++;
            }
            List<Integer> run = new ArrayList<>();
            for (int k = start; k <= end; k++) run.add(list.get(k));
            tryGroup(run, ports, oldBus, oldLabel, used, out, taken);
            start = end + 1;
        }
    }

    private static void tryGroup(List<Integer> run, List<Port> ports, String[] oldBus, String[] oldLabel,
                                 boolean[] used, List<Group> out, Set<String> taken) {
        if (run.size() < 2) return;

        // 1) Все уже были одной шиной с общим именем — сохраняем имя.
        String commonBus = null;
        boolean sameBus = true;
        for (int idx : run) {
            String b = oldBus[idx];
            if (b.isEmpty()) { sameBus = false; break; }
            if (commonBus == null) commonBus = b;
            else if (!commonBus.equals(b)) { sameBus = false; break; }
        }
        String name = sameBus ? commonBus : null;

        // 2) Старые подписи вида a7, a6, ... / DATA3: общий префикс + полный набор цифр 0..N-1.
        if (name == null) {
            String prefix = null;
            boolean labelsOk = true;
            boolean allEmpty = true;
            Set<Integer> suffixes = new HashSet<>();
            for (int idx : run) {
                String l = oldLabel[idx];
                if (!l.isEmpty()) allEmpty = false;
                if (l.isEmpty()) { labelsOk = false; break; }
                int cut = l.length();
                while (cut > 0 && Character.isDigit(l.charAt(cut - 1))) cut--;
                String base = l.substring(0, cut);
                String num = l.substring(cut);
                if (base.isEmpty() || num.isEmpty()) { labelsOk = false; break; }
                if (prefix == null) prefix = base;
                else if (!prefix.equals(base)) { labelsOk = false; break; }
                try {
                    suffixes.add(Integer.parseInt(num));
                } catch (Exception ex) {
                    labelsOk = false;
                    break;
                }
            }
            boolean contiguous = labelsOk && suffixes.size() == run.size();
            if (contiguous) {
                for (int b = 0; b < run.size(); b++) {
                    if (!suffixes.contains(b)) { contiguous = false; break; }
                }
            }
            if (contiguous && prefix != null && !prefix.isEmpty()) {
                name = cutName(prefix);
            } else if (allEmpty) {
                name = uniqueName(taken, oldBus, oldLabel);
            } else {
                return; // обычные одиночные подписи не трогаем
            }
        }
        if (name == null || name.isEmpty()) name = uniqueName(taken, oldBus, oldLabel);
        name = cutName(name);
        // Разводим одинаковые имена, если это независимые группы.
        String unique = name;
        int suffix = 2;
        while (taken.contains(unique)) {
            String s = String.valueOf(suffix++);
            int maxBase = Math.max(1, 5 - s.length());
            unique = (name.length() > maxBase ? name.substring(0, maxBase) : name) + s;
        }
        taken.add(unique);

        List<Port> groupPorts = new ArrayList<>();
        for (int idx : run) {
            if (used[idx]) return;
            used[idx] = true;
            groupPorts.add(ports.get(idx));
        }
        out.add(new Group(unique, groupPorts));
    }

    private static String uniqueName(Set<String> taken, String[] oldBus, String[] oldLabel) {
        String base = "BUS";
        if (!taken.contains(base)) return base;
        for (int i = 2; i < 1000; i++) {
            String s = String.valueOf(i);
            String n = "BUS" + s;
            if (n.length() > 5) n = "B" + s;
            if (!taken.contains(n)) return n;
        }
        return "B";
    }

    private static String cutName(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 5 ? t.substring(0, 5) : t;
    }

    public static boolean isCandidate(Port p, String[][] blocks, int w, int h) {
        if (p == null || blocks == null || p.x < 0 || p.y < 0 || p.x >= w || p.y >= h) return false;
        if (p.y >= blocks.length || blocks[p.y] == null || p.x >= blocks[p.y].length) return false;
        String raw = blocks[p.y][p.x];
        if (raw == null) return false;
        String n = CircuitRenderer.blockName(raw);
        return n.equals("arrow") || n.equals("bridge") || n.equals("getter");
    }

    public static char dirAt(String[][] blocks, int x, int y) {
        if (blocks == null || y < 0 || y >= blocks.length || blocks[y] == null || x < 0 || x >= blocks[y].length) return 'u';
        String raw = blocks[y][x];
        return CircuitRenderer.blockDirChar(raw);
    }

    public static List<Group> groupsOf(List<Port> ports) {
        if (ports == null) return Collections.emptyList();
        Map<String, List<Port>> map = new HashMap<>();
        for (Port p : ports) {
            if (p == null || !p.isBusPort()) continue;
            map.computeIfAbsent(p.bus, k -> new ArrayList<>()).add(p);
        }
        List<Group> res = new ArrayList<>();
        for (Map.Entry<String, List<Port>> e : map.entrySet()) {
            List<Port> list = e.getValue();
            list.sort((a, b) -> Integer.compare(b.bit, a.bit));
            res.add(new Group(e.getKey(), list));
        }
        return res;
    }
}
