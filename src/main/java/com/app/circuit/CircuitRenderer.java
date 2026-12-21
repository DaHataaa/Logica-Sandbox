package com.app.circuit;

import com.app.graphics.ColorConfig;
import com.app.graphics.SpriteManager;
import javafx.geometry.VPos;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Отрисовка блока интегральной схемы. Используется и в мире (GridRenderer),
 * и в мастере/библиотеке — чтобы превью совпадало с тем, что видно на карте.
 */
public final class CircuitRenderer {

    public interface LitProvider {
        boolean isLit(int offX, int offY);
    }

    private CircuitRenderer() {
    }

    private static final class Colors {
        final Color bg;
        final Color grid;
        final Color signalOn;
        final Color arrow;
        final ColorConfig raw;
        final Map<String, Color> blockColors = new HashMap<>();

        Colors(ColorConfig raw) {
            this.raw = raw;
            this.bg = Color.web(raw.getBackground());
            this.grid = Color.web(raw.getGrid());
            this.signalOn = Color.web(raw.getSignalOn());
            this.arrow = Color.web(raw.getArrow());
        }

        Color block(String name) {
            Color c = blockColors.get(name);
            if (c == null) {
                String hex = raw.getColorForBlock(name);
                try {
                    c = Color.web(hex);
                } catch (Exception e) {
                    c = grid;
                }
                blockColors.put(name, c);
            }
            return c;
        }
    }

    public static String blockName(String block) {
        if (block == null || block.isEmpty() || block.equals("0")) return "0";
        int pipe = block.indexOf('|');
        String b = pipe >= 0 ? block.substring(0, pipe) : block;
        if (b.equals("power") || b.equals("peg")) return b;
        int us = b.indexOf('_');
        if (us > 0) return b.substring(0, us);
        return b;
    }

    public static char blockDirChar(String block) {
        if (block == null) return 'u';
        int pipe = block.indexOf('|');
        String b = pipe >= 0 ? block.substring(0, pipe) : block;
        int us = b.indexOf('_');
        if (us >= 0 && us + 2 < b.length()) return b.charAt(us + 2);
        return 'u';
    }

    /** Подбирает размер клетки, чтобы блок целиком влез в область. */
    public static double fitCellSize(CircuitDefinition def, double availW, double availH, double maxCell) {
        int bw = def.getBlockWidth();
        int bh = def.getBlockHeight();
        double c = Math.min(availW / bw, availH / bh);
        if (c > maxCell) c = maxCell;
        if (c < 2) c = 2;
        return c;
    }

    private static void drawArrowHead(GraphicsContext gc, double cx, double cy,
                                      double dx, double dy, double half, Color color) {
        double px = -dy;
        double py = dx;
        double tipX = cx + dx * half;
        double tipY = cy + dy * half;
        double baseX = cx - dx * half * 0.72;
        double baseY = cy - dy * half * 0.72;
        double wing = half * 0.82;
        gc.setFill(color);
        gc.fillPolygon(
                new double[]{tipX, baseX + px * wing, baseX - px * wing},
                new double[]{tipY, baseY + py * wing, baseY - py * wing},
                3
        );
    }

    /**
     * Рисует блок схемы.
     *
     * @param originX          левый верхний угол блока на экране
     * @param originY          верхний угол
     * @param cellSize         размер клетки на экране
     * @param lit              откуда брать состояние клеток блока (смещения от угла); null — всё выключено
     * @param internalSignals  состояния внутренних клеток снимка (для превью), может быть null
     * @param previewEnabled   разрешено ли превью при достаточном размере блока
     */
    public static void render(GraphicsContext gc, CircuitDefinition def, int rotation,
                              double originX, double originY, double cellSize,
                              LitProvider lit, boolean[] internalSignals,
                              int previewMinPx, boolean previewEnabled) {
        render(gc, def, rotation, false, originX, originY, cellSize, lit, internalSignals, previewMinPx, previewEnabled);
    }

    public static void render(GraphicsContext gc, CircuitDefinition def, int rotation, boolean mirrored,
                              double originX, double originY, double cellSize,
                              LitProvider lit, boolean[] internalSignals,
                              int previewMinPx, boolean previewEnabled) {
        renderInternal(gc, def, rotation, mirrored, originX, originY, cellSize, lit,
                internalSignals, previewMinPx, previewEnabled, null);
    }

