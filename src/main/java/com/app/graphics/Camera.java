package com.app.graphics;

import com.app.Config;
import javafx.animation.AnimationTimer;

/**
 * Камера редактора карты с плавным «физическим» зумом.
 *
 * Масштаб описывается критически демпфированным осциллятором:
 *     x'' + 2ω·x' + ω²·(x − target) = 0
 * где x — текущий размер клетки на экране (в пикселях), target — цель, ω — жёсткость (1/с).
 * Точное решение на шаге dt:
 *     y0 = x − target,  B = v + ω·y0
 *     y(t) = (y0 + B·t)·e^(−ω·t),  v(t) = (v − ω·B·t)·e^(−ω·t)
 * Такая формула не зависит от FPS, устойчива к лагам, даёт инерцию без переколебаний и
 * затухает примерно за 0.25–0.3 с (не «висит»). Повторный тик колеса меняет только target,
 * не сбрасывая скорость и позицию — движение продолжается без рывков. Зум во время анимации
 * дробный (рендер масштабирует клетки с nearest-neighbor), а в покое приходит ровно к целому
 * размеру клетки — сетка и спрайты без щелей.
 */
public class Camera {
    private double x;
    private double y;
    private double zoom;
    private int viewportWidth;
    private int viewportHeight;

    private final int worldSizePx;
    private final double minZoom;
    private final double maxZoom;
    private final int minCellScreen;
    private final int maxCellScreen;
    private final int baseCellSize;

    private double targetZoom;
    private boolean zoomAnimating;
    private double zoomVelocity;       // скорость изменения размера клетки, px/с
    private long zoomLastNanos;
    private double zoomAnchorX;
    private double zoomAnchorY;
    private AnimationTimer zoomTimer;

    private static final double ZOOM_OMEGA = 22.0;        // жёсткость пружины, 1/с (затухание ~0.26 с)
    private static final double ZOOM_SETTLE_POS = 0.004;  // px размера клетки
    private static final double ZOOM_SETTLE_VEL = 0.05;   // px/с

    public Camera(int worldSizeCells, int baseCellSize, int viewportWidth, int viewportHeight) {
        this.baseCellSize = baseCellSize;
        this.worldSizePx = worldSizeCells * baseCellSize;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;

        Config config = Config.getInstance();
        this.minCellScreen = Math.max(1, config.getCellSizeMin());
        this.maxCellScreen = Math.max(this.minCellScreen, config.getCellSizeMax());
        this.minZoom = (double) minCellScreen / baseCellSize;
        this.maxZoom = (double) maxCellScreen / baseCellSize;
        // В покое клетка на экране — целое число пикселей; стартуем крупнее (24 px).
        double initialZoom = snapZoom(1.5);
        this.zoom = initialZoom;
        this.targetZoom = initialZoom;
        this.zoomVelocity = 0;

        this.x = (worldSizePx - viewportWidth) / 2.0;
        this.y = (worldSizePx - viewportHeight) / 2.0;

        initZoomTimer();
    }

