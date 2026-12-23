package io.github.petrickfaria.buildwand;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

enum Operation { PLACE, DESTROY, REPLACE }

enum ShapeMode {
    AREA, FILL, DIRECTION, CIRCLE, SPHERE, SQUARE, CUBE;

    boolean planar() { return this == CIRCLE || this == SQUARE; }
    boolean geometric() { return ordinal() >= CIRCLE.ordinal(); }
    boolean twoPoints() { return this == FILL || geometric(); }
}

enum Extension {
    FULL, UPPER, LOWER;

    boolean includes(int vertical) {
        return switch (this) {
            case FULL -> true;
            case UPPER -> vertical >= 0;
            case LOWER -> vertical <= 0;
        };
    }
}

record WandSettings(Operation operation, ShapeMode mode, int planes, boolean hollow, int length, Extension extension) {
    private static final String SHAPE_DEFAULTS = "ShapeDefaults";

    static WandSettings read(ItemStack stack) {
        CompoundTag tag = WandItem.data(stack);
        return read(tag, mode(tag));
    }

    static WandSettings forMode(ItemStack stack, ShapeMode mode) {
        return read(WandItem.data(stack), mode);
    }

    private static ShapeMode mode(CompoundTag tag) {
        return ShapeMode.values()[Math.floorMod(tag.getIntOr("Mode", ShapeMode.FILL.ordinal()), ShapeMode.values().length)];
    }

    private static boolean separateShapes(CompoundTag tag) {
        return tag.getBooleanOr(SHAPE_DEFAULTS, !tag.contains("Hollow") && !tag.contains("Extension"));
    }

    private static String shapeKey(ShapeMode mode, boolean separate) {
        return !separate ? "" : switch (mode) {
            case SPHERE -> "Sphere";
            case CUBE -> "Cube";
            default -> "";
        };
    }

    private static WandSettings read(CompoundTag tag, ShapeMode mode) {
        String shape = shapeKey(mode, separateShapes(tag));
        int planes = tag.getIntOr("Planes", 0) & 7;
        int extension = tag.getIntOr(shape + "Extension", Extension.FULL.ordinal());
        return new WandSettings(
            Operation.values()[Math.floorMod(tag.getIntOr("Operation", 0), Operation.values().length)], mode,
            planes == 0 ? 1 : planes, tag.getBooleanOr(shape + "Hollow", !shape.isEmpty()),
            Math.max(1, Math.min(25, tag.getIntOr("Length", 0))),
            Extension.values()[Math.floorMod(extension, Extension.values().length)]);
    }

    void write(ItemStack stack) {
        WandItem.updateData(stack, tag -> {
            if (mode(tag) != mode || tag.getIntOr("Operation", 0) != operation.ordinal()) tag.remove("Anchor");
            boolean separate = separateShapes(tag);
            String shape = shapeKey(mode, separate);
            tag.putBoolean(SHAPE_DEFAULTS, separate);
            tag.putInt("Operation", operation.ordinal());
            tag.putInt("Mode", mode.ordinal());
            tag.putInt("Planes", planes);
            tag.putBoolean(shape + "Hollow", hollow);
            tag.putInt("Length", length);
            tag.putInt(shape + "Extension", extension.ordinal());
        });
    }
}
