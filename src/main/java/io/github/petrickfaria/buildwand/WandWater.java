package io.github.petrickfaria.buildwand;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.LongConsumer;

/** Associates actual water changes with the wand operation that caused them. */
public final class WandWater {
    private static final Map<ServerLevel, World> WORLDS = new IdentityHashMap<>();

    private WandWater() {}

    private static final class World {
        final Long2ObjectOpenHashMap<Journal> owners = new Long2ObjectOpenHashMap<>();
        Flow flow;
        int journals;
    }

    static final class Journal implements AutoCloseable {
        private final ServerLevel level;
        private final World world;
        private final LongConsumer invalidateSource;
        private final LongOpenHashSet sources = new LongOpenHashSet();
        final Long2ObjectLinkedOpenHashMap<BlockState> spread = new Long2ObjectLinkedOpenHashMap<>();
        boolean paused = true;

        Journal(ServerLevel level, LongConsumer invalidateSource) {
            this.level = level;
            this.invalidateSource = invalidateSource;
            world = WORLDS.computeIfAbsent(level, ignored -> new World());
            world.journals++;
        }

        void addSource(BlockPos pos) {
            long key = pos.asLong();
            world.owners.put(key, this);
            sources.add(key);
        }

        void forget(long key) {
            world.owners.remove(key, this);
            if (sources.remove(key)) invalidateSource.accept(key);
            else spread.remove(key);
        }

        @Override public void close() {
            for (var it = sources.iterator(); it.hasNext();) world.owners.remove(it.nextLong(), this);
            for (var it = spread.keySet().iterator(); it.hasNext();) world.owners.remove(it.nextLong(), this);
            if (--world.journals == 0) WORLDS.remove(level);
        }
    }

    public static boolean delay(ServerLevel level, BlockPos pos, FluidState fluid) {
        World world = WORLDS.get(level);
        if (world == null) return false;
        Journal owner = world.owners.get(pos.asLong());
        if (owner == null || !owner.paused) return false;
        level.scheduleTick(pos, fluid.getType(), fluid.getType().getTickDelay(level));
        return true;
    }

    public static Flow flow(ServerLevel level, BlockPos origin) {
        World world = WORLDS.get(level);
        return world == null ? null : new Flow(world, world.owners.get(origin.asLong()));
    }

    public static final class Flow implements AutoCloseable {
        private final World world;
        private final Flow previous;
        private final Journal origin;
        private Long2ObjectOpenHashMap<Journal> renewals;
        private Journal candidate;
        private int independent;

        private Flow(World world, Journal origin) {
            this.world = world;
            this.origin = origin;
            previous = world.flow;
            world.flow = this;
        }

        @Override public void close() { world.flow = previous; }
    }

    public static void startSources(ServerLevel level) {
        World world = WORLDS.get(level);
        if (world != null && world.flow != null) {
            world.flow.candidate = null;
            world.flow.independent = 0;
        }
    }

    public static boolean source(ServerLevel level, BlockPos pos) {
        World world = WORLDS.get(level);
        if (world == null || world.flow == null) return true;
        Journal owner = world.owners.get(pos.asLong());
        if (owner == null) world.flow.independent++;
        else if (owner.paused) return false;
        else world.flow.candidate = owner;
        return true;
    }

    public static void renewal(ServerLevel level, BlockPos pos, FluidState fluid) {
        World world = WORLDS.get(level);
        if (world == null || world.flow == null || !fluid.isSource()) return;
        Flow flow = world.flow;
        if (flow.renewals == null) flow.renewals = new Long2ObjectOpenHashMap<>();
        // A source that would renew from two independent sources belongs to the world.
        flow.renewals.put(pos.asLong(), flow.independent >= 2 ? null : flow.candidate);
    }

    public static void blockChanged(ServerLevel level, BlockPos pos, BlockState before) {
        World world = WORLDS.get(level);
        if (world == null) return;
        BlockState after = level.getBlockState(pos);
        if (before == after) return;
        long key = pos.asLong();
        Journal owner = world.owners.get(key);
        Flow flow = world.flow;
        boolean water = after.getFluidState().is(FluidTags.WATER);
        boolean renewal = water && after.getFluidState().isSource() && flow != null
            && flow.renewals != null && flow.renewals.containsKey(key);
        Journal cause = renewal ? flow.renewals.remove(key) : flow == null ? null : flow.origin;
        if (owner != null) {
            if (!water || flow == null || renewal && cause == null) owner.forget(key);
            else return;
        }
        if (!water || cause == null || cause.paused || before.getFluidState().isSource()) return;
        if (after.is(Blocks.WATER)) {
            // Vanilla drops plants that flowing water breaks. Restoring the plants would duplicate them.
            cause.spread.put(key, before.isAir() || before.is(Blocks.WATER) ? before : Blocks.AIR.defaultBlockState());
        } else if (before.getBlock() == after.getBlock() && !before.hasBlockEntity() && before.getFluidState().isEmpty()) {
            cause.spread.put(key, before);
        } else return;
        world.owners.put(key, cause);
    }
}
