package io.github.petrickfaria.buildwand;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.SimpleContainer;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/** Walks the same positions, in the same order, as the build queue. */
final class PreviewPlan {
    private static final Direction[] FACES = Direction.values();
    record Change(BlockPos pos, BlockState before, BlockState after, boolean scheduled) {}

    private final Player player;
    private final Level level;
    private final BlockHitResult hit;
    private final Materials.Orientation orientation;
    private final Operation operation;
    private final ItemStack material;
    private final BlockItem filter;
    final MaterialPalette palette;
    final int[] available;
    final int[] needed;
    final int[] missing;
    private final int[] remaining;
    private final LongArrayList candidates;
    private final MaterialPalette.Assignment assignment;
    private boolean palettePlanned;
    private int paletteIndex;
    boolean paletteWaitingForChunks;
    private BlockPos minimum;
    private BlockPos maximum;
    private final int limit;
    private final boolean creative;
    private final boolean contextualPlacement;
    private final boolean validMaterial;
    private final boolean water;
    private final boolean needsInPlaneDistance;
    private final BlockItemStateProperties stateProperties;
    private final Iterator<BlockPos> positions;
    private final SimpleContainer tools;
    private final SimpleContainer originalTools;
    private final int[] toolBudget;
    private final SimpleContainer reserve;
    private final SimpleContainer reserveSnapshot;
    private final Long2ObjectOpenHashMap<Section> watched = new Long2ObjectOpenHashMap<>();
    private final List<Section> sections = new ArrayList<>();
    private final LongOpenHashSet missingChunks = new LongOpenHashSet();
    private int validationSection;
    private int validationIndex;
    private AABB playerBounds;
    private boolean hasEmptyPosition;
    long selected;
    long eligible;
    long targets;
    long withoutTool;
    boolean worldClipped;
    int processable;
    boolean done;