    /**
     * Вариант с заранее отрисованной кэшированной картинкой внутренней схемы:
     * в кадре вставляется одним drawImage вместо тысяч fillRect.
     */
    public static void renderWithCachedPreview(GraphicsContext gc, CircuitDefinition def, int rotation, boolean mirrored,
                                               double originX, double originY, double cellSize,
                                               LitProvider lit, int previewMinPx, boolean previewEnabled,
                                               WritableImage previewImage) {
        renderInternal(gc, def, rotation, mirrored, originX, originY, cellSize, lit,
                null, previewMinPx, previewEnabled, previewImage);
    }

    private static void renderInternal(GraphicsContext gc, CircuitDefinition def, int rotation, boolean mirrored,
                                       double originX, double originY, double cellSize,
                                       LitProvider lit, boolean[] internalSignals,
                                       int previewMinPx, boolean previewEnabled, WritableImage previewImage) {
        if (def == null || cellSize <= 0) return;
        Colors colors = new Colors(SpriteManager.getInstance().getColors());

        int defW = def.getBlockWidth();
        int defH = def.getBlockHeight();
        int r = ((rotation % 4) + 4) % 4;
        int fw = (r & 1) == 0 ? defW : defH;
        int fh = (r & 1) == 0 ? defH : defW;
        double wPx = fw * cellSize;
        double hPx = fh * cellSize;

        gc.save();
        try {
            // 1. Фон блока
            gc.setFill(colors.bg);
            gc.fillRect(originX, originY, wPx, hPx);

            // 2. Подсветка клеток
            if (lit != null) {
                gc.setFill(colors.signalOn);
                for (int cy = 0; cy < defH; cy++) {
                    for (int cx = 0; cx < defW; cx++) {
                        int ox = CircuitInstance.orientCellX(cx, cy, defW, defH, r, mirrored);
                        int oy = CircuitInstance.orientCellY(cx, cy, defW, defH, r, mirrored);
                        if (lit.isLit(ox, oy)) {
                            gc.fillRect(originX + ox * cellSize, originY + oy * cellSize,
                                    cellSize + 0.5, cellSize + 0.5);
                        }
                    }
                }
            }

            // 3. Содержимое: превью схемы или подпись
            boolean wantPreview = previewEnabled && (internalSignals != null || previewImage != null)
                    && cellSize >= 6 && Math.max(wPx, hPx) >= previewMinPx && fw >= 3 && fh >= 3;
            if (wantPreview) {
                if (previewImage != null) {
                    drawPreviewImage(gc, colors, r, mirrored, originX, originY, cellSize, fw, fh, previewImage);
                } else {
                    drawPreview(gc, colors, def, r, mirrored, originX, originY, cellSize, fw, fh, internalSignals);
                }
            } else {
                if (cellSize >= 8) {
                    // Едва заметная внутренняя сетка, чтобы блок выглядел как матрица
                    gc.setStroke(Color.web(colors.raw.getGrid(), 0.14));
                    gc.setLineWidth(Math.max(1.0, cellSize * 0.035));
                    for (int i = 1; i < fw; i++) {
                        double x = originX + i * cellSize;
                        gc.strokeLine(x, originY, x, originY + hPx);
                    }
                    for (int j = 1; j < fh; j++) {
                        double y = originY + j * cellSize;
                        gc.strokeLine(originX, y, originX + wPx, y);
                    }
                }
                drawCenterLabel(gc, colors, def, defW, defH, originX, originY, wPx, hPx, cellSize);
            }

            // 3.5. Связки «порт на рамке ↔ его блок во внутреннем превью»
            if (wantPreview && lit != null && def.ports != null && !def.ports.isEmpty()) {
                drawPortPreviewLinks(gc, colors, def, r, mirrored, originX, originY,
                        cellSize, fw, fh, defW, defH, lit);
            }

            // 4. Рамка
            if (cellSize < 4) {
                gc.setStroke(colors.grid);
                gc.setLineWidth(1);
                gc.strokeRect(originX + 0.5, originY + 0.5, Math.max(1, wPx - 1), Math.max(1, hPx - 1));
            } else {
                double lw = Math.max(1.6, cellSize * 0.085);
                gc.setStroke(colors.grid);
                gc.setLineWidth(lw);
                gc.strokeRect(originX + lw / 2, originY + lw / 2, wPx - lw, hPx - lw);
            }

            // 5. Порты: полупрозрачные стрелки направления + непрозрачные подписи
            if (def.ports != null && cellSize >= 4) {
                Color arrowFill = Color.web(colors.raw.getArrow(), 0.26);
                for (int i = 0; i < def.ports.size(); i++) {
                    Port p = def.ports.get(i);
                    int bx = def.portBlockX(p);
                    int by = def.portBlockY(p);
                    int ox = CircuitInstance.orientCellX(bx, by, defW, defH, r, mirrored);
                    int oy = CircuitInstance.orientCellY(bx, by, defW, defH, r, mirrored);
                    double px = originX + ox * cellSize;
                    double py = originY + oy * cellSize;
                    Side ws = CircuitInstance.orientSide(p.side, r, mirrored);
                    double dx = ws.dx;
                    double dy = ws.dy;
                    if (p.kind == Port.Kind.IN) {
                        dx = -dx;
                        dy = -dy;
                    }
                    drawArrowHead(gc, px + cellSize / 2, py + cellSize / 2, dx, dy, cellSize * 0.34, arrowFill);

                    String label;
                    if (p.isBusPort()) {
                        label = def.busNumbersExpanded ? String.valueOf(p.bit) : "";
                    } else {
                        label = p.label == null ? "" : p.label.trim();
                    }
                    if (!label.isEmpty() && cellSize >= 7) {
                        int len = label.length();
                        double fs = Math.min(cellSize * 0.48, cellSize * 0.84 / (0.62 * Math.max(1, len)));
                        fs = Math.max(4.0, fs);
                        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
                        gc.setFill(colors.grid);
                        gc.setTextAlign(TextAlignment.CENTER);
                        gc.setTextBaseline(VPos.CENTER);
                        gc.fillText(label, px + cellSize / 2, py + cellSize / 2 + fs * 0.04);
                    }
                }
                if (cellSize >= 5) {
                    drawBusLabels(gc, colors, def, r, mirrored, originX, originY, cellSize, fw, fh, defW, defH);
                }
            }
        } finally {
            gc.restore();
        }
    }

