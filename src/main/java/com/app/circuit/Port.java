package com.app.circuit;

/**
 * Порт схемы: ссылается на клетку внутри снимка (x, y), имеет тип (вход/выход),
 * сторону блока, порядок на стороне и короткую подпись (до 4 символов).
 */
public class Port {
    public enum Kind { IN, OUT }

    public int x;
    public int y;
    public Kind kind = Kind.IN;
    public Side side = Side.LEFT;
    public int order = 0;
    public String label = "";

    public Port() {
    }

    public Port(int x, int y, Kind kind, Side side, int order, String label) {
        this.x = x;
        this.y = y;
        this.kind = kind;
        this.side = side;
        this.order = order;
        this.label = label == null ? "" : label;
    }

    public Port copy() {
        return new Port(x, y, kind, side, order, label);
    }

    public static Kind opposite(Kind k) {
        return k == Kind.IN ? Kind.OUT : Kind.IN;
    }
}
