package io.github.petrickfaria.buildwand;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

enum Operation { PLACE, DESTROY, REPLACE }

enum ShapeMode {
    AREA, FILL, DIRECTION, CIRCLE, SPHERE, SQUARE, CUBE, PYRAMID, STAR_2D, STAR_3D;

    boolean planar() { return this == CIRCLE || this == SQUARE || this == STAR_2D; }
    boolean geometric() { return ordinal() >= CIRCLE.ordinal(); }
    boolean oriented() { return planar() || this == STAR_3D; }
    boolean star() { return this == STAR_2D || this == STAR_3D; }
    boolean extent() { return geometric() && this != STAR_2D; }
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

record WandSettings(Operation operation, ShapeMode mode, int planes, boolean hollow, int length, Extension extension, int tips) {
    WandSettings(Operation operation, ShapeMode mode, int planes, boolean hollow, int length, Extension extension) {
        this(operation, mode, planes, hollow, length, extension, 5);
    }

    WandSettings {
        if (mode == ShapeMode.STAR_3D) planes = Math.max(1, Integer.lowestOneBit(planes & 7));
        if (mode == ShapeMode.PYRAMID && extension == Extension.FULL) extension = Extension.UPPER;
        if (mode == ShapeMode.STAR_2D) extension = Extension.FULL;
        if (tips != 4 && tips != 5 && tips != 6 && tips != 8) tips = 5;
    }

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
        if (mode == ShapeMode.PYRAMID) return "Pyramid";
        if (mode == ShapeMode.STAR_2D) return "Star2D";
        if (mode == ShapeMode.STAR_3D) return "Star3D";
        return !separate ? "" : switch (mode) {
            case SPHERE -> "Sphere";
            case CUBE -> "Cube";
            default -> "";
        };
    }

    private static WandSettings read(CompoundTag tag, ShapeMode mode) {
        String shape = shapeKey(mode, separateShapes(tag));
        int planes = tag.getIntOr(mode.star() ? shape + "Planes" : "Planes", 0) & 7;
        int extension = tag.getIntOr(shape + "Extension",
            mode == ShapeMode.PYRAMID ? Extension.UPPER.ordinal() : Extension.FULL.ordinal());
        return new WandSettings(
            Operation.values()[Math.floorMod(tag.getIntOr("Operation", 0), Operation.values().length)], mode,
            planes == 0 ? 1 : planes, tag.getBooleanOr(shape + "Hollow", !shape.isEmpty() && mode != ShapeMode.STAR_2D),
            Math.max(1, Math.min(25, tag.getIntOr("Length", 0))),
            Extension.values()[Math.floorMod(extension, Extension.values().length)],
            mode.star() ? tag.getIntOr(shape + "Tips", 5) : 5);
    }

    void write(ItemStack stack) {
        WandItem.updateData(stack, tag -> {
            boolean separate = separateShapes(tag);
            String shape = shapeKey(mode, separate);
            tag.putBoolean(SHAPE_DEFAULTS, separate);
            tag.putInt("Operation", operation.ordinal());
            tag.putInt("Mode", mode.ordinal());
            if (mode.star()) {
                tag.putInt(shape + "Planes", planes);
                tag.putInt(shape + "Tips", tips);
            } else if (mode != ShapeMode.PYRAMID) {
                tag.putInt("Planes", planes);
            }
            tag.putBoolean(shape + "Hollow", hollow);
            tag.putInt("Length", length);
            tag.putInt(shape + "Extension", extension.ordinal());
        });
    }
}
