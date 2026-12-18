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
    static WandSettings read(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null) tag = new CompoundTag();
        int planes = tag.getInt("Planes") & 7;
        return new WandSettings(
            Operation.values()[Math.floorMod(tag.getInt("Operation"), Operation.values().length)],
            ShapeMode.values()[Math.floorMod(tag.getInt("Mode"), ShapeMode.values().length)],
            planes == 0 ? 1 : planes, tag.getBoolean("Hollow"),
            Math.max(1, Math.min(25, tag.getInt("Length"))),
            Extension.values()[Math.floorMod(tag.getInt("Extension"), Extension.values().length)]);
    }

    void write(ItemStack stack) {
        CompoundTag tag = stack.getOrCreateTag();
        if (tag.getInt("Mode") != mode.ordinal() || tag.getInt("Operation") != operation.ordinal()) {
            tag.remove("Anchor");
        }
        tag.putInt("Operation", operation.ordinal());
        tag.putInt("Mode", mode.ordinal());
        tag.putInt("Planes", planes);
        tag.putBoolean("Hollow", hollow);
        tag.putInt("Length", length);
        tag.putInt("Extension", extension.ordinal());
    }
}