    /** Геометрия одной шины на конкретной стороне блока (координаты — в клетках). */
    private static final class BusGeom {
        final CircuitBuses.Group group;
        final Side side;
        final double a1, a2; // диапазон вдоль стороны
        double trimLo = 0.16, trimHi = 0.16; // отступы от краёв, чтобы соседние шины не сливались

        BusGeom(CircuitBuses.Group group, Side side, double a1, double a2) {
            this.group = group;
            this.side = side;
            this.a1 = a1;
            this.a2 = a2;
        }
    }

    private static void drawBusLabels(GraphicsContext gc, Colors colors, CircuitDefinition def,
                                      int r, boolean mirrored, double originX, double originY,
                                      double cellSize, int fw, int fh, int defW, int defH) {
        if (def.ports == null || def.ports.isEmpty()) return;
        Color busColor = Color.web(colors.raw.getArrow(), 0.62);

        // Собираем геометрию шин; одна шина может теоретически занимать несколько сторон.
        List<BusGeom> geoms = new ArrayList<>();
        for (CircuitBuses.Group g : CircuitBuses.groupsOf(def.ports)) {
            if (g.ports == null || g.ports.isEmpty()) continue;
            for (Side side : Side.values()) {
                int minOx = Integer.MAX_VALUE, maxOx = Integer.MIN_VALUE;
                int minOy = Integer.MAX_VALUE, maxOy = Integer.MIN_VALUE;
                boolean any = false;
                for (Port p : g.ports) {
                    if (p.side != side) continue;
                    any = true;
                    int bx = def.portBlockX(p);
                    int by = def.portBlockY(p);
                    int ox = CircuitInstance.orientCellX(bx, by, defW, defH, r, mirrored);
                    int oy = CircuitInstance.orientCellY(bx, by, defW, defH, r, mirrored);
                    if (ox < minOx) minOx = ox;
                    if (ox > maxOx) maxOx = ox;
                    if (oy < minOy) minOy = oy;
                    if (oy > maxOy) maxOy = oy;
                }
                if (!any) continue;
                Side ws = CircuitInstance.orientSide(side, r, mirrored);
                boolean horizontal = ws == Side.TOP || ws == Side.BOTTOM;
                double a1 = horizontal ? minOx : minOy;
                double a2 = (horizontal ? maxOx : maxOy) + 1.0;
                geoms.add(new BusGeom(g, ws, a1, a2));
            }
        }
        if (geoms.isEmpty()) return;

        // Если рядом на одной стороне есть ещё одна шина — раздвигаем скобки и подписи,
        // чтобы между ними оставался явный визуальный зазор с разделительными штрихами.
        for (Side ws : Side.values()) {
            List<BusGeom> list = new ArrayList<>();
            for (BusGeom x : geoms) if (x.side == ws) list.add(x);
            if (list.size() < 2) continue;
            list.sort(Comparator.comparingDouble(x -> x.a1));
            for (int i = 0; i < list.size(); i++) {
                BusGeom cur = list.get(i);
                if (i > 0 && cur.a1 - list.get(i - 1).a2 <= 1.25) cur.trimLo = 0.34;
                if (i + 1 < list.size() && list.get(i + 1).a1 - cur.a2 <= 1.25) cur.trimHi = 0.34;
            }
        }

        double lw = Math.max(1.2, cellSize * 0.08);
        double tick = Math.max(2.0, cellSize * 0.24);
        double depth = cellSize * 0.98;
        for (BusGeom x : geoms) {
            CircuitBuses.Group g = x.group;
            Side ws = x.side;
            boolean horizontal = ws == Side.TOP || ws == Side.BOTTOM;
            double s1 = (horizontal ? originX : originY) + x.a1 * cellSize;
            double s2 = (horizontal ? originX : originY) + x.a2 * cellSize;
            double lineA = s1 + x.trimLo * cellSize;
            double lineB = s2 - x.trimHi * cellSize;
            if (lineB - lineA < cellSize * 0.30) {
                // Совсем короткая шина (2 бита) — оставляем хотя бы небольшую скобку.
                lineA = s1 + Math.min(x.trimLo, 0.12) * cellSize;
                lineB = s2 - Math.min(x.trimHi, 0.12) * cellSize;
                if (lineB < lineA) { lineA = lineB = (s1 + s2) / 2.0; }
            }

            // Скобка шины с концевыми засечками: [____] — хорошо отделяет соседние шины.
            gc.setStroke(busColor);
            gc.setLineWidth(lw);
            gc.setLineCap(StrokeLineCap.BUTT);
            if (horizontal) {
                double ly = ws == Side.TOP ? originY + depth : originY + fh * cellSize - depth;
                double ty = ws == Side.TOP ? ly - tick : ly + tick;
                gc.strokeLine(lineA, ly, lineB, ly);
                if (lineB - lineA > 0.5) {
                    gc.strokeLine(lineA, ly, lineA, ty);
                    gc.strokeLine(lineB, ly, lineB, ty);
                }
            } else {
                double lx = ws == Side.LEFT ? originX + depth : originX + fw * cellSize - depth;
                double tx = ws == Side.LEFT ? lx - tick : lx + tick;
                gc.strokeLine(lx, lineA, lx, lineB);
                if (lineB - lineA > 0.5) {
                    gc.strokeLine(lx, lineA, tx, lineA);
                    gc.strokeLine(lx, lineB, tx, lineB);
                }
            }

            if (def.busNumbersExpanded || cellSize < 6) continue;
            String text = g.name + "[" + g.msb + ":" + g.lsb + "]";
            int len = Math.max(1, text.length());
            double availSpan = Math.max(0.0, (s2 - s1) - (x.trimLo + x.trimHi) * cellSize);
            double avail = Math.max(cellSize * 0.55, availSpan * 0.96);
            double maxFs = Math.min(cellSize * 0.50, avail / (0.62 * len));
            if (maxFs < 3.0) continue;
            double textW = len * maxFs * 0.62;
            double pillW = Math.min(availSpan > 0 ? availSpan : cellSize, textW + maxFs * 0.66);
            double pillH = maxFs * 1.42;
            double trimA = x.trimLo * cellSize, trimB = x.trimHi * cellSize;
            double center = (s1 + s2) / 2.0;
            double minC = s1 + trimA + pillW / 2.0;
            double maxC = s2 - trimB - pillW / 2.0;
            if (maxC >= minC) center = Math.max(minC, Math.min(maxC, center));

            // Мягкая подложка под подписью — текст читается поверх стрелок и линий сетки.
            Color bg = colors.bg;
            gc.setFont(Font.font("Monospaced", FontWeight.BOLD, maxFs));
            gc.setTextAlign(TextAlignment.CENTER);
            gc.setTextBaseline(VPos.CENTER);
            if (horizontal) {
                double cy = ws == Side.TOP ? originY + cellSize * 0.5 : originY + (fh - 0.5) * cellSize;
                gc.setFill(Color.color(bg.getRed(), bg.getGreen(), bg.getBlue(), 0.90));
                gc.fillRoundRect(center - pillW / 2.0, cy - pillH / 2.0, pillW, pillH,
                        pillH * 0.55, pillH * 0.55);
                gc.setFill(colors.grid);
                gc.fillText(text, center, cy + maxFs * 0.03);
            } else {
                double cx = ws == Side.LEFT ? originX + cellSize * 0.5 : originX + (fw - 0.5) * cellSize;
                gc.save();
                try {
                    gc.translate(cx, center);
                    gc.rotate(-90.0);
                    gc.setFill(Color.color(bg.getRed(), bg.getGreen(), bg.getBlue(), 0.90));
                    gc.fillRoundRect(-pillW / 2.0, -pillH / 2.0, pillW, pillH,
                            pillH * 0.55, pillH * 0.55);
                    gc.setFill(colors.grid);
                    gc.fillText(text, 0, maxFs * 0.03);
                } finally {
                    gc.restore();
                }
            }
        }
    }

