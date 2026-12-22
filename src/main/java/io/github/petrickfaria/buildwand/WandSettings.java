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
        CompoundTag tag = WandItem.data(stack);
        int planes = tag.getIntOr("Planes", 0) & 7;
        return new WandSettings(
            Operation.values()[Math.floorMod(tag.getIntOr("Operation", 0), Operation.values().length)],
            ShapeMode.values()[Math.floorMod(tag.getIntOr("Mode", 0), ShapeMode.values().length)],
            planes == 0 ? 1 : planes, tag.getBooleanOr("Hollow", false),
            Math.max(1, Math.min(25, tag.getIntOr("Length", 0))),
            Extension.values()[Math.floorMod(tag.getIntOr("Extension", 0), Extension.values().length)]);
    }

    void write(ItemStack stack) {
        WandItem.updateData(stack, tag -> {
            if (tag.getIntOr("Mode", 0) != mode.ordinal() || tag.getIntOr("Operation", 0) != operation.ordinal()) {
                tag.remove("Anchor");
            }
            tag.putInt("Operation", operation.ordinal());
            tag.putInt("Mode", mode.ordinal());
            tag.putInt("Planes", planes);
            tag.putBoolean("Hollow", hollow);
            tag.putInt("Length", length);
            tag.putInt("Extension", extension.ordinal());
        });
    }
}