    PreviewPlan(Player player, WandSettings settings, BlockPos origin, BlockHitResult hit, ItemStack wand,
                ItemStack material, int limit, Materials.Orientation orientation, boolean contextualPlacement) {
        this.player = player;
        level = player.level();
        this.hit = hit;
        this.orientation = orientation;
        this.material = material;
        this.limit = limit;
        this.contextualPlacement = contextualPlacement;
        operation = settings.operation();
        water = Materials.isWater(material);
        validMaterial = water ? player.isCreative() && operation == Operation.PLACE
            : Materials.validMaterial(material) && ((BlockItem) material.getItem()).getBlock().isEnabled(level.enabledFeatures());
        stateProperties = material.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY);
        creative = player.isCreative();
        palette = MaterialPalette.active(player, wand, operation);
        available = creative ? new int[palette.entries().size()] : palette.available(player);
        needed = new int[available.length];
        missing = new int[available.length];
        remaining = available.clone();
        candidates = palette.enabled() ? new LongArrayList() : null;
        assignment = candidates == null ? null : palette.assignment(origin, hit, settings, orientation.horizontal());
        playerBounds = player.getBoundingBox();
        filter = operation == Operation.DESTROY ? Materials.destructionFilter(player.getOffhandItem()) : null;
        needsInPlaneDistance = Selection.needsInPlaneDistance(settings, origin, hit.getBlockPos());
        positions = needsInPlaneDistance ? java.util.Collections.emptyIterator()
            : Selection.positions(level, settings, origin, hit, orientation.horizontal(), this::observe);
        if (creative || operation == Operation.PLACE) {
            tools = originalTools = reserve = reserveSnapshot = null;
            toolBudget = null;
        } else {
            var stored = new WandTools(wand.copy(), level.registryAccess());
            tools = new SimpleContainer(WandTools.COUNT);
            originalTools = new SimpleContainer(WandTools.COUNT);
            reserve = operation == Operation.DESTROY ? WandTools.reserve(player.getInventory()) : null;
            reserveSnapshot = reserve == null ? null : WandTools.reserve(player.getInventory());
            toolBudget = new int[WandTools.COUNT];
            for (int i = 0; i < toolBudget.length; i++) {
                tools.setItem(i, stored.getItem(i));
                refill(i);
                originalTools.setItem(i, tools.getItem(i));
            }
        }
    }

    void advance(int budget, long deadline, Consumer<Change> emit) {
        boolean place = operation == Operation.PLACE;
        while (budget-- > 0 && System.nanoTime() < deadline) {
            boolean hasPosition = positions.hasNext();
            if (candidates != null) {
                if (!palettePlanned && (!hasPosition || candidates.size() >= limit)) {
                    assignment.seal(palette.quotas(candidates.size()));
                    palettePlanned = true;
                }
                if (palettePlanned && paletteIndex < candidates.size()) {
                    long pos = candidates.getLong(paletteIndex++);
                    emitPalette(BlockPos.of(pos), assignment.next(pos), emit);
                    continue;
                }
            }
            if (!hasPosition) {
                done = true;
                return;
            }
            BlockPos pos = positions.next();
            if (pos == null) continue;
            if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
                worldClipped = true;
                continue;
            }
            if (!level.isLoaded(pos)) {
                missingChunks.add(ChunkPos.asLong(pos));
                if (candidates != null && !palettePlanned && candidates.size() < limit) paletteWaitingForChunks = true;
                Selection.skipUnloadedRun(positions, pos);
                continue;
            }
            selected++;
            if (minimum == null) minimum = maximum = pos.immutable();
            else {
                int x = pos.getX(), y = pos.getY(), z = pos.getZ();
                if (x < minimum.getX() || y < minimum.getY() || z < minimum.getZ()) {
                    minimum = new BlockPos(Math.min(minimum.getX(), x), Math.min(minimum.getY(), y), Math.min(minimum.getZ(), z));
                }
                if (x > maximum.getX() || y > maximum.getY() || z > maximum.getZ()) {
                    maximum = new BlockPos(Math.max(maximum.getX(), x), Math.max(maximum.getY(), y), Math.max(maximum.getZ(), z));
                }
            }
            BlockState before = level.getBlockState(pos);
            observe(pos, before);
            if (place && before.isAir()) hasEmptyPosition = true;
            if (!Materials.canTarget(operation, before, filter)
                || player instanceof ServerPlayer server && !WandServer.available(server, pos)) continue;

            targets++;
            if (candidates != null) {
                if (originalTools != null && (before.getDestroySpeed(level, pos) < 0
                    || Materials.tool(originalTools, before, level, pos) < 0)) {
                    withoutTool++;
                    continue;
                }
                if (candidates.size() < limit) {
                    candidates.add(pos.asLong());
                    assignment.add(pos.asLong());
                } else {
                    BlockState after = placeMaterial(pos, palette.entry(0).stack());
                    if (after != null && after != before) {
                        eligible++;
                        emit.accept(new Change(pos, before, after, false));
                    }
                }
                continue;
            }
            boolean scheduled = processable < limit;
            int tool = -1;
            float hardness = 0;
            if (tools != null) {
                hardness = before.getDestroySpeed(level, pos);
                if (hardness < 0) continue;
                if (scheduled) tool = Materials.tool(tools, before, level, pos);
                scheduled &= tool >= 0;
                if (!scheduled && Materials.tool(originalTools, before, level, pos) < 0) {
                    withoutTool++;
                    continue;
                }
            }

            BlockState after = null;
            if (operation != Operation.DESTROY) {
                if (!validMaterial) continue;
                if (contextualPlacement) {
                    for (Direction direction : FACES) observe(pos.relative(direction));
                }
                after = water ? Materials.waterSource(level, pos)
                    : Materials.placement(Materials.context(player, pos, hit, material, orientation), place);
                if (after == null || after == before) continue;
                if (!water) after = stateProperties.apply(after);
                if (after == before) continue;
            }

            eligible++;
            if (scheduled) {
                processable++;
                if (tool >= 0 && hardness != 0) useTool(tool);
            }
            emit.accept(new Change(pos, before, after, scheduled));
        }
    }

    boolean incomplete() { return !done || !missingChunks.isEmpty(); }

    String refusal() {
        if (processable > 0 || incomplete()) return null;
        if (needsInPlaneDistance) return "preview_star_2d_distance";
        if (selected == 0) return worldClipped ? "preview_outside_world" : "preview_empty_geometry";
        if (targets == 0) {
            if (operation != Operation.PLACE) return "preview_no_targets";
            return hasEmptyPosition ? "preview_no_valid_change" : "preview_no_space";
        }
        if (targets == withoutTool) return "preview_no_tool";
        if (eligible > 0) return operation != Operation.DESTROY && (palette.enabled() || limit == 0)
            ? "preview_no_material" : "preview_no_tool";
        return "preview_no_valid_change";
    }

    BlockPos dimensions() {
        return minimum == null ? BlockPos.ZERO : maximum.subtract(minimum).offset(1, 1, 1);
    }

    private BlockState placeMaterial(BlockPos pos, ItemStack stack) {
        if (contextualPlacement) for (Direction direction : FACES) observe(pos.relative(direction));
        BlockState state = Materials.placement(Materials.context(player, pos, hit, stack, orientation),
            operation == Operation.PLACE);
        return state == null ? null : stack.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY).apply(state);
    }

    private void emitPalette(BlockPos pos, int index, Consumer<Change> emit) {
        if (!level.isLoaded(pos)) {
            missingChunks.add(ChunkPos.asLong(pos));
            return;
        }
        BlockState before = level.getBlockState(pos);
        if (!Materials.canTarget(operation, before, filter)) return;
        BlockState after = placeMaterial(pos, palette.entry(index).stack());
        if (after == null || after == before) return;
        if (paletteWaitingForChunks) {
            eligible++;
            emit.accept(new Change(pos, before, after, false));
            return;
        }
        int tool = tools == null ? -1 : Materials.tool(tools, before, level, pos);
        if (tools != null && tool < 0) return;
        needed[index]++;
        eligible++;
        boolean scheduled = creative || remaining[index] > 0;
        if (scheduled) {
            if (!creative) remaining[index]--;
            processable++;
            if (tool >= 0 && before.getDestroySpeed(level, pos) != 0) useTool(tool);
        } else missing[index]++;
        emit.accept(new Change(pos, before, after, scheduled));
    }

    private void observe(BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) return;
        if (level.isLoaded(pos)) observe(pos, level.getBlockState(pos));
        else {
            missingChunks.add(ChunkPos.asLong(pos));
            if (candidates != null && !palettePlanned && candidates.size() < limit) paletteWaitingForChunks = true;
        }
    }

    private void useTool(int slot) {
        var tool = tools.getItem(slot).get(DataComponents.TOOL);
        if (tool == null || toolBudget[slot] == Integer.MAX_VALUE) return;
        toolBudget[slot] -= tool.damagePerBlock();
        if (toolBudget[slot] <= 0) {
            tools.setItem(slot, ItemStack.EMPTY);
            refill(slot);
        }
    }

    private void refill(int slot) {
        if (reserve != null && tools.getItem(slot).isEmpty()) {
            int source = WandTools.firstTool(reserve, slot);
            if (source >= 0) tools.setItem(slot, reserve.removeItem(source, 1));
        }
        ItemStack tool = tools.getItem(slot);
        toolBudget[slot] = tool.isDamageableItem() ? tool.getMaxDamage() - tool.getDamageValue() : Integer.MAX_VALUE;
    }

    private void observe(BlockPos pos, BlockState state) {
        Section section = watched.computeIfAbsent(SectionPos.asLong(pos), id -> {
            Section added = new Section(SectionPos.of(id).origin());
            sections.add(added);
            return added;
        });
        int index = SectionStates.index(pos);
        if (section.positions.get(index)) return;
        section.positions.set(index);
        section.states.put(index, state);
    }

    boolean inputsChanged(int budget) {
        if (palette.enabled() && !creative && !java.util.Arrays.equals(available, palette.available(player))) return true;
        if (reserveSnapshot != null && !WandTools.sameReserve(reserveSnapshot, player.getInventory())) return true;
        for (var chunks = missingChunks.iterator(); chunks.hasNext();) {
            long chunk = chunks.nextLong();
            if (level.getChunkSource().hasChunk(ChunkPos.getX(chunk), ChunkPos.getZ(chunk))) return true;
        }
        if (sections.isEmpty()) return false;
        while (budget-- > 0) {
            Section section = sections.get(validationSection);
            if (!level.isLoaded(section.origin)) return true;
            int next = section.positions.nextSetBit(validationIndex);
            if (next < 0) {
                validationIndex = 0;
                if (++validationSection == sections.size()) {
                    validationSection = 0;
                    break;
                }
            } else {
                validationIndex = next + 1;
                if (section.states.get(next) != level.getBlockState(SectionStates.position(section.origin, next))) return true;
            }
        }
        return false;
    }

    boolean playerCollisionChanged() {
        if (operation == Operation.DESTROY) return false;
        AABB current = player.getBoundingBox();
        if (current.equals(playerBounds)) return false;
        AABB previous = playerBounds;
        playerBounds = current;
        return overlapsWatched(previous, current) || overlapsWatched(current, previous);
    }

    private boolean overlapsWatched(AABB area, AABB other) {
        var pos = new BlockPos.MutableBlockPos();
        for (int y = Mth.floor(area.minY); y <= Mth.floor(area.maxY); y++) {
            for (int z = Mth.floor(area.minZ); z <= Mth.floor(area.maxZ); z++) {
                for (int x = Mth.floor(area.minX); x <= Mth.floor(area.maxX); x++) {
                    pos.set(x, y, z);
                    Section section = watched.get(SectionPos.asLong(pos));
                    if (section == null || !section.positions.get(SectionStates.index(pos))) continue;
                    AABB cell = new AABB(pos);
                    if (cell.intersects(area) && !cell.intersects(other)) return true;
                }
            }
        }
        return false;
    }

    private record Section(BlockPos origin, BitSet positions, SectionStates states) {
        Section(BlockPos origin) { this(origin, new BitSet(), new SectionStates()); }
    }
}