    /**
     * Линии от края порта на рамке блока к краю соответствующего мини-блока во внутреннем превью.
     * Цвет — как у порта (полупрозрачный arrow); если порт под сигналом — signal_on.
     */
    private static void drawPortPreviewLinks(GraphicsContext gc, Colors colors, CircuitDefinition def,
                                             int r, boolean mirrored,
                                             double originX, double originY, double cellSize,
                                             int fw, int fh, int defW, int defH,
                                             LitProvider lit) {
        double snapW = def.width, snapH = def.height;
        if (snapW <= 0 || snapH <= 0) return;
        double baseW = (defW - 2) * cellSize;
        double baseH = (defH - 2) * cellSize;
        double sc = Math.min(baseW / snapW, baseH / snapH);
        double drawW = snapW * sc;
        double drawH = snapH * sc;
        double centerX = originX + fw * cellSize / 2.0;
        double centerY = originY + fh * cellSize / 2.0;
        double lw = Math.max(1.6, Math.min(4.0, cellSize * 0.085));
        double portHalf = cellSize * 0.5;
        double miniHalf = sc * (sc >= 7 ? 0.33 : 0.5);

        gc.save();
        try {
            gc.setLineCap(StrokeLineCap.ROUND);
            gc.setLineWidth(lw);
            for (int i = 0; i < def.ports.size(); i++) {
                Port p = def.ports.get(i);
                if (p == null) continue;

                int pbx = def.portBlockX(p);
                int pby = def.portBlockY(p);
                int pox = CircuitInstance.orientCellX(pbx, pby, defW, defH, r, mirrored);
                int poy = CircuitInstance.orientCellY(pbx, pby, defW, defH, r, mirrored);
                double portX = originX + (pox + 0.5) * cellSize;
                double portY = originY + (poy + 0.5) * cellSize;

                double sx = Math.max(0, Math.min(snapW - 1, p.x));
                double sy = Math.max(0, Math.min(snapH - 1, p.y));
                double lx = -drawW / 2.0 + (sx + 0.5) * sc;
                double ly = -drawH / 2.0 + (sy + 0.5) * sc;
                if (mirrored) lx = -lx;
                double rx, ry;
                switch (r) {
                    case 1: rx = -ly; ry = lx; break;
                    case 2: rx = -lx; ry = -ly; break;
                    case 3: rx = ly; ry = -lx; break;
                    default: rx = lx; ry = ly; break;
                }
                double miniX = centerX + rx;
                double miniY = centerY + ry;

                boolean on = lit.isLit(pox, poy);
                Color col = on ? colors.signalOn : Color.web(colors.raw.getArrow(), 0.26);
                double dx = miniX - portX;
                double dy = miniY - portY;
                double tStart = rectExitFraction(dx, dy, portHalf);
                double tEnd = 1.0 - rectExitFraction(dx, dy, miniHalf);
                double startX = portX, startY = portY;
                double endX = miniX, endY = miniY;
                if (tEnd > tStart) {
                    startX = portX + dx * tStart;
                    startY = portY + dy * tStart;
                    endX = portX + dx * tEnd;
                    endY = portY + dy * tEnd;
                }
                gc.setStroke(col);
                gc.strokeLine(startX, startY, endX, endY);
                double dotR = lw * 0.62;
                gc.setFill(col);
                gc.fillOval(endX - dotR, endY - dotR, dotR * 2, dotR * 2);
            }
        } finally {
            gc.restore();
        }
    }

