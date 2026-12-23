package io.github.petrickfaria.buildwand;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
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
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.bus.api.EventPriority;
import net.minecraft.util.TriState;
import net.minecraft.world.SimpleContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class WandServer {
    private static final int MAX_ACTIVE = 4;
    private static final int MAX_HISTORIES = 4;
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
        NeoForge.EVENT_BUS.addListener(ServerStoppedEvent.class, WandServer::stopped);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.BreakEvent.class, WandServer::externalBreak);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.EntityPlaceEvent.class, WandServer::externalPlace);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockEvent.EntityMultiPlaceEvent.class, WandServer::externalPlace);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ExplosionEvent.Detonate.class, WandServer::explosion);
    }

    static void cancelSelection(ServerPlayer player) {
        ItemStack wand = player.getMainHandItem();
        if (wand.getItem() instanceof WandItem && canBuild(player) && player.containerMenu == player.inventoryMenu
            && WandSettings.read(wand).mode().twoPoints() && WandItem.Anchor.get(wand, player.level()) != null) {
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
        if (!player.isCreative() && WandItem.remaining(wand) == 0) {
            say(player, "depleted");
            return;
        }
        WandSettings settings = WandSettings.read(wand);
        ServerLevel level = player.level();
        WandItem.Anchor anchor = WandItem.Anchor.get(wand, level);
        if (anchor != null && !anchor.valid(level)) {
            WandItem.Anchor.clear(wand);
            anchor = null;
        }
        if (settings.mode().twoPoints() && anchor == null) {
            WandItem.Anchor.set(wand, level, hit.getBlockPos());
            say(player, "anchor");
            return;
        }
        ItemStack material = settings.operation() == Operation.DESTROY ? ItemStack.EMPTY
            : Materials.choose(player, level.getBlockState(hit.getBlockPos()));
        if (settings.operation() != Operation.DESTROY && !Materials.validMaterial(material)) {
            say(player, "invalid_material");
            return;
        }
        WandItem.Anchor.clear(wand);
        BlockPos first = anchor == null ? hit.getBlockPos() : anchor.pos();
        Iterator<BlockPos> positions = Selection.positions(level, settings, first, hit, player.getDirection());
        enqueue(new Build(player, wand, tier.capacity, settings, material, hit, positions));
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
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
            && level.hasChunkAt(pos) && level.mayInteract(player, pos);
    }

    static void cancel(ServerPlayer player) {
        Work work = ACTIVE.remove(player.getUUID());
        if (work != null) work.finish(Stop.CANCELLED);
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

    record Scan(int checked, int occupied, int invalid, int empty, int pending) {
        static final Scan NONE = new Scan(0, 0, 0, 0, -1);
    }

    record Progress(boolean undo, int processed, int target, Scan scan) {
        static final Progress IDLE = new Progress(false, 0, 0, Scan.NONE);
        int percentage() { return target == 0 ? 0 : Math.min(100, (int) ((long) processed * 100 / target)); }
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
            if (stop != null) job.finish(stop);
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
        if (job instanceof Build build) build.releaseWand();
        HISTORY.remove(id);
    }

    public static void stopped(ServerStoppedEvent event) {
        ACTIVE.clear();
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
        DURABILITY("stop_durability"), UNLOADED("stop_unloaded"), FULL("already_full"),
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
        UUID id = player.getUUID();
        HISTORY.remove(id);
        while (HISTORY.size() >= MAX_HISTORIES) HISTORY.remove(HISTORY.keySet().iterator().next());
        HISTORY.put(id, history);
    }

    private abstract static class Work {
        final ServerPlayer player;
        final History history;
        long nextReport;
        long lastWorldTick;

        Work(ServerPlayer player, History history) {
            this.player = player;
            this.history = history;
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
            say(player, status.undo ? "progress_undo" : "progress_build",
                status.processed, status.target, status.percentage());
            nextReport = history.level.getLevelData().getGameTime() + 20;
        }

        void tickProgress() {
            if (history.level.getLevelData().getGameTime() >= nextReport) reportProgress();
        }

        abstract Progress progress();
        abstract Stop step(long deadline, int maxBlocks, int maxProbes);
        abstract void finish(Stop stop);
    }

    private static final class Build extends Work {
        final UUID id = UUID.randomUUID();
        final ItemStack originalWand;
        final int capacity;
        final WandSettings settings;
        final ItemStack material;
        final BlockItem destructionFilter;
        final BlockHitResult hit;
        final Materials.Orientation orientation;
        final Iterator<BlockPos> positions;
        final int target;
        final int selectionBound;
        boolean skippedUnloaded;
        int checked;
        int occupied;
        int invalid;
        int empty;
        int processed;

        Build(ServerPlayer player, ItemStack wand, int capacity, WandSettings settings, ItemStack material,
              BlockHitResult hit, Iterator<BlockPos> positions) {
            super(player, new History(player.level(), player.isCreative(), material));
            this.originalWand = wand;
            this.capacity = capacity;
            this.settings = settings;
            this.material = material;
            this.destructionFilter = settings.operation() == Operation.DESTROY
                ? Materials.destructionFilter(player.getOffhandItem()) : null;
            this.hit = hit;
            this.orientation = Materials.Orientation.capture(player);
            this.positions = positions;
            int budget = Materials.batchLimit(player, wand, capacity, material);
            this.selectionBound = settings.mode() == ShapeMode.AREA ? -1
                : Selection.targetUpperBound(positions, settings, Integer.MAX_VALUE);
            this.target = selectionBound < 0 ? budget : Math.min(budget, selectionBound);
            WandItem.bindOperation(wand, id);
        }

        @Override Progress progress() {
            int pending = selectionBound < 0 ? -1 : Math.max(0, selectionBound - checked);
            return new Progress(false, processed, Math.max(target, processed),
                new Scan(checked, occupied, invalid, empty, pending));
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
            WandItem.unbindOperation(findWand(), id);
            WandItem.unbindOperation(originalWand, id);
        }

        @Override Stop step(long deadline, int maxBlocks, int maxProbes) {
            ItemStack wand = findWand();
            if (wand.isEmpty()) return Stop.WAND_UNAVAILABLE;
            SimpleContainer tools = null;
            if (!history.creative && settings.operation() != Operation.PLACE) {
                tools = player.containerMenu instanceof WandMenu menu && menu.wand() == wand
                    ? menu.tools() : WandItem.tools(wand, player.level().registryAccess());
            }
            ItemStack source = ItemStack.EMPTY;
            int successes = 0;
            for (int probes = 0; probes < maxProbes && successes < maxBlocks && System.nanoTime() < deadline; probes++) {
                if (!positions.hasNext()) return scanComplete();

                BlockPos pos = positions.next();
                if (pos == null) continue;
                if (checked < Integer.MAX_VALUE) checked++;
                if (!history.level.hasChunkAt(pos)) {
                    skippedUnloaded = true;
                    // A skipped run is unknown until its chunk is loaded. Count only the position inspected.
                    if (invalid < Integer.MAX_VALUE) invalid++;
                    Selection.skipUnloadedRun(positions, pos);
                    continue;
                }
                BlockState before = history.level.getBlockState(pos);
                if (!before.isAir() && (settings.operation() == Operation.PLACE
                    || !Materials.matchesDestructionFilter(before, destructionFilter))) {
                    if (occupied < Integer.MAX_VALUE) occupied++;
                    continue;
                }
                if (!available(player, pos)) {
                    if (invalid < Integer.MAX_VALUE) invalid++;
                    continue;
                }
                if (before.isAir() && empty < Integer.MAX_VALUE) empty++;

                Stop stop = exhausted(capacity, processed, durabilityBudget(wand));
                if (stop != null) return stop;
                if (!history.creative && !material.isEmpty() && source.isEmpty()) {
                    source = Materials.source(player, material);
                    if (source.isEmpty()) return Stop.MATERIALS;
                }

                if (apply(wand, pos, before, source, tools)) {
                    successes++;
                    processed++;
                    stop = exhausted(capacity, processed, durabilityBudget(wand));
                    if (stop != null) return stop;
                } else if (invalid < Integer.MAX_VALUE) invalid++;
            }
            return positions.hasNext() ? null : scanComplete();
        }

        private Stop scanComplete() {
            if (skippedUnloaded) return Stop.UNLOADED;
            if (settings.operation() == Operation.PLACE && occupied > 0 && processed == 0 && empty == 0 && invalid == 0) {
                return Stop.FULL;
            }
            return Stop.COMPLETE;
        }

        private int durabilityBudget(ItemStack wand) {
            return history.creative ? capacity : WandItem.remaining(wand);
        }

        private boolean apply(ItemStack wand, BlockPos pos, BlockState before, ItemStack source, SimpleContainer tools) {
            ServerLevel level = history.level;
            boolean place = settings.operation() != Operation.DESTROY;
            boolean destroy = settings.operation() != Operation.PLACE;
            if (!Materials.canTarget(settings.operation(), before, destructionFilter)) return false;
            if (destroy && !history.creative && before.getDestroySpeed(level, pos) < 0) return false;

            int slot = destroy && !history.creative ? Materials.tool(tools, before, level, pos) : -1;
            if (destroy && !history.creative && slot < 0) return false;
            ItemStack tool = slot >= 0 ? tools.getItem(slot) : ItemStack.EMPTY;
            var context = place ? Materials.context(player, pos, hit, Materials.one(material), orientation) : null;
            BlockState predicted = null;
            if (place) {
                predicted = Materials.placement(context, !destroy);
                if (predicted == null || predicted == before) return false;
            }

            if (destroy && !allowBreak(player, pos, tool, before)) return false;
            if (level.getBlockState(pos) != before) return false;
            Drops drops = destroy && !history.creative && level.getGameRules().get(GameRules.BLOCK_DROPS)
                ? blockDrops(player, pos, before, tool) : Drops.NONE;
            int xp = drops.experience();
            List<ItemStack> loot = drops.items();
            if (place && !history.creative && !Materials.matches(source, material)) return false;
            if (!changeBlock(player, pos, before, context, Blocks.AIR.defaultBlockState(), hit.getDirection(),
                destroy ? null : predicted)) return false;

            invalidate(level, pos, history);
            if (!history.creative) {
                if (place) source.shrink(1);
                WandItem.wear(wand, WandItem.wear(wand) + 1);
                if (slot >= 0) xp = wearTool(tools, slot, tool, before, pos, xp);
                for (ItemStack item : loot) Materials.give(player, item);
                if (xp > 0) Experience.change(player, xp);
            }
            history.add(pos, before, level.getBlockState(pos), loot, drops.experience());
            return true;
        }

        private int wearTool(SimpleContainer tools, int slot, ItemStack tool, BlockState before, BlockPos pos, int xp) {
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
            return xp;
        }

        @Override void finish(Stop stop) {
            releaseWand();
            if (processed > 0) {
                history.undoCursor = history.positions.size() - 1;
                remember(player, history);
            }
            String key = stop == Stop.COMPLETE && processed == 0 ? "nothing" : stop.message;
            say(player, key, processed);
            if (player.containerMenu instanceof WandMenu) player.sendSystemMessage(BuildWand.tr(key, processed));
        }
    }

    private static final class Undo extends Work {
        final int target;
        int cursor;
        int restored;
        int skipped;

        Undo(ServerPlayer player, History history) {
            super(player, history);
            cursor = history.undoCursor;
            target = cursor + 1;
        }

        @Override Progress progress() { return new Progress(true, target - cursor - 1, target, Scan.NONE); }

        @Override Stop step(long deadline, int maxBlocks, int maxProbes) {
            int work = 0;
            while (cursor >= 0 && work++ < maxBlocks && System.nanoTime() < deadline) {
                if (restore(cursor)) restored++;
                else skipped++;
                cursor--;
            }
            return cursor < 0 ? Stop.COMPLETE : null;
        }

        private boolean restore(int index) {
            if (history.after.getInt(index) < 0) return false;
            BlockPos pos = BlockPos.of(history.positions.getLong(index));
            if (!available(player, pos)) return false;
            ServerLevel level = history.level;
            BlockState current = level.getBlockState(pos);
            if (Block.getId(current) != history.after.getInt(index) || !Materials.supported(current)) return false;
            BlockState before = Block.stateById(history.before.getInt(index));
            List<ItemStack> drops = history.loot.get(history.dropTable.getInt(index));
            int xp = history.xp.getInt(index);
            if (!history.creative) {
                if (Experience.available(player) < xp) return false;
                for (ItemStack drop : drops) {
                    if (Materials.count(player, drop) < drop.getCount()) return false;
                }
            }
            if (!before.isAir() && (!before.canSurvive(level, pos)
                || !level.isUnobstructed(before, pos, net.minecraft.world.phys.shapes.CollisionContext.of(player)))) return false;
            if (!current.isAir() && !allowBreak(player, pos, ItemStack.EMPTY, current)) return false;
            if (!changeBlock(player, pos, current, null, before, Direction.UP, null)) return false;
            invalidate(level, pos, history);
            if (!history.creative) {
                for (ItemStack drop : drops) Materials.take(player, drop, drop.getCount());
                if (xp > 0) Experience.change(player, -xp);
                if (!current.isAir()) Materials.give(player, history.material);
            }
            return true;
        }

        @Override void finish(Stop stop) {
            if (cursor >= 0) {
                history.undoCursor = cursor;
                remember(player, history);
            }
            if (stop == Stop.COMPLETE) say(player, "undo_done", restored, skipped);
            else say(player, stop.message, restored);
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

    private static final class History {
        final ServerLevel level;
        final boolean creative;
        final ItemStack material;
        int undoCursor = -1;
        final LongArrayList positions = new LongArrayList();
        final IntArrayList before = new IntArrayList();
        final IntArrayList after = new IntArrayList();
        final IntArrayList xp = new IntArrayList();
        final IntArrayList dropTable = new IntArrayList();
        final Long2IntOpenHashMap index = new Long2IntOpenHashMap();
        final List<List<ItemStack>> loot = new ArrayList<>();
        final Map<List<Tag>, Integer> palette = new HashMap<>();
        final RegistryOps<Tag> lootOps;

        History(ServerLevel level, boolean creative, ItemStack material) {
            this.level = level;
            this.creative = creative;
            this.material = material;
            lootOps = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
            index.defaultReturnValue(-1);
        }

        void add(BlockPos pos, BlockState old, BlockState current, List<ItemStack> drops, int experience) {
            if (old == current) return;
            List<Tag> encoded = drops.isEmpty() ? List.of()
                : drops.stream().map(stack -> ItemStack.CODEC.encodeStart(lootOps, stack).getOrThrow()).toList();
            int bundle = palette.getOrDefault(encoded, -1);
            if (bundle < 0) {
                // Bound the retained data from mods that generate uniquely tagged loot.
                if (loot.size() >= 8192) return;
                bundle = loot.size();
                loot.add(drops);
                palette.put(encoded, bundle);
            }
            index.put(pos.asLong(), positions.size());
            positions.add(pos.asLong());
            before.add(Block.getId(old));
            after.add(Block.getId(current));
            dropTable.add(bundle);
            xp.add(experience);
        }

        void invalidate(BlockPos pos) {
            int changed = index.get(pos.asLong());
            if (changed >= 0) after.set(changed, -1);
        }
    }
}
