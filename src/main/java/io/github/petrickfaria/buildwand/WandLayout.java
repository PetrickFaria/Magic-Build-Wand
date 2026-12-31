package io.github.petrickfaria.buildwand;

import java.util.List;

final class WandLayout {
    static final int WIDTH = 222;
    static final int HEIGHT = 240;
    static final int ITEM_SIZE = 16;
    static final int SLOT_INSET = 1;
    static final int SLOT_SIZE = ITEM_SIZE + 2 * SLOT_INSET;
    static final int SLOT_STEP = SLOT_SIZE + 2;
    static final int TOOL_Y = 19;
    static final int HOTBAR_Y = 221;
    static final int COLUMN_WIDTH = 66;
    static final int LEFT = 4, CENTER = 73, RIGHT = 152;
    static final int TOP_ROW = 55;
    static final int ROW_STEP = 16;
    static final int BUTTON_HEIGHT = 15;
    static final List<ShapeMode> FORMAT_ORDER = List.of(ShapeMode.FILL, ShapeMode.AREA, ShapeMode.DIRECTION,
        ShapeMode.CIRCLE, ShapeMode.SPHERE, ShapeMode.SQUARE, ShapeMode.CUBE);

    private WandLayout() {}

    static int toolLeft(int index) {
        return (WIDTH - ((WandTools.COUNT - 1) * SLOT_STEP + SLOT_SIZE)) / 2 + index * SLOT_STEP;
    }

    static int slotLeft(int index) {
        return (WIDTH - (8 * SLOT_STEP + SLOT_SIZE)) / 2 + index * SLOT_STEP;
    }
}