    /** Доля пути от центра прямоугольника до его края вдоль вектора (dx, dy). */
    private static double rectExitFraction(double dx, double dy, double half) {
        double t = Double.POSITIVE_INFINITY;
        double ax = Math.abs(dx);
        double ay = Math.abs(dy);
        if (ax > 1e-9) t = Math.min(t, half / ax);
        if (ay > 1e-9) t = Math.min(t, half / ay);
        return Double.isInfinite(t) ? 1.0 : t;
    }

    private static void drawCenterLabel(GraphicsContext gc, Colors colors, CircuitDefinition def,
                                        int defW, int defH, double originX, double originY,
                                        double wPx, double hPx, double cellSize) {
        if (def.label == null || def.label.trim().isEmpty() || cellSize < 6) return;
        String t = def.label.trim();
        double maxW = (defW - 2) * cellSize * 0.88;
        double maxH = (defH - 2) * cellSize * 0.58;
        if (maxW <= 1 || maxH <= 1) return;
        double fs = Math.min(maxH, maxW / (0.62 * Math.max(1, t.length())));
        fs = Math.max(4.0, fs);
        gc.setFont(Font.font("Monospaced", FontWeight.BOLD, fs));
        gc.setFill(colors.grid);
        gc.setTextAlign(TextAlignment.CENTER);
        gc.setTextBaseline(VPos.CENTER);
        gc.fillText(t, originX + wPx / 2, originY + hPx / 2 + fs * 0.03);
    }

