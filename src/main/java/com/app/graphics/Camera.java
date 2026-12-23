package com.app.graphics;

import com.app.Config;
import javafx.animation.AnimationTimer;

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

    // Плавный «физический» зум: критически демпфированная пружина в единицах клеток экрана.
    // Повторные тики колеса только сдвигают цель и не сбрасывают текущую скорость/позицию,
    // поэтому во время инерции зум продолжает движение без рывков и перезапусков.
    // Клетка на экране по-прежнему целое число пикселей — спрайты и сетка не «плывут» и не дают щелей.
    private double targetZoom;
    private boolean zoomAnimating;
    private double zoomCellPos;
    private double zoomCellVel;
    private long zoomLastNanos;
    private double zoomAnchorX;
    private double zoomAnchorY;
    private AnimationTimer zoomTimer;

    private static final double ZOOM_OMEGA = 26.0;            // жёсткость пружины, 1/с
    private static final double ZOOM_SETTLE_POS = 0.002;      // клеток
    private static final double ZOOM_SETTLE_VEL = 0.03;       // клеток/с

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
        // Клетка на экране всегда целое число пикселей — спрайты и сетка не «плывут» и не дают щелей.
        // Стартуем крупнее (24 px на клетку вместо 16), чтобы блоки и сетка сразу читались.
        double initialZoom = snapZoom(1.5);
        this.zoom = initialZoom;
        this.targetZoom = initialZoom;
        this.zoomCellPos = initialZoom * baseCellSize;
        this.zoomCellVel = 0;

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

    /**
     * Один шаг пружины зума. Точное решение критически демпфированного осциллятора на интервале dt:
     * не зависит от частоты кадров, устойчиво при лагах и сохраняет скорость при смене цели.
     */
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
        double y0 = zoomCellPos - targetCell;
        double v0 = zoomCellVel;
        double b = v0 + ZOOM_OMEGA * y0;
        double e = Math.exp(-ZOOM_OMEGA * dt);
        double y = (y0 + b * dt) * e;
        double v = (v0 - ZOOM_OMEGA * b * dt) * e;
        zoomCellPos = targetCell + y;
        zoomCellVel = v;

        if (Math.abs(y) < ZOOM_SETTLE_POS && Math.abs(v) < ZOOM_SETTLE_VEL) {
            zoomCellPos = targetCell;
            zoomCellVel = 0;
            if (Math.abs(zoom - targetZoom) > 1e-9) {
                applyZoom(targetZoom, zoomAnchorX, zoomAnchorY);
            }
            zoomAnimating = false;
            zoomTimer.stop();
            return;
        }
        double cellNow = Math.max(minCellScreen, Math.min(maxCellScreen, Math.round(zoomCellPos)));
        double newZoom = cellNow / baseCellSize;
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

    /** Применяет уже округлённый зум, сохраняя мировую точку под экранным якорем на месте. */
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

        // Меняем только цель: позиция и скорость пружины сохраняются, поэтому повторный зум
        // во время инерции не сбрасывает движение, а плавно продолжает его к новой цели.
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
        zoomCellVel = 0;
        targetZoom = zoom;
        zoomCellPos = zoom * baseCellSize;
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
    /** Текущая скорость пружины зума в клетках экрана в секунду (для тестов/диагностики). */
    public double getZoomVelocity() { return zoomCellVel; }
    /** Непрерывная позиция пружины зума в пикселях клетки (для тестов/диагностики). */
    public double getZoomCellPosition() { return zoomCellPos; }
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

    public int getCellScreenSize() {
        return (int) Math.max(1, Math.round(baseCellSize * zoom));
    }

    public void stop() {
        zoomAnimating = false;
        zoomCellVel = 0;
        if (zoomTimer != null) zoomTimer.stop();
    }
}
