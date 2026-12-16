package com.app.circuit;

/**
 * Таблица истинности скомпилированной комбинационной схемы.
 * Хранится только в памяти на время сессии.
 */
public final class CircuitFastTable {
    public final CircuitDefinition def;
    public final int inputs;
    public final int ports;
    public final int words;
    public final int rows;
    /** row-major: table[inputMask * words + wordIndex], бит portIndex = сигнал порта. */
    public final long[] table;

    public CircuitFastTable(CircuitDefinition def, int inputs, int ports, int words, int rows, long[] table) {
        this.def = def;
        this.inputs = inputs;
        this.ports = ports;
        this.words = words;
        this.rows = rows;
        this.table = table;
    }

    public long rowWord(int inputMask, int wordIndex) {
        return table[inputMask * words + wordIndex];
    }
}