    private static void drawPreview(GraphicsContext gc, Colors colors, CircuitDefinition def, int r,
                                    boolean mirrored, double originX, double originY, double cellSize,
                                    int fw, int fh, boolean[] internalSignals) {
        double ix0 = originX + cellSize;
        double iy0 = originY + cellSize;
        double iw = (fw - 2) * cellSize;
        double ih = (fh - 2) * cellSize;
        if (iw <= 2 || ih <= 2) return;

        gc.save();
        try {
            gc.beginPath();
            gc.rect(ix0, iy0, iw, ih);
            gc.clip();
            gc.setFill(colors.bg);
            gc.fillRect(ix0, iy0, iw, ih);

            int defW = def.getBlockWidth();
            int defH = def.getBlockHeight();
            // Внутренняя область в системе координат определения (до поворота)
            double baseW = (defW - 2) * cellSize;
            double baseH = (defH - 2) * cellSize;
            double snapW = def.width;
            double snapH = def.height;
            if (snapW <= 0 || snapH <= 0) return;
            double sc = Math.min(baseW / snapW, baseH / snapH);
            double drawW = snapW * sc;
            double drawH = snapH * sc;
            double ox = -drawW / 2;
            double oy = -drawH / 2;

            gc.translate(ix0 + iw / 2, iy0 + ih / 2);
            gc.rotate(r * 90.0);
            if (mirrored) gc.scale(-1, 1);

            boolean tiny = sc < 4.0;
            Color gridSoft = colors.grid.interpolate(colors.bg, 0.28);
            for (int y = 0; y < def.height; y++) {
                for (int x = 0; x < def.width; x++) {
                    String b = (def.blocks != null && y < def.blocks.length && def.blocks[y] != null
                            && x < def.blocks[y].length) ? def.blocks[y][x] : "0";
                    if (b == null || b.equals("0")) continue;
                    int idx = y * def.width + x;
                    boolean on = internalSignals != null && idx < internalSignals.length && internalSignals[idx];
                    double rx = ox + x * sc;
                    double ry = oy + y * sc;
                    if (tiny) {
                        gc.setGlobalAlpha(1.0);
                        gc.setFill(on ? colors.signalOn : gridSoft);
                        gc.fillRect(rx, ry, Math.max(0.9, sc), Math.max(0.9, sc));
                        continue;
                    }
                    Color c = colors.block(blockName(b));
                    gc.setFill(c);
                    if (sc >= 7) {
                        double inset = sc * 0.17;
                        gc.setGlobalAlpha(0.78);
                        gc.fillRect(rx + inset, ry + inset, sc - 2 * inset, sc - 2 * inset);
                    } else {
                        gc.setGlobalAlpha(0.78);
                        gc.fillRect(rx, ry, Math.max(0.7, sc - 0.2), Math.max(0.7, sc - 0.2));
                    }
                    if (on) {
                        gc.setGlobalAlpha(1.0);
                        gc.setFill(colors.signalOn);
                        if (sc >= 8) {
                            double in = sc * 0.27;
                            gc.fillRect(rx + in, ry + in, sc - 2 * in, sc - 2 * in);
                        } else {
                            gc.fillRect(rx, ry, Math.max(0.7, sc - 0.2), Math.max(0.7, sc - 0.2));
                        }
                    }
                    gc.setGlobalAlpha(1.0);
                }
            }
        } finally {
            gc.restore();
        }

        gc.setStroke(Color.web(colors.raw.getGrid(), 0.55));
        gc.setLineWidth(1);
        gc.strokeRect(ix0 + 0.5, iy0 + 0.5, iw - 1, ih - 1);
    }

