package io.github.petrickfaria.buildwand;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.SimpleContainer;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

final class Materials {
    private static final Method PLACEMENT = placementMethod();

    private static Method placementMethod() {
        try {
            Method method = BlockItem.class.getDeclaredMethod("getPlacementState", BlockPlaceContext.class);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Materials() {}

    static ItemStack one(ItemStack stack) {
        ItemStack copy = stack.copy();
        copy.setCount(1);
        return copy;
    }

    static ItemStack choose(Player player, BlockState clicked, Operation operation) {
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.isEmpty()) {
            return offhand.getItem() instanceof BlockItem || player.isCreative() && operation == Operation.PLACE && isWater(offhand)
                ? one(offhand) : ItemStack.EMPTY;
        }
        ItemStack result = new ItemStack(clicked.getBlock());
        return result.getItem() instanceof BlockItem ? result : ItemStack.EMPTY;
    }

    static BlockItem destructionFilter(ItemStack offhand) {
        return offhand.getItem() instanceof BlockItem block ? block : null;
    }

    static boolean matchesDestructionFilter(BlockState state, BlockItem filter) {
        if (filter == null) return true;
        // Standing and wall variants (e.g. torches) can share the same inventory item.
        return state.is(filter.getBlock()) || state.getBlock().asItem() == filter;
    }

    static boolean canTarget(Operation operation, BlockState state, BlockItem filter) {
        return (operation == Operation.PLACE) == state.isAir()
            && supported(state) && matchesDestructionFilter(state, filter);
    }

    static boolean isWater(ItemStack material) {
        return material.is(Items.WATER_BUCKET);
    }

    static BlockState waterSource(Level level, BlockPos pos) {
        return level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos)
            ? null : Blocks.WATER.defaultBlockState();
    }

    static boolean validMaterial(ItemStack material) {
        return isWater(material) || material.getItem() instanceof BlockItem block && supported(block.getBlock().defaultBlockState());
    }

    static boolean validForLevel(ItemStack material, Level level) {
        return validMaterial(material) && (!(material.getItem() instanceof BlockItem block)
            || block.getBlock().isEnabled(level.enabledFeatures()));
    }

    static String selectionProblem(Player player, Operation operation, ItemStack material, MaterialPalette palette) {
        if (operation == Operation.DESTROY) return null;
        if (!palette.enabled() && !validForLevel(material, player.level())) return "invalid_material";
        if (player.isCreative()) return null;
        if (palette.enabled()) {
            for (var entry : palette.entries()) {
                if (available(player, entry.stack()) > 0) return null;
            }
            return "preview_no_palette_material";
        }
        return available(player, material) == 0 ? "preview_no_material" : null;
    }

    static int batchLimit(Player player, ItemStack wand, int capacity, ItemStack material) {
        if (player.isCreative()) return capacity;
        int limit = Math.min(capacity, WandItem.remaining(wand));
        return material.isEmpty() ? limit : Math.min(limit, count(player, material));
    }

