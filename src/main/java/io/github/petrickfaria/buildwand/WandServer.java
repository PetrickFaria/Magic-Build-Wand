package io.github.petrickfaria.buildwand;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.common.CommonHooks;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.level.BlockDropsEvent;
import net.minecraft.world.entity.item.ItemEntity;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.ExplosionEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.bus.api.EventPriority;
import net.minecraft.util.TriState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class WandServer {
    private static final int MAX_ACTIVE = 4;
    private static final int MAX_BLOCKS_PER_TICK = 128;
    private static final int MAX_PROBES_PER_TICK = 2_048;
    private static final long TICK_BUDGET_NS = 4_000_000;
    private static final Map<UUID, Work> ACTIVE = new LinkedHashMap<>();
    private static final Map<UUID, History> HISTORY = new LinkedHashMap<>();
    private static final ThreadLocal<Boolean> POSTING_EVENT = ThreadLocal.withInitial(() -> false);

    private WandServer() {}

    static void register() {
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, PlayerInteractEvent.RightClickBlock.class, WandServer::rightClick);
        NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, WandServer::tick);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, WandServer::dimensionChanged);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.Clone.class, WandServer::respawned);
        NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, WandServer::logout);
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, WandServer::stopped);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.BreakEvent.class, WandServer::externalBreak);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.EntityPlaceEvent.class, WandServer::externalPlace);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.EntityMultiPlaceEvent.class, WandServer::externalPlace);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ExplosionEvent.Detonate.class, WandServer::explosion);
    }

    static void cancelSelection(ServerPlayer player) {
        ItemStack wand = player.getMainHandItem();
        if (wand.getItem() instanceof WandItem && canBuild(player) && player.containerMenu == player.inventoryMenu
            && WandItem.Anchor.get(wand, player.level()) != null) {
            WandItem.Anchor.clear(wand);
            say(player, "selection_cancelled");
        }
    }

    static void activate(ServerPlayer player, BlockHitResult hit) {
        if (player.isShiftKeyDown()) {
            WandItem.Anchor.clear(player.getMainHandItem());
            return;
        }
        ItemStack wand = player.getMainHandItem();
        if (!(wand.getItem() instanceof WandItem tier) || !canBuild(player)
            || player.containerMenu != player.inventoryMenu || !reachable(player, hit.getBlockPos())) return;
        if (!canQueue(player)) return;
        if (!inWorld(player.level(), hit.getBlockPos())) {
            say(player, "preview_outside_world");
            return;
        }
        if (!player.isCreative() && WandItem.remaining(wand) == 0) {
            say(player, "depleted");
            return;
        }
        WandSettings settings = WandSettings.read(wand);
        ServerLevel level = player.level();
        WandItem.Anchor anchor = settings.mode().twoPoints() ? WandItem.Anchor.get(wand, level) : null;
        if (anchor != null && !anchor.valid(level)) {
            WandItem.Anchor.clear(wand);
            anchor = null;
        }
        if (settings.mode().twoPoints() && anchor == null) {
            WandItem.Anchor.set(wand, level, hit.getBlockPos());
            say(player, "anchor");
            return;
        }
        if (anchor != null && Selection.needsInPlaneDistance(settings, anchor.pos(), hit.getBlockPos())) {
            say(player, "preview_star_2d_distance");
            return;
        }
        MaterialPalette palette = MaterialPalette.active(player, wand, settings.operation());
        ItemStack material = settings.operation() == Operation.DESTROY || palette.enabled() ? ItemStack.EMPTY
            : Materials.choose(player, level.getBlockState(hit.getBlockPos()), settings.operation());
        if (settings.operation() != Operation.DESTROY && !palette.enabled() && !Materials.validForLevel(material, level)) {
            say(player, "invalid_material");
            return;
        }
        if (settings.operation() != Operation.PLACE) {
            var tools = WandTools.forPlayer(player, wand);
            tools.recover(player.getInventory());
            if (settings.operation() == Operation.DESTROY) tools.takeTools(player.getInventory());
        }
        enqueue(new Build(player, wand, tier.capacity, settings, material, palette, anchor, hit));
    }

    private static boolean reachable(ServerPlayer player, BlockPos pos) {
        return player.level().hasChunkAt(pos) && player.isWithinBlockInteractionRange(pos, 1.0);
    }

    private static boolean canBuild(ServerPlayer player) {
        GameType mode = player.gameMode.getGameModeForPlayer();
        return player.isAlive() && (mode == GameType.SURVIVAL || mode == GameType.CREATIVE);
    }

    static boolean available(ServerPlayer player, BlockPos pos) {
        ServerLevel level = player.level();
        return inWorld(level, pos) && level.hasChunkAt(pos) && level.mayInteract(player, pos);
    }

    private static boolean inWorld(ServerLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos);
    }

    static void cancel(ServerPlayer player) {
        Work work = ACTIVE.remove(player.getUUID());
        if (work != null) work.end(Stop.CANCELLED);
    }

    private static boolean canQueue(ServerPlayer player) {
        if (busy(player)) {
            say(player, "busy");
            return false;
        }
        if (ACTIVE.size() >= MAX_ACTIVE) {
            say(player, "queue_full");
            return false;
        }
        return true;
    }

    private static void enqueue(Work work) {
        ACTIVE.put(work.player.getUUID(), work);
        work.reportProgress();
    }

    record Scan(int checked, int occupied, int invalid, int empty, int pending, int failed) {
        static final Scan NONE = new Scan(0, 0, 0, 0, -1, 0);
    }

    record Progress(boolean undo, int processed, int target, Scan scan) {
        static final Progress IDLE = new Progress(false, 0, 0, Scan.NONE);
        int percentage() {
            int progress = undo ? scan.checked : processed;
            return target == 0 ? 0 : Math.min(100, (int) ((long) progress * 100 / target));
        }
    }

    static Progress progress(ServerPlayer player) {
        Work job = ACTIVE.get(player.getUUID());
        return job == null ? Progress.IDLE : job.progress();
    }

    static boolean busy(ServerPlayer player) {
        return ACTIVE.containsKey(player.getUUID());
    }

    static boolean inUse(ServerPlayer player, ItemStack wand) {
        return ACTIVE.get(player.getUUID()) instanceof Build build && build.id.equals(WandItem.operationId(wand));
    }

    static void returnTools(ServerPlayer player, ItemStack wand, WandTools tools) {
        if (inUse(player, wand) && ACTIVE.get(player.getUUID()) instanceof Build build
            && !build.history.creative && build.settings.operation() != Operation.PLACE) {
            WandTools.deferReturn(wand);
        } else {
            WandTools.settleReturn(player, wand, tools);
        }
    }

    static void undo(ServerPlayer player) {
        UUID id = player.getUUID();
        if (!canQueue(player)) return;
        History history = HISTORY.get(id);
        if (history == null || history.level != player.level() || history.creative != player.isCreative() || !canBuild(player)) {
            say(player, "undo_empty");
            return;
        }
        HISTORY.remove(id);
        enqueue(new Undo(player, history));
    }

    public static void rightClick(PlayerInteractEvent.RightClickBlock event) {
        if (event.getHand() == InteractionHand.MAIN_HAND && event.getItemStack().getItem() instanceof WandItem) {
            event.setUseBlock(TriState.FALSE);
        }
    }

    public static void tick(ServerTickEvent.Post event) {
        if (ACTIVE.isEmpty()) return;
        long deadline = System.nanoTime() + TICK_BUDGET_NS;
        int count = ACTIVE.size();
        for (int i = 0; i < count && !ACTIVE.isEmpty() && System.nanoTime() < deadline; i++) {
            var entry = ACTIVE.entrySet().iterator().next();
            UUID id = entry.getKey();
            Work job = entry.getValue();
            ACTIVE.remove(id);
            Stop stop;
            try {
                stop = !job.valid() ? Stop.INVALID : job.nextWorldTick()
                    ? job.step(deadline, MAX_BLOCKS_PER_TICK / count, MAX_PROBES_PER_TICK / count) : null;
            } catch (RuntimeException error) {
                LogUtils.getLogger().error("MagicBuildWand operation halted", error);
                stop = Stop.FAILED;
            }
            if (stop != null) job.end(stop);
            else {
                ACTIVE.put(id, job);
                job.tickProgress();
            }
        }
    }

    public static void dimensionChanged(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) clearSelections(player);
    }

    public static void respawned(PlayerEvent.Clone event) {
        if (event.isWasDeath() && event.getEntity() instanceof ServerPlayer player) clearSelections(player);
    }

    private static void clearSelections(ServerPlayer player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.getItem() instanceof WandItem) WandItem.Anchor.clear(stack);
        }
        ItemStack carried = player.containerMenu.getCarried();
        if (carried.getItem() instanceof WandItem) WandItem.Anchor.clear(carried);
    }

    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        Work job = ACTIVE.remove(id);
        if (job != null) job.end(Stop.CANCELLED);
    }

    public static void stopped(ServerStoppingEvent event) {
        for (Work job : ACTIVE.values()) {
            job.chunks.close();
            if (job instanceof Build build) build.releaseWand();
            job.history.releaseWater();
        }
        ACTIVE.clear();
        HISTORY.values().forEach(History::releaseWater);
        HISTORY.clear();
    }

    public static void externalBreak(BlockEvent.BreakEvent event) {
        if (!POSTING_EVENT.get()) invalidate(event.getLevel(), event.getPos(), null);
    }

    public static void externalPlace(BlockEvent.EntityPlaceEvent event) {
        if (POSTING_EVENT.get()) return;
        if (event instanceof BlockEvent.EntityMultiPlaceEvent multi) {
            for (BlockSnapshot snapshot : multi.getReplacedBlockSnapshots()) invalidate(event.getLevel(), snapshot.getPos(), null);
        } else invalidate(event.getLevel(), event.getPos(), null);
    }

    public static void explosion(ExplosionEvent.Detonate event) {
        for (BlockPos pos : event.getAffectedBlocks()) invalidate(event.getLevel(), pos, null);
    }

    private static void invalidate(Object level, BlockPos pos, History exclude) {
        for (History history : HISTORY.values()) {
            if (history != exclude && history.level == level) history.invalidate(pos);
        }
        for (Work work : ACTIVE.values()) {
            History history = work.history;
            if (history != exclude && history.level == level) history.invalidate(pos);
        }
    }

    private static void say(ServerPlayer player, String key, Object... args) {
        player.displayClientMessage(BuildWand.tr(key, args), true);
    }

    enum Stop {
        COMPLETE("completed"), CAPACITY("stop_capacity"), MATERIALS("stop_materials"),
        DURABILITY("stop_durability"), CHUNK_TIMEOUT("stop_chunk_timeout"), FULL("already_full"),
        WAND_UNAVAILABLE("stop_wand_unavailable"), INVALID("stop_invalid"), FAILED("stop_failed"), CANCELLED("cancelled");

        final String message;
        Stop(String message) { this.message = message; }
    }

    static Stop exhausted(int capacity, int processed, int durability) {
        if (processed >= capacity) return Stop.CAPACITY;
        if (durability <= 0) return Stop.DURABILITY;
        return null;
    }

    private static void remember(ServerPlayer player, History history) {
        History previous = HISTORY.put(player.getUUID(), history);
        if (previous != null && previous != history) previous.releaseWater();
    }

    private abstract static class Work {
        final ServerPlayer player;
        final History history;
        final WandChunks chunks;
        long nextReport;
        long lastWorldTick;

        Work(ServerPlayer player, History history) {
            this.player = player;
            this.history = history;
            chunks = new WandChunks(history.level);
            lastWorldTick = history.level.getLevelData().getGameTime();
        }

        boolean nextWorldTick() {
            long now = history.level.getLevelData().getGameTime();
            if (now == lastWorldTick) return false;
            lastWorldTick = now;
            return true;
        }

        boolean valid() {
            return player.level() == history.level && canBuild(player) && history.creative == player.isCreative();
        }

        void reportProgress() {
            Progress status = progress();
            Scan scan = status.scan;
            long ignored = status.undo ? scan.invalid : (long) scan.occupied + scan.invalid;
            say(player, scan.pending < 0 ? "progress_counts_unknown" : status.undo ? "progress_undo_counts" : "progress_counts",
                status.processed, ignored, scan.failed, scan.pending);
            nextReport = history.level.getLevelData().getGameTime() + 20;
        }

        void tickProgress() {
            if (history.level.getLevelData().getGameTime() >= nextReport) reportProgress();
        }

        final void end(Stop stop) {
            chunks.close();
            finish(stop);
        }

        abstract Progress progress();
        abstract Stop step(long deadline, int maxBlocks, int maxProbes);
        abstract void finish(Stop stop);
    }

    private static final class Build extends Work {
        final UUID id;
        final ItemStack originalWand;
        final int capacity;
        final WandSettings settings;
        final ItemStack material;
        final BlockItem destructionFilter;
        final BlockHitResult hit;
        final Materials.Orientation orientation;
        Iterator<BlockPos> positions;
        final MaterialPalette palette;
        final WandItem.Anchor anchor;
        final LongArrayList planned;
        final int[] missing;
        final int[] remainingMaterials;
        final MaterialPalette.Assignment assignment;
        boolean palettePlanned;
        int target;
        final int selectionBound;
        BlockPos pendingPos;
        int checked;
        int occupied;
        int invalid;
        int empty;
        int failed;
        int processed;
        boolean usableTool;
        boolean modifiableTarget;

        Build(ServerPlayer player, ItemStack wand, int capacity, WandSettings settings, ItemStack material,
              MaterialPalette palette, WandItem.Anchor anchor, BlockHitResult hit) {
            super(player, new History(player.level(), player.isCreative(), material, palette));
            this.id = history.id;
            this.originalWand = wand;
            this.capacity = capacity;
            this.settings = settings;
            this.material = material;
            this.palette = palette;
            this.anchor = anchor;
            BlockPos first = anchor == null ? hit.getBlockPos() : anchor.pos();
            this.planned = palette.enabled() ? new LongArrayList() : null;
            this.missing = new int[palette.entries().size()];
            this.remainingMaterials = history.creative ? new int[missing.length] : palette.available(player);
            this.destructionFilter = settings.operation() == Operation.DESTROY
                ? Materials.destructionFilter(player.getOffhandItem()) : null;
            this.hit = hit;
            this.orientation = Materials.Orientation.capture(player);
            assignment = planned == null ? null : palette.assignment(first, hit, settings, orientation.horizontal());
            positions = Selection.positions(history.level, settings, first, hit, orientation.horizontal(), null, chunks::ready);
            int budget = Materials.batchLimit(player, wand, capacity, material);
            this.selectionBound = settings.mode() == ShapeMode.AREA ? -1
                : Selection.targetUpperBound(positions, settings, Integer.MAX_VALUE);
            this.target = selectionBound < 0 ? budget : Math.min(budget, selectionBound);
            WandItem.bindOperation(wand, id);
        }

        @Override Progress progress() {
            int pending = selectionBound < 0 ? -1 : Math.max(0, selectionBound - checked);
            return new Progress(false, processed, Math.max(target, processed),
                new Scan(checked, occupied, invalid, empty, pending, failed));
        }

        private ItemStack findWand() {
            var inventory = player.getInventory();
            ItemStack match = ItemStack.EMPTY;
            for (int slot = 0; slot <= inventory.getContainerSize(); slot++) {
                ItemStack candidate = slot == inventory.getContainerSize() ? player.containerMenu.getCarried()
                    : inventory.getItem(slot);
                if (!id.equals(WandItem.operationId(candidate))) continue;
                if (candidate == originalWand) return candidate;
                if (!match.isEmpty() && match != candidate) return ItemStack.EMPTY;
                match = candidate;
            }
            return match;
        }

        void releaseWand() {
            ItemStack wand = findWand();
            WandItem.unbindOperation(wand, id);
            WandItem.unbindOperation(originalWand, id);
            if (!wand.isEmpty() && WandTools.returnPending(wand)) {
                WandTools.settleReturn(player, wand, WandTools.forPlayer(player, wand));
            }
        }

        @Override Stop step(long deadline, int maxBlocks, int maxProbes) {
            ItemStack wand = findWand();
            if (wand.isEmpty()) return Stop.WAND_UNAVAILABLE;
            WandTools tools = !history.creative && settings.operation() != Operation.PLACE
                ? WandTools.forPlayer(player, wand) : null;
            ItemStack source = ItemStack.EMPTY;
            int successes = 0;
            for (int probes = 0; probes < maxProbes && successes < maxBlocks && System.nanoTime() < deadline; probes++) {
                chunks.newProbe();
                if (pendingPos == null) {
                    if (!positions.hasNext()) {
                        if (planning()) return beginPalette();
                        return scanComplete();
                    }
                    pendingPos = positions.next();
                    if (chunks.waiting()) return chunks.timedOut() ? Stop.CHUNK_TIMEOUT : null;
                    if (pendingPos == null) continue;
                }

                BlockPos pos = pendingPos;
                if (!inWorld(history.level, pos) || !history.level.mayInteract(player, pos)) {
                    pendingPos = null;
                    if (checked < Integer.MAX_VALUE) checked++;
                    if (invalid < Integer.MAX_VALUE) invalid++;
                    if (palettePlanned) assignment.next(pos.asLong());
                    continue;
                }
                if (!chunks.ready(pos)) return chunks.timedOut() ? Stop.CHUNK_TIMEOUT : null;
                pendingPos = null;
                if (checked < Integer.MAX_VALUE) checked++;
                BlockState before = history.level.getBlockState(pos);
                int entry = palettePlanned ? assignment.next(pos.asLong()) : -1;
                if (!Materials.canTarget(settings.operation(), before, destructionFilter)) {
                    if (!before.isAir() && occupied < Integer.MAX_VALUE) occupied++;
                    else if (invalid < Integer.MAX_VALUE) invalid++;
                    continue;
                }
                if (before.isAir() && empty < Integer.MAX_VALUE) empty++;

                modifiableTarget = true;
                Stop stop = exhausted(capacity, processed, durabilityBudget(wand));
                if (stop != null) return stop;
                if (planning()) {
                    if (tools != null && (before.getDestroySpeed(history.level, pos) < 0
                        || Materials.tool(tools, before, history.level, pos) < 0)) continue;
                    planned.add(pos.asLong());
                    assignment.add(pos.asLong());
                    if (planned.size() >= Math.min(capacity, durabilityBudget(wand))) return beginPalette();
                    continue;
                }
                if (!history.creative && !material.isEmpty() && source.isEmpty()) {
                    source = Materials.source(player, material);
                    if (source.isEmpty()) return Stop.MATERIALS;
                }

                ItemStack selected = entry < 0 ? material : palette.entry(entry).stack();
                if (apply(wand, pos, before, selected, source, tools, entry)) {
                    successes++;
                    stop = exhausted(capacity, processed, durabilityBudget(wand));
                    if (stop != null) return stop;
                } else if (failed < Integer.MAX_VALUE) failed++;
            }
            return pendingPos != null || positions.hasNext() || planning() ? null : scanComplete();
        }

        private boolean planning() { return planned != null && !palettePlanned; }

        private Stop beginPalette() {
            if (planned.isEmpty()) return scanComplete();
            assignment.seal(palette.quotas(planned.size()));
            palettePlanned = true;
            target = planned.size();
            positions = planned.longStream().mapToObj(BlockPos::of).iterator();
            checked = occupied = invalid = empty = failed = 0;
            return null;
        }

        private Stop scanComplete() {
            if (settings.operation() == Operation.PLACE && occupied > 0 && processed == 0
                && empty == 0 && invalid == 0 && failed == 0) {
                return Stop.FULL;
            }
            return Stop.COMPLETE;
        }

        private int durabilityBudget(ItemStack wand) {
            return history.creative ? capacity : WandItem.remaining(wand);
        }

        private boolean apply(ItemStack wand, BlockPos pos, BlockState before, ItemStack material,
                              ItemStack source, WandTools tools, int entry) {
            ServerLevel level = history.level;
            boolean place = settings.operation() != Operation.DESTROY;
            boolean destroy = settings.operation() != Operation.PLACE;
            if (destroy && !history.creative && before.getDestroySpeed(level, pos) < 0) return false;

            int slot = destroy && !history.creative ? Materials.tool(tools, before, level, pos) : -1;
            if (destroy && !history.creative && slot < 0) return false;
            usableTool = true;
            ItemStack tool = slot >= 0 ? tools.getItem(slot) : ItemStack.EMPTY;
            boolean water = history.water != null;
            var context = place && !water ? Materials.context(player, pos, hit, Materials.one(material), orientation) : null;
            BlockState predicted = null;
            if (place) {
                predicted = water ? Materials.waterSource(level, pos) : Materials.placement(context, !destroy);
                if (predicted != null && entry >= 0) {
                    predicted = material.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY).apply(predicted);
                }
                if (predicted == null || predicted == before) return false;
            }

            if (entry >= 0 && !history.creative) {
                source = Materials.source(player, material);
                if (remainingMaterials[entry] == 0 || source.isEmpty()) {
                    missing[entry]++;
                    return false;
                }
            }
            if (destroy && !allowBreak(player, pos, tool, before)) return false;
            if (level.getBlockState(pos) != before) return false;
            Drops drops = destroy && !history.creative && level.getGameRules().get(GameRules.BLOCK_DROPS)
                ? blockDrops(player, pos, before, tool) : Drops.NONE;
            int xp = drops.experience();
            List<ItemStack> loot = drops.items();
            if (place && !history.creative && !Materials.matches(source, material)) return false;
            int bundle = history.bundle(loot);
            var target = water ? predicted : Blocks.AIR.defaultBlockState();
            if (!changeBlock(player, pos, before, context, target, hit.getDirection(),
                destroy ? null : predicted)) return false;

            BlockState placed = level.getBlockState(pos);
            history.add(pos, before, placed, bundle, drops.experience(), entry);
            if (water && placed.is(Blocks.WATER) && placed.getFluidState().isSource()) history.water.addSource(pos);
            // Keep the committed change even if a tool or mod callback fails during compensation.
            if (processed++ == 0 && anchor != null && anchor.equals(WandItem.Anchor.get(wand, level))) {
                WandItem.Anchor.clear(wand);
            }
            invalidate(level, pos, history);
            if (!history.creative) {
                if (place) {
                    source.shrink(1);
                    if (entry >= 0) remainingMaterials[entry]--;
                }
                WandItem.wear(wand, WandItem.wear(wand) + 1);
                if (slot >= 0) xp = wearTool(tools, slot, tool, before, pos, xp);
                for (ItemStack item : loot) Materials.give(player, item);
                if (xp > 0) Experience.change(player, xp);
            }
            return true;
        }

        private int wearTool(WandTools tools, int slot, ItemStack tool, BlockState before, BlockPos pos, int xp) {
            ItemStack used = tool.copy();
            used.mineBlock(history.level, before, pos, player);
            if (!used.isEmpty() && used.isDamaged() && xp > 0
                && Materials.enchantment(history.level, Enchantments.MENDING, used) > 0) {
                int potential = EnchantmentHelper.modifyDurabilityToRepairFromXp(history.level, used, xp);
                if (potential > 0) {
                    int repairs = Math.min(used.getDamageValue(), potential);
                    used.setDamageValue(used.getDamageValue() - repairs);
                    xp -= (int) (((long) repairs * xp + potential - 1) / potential);
                }
            }
            tools.setItem(slot, used);
            if (used.isEmpty() && settings.operation() == Operation.DESTROY) tools.fill(slot, player.getInventory());
            return xp;
        }

        @Override void finish(Stop stop) {
            releaseWand();
            if (history.water != null) history.water.paused = false;
            if (processed > 0) {
                history.undoCursor = history.positions.size() - 1;
                remember(player, history);
            } else history.releaseWater();
            String key = stop != Stop.COMPLETE ? stop.message : processed == 0 ? refusal()
                : failed > 0 ? "completed_with_failures" : stop.message;
            var result = BuildWand.tr(key, processed, (long) invalid + occupied, failed);
            player.displayClientMessage(result, true);
            if (player.containerMenu instanceof WandMenu) player.sendSystemMessage(result);
            for (int i = 0; i < missing.length; i++) {
                if (missing[i] > 0) player.sendSystemMessage(BuildWand.tr("palette_shortage",
                    palette.entry(i).stack().getHoverName(), missing[i]));
            }
        }

        private String refusal() {
            for (int shortage : missing) if (shortage > 0) return "preview_no_material";
            if (checked == 0) {
                if (settings.mode().star() && Selection.starBoundsClipped(history.level, settings, anchor.pos(), hit.getBlockPos())) {
                    return "preview_outside_world";
                }
                return "preview_empty_geometry";
            }
            if (modifiableTarget && !history.creative && settings.operation() != Operation.PLACE && !usableTool) {
                return "preview_no_tool";
            }
            if (!modifiableTarget && settings.operation() != Operation.PLACE) return "preview_no_targets";
            return "preview_no_valid_change";
        }
    }

    private enum Restore { RESTORED, SKIPPED, FAILED }

    private static final class Undo extends Work {
        int cursor;

        Undo(ServerPlayer player, History history) {
            super(player, history);
            cursor = history.undoCursor;
            if (history.water != null) history.water.paused = true;
        }

        @Override Progress progress() {
            int spread = history.water == null ? 0 : history.water.spread.size();
            int target = history.positions.size() + history.undoSpreadChecked + spread;
            int pending = cursor + 1 + spread;
            return new Progress(true, history.undoRestored, target,
                new Scan(target - pending, 0, history.undoSkipped, 0, pending, history.undoFailed));
        }

        @Override Stop step(long deadline, int maxBlocks, int maxProbes) {
            int work = 0;
            while (cursor >= 0 && work++ < maxBlocks && System.nanoTime() < deadline) {
                BlockPos pos = BlockPos.of(history.positions.getLong(cursor));
                if (history.after.getInt(cursor) < 0 || !inWorld(history.level, pos)
                    || !history.level.mayInteract(player, pos)) {
                    history.undoSkipped++;
                    cursor--;
                    continue;
                }
                if (!chunks.ready(pos)) return chunks.timedOut() ? Stop.CHUNK_TIMEOUT : null;
                record(restore(cursor, pos));
                cursor--;
            }
            if (cursor >= 0) return null;
            var water = history.water;
            if (water == null) return Stop.COMPLETE;
            // Once the direct sources are gone, restore the recorded spread in reverse order.
            while (!water.spread.isEmpty() && work++ < maxBlocks && System.nanoTime() < deadline) {
                long key = water.spread.lastLongKey();
                BlockPos pos = BlockPos.of(key);
                if (!inWorld(history.level, pos) || !history.level.mayInteract(player, pos)) {
                    record(Restore.SKIPPED);
                } else {
                    if (!chunks.ready(pos)) return chunks.timedOut() ? Stop.CHUNK_TIMEOUT : null;
                    record(restoreSpread(pos, water.spread.get(key)));
                }
                water.forget(key);
                history.undoSpreadChecked++;
            }
            return water.spread.isEmpty() ? Stop.COMPLETE : null;
        }

        private void record(Restore result) {
            switch (result) {
                case RESTORED -> history.undoRestored++;
                case SKIPPED -> history.undoSkipped++;
                case FAILED -> history.undoFailed++;
            }
        }

        private Restore restoreSpread(BlockPos pos, BlockState before) {
            BlockState current = history.level.getBlockState(pos);
            if (!current.getFluidState().is(FluidTags.WATER) || current == before
                || !Materials.supported(current) || !Materials.supported(before)) return Restore.SKIPPED;
            if (!allowBreak(player, pos, ItemStack.EMPTY, current)) return Restore.FAILED;
            if (!changeBlock(player, pos, current, null, before, Direction.UP, null)) return Restore.FAILED;
            invalidate(history.level, pos, history);
            return Restore.RESTORED;
        }

        private Restore restore(int index, BlockPos pos) {
            ServerLevel level = history.level;
            BlockState current = level.getBlockState(pos);
            if (Block.getId(current) != history.after.getInt(index) || !Materials.supported(current)) return Restore.SKIPPED;
            BlockState before = Block.stateById(history.before.getInt(index));
            List<ItemStack> drops = history.loot.get(history.dropTable.getInt(index)).items;
            int xp = history.xp.getInt(index);
            if (!history.creative) {
                if (Experience.available(player) < xp) return Restore.FAILED;
                for (ItemStack drop : drops) {
                    if (Materials.count(player, drop) < drop.getCount()) return Restore.FAILED;
                }
            }
            if (!before.isAir() && (!before.canSurvive(level, pos)
                || !level.isUnobstructed(before, pos, net.minecraft.world.phys.shapes.CollisionContext.of(player)))) return Restore.FAILED;
            if (!current.isAir() && !allowBreak(player, pos, ItemStack.EMPTY, current)) return Restore.FAILED;
            if (!changeBlock(player, pos, current, null, before, Direction.UP, null)) return Restore.FAILED;
            invalidate(level, pos, history);
            if (!history.creative) {
                for (ItemStack drop : drops) Materials.take(player, drop, drop.getCount());
                if (xp > 0) Experience.change(player, -xp);
                if (!current.isAir()) Materials.give(player, history.material(index));
            }
            return Restore.RESTORED;
        }

        @Override void finish(Stop stop) {
            if (history.water != null) history.water.paused = false;
            if (cursor >= 0 || history.water != null && !history.water.spread.isEmpty()) {
                history.undoCursor = cursor;
                remember(player, history);
            } else history.releaseWater();
            if (stop == Stop.COMPLETE) say(player, "undo_done", history.undoRestored, history.undoSkipped, history.undoFailed);
            else say(player, stop.message, history.undoRestored, history.undoSkipped, history.undoFailed);
        }
    }

    private static boolean allowBreak(ServerPlayer player, BlockPos pos, ItemStack tool, BlockState before) {
        ServerLevel level = player.level();
        if (level.getBlockState(pos) != before) return false;
        int selected = player.getInventory().getSelectedSlot();
        ItemStack hand = player.getInventory().getItem(selected);
        player.getInventory().setItem(selected, tool.copy());
        POSTING_EVENT.set(true);
        try {
            return !CommonHooks.fireBlockBreak(level, player.gameMode.getGameModeForPlayer(), player, pos, before).isCanceled();
        } finally {
            POSTING_EVENT.remove();
            player.getInventory().setItem(selected, hand);
        }
    }

    private record Drops(List<ItemStack> items, int experience) {
        private static final Drops NONE = new Drops(List.of(), 0);
    }

    private static Drops blockDrops(ServerPlayer player, BlockPos pos, BlockState before, ItemStack tool) {
        ServerLevel level = player.level();
        var entities = new ArrayList<ItemEntity>();
        for (ItemStack stack : Block.getDrops(before, level, pos, null, player, tool)) {
            entities.add(new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, stack));
        }
        var event = NeoForge.EVENT_BUS.post(new BlockDropsEvent(level, pos, before, null, entities, player, tool));
        if (event.isCanceled()) return Drops.NONE;
        return new Drops(Materials.totals(event.getDrops().stream().map(ItemEntity::getItem).toList()),
            event.getDroppedExperience());
    }

    private static boolean changeBlock(ServerPlayer player, BlockPos pos, BlockState before,
                                       net.minecraft.world.item.context.BlockPlaceContext context,
                                       BlockState target, Direction face, BlockState ignoreMobsFor) {
        ServerLevel level = player.level();
        if (level.captureBlockSnapshots || level.restoringBlockSnapshots || level.getBlockState(pos) != before) return false;
        if (context == null && target == before) return false;
        List<BlockSnapshot> changes = level.capturedBlockSnapshots;
        if (!changes.isEmpty()) return false;
        boolean committed = false;
        BlockSnapshot original = BlockSnapshot.create(level.dimension(), level, pos);
        level.captureBlockSnapshots = true;
        try {
            if (context != null) {
                if (!before.isAir() && !level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL)) return false;
                if (!Materials.place(context, ignoreMobsFor).consumesAction() || level.getBlockState(pos).isAir()) return false;
            } else if (!level.setBlock(pos, target, Block.UPDATE_ALL)) return false;

            level.captureBlockSnapshots = false;
            BlockState placed = level.getBlockState(pos);
            if (placed == before || !Materials.supported(placed)
                || changes.stream().anyMatch(snapshot -> !snapshot.getPos().equals(pos))) return false;
            if (!placed.isAir()) {
                POSTING_EVENT.set(true);
                try {
                    if (EventHooks.onBlockPlace(player, original, face)) return false;
                } finally {
                    POSTING_EVENT.remove();
                }
            }
            if (level.getBlockState(pos) != placed) return false;
            committed = true;
            try {
                placed.onPlace(level, pos, before, false);
                level.markAndNotifyBlock(pos, level.getChunkAt(pos), before, placed, Block.UPDATE_ALL, 512);
            } catch (RuntimeException error) {
                LogUtils.getLogger().error("A block callback failed after committing the wand change at {}", pos, error);
            }
            return true;
        } finally {
            level.captureBlockSnapshots = false;
            if (!committed) {
                level.restoringBlockSnapshots = true;
                try {
                    for (int i = changes.size() - 1; i >= 0; i--) changes.get(i).restore(Block.UPDATE_CLIENTS);
                } finally {
                    level.restoringBlockSnapshots = false;
                }
            }
            changes.clear();
        }
    }

    private record LootBundle(List<ItemStack> items) {
        @Override public boolean equals(Object other) {
            if (!(other instanceof LootBundle bundle) || items.size() != bundle.items.size()) return false;
            for (int i = 0; i < items.size(); i++) {
                if (!ItemStack.matches(items.get(i), bundle.items.get(i))) return false;
            }
            return true;
        }

        @Override public int hashCode() {
            int hash = 1;
            for (ItemStack stack : items) {
                hash = 31 * hash + ItemStack.hashItemAndComponents(stack);
                hash = 31 * hash + stack.getCount();
            }
            return hash;
        }
    }

    private static final class History {
        final UUID id = UUID.randomUUID();
        final ServerLevel level;
        final boolean creative;
        final ItemStack material;
        final MaterialPalette materials;
        final IntArrayList materialSlots = new IntArrayList();
        int undoCursor = -1;
        int undoRestored;
        int undoSkipped;
        int undoFailed;
        int undoSpreadChecked;
        final WandWater.Journal water;
        final LongArrayList positions = new LongArrayList();
        final IntArrayList before = new IntArrayList();
        final IntArrayList after = new IntArrayList();
        final IntArrayList xp = new IntArrayList();
        final IntArrayList dropTable = new IntArrayList();
        final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
        final List<LootBundle> loot = new ArrayList<>();
        final Map<LootBundle, Integer> palette = new HashMap<>();

        History(ServerLevel level, boolean creative, ItemStack material, MaterialPalette materials) {
            this.level = level;
            this.creative = creative;
            this.material = material;
            this.materials = materials;
            index.defaultReturnValue(-1);
            water = Materials.isWater(material) ? new WandWater.Journal(level, this::invalidate) : null;
            bundle(List.of());
        }

        int bundle(List<ItemStack> drops) {
            if (drops.isEmpty() && !loot.isEmpty()) return 0;
            return palette.computeIfAbsent(new LootBundle(drops), key -> {
                int ordinal = loot.size();
                loot.add(key);
                return ordinal;
            });
        }

        void add(BlockPos pos, BlockState old, BlockState current, int bundle, int experience, int materialSlot) {
            if (old == current) return;
            index.put(pos.asLong(), positions.size());
            positions.add(pos.asLong());
            before.add(Block.getId(old));
            after.add(Block.getId(current));
            dropTable.add(bundle);
            xp.add(experience);
            if (materials.enabled()) materialSlots.add(materialSlot);
        }

        ItemStack material(int changed) {
            return materials.enabled() ? materials.entry(materialSlots.getInt(changed)).stack() : material;
        }

        void releaseWater() {
            if (water != null) water.close();
        }

        void invalidate(BlockPos pos) { invalidate(pos.asLong()); }

        private void invalidate(long pos) {
            int changed = index.get(pos);
            if (changed >= 0) after.set(changed, -1);
        }
    }
}
