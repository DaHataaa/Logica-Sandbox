package com.app.circuit;

/**
 * План «путевой» предкомпиляции для схем с циклом (там, где таблица истинности
 * неприменима). Логические блоки не сворачиваются и считаются как обычно, а
 * цепочки стрелок (arrow -> arrow -> ...) схлопываются: изменение проходит весь
 * путь за один такт. Хранится только в памяти.
 */
public final class CircuitPathTable {
    public final CircuitDefinition def;
    /** Число клеток схемы (слои включительно). */
    public final int cells;
    /** Для каждой клетки: следующая клетка, если обе — arrow и стрелка ведёт в неё; иначе -1. */
    public final int[] arrowNext;
    /** Стрелки, входящие в цепочку arrow -> arrow (первая, средние и последняя); одиночные — false. */
    public final boolean[] fastArrow;
    /** Сколько связок arrow -> arrow схлопывается. */
    public final int arrowLinks;
    /** Сколько путей из двух и более стрелок найдено. */
    public final int chains;
    /** Максимальная длина пути из стрелок (в клетках). */
    public final int maxChainLen;

    public CircuitPathTable(CircuitDefinition def, int cells, int[] arrowNext,
                            int arrowLinks, int chains, int maxChainLen) {
        this.def = def;
        this.cells = cells;
        this.arrowNext = arrowNext == null ? new int[0] : arrowNext;
        this.arrowLinks = arrowLinks;
        this.chains = chains;
        this.maxChainLen = maxChainLen;
        boolean[] fast = new boolean[Math.max(0, cells)];
        for (int i = 0; i < fast.length && i < this.arrowNext.length; i++) {
            int nx = this.arrowNext[i];
            if (nx >= 0 && nx < fast.length) {
                fast[i] = true;
                fast[nx] = true;
            }
        }
        this.fastArrow = fast;
    }

    /** Входит ли клетка в цепочку arrow -> arrow (только такие стрелки ускоряются в path-режиме). */
    public boolean isFastArrow(int idx) {
        return idx >= 0 && idx < fastArrow.length && fastArrow[idx];
    }

    /** Короткая подпись для тоста/маркера. */
    public String summary() {
        return arrowLinks + (arrowLinks == 1 ? " link / " : " links / ") + chains
                + (chains == 1 ? " path" : " paths") + " in one tick";
    }
}