    private void initZoomTimer() {
        zoomTimer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                stepZoom(now);
            }
        };
    }

    /** Один шаг точного решения критически демпфированного осциллятора. */
    private void stepZoom(long now) {
        if (!zoomAnimating) {
            zoomTimer.stop();
            return;
        }
        if (zoomLastNanos == 0) {
            zoomLastNanos = now;
            return;
        }
        double dt = (now - zoomLastNanos) / 1_000_000_000.0;
        zoomLastNanos = now;
        if (dt <= 0) return;
        if (dt > 0.12) dt = 0.12;

        double targetCell = targetZoom * baseCellSize;
        double cell = zoom * baseCellSize;
        double y0 = cell - targetCell;
        double v0 = zoomVelocity;
        double b = v0 + ZOOM_OMEGA * y0;
        double e = Math.exp(-ZOOM_OMEGA * dt);
        double y = (y0 + b * dt) * e;
        double v = (v0 - ZOOM_OMEGA * b * dt) * e;

        double newCell = targetCell + y;
        double minCell = minZoom * baseCellSize;
        double maxCell = maxZoom * baseCellSize;
        if (newCell <= minCell) {
            newCell = minCell;
            if (v < 0) v = 0;
        } else if (newCell >= maxCell) {
            newCell = maxCell;
            if (v > 0) v = 0;
        }

        if (Math.abs(newCell - targetCell) < ZOOM_SETTLE_POS && Math.abs(v) < ZOOM_SETTLE_VEL) {
            zoomVelocity = 0;
            if (Math.abs(zoom - targetZoom) > 1e-9) {
                applyZoom(targetZoom, zoomAnchorX, zoomAnchorY);
            }
            zoomAnimating = false;
            zoomTimer.stop();
            return;
        }

        zoomVelocity = v;
        double newZoom = newCell / baseCellSize;
        if (Math.abs(newZoom - zoom) > 1e-9) {
            applyZoom(newZoom, zoomAnchorX, zoomAnchorY);
        }
    }

    private double snapZoom(double z) {
        double cell = Math.round(z * baseCellSize);
        if (cell < minCellScreen) cell = minCellScreen;
        if (cell > maxCellScreen) cell = maxCellScreen;
        return cell / baseCellSize;
    }

    /** Применяет зум, сохраняя мировую точку под экранным якорем на месте. */
    private void applyZoom(double newZoom, double mouseScreenX, double mouseScreenY) {
        if (Math.abs(newZoom - zoom) < 1e-9) return;
        double worldX = screenToWorldX(mouseScreenX);
        double worldY = screenToWorldY(mouseScreenY);
        zoom = newZoom;
        x = worldX - mouseScreenX / zoom;
        y = worldY - mouseScreenY / zoom;
    }

    public void moveWorld(double dx, double dy) {
        x += dx;
        y += dy;
    }

    public void moveScreen(double dx, double dy) {
        x -= dx / zoom;
        y -= dy / zoom;
    }

    /** Зум колесом (якорь — позиция курсора). */
    public void zoom(double factor, double mouseScreenX, double mouseScreenY) {
        zoomAt(factor, mouseScreenX, mouseScreenY, 0);
    }

    /** Зум кнопками/клавиатурой. */
    public void zoomAt(double factor, double screenX, double screenY) {
        zoomAt(factor, screenX, screenY, 0);
    }

    /** Зум из центра (fallback). */
    public void zoomFromCenter(double factor) {
        zoomAt(factor, viewportWidth / 2.0, viewportHeight / 2.0, 0);
    }

    private void zoomAt(double factor, double screenX, double screenY, double impulse) {
        // Целимся от текущей цели, чтобы быстрые тики колеса накапливались, а не терялись.
        double curTargetCell = targetZoom * baseCellSize;
        double newCell = Math.round(curTargetCell * factor);
        if (factor > 1.0 && newCell <= curTargetCell) newCell = Math.floor(curTargetCell + 1e-6) + 1.0;
        if (factor < 1.0 && newCell >= curTargetCell) newCell = Math.ceil(curTargetCell - 1e-6) - 1.0;
        if (newCell < minCellScreen) newCell = minCellScreen;
        if (newCell > maxCellScreen) newCell = maxCellScreen;

        double newZoom = newCell / baseCellSize;
        zoomAnchorX = screenX;
        zoomAnchorY = screenY;
        if (Math.abs(newZoom - targetZoom) < 1e-9) return;

        // Меняем только цель: скорость и текущая позиция пружины сохраняются, поэтому повторный
        // зум во время инерции не сбрасывает движение, а плавно продолжает его к новой цели.
        targetZoom = newZoom;
        if (!zoomAnimating) {
            zoomAnimating = true;
            zoomLastNanos = 0;
            if (zoomTimer != null) zoomTimer.start();
        }
    }

    /** Мгновенно останавливает инерцию/анимацию зума (например, при выходе из редактора). */
    public void stopZoomInertia() {
        zoomAnimating = false;
        zoomVelocity = 0;
        double snapped = snapZoom(zoom);
        if (Math.abs(snapped - zoom) > 1e-9) {
            applyZoom(snapped, viewportWidth / 2.0, viewportHeight / 2.0);
        }
        targetZoom = zoom;
        if (zoomTimer != null) zoomTimer.stop();
    }

    public void setViewportSize(int width, int height) {
        this.viewportWidth = width;
        this.viewportHeight = height;
    }

    public double getX() { return x; }
    public double getY() { return y; }
    public double getZoom() { return zoom; }
    public double getTargetZoom() { return targetZoom; }
    public boolean isZoomAnimating() { return zoomAnimating; }
    /** Текущая скорость пружины зума в пикселях клетки в секунду (для тестов/диагностики). */
    public double getZoomVelocity() { return zoomVelocity; }
    /** Текущий непрерывный размер клетки на экране в пикселях (для тестов/диагностики). */
    public double getZoomCellPosition() { return zoom * baseCellSize; }
    public int getViewportWidth() { return viewportWidth; }
    public int getViewportHeight() { return viewportHeight; }
    public int getBaseCellSize() { return baseCellSize; }
    public int getWorldSizePx() { return worldSizePx; }

    public double worldToScreenX(double worldX) {
        return (worldX - x) * zoom;
    }

    public double worldToScreenY(double worldY) {
        return (worldY - y) * zoom;
    }

    public double screenToWorldX(double screenX) {
        return screenX / zoom + x;
    }

    public double screenToWorldY(double screenY) {
        return screenY / zoom + y;
    }

    public int getVisibleStartX(int worldSizeCells) {
        double startWorldX = x;
        int start = (int) Math.floor(startWorldX / baseCellSize);
        return Math.max(0, Math.min(worldSizeCells, start));
    }

    public int getVisibleStartY(int worldSizeCells) {
        double startWorldY = y;
        int start = (int) Math.floor(startWorldY / baseCellSize);
        return Math.max(0, Math.min(worldSizeCells, start));
    }

    public int getVisibleEndX(int worldSizeCells) {
        double endWorldX = x + viewportWidth / zoom;
        int end = (int) Math.ceil(endWorldX / baseCellSize) + 1;
        return Math.max(0, Math.min(worldSizeCells, end));
    }

    public int getVisibleEndY(int worldSizeCells) {
        double endWorldY = y + viewportHeight / zoom;
        int end = (int) Math.ceil(endWorldY / baseCellSize) + 1;
        return Math.max(0, Math.min(worldSizeCells, end));
    }

    /** Округлённый размер клетки для оверлеев/хит-тестов, требующих целых пикселей. */
    public int getCellScreenSize() {
        return (int) Math.max(1, Math.round(baseCellSize * zoom));
    }

    public void stop() {
        zoomAnimating = false;
        zoomVelocity = 0;
        if (zoomTimer != null) zoomTimer.stop();
    }
}
