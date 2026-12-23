package io.github.petrickfaria.buildwand;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Most positions in a section share one state. Store the exceptions only. */
final class SectionStates {
    private BlockState common;
    private Int2ObjectOpenHashMap<BlockState> exceptions;

    static int index(BlockPos pos) {
        return (pos.getX() & 15) | (pos.getY() & 15) << 4 | (pos.getZ() & 15) << 8;
    }

    static BlockPos position(BlockPos origin, int index) {
        return origin.offset(index & 15, (index >> 4) & 15, index >> 8);
    }

    void put(int index, BlockState state) {
        if (common == null) common = state;
        if (state != common) {
            if (exceptions == null) exceptions = new Int2ObjectOpenHashMap<>();
            exceptions.put(index, state);
        } else if (exceptions != null) exceptions.remove(index);
    }

    BlockState get(int index) {
        return exceptions == null ? common : exceptions.getOrDefault(index, common);
    }
}
