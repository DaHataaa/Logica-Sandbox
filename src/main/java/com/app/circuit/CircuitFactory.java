package com.app.circuit;

import com.app.core.World;

import java.util.ArrayList;
import java.util.List;

/**
 * Создание черновика схемы из выделенной области мира.
 * Снимает выделенный прямоугольник со всех слоёв мира: главный слой (где будут порты)
 * становится слоем 1, остальные непустые слои — слоями 2..N в исходном порядке.
 */
public final class CircuitFactory {

    public static class BuildResult {
        public final CircuitDefinition definition;
        public final String error;

        private BuildResult(CircuitDefinition definition, String error) {
            this.definition = definition;
            this.error = error;
        }

        public static BuildResult ok(CircuitDefinition def) {
            return new BuildResult(def, null);
        }

        public static BuildResult fail(String error) {
            return new BuildResult(null, error);
        }

        public boolean isOk() {
            return definition != null;
        }
    }

    private CircuitFactory() {
    }

    public static BuildResult fromWorld(World world, int mainLayer, int minX, int minY, int maxX, int maxY) {
        int size = world.getSize();
        int worldLayers = world.getLayers();
        int x1 = Math.max(0, Math.min(minX, maxX));
        int x2 = Math.min(size - 1, Math.max(minX, maxX));
        int y1 = Math.max(0, Math.min(minY, maxY));
        int y2 = Math.min(size - 1, Math.max(minY, maxY));
        if (x1 > x2 || y1 > y2) {
            return BuildResult.fail("Selection is empty.");
        }

        int main = Math.max(0, Math.min(worldLayers - 1, mainLayer));

        // Вложенность запрещена: выделение не должно пересекать уже размещённые схемы (на любом слое).
        for (CircuitInstance inst : world.getCircuitsSnapshot()) {
            int ix1 = inst.x;
            int iy1 = inst.y;
            int ix2 = inst.x + inst.getWidth() - 1;
            int iy2 = inst.y + inst.getHeight() - 1;
            boolean intersects = !(ix2 < x1 || ix1 > x2 || iy2 < y1 || iy1 > y2);
            if (intersects) {
                return BuildResult.fail("Selection contains a placed circuit. Nesting is not allowed.");
            }
        }

        // Обрезаем пустые поля по объединению содержимого всех слоёв.
        int bx1 = Integer.MAX_VALUE, by1 = Integer.MAX_VALUE;
        int bx2 = Integer.MIN_VALUE, by2 = Integer.MIN_VALUE;
        for (int l = 0; l < worldLayers; l++) {
            for (int y = y1; y <= y2; y++) {
                for (int x = x1; x <= x2; x++) {
                    int idx = world.getIdx(l, x, y);
                    int t = world.blockTypes[idx];
                    if (t != World.TYPE_EMPTY && t != World.TYPE_CIRCUIT) {
                        if (x < bx1) bx1 = x;
                        if (x > bx2) bx2 = x;
                        if (y < by1) by1 = y;
                        if (y > by2) by2 = y;
                    }
                }
            }
        }
        if (bx1 == Integer.MAX_VALUE) {
            return BuildResult.fail("Selection has no blocks to put into a circuit.");
        }

        int w = bx2 - bx1 + 1;
        int h = by2 - by1 + 1;

        CircuitDefinition def = new CircuitDefinition();
        def.id = "";
        def.name = "";
        def.description = "";
        def.label = "";
        def.width = w;
        def.height = h;
        def.ports = new ArrayList<>();

        // Главный слой — всегда слой 1 схемы.
        def.blocks = copyLayer(world, main, bx1, by1, w, h);

        List<String[][]> extras = new ArrayList<>();
        for (int l = 0; l < worldLayers; l++) {
            if (l == main) continue;
            boolean hasContent = false;
            outer:
            for (int y = by1; y <= by2; y++) {
                for (int x = bx1; x <= bx2; x++) {
                    int t = world.blockTypes[world.getIdx(l, x, y)];
                    if (t != World.TYPE_EMPTY && t != World.TYPE_CIRCUIT) {
                        hasContent = true;
                        break outer;
                    }
                }
            }
            if (hasContent) extras.add(copyLayer(world, l, bx1, by1, w, h));
        }
        def.layerCount = 1 + extras.size();
        def.extraLayers = extras.toArray(new String[extras.size()][][]);
        def.invalidateGeometry();
        return BuildResult.ok(def);
    }

    private static String[][] copyLayer(World world, int layer, int bx, int by, int w, int h) {
        String[][] out = new String[h][w];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                String b = world.getBlock(layer, bx + x, by + y);
                out[y][x] = (b == null || b.isEmpty()) ? "0" : b;
            }
        }
        return out;
    }
}
