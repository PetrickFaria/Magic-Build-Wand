package io.github.petrickfaria.buildwand;

import java.util.List;

final class WandLayout {
    static final int WIDTH = 212;
    static final int HEIGHT = 240;
    static final int SLOT_SIZE = 22;
    static final int SLOT_STEP = 23;
    static final int TOOL_Y = 21;
    static final int HOTBAR_Y = 214;
    static final int COLUMN_WIDTH = 66;
    static final int LEFT = 4, CENTER = 73, RIGHT = 142;
    static final int TOP_ROW = 61;
    static final int ROW_STEP = 13;
    static final int BUTTON_HEIGHT = 12;
    static final List<ShapeMode> FORMAT_ORDER = List.of(ShapeMode.FILL, ShapeMode.AREA, ShapeMode.DIRECTION,
        ShapeMode.CIRCLE, ShapeMode.SPHERE, ShapeMode.SQUARE, ShapeMode.CUBE);

    private WandLayout() {}

    static int toolLeft(int index) {
        return (WIDTH - (2 * SLOT_STEP + SLOT_SIZE)) / 2 + index * SLOT_STEP;
    }

    static int slotLeft(int index) {
        return (WIDTH - (8 * SLOT_STEP + SLOT_SIZE)) / 2 + index * SLOT_STEP;
    }
}
