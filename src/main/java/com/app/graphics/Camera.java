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

    // Плавный зум: камера едет к целевому размеру клетки по easing за несколько кадров.
    // Клетка на экране по-прежнему целое число пикселей — спрайты и сетка не «плывут» и не дают щелей,
    // но переход между размерами клетки ощущается плавным, а не мгновенным прыжком.
    private double targetZoom;
    private boolean zoomAnimating;
    private double zoomAnimFrom;
    private double zoomAnimStartNanos;
    private double zoomAnimDurationNanos;
    private double zoomAnchorX;
    private double zoomAnchorY;
    private AnimationTimer zoomTimer;

    private static final double ZOOM_BASE_DURATION_MS = 105.0;
    private static final double ZOOM_MS_PER_CELL = 15.0;
    private static final double ZOOM_MAX_DURATION_MS = 220.0;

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

    /** Один шаг плавного зума: eased-прогресс от старой клетки к целевой, шаги по целым пикселям. */
    private void stepZoom(long now) {
        if (!zoomAnimating) {
            zoomTimer.stop();
            return;
        }
        if (zoomAnimStartNanos == 0) zoomAnimStartNanos = now;
        double t = (now - zoomAnimStartNanos) / zoomAnimDurationNanos;
        if (t >= 1.0) {
            if (Math.abs(targetZoom - zoom) > 1e-9) {
                applyZoom(targetZoom, zoomAnchorX, zoomAnchorY);
            }
            zoomAnimating = false;
            zoomTimer.stop();
            return;
        }
        if (t < 0) t = 0;
        // ease-out cubic: быстрый отклик в начале и мягкое торможение в конце
        double eased = 1.0 - Math.pow(1.0 - t, 3.0);
        double fromCell = zoomAnimFrom * baseCellSize;
        double toCell = targetZoom * baseCellSize;
        double cellNow = Math.round(fromCell + (toCell - fromCell) * eased);
        double newZoom = snapZoom(cellNow / baseCellSize);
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

        targetZoom = newZoom;
        zoomAnimFrom = zoom;
        zoomAnimStartNanos = 0;
        double cells = Math.abs(targetZoom - zoom) * baseCellSize;
        double durMs = Math.min(ZOOM_MAX_DURATION_MS, ZOOM_BASE_DURATION_MS + cells * ZOOM_MS_PER_CELL);
        zoomAnimDurationNanos = durMs * 1_000_000.0;
        zoomAnimating = true;
        if (zoomTimer != null) zoomTimer.start();
    }

    /** Мгновенно останавливает анимацию зума (например, при выходе из редактора). */
    public void stopZoomInertia() {
        zoomAnimating = false;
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
        if (zoomTimer != null) zoomTimer.stop();
    }
}
