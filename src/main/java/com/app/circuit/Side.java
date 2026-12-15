package com.app.circuit;

/**
 * Сторона блока схемы. Порядок объявления соответствует повороту по часовой стрелке:
 * TOP -> RIGHT -> BOTTOM -> LEFT.
 */
public enum Side {
    TOP(0, -1),
    RIGHT(1, 0),
    BOTTOM(0, 1),
    LEFT(-1, 0);

    public final int dx;
    public final int dy;

    Side(int dx, int dy) {
        this.dx = dx;
        this.dy = dy;
    }

    public Side rotateCW(int steps) {
        Side[] v = values();
        int i = (ordinal() + (steps % 4) + 4) % 4;
        return v[i];
    }

    public Side opposite() {
        return rotateCW(2);
    }

    public String shortKey() {
        switch (this) {
            case TOP: return "T";
            case RIGHT: return "R";
            case BOTTOM: return "B";
            default: return "L";
        }
    }
}