    static boolean matches(ItemStack stack, ItemStack template) {
        return !stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, template);
    }

    static int count(Player player, ItemStack template) {
        if (template.isEmpty()) return 0;
        int available = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (matches(stack, template)) available += stack.getCount();
        }
        return available;
    }

    static int available(Player player, ItemStack template) {
        int count = matches(player.getOffhandItem(), template) ? player.getOffhandItem().getCount() : 0;
        for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
            if (matches(stack, template)) count += stack.getCount();
        }
        return count;
    }

    static ItemStack source(Player player, ItemStack template) {
        if (matches(player.getOffhandItem(), template)) return player.getOffhandItem();
        for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
            if (matches(stack, template)) return stack;
        }
        return ItemStack.EMPTY;
    }

    static void take(Player player, ItemStack template, int wanted) {
        ItemStack offhand = player.getOffhandItem();
        if (matches(offhand, template)) wanted -= remove(offhand, wanted);
        for (int i = 0; i < player.getInventory().getContainerSize() && wanted > 0; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (matches(stack, template)) wanted -= remove(stack, wanted);
        }
        player.getInventory().setChanged();
    }

    private static int remove(ItemStack stack, int wanted) {
        int count = Math.min(stack.getCount(), wanted);
        stack.shrink(count);
        return count;
    }

    static void give(ServerPlayer player, ItemStack stack) {
        ItemStack remainder = stack.copy();
        player.getInventory().add(remainder);
        if (!remainder.isEmpty()) player.drop(remainder, false);
    }

    static List<ItemStack> totals(List<ItemStack> stacks) {
        List<ItemStack> totals = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            ItemStack existing = totals.stream().filter(s -> matches(s, stack)).findFirst().orElse(ItemStack.EMPTY);
            if (existing.isEmpty()) totals.add(stack.copy());
            else existing.grow(stack.getCount());
        }
        return totals;
    }

    static boolean supported(BlockState state) {
        var block = state.getBlock();
        return !state.hasBlockEntity() && !(block instanceof DoorBlock || block instanceof BedBlock
            || block instanceof DoublePlantBlock || block instanceof PistonBaseBlock
            || block instanceof PistonHeadBlock || block instanceof MovingPistonBlock);
    }

    static int tool(SimpleContainer tools, BlockState state, Level level, BlockPos pos) {
        int selected = -1;
        float speed = -1;
        boolean pickaxe = state.is(BlockTags.MINEABLE_WITH_PICKAXE);
        boolean shovel = state.is(BlockTags.MINEABLE_WITH_SHOVEL);
        boolean axe = state.is(BlockTags.MINEABLE_WITH_AXE);
        for (int slot = 0; slot < tools.getContainerSize(); slot++) {
            ItemStack candidate = tools.getItem(slot);
            if (!WandTools.accepts(candidate) || (state.requiresCorrectToolForDrops() && !candidate.isCorrectToolForDrops(state))) continue;
            if ((pickaxe || shovel || axe) && !(pickaxe && candidate.is(ItemTags.PICKAXES)
                || shovel && candidate.is(ItemTags.SHOVELS) || axe && candidate.is(ItemTags.AXES))) continue;
            float effectiveSpeed = candidate.getDestroySpeed(state);
            int efficiency = enchantment(level, Enchantments.EFFICIENCY, candidate);
            if (effectiveSpeed > 1 && efficiency > 0) effectiveSpeed += efficiency * efficiency + 1;
            if (effectiveSpeed > speed) {
                speed = effectiveSpeed;
                selected = slot;
            }
        }
        return selected;
    }

    static int enchantment(Level level, ResourceKey<Enchantment> key, ItemStack stack) {
        return EnchantmentHelper.getItemEnchantmentLevel(level.registryAccess().getOrThrow(key), stack);
    }

    record Orientation(Direction horizontal, Direction[] nearest, Direction vertical, float rotation) {
        static Orientation capture(Player player) {
            return new Orientation(player.getDirection(), Direction.orderedByNearest(player),
                player.getXRot() < 0 ? Direction.UP : Direction.DOWN, player.getYRot());
        }
    }

    static BlockPlaceContext context(Player player, BlockPos pos, BlockHitResult aim, ItemStack material) {
        return context(player, pos, aim, material, Orientation.capture(player));
    }

    static BlockPlaceContext context(Player player, BlockPos pos, BlockHitResult aim, ItemStack material, Orientation orientation) {
        Direction face = aim.getDirection();
        Vec3 unit = Vec3.atLowerCornerOf(face.getUnitVec3i());
        Vec3 local = aim.getLocation().subtract(Vec3.atCenterOf(aim.getBlockPos()));
        Vec3 location = Vec3.atCenterOf(pos).add(local).subtract(unit);
        var hit = new BlockHitResult(location, face, pos, false);
        return new BlockPlaceContext(player.level(), player, InteractionHand.OFF_HAND, material, hit) {
            @Override public BlockPos getClickedPos() { return pos; }
            @Override public boolean canPlace() { return true; }
            @Override public boolean replacingClickedOnBlock() { return true; }
            @Override public Direction getHorizontalDirection() { return orientation.horizontal; }
            @Override public Direction getNearestLookingDirection() { return orientation.nearest[0]; }
            @Override public Direction getNearestLookingVerticalDirection() { return orientation.vertical; }
            @Override public Direction[] getNearestLookingDirections() { return orientation.nearest.clone(); }
            @Override public float getRotation() { return orientation.rotation; }
            @Override public boolean isSecondaryUseActive() { return false; }
        };
    }

    static BlockState placement(BlockPlaceContext context, boolean ignoreMobs) {
        if (!(context.getItemInHand().getItem() instanceof BlockItem item)) return null;
        BlockPlaceContext updated = item.updatePlacementContext(context);
        if (updated == null || !updated.getClickedPos().equals(context.getClickedPos())) return null;
        BlockState state = predict(item, updated);
        if (state != null || !ignoreMobs) return state;
        // BlockItem.getPlacementState already checks entity collision before returning a state.
        List<Mob> mobs = buildingMobs(updated, new AABB(updated.getClickedPos()));
        return mobs.isEmpty() ? null : ignoringBuildingMobs(mobs, () -> predict(item, updated));
    }

    private static BlockState predict(BlockItem item, BlockPlaceContext context) {
        try {
            BlockState state = (BlockState) PLACEMENT.invoke(item, context);
            return state != null && supported(state) && !state.isAir() && context.getLevel().isUnobstructed(
                state, context.getClickedPos(), CollisionContext.of(context.getPlayer())) ? state : null;
        } catch (IllegalAccessException | InvocationTargetException exception) {
            throw new IllegalStateException("Could not determine wand placement", exception);
        }
    }

    static InteractionResult place(BlockPlaceContext context, BlockState ignoreMobsFor) {
        BlockItem item = (BlockItem) context.getItemInHand().getItem();
        if (ignoreMobsFor == null) return item.place(context);
        BlockPos pos = context.getClickedPos();
        var collision = ignoreMobsFor.getCollisionShape(context.getLevel(), pos, CollisionContext.of(context.getPlayer()));
        if (collision.isEmpty()) return item.place(context);
        List<Mob> mobs = buildingMobs(context, collision.bounds().move(pos));
        return mobs.isEmpty() ? item.place(context) : ignoringBuildingMobs(mobs, () -> item.place(context));
    }

    private static List<Mob> buildingMobs(BlockPlaceContext context, AABB bounds) {
        return context.getLevel().getEntitiesOfClass(Mob.class, bounds, mob -> mob.blocksBuilding && !mob.isRemoved());
    }

    private static <T> T ignoringBuildingMobs(List<Mob> mobs, Supplier<T> action) {
        // Preserve the original placement checks and callbacks. Restore flags before the tick continues.
        for (Mob mob : mobs) mob.blocksBuilding = false;
        try {
            return action.get();
        } finally {
            for (Mob mob : mobs) mob.blocksBuilding = true;
        }
    }
}
