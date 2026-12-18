package io.github.petrickfaria.buildwand;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;

@GameTestHolder(BuildWand.ID)
@PrefixGameTestTemplate(false)
public final class WandGameTests {
    private static final BlockPos BASE = new BlockPos(3, 1, 3);
    private static final BlockPos TARGET = BASE.above();

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(message);
    }

    private static ItemStack wand(String tier) {
        return new ItemStack(BuildWand.WANDS.get(tier).get());
    }

    private static ServerPlayer player(GameTestHelper test) {
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "WandGameTest"));
        BlockPos pos = test.absolutePos(BASE.offset(-2, 1, -1));
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        player.setGameMode(GameType.SURVIVAL);
        player.getInventory().setItem(0, wand("wooden"));
        return player;
    }

    private static void click(GameTestHelper test, ServerPlayer player, BlockPos relative, Direction face) {
        BlockPos pos = test.absolutePos(relative);
        Vec3 hit = Vec3.atCenterOf(pos).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.5));
        WandServer.activate(player, new BlockHitResult(hit, face, pos, false));
    }

    private static void settings(ServerPlayer player, Operation operation, ShapeMode mode) {
        new WandSettings(operation, mode, 1, false, 1).write(player.getMainHandItem());
    }

    @GameTest(template = "empty")
    public static void registrationRecipesPersistenceAndXp(GameTestHelper test) {
        int[] capacities = {25, 50, 100, 250, 500, 1000, 1_000_000};
        int index = 0;
        for (String tier : BuildWand.WANDS.keySet()) {
            ItemStack stack = wand(tier);
            WandItem item = (WandItem) stack.getItem();
            require(item.capacity == capacities[index++] && item.durability == item.capacity * 5, tier);
            var recipe = test.getLevel().getRecipeManager().byKey(BuildWand.id(tier + "_build_wand")).orElseThrow();
            require(recipe.getType() == RecipeType.CRAFTING && recipe.getResultItem().getItem() == item, "recipe: " + tier);
        }
        var player = player(test);
        var stack = player.getMainHandItem();
        var tools = WandItem.tools(stack);
        for (int slot = 0; slot < 9; slot++) tools.setStackInSlot(slot, new ItemStack(Items.IRON_PICKAXE));
        require(!tools.isItemValid(0, new ItemStack(Items.DIAMOND_SWORD)), "tool filter");
        WandItem.wear(stack, 125);
        var options = new WandSettings(Operation.REPLACE, ShapeMode.CIRCLE, 7, true, 25);
        options.write(stack);
        var reloaded = ItemStack.of(stack.save(new CompoundTag()));
        require(WandItem.remaining(reloaded) == 0 && !reloaded.isEmpty(), "depleted wand survived save and reload");
        require(WandSettings.read(reloaded).equals(options), "settings persistence");
        for (int slot = 0; slot < 9; slot++) require(WandItem.tools(reloaded).getStackInSlot(slot).is(Items.IRON_PICKAXE), "tool persistence " + slot);
        Experience.change(player, 10);
        Experience.repair(player);
        require(Experience.available(player) == 0 && WandItem.remaining(stack) == 100, "partial XP repair");
        Experience.change(player, 10);
        Experience.repair(player);
        require(Experience.available(player) == 7 && WandItem.remaining(stack) == 125, "round-up XP repair");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void placeTorchOffhandAndUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.PLACE, ShapeMode.AREA);
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(), Blocks.STONE);
        test.setBlock(BASE.east(2), Blocks.STONE);
        player.getInventory().offhand.set(0, new ItemStack(Items.TORCH));
        player.getInventory().setItem(1, new ItemStack(Items.TORCH));
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(8, () -> {
            test.assertBlockPresent(Blocks.TORCH, TARGET);
            test.assertBlockPresent(Blocks.TORCH, TARGET.east());
            test.assertBlockPresent(Blocks.AIR, TARGET.east(2));
            require(Materials.count(player, new ItemStack(Items.TORCH)) == 0, "consumed offhand and inventory");
            require(WandItem.wear(player.getMainHandItem()) == 2, "partial placement wear");
            WandServer.undo(player);
        });
        test.runAtTickTime(16, () -> {
            test.assertBlockPresent(Blocks.AIR, TARGET);
            test.assertBlockPresent(Blocks.AIR, TARGET.east());
            require(Materials.count(player, new ItemStack(Items.TORCH)) == 2, "refund exactly two torches");
            WandServer.undo(player);
        });
        test.runAtTickTime(25, () -> {
            require(Materials.count(player, new ItemStack(Items.TORCH)) == 2, "no repeat undo");
            test.succeed();
        });
    }

    @GameTest(template = "empty")
    public static void replaceBreakLootAndRestrictedUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.REPLACE, ShapeMode.DIRECTION);
        test.setBlock(BASE, Blocks.DIAMOND_ORE);
        ItemStack pick = new ItemStack(Items.IRON_PICKAXE);
        pick.enchant(Enchantments.SILK_TOUCH, 1);
        WandItem.tools(player.getMainHandItem()).setStackInSlot(0, pick);
        player.getInventory().offhand.set(0, new ItemStack(Items.GLASS));
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(8, () -> {
            test.assertBlockPresent(Blocks.GLASS, BASE);
            require(WandItem.wear(player.getMainHandItem()) == 1, "replacement uses one durability");
            require(WandItem.tools(player.getMainHandItem()).getStackInSlot(0).getDamageValue() == 1, "tool wear");
            require(Materials.count(player, new ItemStack(Items.DIAMOND_ORE)) == 1, "Silk Touch loot");
            Materials.take(player, new ItemStack(Items.DIAMOND_ORE), 1);
            WandServer.undo(player);
        });
        test.runAtTickTime(20, () -> {
            test.assertBlockPresent(Blocks.GLASS, BASE);
            require(Materials.count(player, new ItemStack(Items.GLASS)) == 0, "undo refused with missing loot");
            test.succeed();
        });
    }

    @GameTest(template = "empty")
    public static void twoPointCreativeFillAndUndo(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        settings(player, Operation.PLACE, ShapeMode.FILL);
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(2).above(), Blocks.OAK_PLANKS);
        click(test, player, BASE, Direction.UP);
        require(WandItem.Anchor.get(player.getMainHandItem(), player.level) != null, "first point persisted");
        click(test, player, BASE.east(2).above(), Direction.WEST);
        test.runAtTickTime(8, () -> {
            test.assertBlockPresent(Blocks.STONE, BASE);
            test.assertBlockPresent(Blocks.OAK_PLANKS, TARGET);
            test.assertBlockPresent(Blocks.OAK_PLANKS, TARGET.east());
            require(WandItem.wear(player.getMainHandItem()) == 0, "creative wear");
            WandServer.undo(player);
        });
        test.runAtTickTime(20, () -> {
            test.assertBlockPresent(Blocks.AIR, TARGET);
            test.assertBlockPresent(Blocks.OAK_PLANKS, TARGET.east(2));
            require(Materials.count(player, new ItemStack(Items.OAK_PLANKS)) == 0, "creative undo creates no materials");
            test.succeed();
        });
    }

    @GameTest(template = "empty", batch = "mining")
    public static void destroyFallbackToolXpAndUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.DESTROY, ShapeMode.AREA);
        test.setBlock(BASE, Blocks.DIAMOND_ORE);
        test.setBlock(BASE.east(), Blocks.DIAMOND_ORE);
        var tools = WandItem.tools(player.getMainHandItem());
        ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
        worn.setDamageValue(worn.getMaxDamage() - 1);
        tools.setStackInSlot(0, worn);
        tools.setStackInSlot(1, new ItemStack(Items.IRON_PICKAXE));
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(10, () -> {
            test.assertBlockPresent(Blocks.AIR, BASE);
            test.assertBlockPresent(Blocks.AIR, BASE.east());
            var stored = WandItem.tools(player.getMainHandItem());
            require(stored.getStackInSlot(0).isEmpty(), "worn pickaxe broke");
            require(stored.getStackInSlot(1).getDamageValue() == 1, "continued with second pickaxe");
            require(Materials.count(player, new ItemStack(Items.DIAMOND)) == 2, "collected two diamonds");
            require(Experience.available(player) > 0, "collected ore XP");
            WandServer.undo(player);
        });
        test.runAtTickTime(22, () -> {
            test.assertBlockPresent(Blocks.DIAMOND_ORE, BASE);
            test.assertBlockPresent(Blocks.DIAMOND_ORE, BASE.east());
            require(Materials.count(player, new ItemStack(Items.DIAMOND)) == 0, "undo reclaimed the drops");
            require(Experience.available(player) == 0, "undo reclaimed the XP");
            test.succeed();
        });
    }

    @GameTest(template = "empty", batch = "protection")
    public static void deniedPlacementRestoresOriginal(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.REPLACE, ShapeMode.DIRECTION);
        test.setBlock(BASE, Blocks.COBBLESTONE);
        WandItem.tools(player.getMainHandItem()).setStackInSlot(0, new ItemStack(Items.IRON_PICKAXE));
        player.getInventory().offhand.set(0, new ItemStack(Items.GLASS));
        Consumer<BlockEvent.EntityPlaceEvent> protect = event -> {
            if (event.getEntity() == player) event.setCanceled(true);
        };
        MinecraftForge.EVENT_BUS.addListener(protect);
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(20, () -> {
            MinecraftForge.EVENT_BUS.unregister(protect);
            test.assertBlockPresent(Blocks.COBBLESTONE, BASE);
            require(player.getOffhandItem().is(Items.GLASS), "cancelled replacement should not consume glass");
            require(WandItem.wear(player.getMainHandItem()) == 0, "cancelled replacement should not wear wand");
            require(Materials.count(player, new ItemStack(Items.COBBLESTONE)) == 0, "cancelled replacement should not drop loot");
            test.succeed();
        });
    }

    @GameTest(template = "empty", timeoutTicks = 220, batch = "load")
    public static void largeFillRunsAcrossTicks(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("netherite"));
        settings(player, Operation.PLACE, ShapeMode.FILL);
        BlockPos first = new BlockPos(0, 2, 0), last = new BlockPos(7, 5, 7);
        test.setBlock(first, Blocks.STONE);
        test.setBlock(last, Blocks.GLASS);
        for (BlockPos end : new BlockPos[]{first, last}) {
            Vec3 position = Vec3.atBottomCenterOf(test.absolutePos(end.above(2)));
            player.setPos(position.x, position.y, position.z);
            click(test, player, end, Direction.UP);
        }
        require(WandServer.busy(player), "large fill was queued");
        test.runAtTickTime(1, () -> require(WandServer.busy(player), "254 placements may not complete in one tick"));
        test.runAtTickTime(120, () -> {
            require(!WandServer.busy(player), "large fill completed within allotted ticks");
            int glass = 0;
            for (BlockPos pos : BlockPos.betweenClosed(first, last)) {
                if (test.getBlockState(pos).is(Blocks.GLASS)) glass++;
            }
            require(glass == 255, "filled 254 positions and preserved both vertices, got " + glass);
            test.succeed();
        });
    }

    @GameTest(template = "empty")
    public static void geometryAndNineDirections(GameTestHelper test) {
        BlockPos origin = test.absolutePos(BASE);
        for (ShapeMode mode : new ShapeMode[]{ShapeMode.CIRCLE, ShapeMode.SQUARE, ShapeMode.SPHERE, ShapeMode.CUBE}) {
            for (boolean hollow : new boolean[]{false, true}) {
                for (int planes : new int[]{1, 2, 4, 7}) {
                    var settings = new WandSettings(Operation.PLACE, mode, planes, hollow, 1);
                    var hit = new BlockHitResult(Vec3.atCenterOf(origin.east(3)), Direction.UP, origin.east(3), false);
                    int r = Selection.radius(settings, new BlockPos(3, 0, 0));
                    var iterator = Selection.positions(test.getLevel(), settings, origin, hit, Direction.NORTH);
                    Set<BlockPos> positions = new HashSet<>();
                    while (iterator.hasNext()) {
                        BlockPos pos = iterator.next();
                        if (pos != null) require(positions.add(pos.subtract(origin)), "plane intersection repeated " + settings);
                    }
                    for (int x = -r; x <= r; x++) for (int y = -r; y <= r; y++) for (int z = -r; z <= r; z++) {
                        require(positions.contains(new BlockPos(x, y, z)) == Selection.includes(settings, r, x, y, z),
                            "geometry iterator differs from mask " + settings + " " + x + "," + y + "," + z);
                    }
                    require(hollow && r > 0 ? !positions.contains(BlockPos.ZERO) : positions.contains(BlockPos.ZERO), "center inclusion");
                }
            }
        }
        for (Direction face : Direction.values()) {
            Set<BlockPos> starts = new HashSet<>();
            Vec3 n = Vec3.atLowerCornerOf(face.getNormal());
            Vec3 up = Selection.up(face, Direction.NORTH);
            Vec3 right = up.cross(n);
            for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) {
                Vec3 point = Vec3.atCenterOf(origin).add(n.scale(0.5)).add(right.scale(x / 3.0)).add(up.scale(y / 3.0));
                var hit = new BlockHitResult(point, face, origin, false);
                var line = Selection.line(hit, Direction.NORTH, true, 25);
                require(line.size() == 25 && starts.add(line.get(0)), "direction must be unique");
                require(line.get(24).subtract(origin).equals(line.get(0).subtract(origin).multiply(25)), "line continues");
                require(Selection.line(hit, Direction.NORTH, false, 1).get(0).equals(origin), "destruction starts at an existing target");
            }
        }
        test.succeed();
    }
}