    private static void drawPreviewImage(GraphicsContext gc, Colors colors, int r, boolean mirrored,
                                         double originX, double originY, double cellSize,
                                         int fw, int fh, WritableImage image) {
        double ix0 = originX + cellSize;
        double iy0 = originY + cellSize;
        double iw = (fw - 2) * cellSize;
        double ih = (fh - 2) * cellSize;
        if (iw <= 2 || ih <= 2 || image == null) return;

        int defW = (r & 1) == 0 ? fw : fh;
        int defH = (r & 1) == 0 ? fh : fw;
        double baseW = (defW - 2) * cellSize;
        double baseH = (defH - 2) * cellSize;

        gc.save();
        try {
            gc.beginPath();
            gc.rect(ix0, iy0, iw, ih);
            gc.clip();
            gc.setFill(colors.bg);
            gc.fillRect(ix0, iy0, iw, ih);
            gc.translate(ix0 + iw / 2, iy0 + ih / 2);
            gc.rotate(r * 90.0);
            if (mirrored) gc.scale(-1, 1);
            gc.setImageSmoothing(false);
            gc.drawImage(image, -baseW / 2, -baseH / 2, baseW, baseH);
        } finally {
            gc.restore();
        }

        gc.setStroke(Color.web(colors.raw.getGrid(), 0.55));
        gc.setLineWidth(1);
        gc.strokeRect(ix0 + 0.5, iy0 + 0.5, iw - 1, ih - 1);
    }

