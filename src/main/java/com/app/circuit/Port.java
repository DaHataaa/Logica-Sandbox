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
    /** Общее имя шины (пусто — обычный одиночный порт). */
    public String bus = "";
    /** Номер бита в шине: 0 = LSB. */
    public int bit = -1;
    /** Явно одиночный порт: не объединять в шину автоматически. */
    public boolean noBus = false;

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
        Port p = new Port(x, y, kind, side, order, label);
        p.bus = bus == null ? "" : bus;
        p.bit = bit;
        p.noBus = noBus;
        return p;
    }

    public boolean isBusPort() {
        return bus != null && !bus.isEmpty() && bit >= 0;
    }

    public static Kind opposite(Kind k) {
        return k == Kind.IN ? Kind.OUT : Kind.IN;
    }
}