    /**
     * Растеризует внутреннюю схему (главный слой) в WritableImage через int[]-буфер.
     * Используется для кэша превью при сильном зуме.
     */
    public static WritableImage createInternalPreviewImage(CircuitDefinition def, int pxW, int pxH,
                                                           boolean[] signals) {
        if (def == null || pxW <= 0 || pxH <= 0) return null;
        Colors colors = new Colors(SpriteManager.getInstance().getColors());
        int bg = toArgb(colors.bg);
        int sig = toArgb(colors.signalOn);
        int[] pixels = new int[pxW * pxH];
        Arrays.fill(pixels, bg);

        if (def.blocks != null && def.width > 0 && def.height > 0) {
            double sc = Math.min(pxW / (double) def.width, pxH / (double) def.height);
            double ox = (pxW - def.width * sc) / 2.0;
            double oy = (pxH - def.height * sc) / 2.0;
            Map<String, Integer> blockCache = new HashMap<>();
            int insetPx = sc >= 7 ? Math.max(1, (int) Math.round(sc * 0.17)) : 0;
            boolean tiny = sc < 4.0;
            int gridSoft = blend(toArgb(colors.grid), bg, 0.72);

            for (int y = 0; y < def.height; y++) {
                if (def.blocks[y] == null) continue;
                for (int x = 0; x < def.width; x++) {
                    String b = (x < def.blocks[y].length) ? def.blocks[y][x] : "0";
                    if (b == null || b.equals("0")) continue;
                    String name = blockName(b);
                    if (name.equals("0")) continue;
                    int idx = y * def.width + x;
                    boolean on = signals != null && idx < signals.length && signals[idx];

                    int rx = (int) Math.round(ox + x * sc);
                    int ry = (int) Math.round(oy + y * sc);
                    int rw = Math.max(1, (int) Math.round(ox + (x + 1) * sc) - rx);
                    int rh = Math.max(1, (int) Math.round(oy + (y + 1) * sc) - ry);

                    if (tiny) {
                        // Мелкое превью: клетки-связи цветом grid, активные — signal_on
                        fillRect(pixels, pxW, pxH, rx, ry, rw, rh, on ? sig : gridSoft);
                        continue;
                    }

                    Integer col = blockCache.get(name);
                    if (col == null) {
                        col = blend(toArgb(colors.block(name)), bg, 0.78);
                        blockCache.put(name, col);
                    }
                    if (insetPx > 0 && rw > 2 * insetPx && rh > 2 * insetPx) {
                        fillRect(pixels, pxW, pxH, rx + insetPx, ry + insetPx,
                                rw - 2 * insetPx, rh - 2 * insetPx, col);
                    } else {
                        fillRect(pixels, pxW, pxH, rx, ry, rw, rh, col);
                    }
                    if (on) {
                        // Сигнальный квадратик поверх элемента
                        if (sc >= 8) {
                            int sIn = Math.max(1, (int) Math.round(sc * 0.27));
                            fillRect(pixels, pxW, pxH, rx + sIn, ry + sIn,
                                    Math.max(1, rw - 2 * sIn), Math.max(1, rh - 2 * sIn), sig);
                        } else {
                            fillRect(pixels, pxW, pxH, rx, ry, rw, rh, sig);
                        }
                    }
                }
            }
        }

        WritableImage img = new WritableImage(pxW, pxH);
        img.getPixelWriter().setPixels(0, 0, pxW, pxH, PixelFormat.getIntArgbInstance(), pixels, 0, pxW);
        return img;
    }

    private static int toArgb(Color c) {
        int a = (int) Math.round(c.getOpacity() * 255.0);
        int r = (int) Math.round(c.getRed() * 255.0);
        int g = (int) Math.round(c.getGreen() * 255.0);
        int b = (int) Math.round(c.getBlue() * 255.0);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int blend(int fg, int bg, double alpha) {
        int fr = (fg >> 16) & 0xFF, fgG = (fg >> 8) & 0xFF, fb = fg & 0xFF;
        int br = (bg >> 16) & 0xFF, bgG = (bg >> 8) & 0xFF, bb = bg & 0xFF;
        int r = (int) Math.round(fr * alpha + br * (1.0 - alpha));
        int g = (int) Math.round(fgG * alpha + bgG * (1.0 - alpha));
        int b = (int) Math.round(fb * alpha + bb * (1.0 - alpha));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static void fillRect(int[] px, int w, int h, int x, int y, int rw, int rh, int color) {
        int x0 = Math.max(0, x), y0 = Math.max(0, y);
        int x1 = Math.min(w, x + rw), y1 = Math.min(h, y + rh);
        if (x0 >= x1 || y0 >= y1) return;
        for (int yy = y0; yy < y1; yy++) {
            int row = yy * w;
            Arrays.fill(px, row + x0, row + x1, color);
        }
    }
}
