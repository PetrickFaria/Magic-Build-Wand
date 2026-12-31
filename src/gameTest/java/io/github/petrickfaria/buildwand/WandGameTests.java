package io.github.petrickfaria.buildwand;

import com.mojang.authlib.GameProfile;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.item.ToolMaterial;
import net.minecraft.resources.Identifier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.neoforged.neoforge.registries.RegisterEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.fml.common.EventBusSubscriber;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.neoforged.neoforge.event.level.BlockEvent;

@EventBusSubscriber(modid = BuildWand.ID)
public final class WandGameTests {
    private static final BlockPos BASE = new BlockPos(3, 1, 3);
    private static final BlockPos TARGET = BASE.above();

    private static final ResourceKey<Item> FIXTURE_PICKAXE = ResourceKey.create(Registries.ITEM,
        Identifier.fromNamespaceAndPath("wand_test_tools", "fixture_pickaxe"));

    private static final Identifier FIXTURE_MATERIAL_ID = Identifier.fromNamespaceAndPath("wand_test_materials", "limestone");
    private static final ResourceKey<Block> FIXTURE_BLOCK = ResourceKey.create(Registries.BLOCK, FIXTURE_MATERIAL_ID);
    private static final ResourceKey<Item> FIXTURE_MATERIAL = ResourceKey.create(Registries.ITEM, FIXTURE_MATERIAL_ID);

    @SubscribeEvent
    public static void registerTests(RegisterEvent event) {
        event.register(Registries.BLOCK, registry -> registry.register(FIXTURE_BLOCK,
            new Block(BlockBehaviour.Properties.of().setId(FIXTURE_BLOCK).strength(2))));
        event.register(Registries.ITEM, registry -> {
            registry.register(FIXTURE_PICKAXE, new Item(new Item.Properties().setId(FIXTURE_PICKAXE)
                .pickaxe(ToolMaterial.IRON, 1, -2.8f)));
            registry.register(FIXTURE_MATERIAL, new BlockItem(BuiltInRegistries.BLOCK.getValue(FIXTURE_MATERIAL_ID),
                new Item.Properties().setId(FIXTURE_MATERIAL)));
        });
        event.register(Registries.TEST_FUNCTION, registry -> {
            registry.register(BuildWand.id("new_shape_geometry"), WandGameTests::newShapeGeometry);
            registry.register(BuildWand.id("star_large_radius_profiles"), WandGameTests::starLargeRadiusProfiles);
            registry.register(BuildWand.id("star_3d_endpoint_matrix"), WandGameTests::star3DEndpointMatrix);
            registry.register(BuildWand.id("star_perpendicular_preview_and_build"), WandGameTests::starPerpendicularPreviewAndBuild);
            registry.register(BuildWand.id("palette_spatial_distribution"), WandGameTests::paletteSpatialDistribution);
            registry.register(BuildWand.id("refusal_keeps_first_point"), WandGameTests::refusalKeepsFirstPoint);
            registry.register(BuildWand.id("large_star_palette"), WandGameTests::largeStarPalette);
            registry.register(BuildWand.id("palette_preview_survival_and_undo"), WandGameTests::palettePreviewSurvivalAndUndo);
            registry.register(BuildWand.id("palette_creative_replace_and_destroy_filter"), WandGameTests::paletteCreativeReplaceAndDestroyFilter);
            registry.register(BuildWand.id("new_wand_defaults_and_legacy_settings"), WandGameTests::newWandDefaultsAndLegacySettings);
            registry.register(BuildWand.id("giant_shapes_across_unloaded_chunks_and_undo"), WandGameTests::giantShapesAcrossUnloadedChunksAndUndo);
            registry.register(BuildWand.id("automatic_tools_inventory_and_manual_slots"), WandGameTests::automaticToolsInventoryAndManualSlots);
            registry.register(BuildWand.id("legacy_nine_tools_survive_full_inventory"), WandGameTests::legacyNineToolsSurviveFullInventory);
            registry.register(BuildWand.id("mixed_destruction_defers_tool_return"), WandGameTests::mixedDestructionDefersToolReturn);
            registry.register(BuildWand.id("cancelled_destruction_returns_tools"), WandGameTests::cancelledDestructionReturnsTools);
            registry.register(BuildWand.id("registration_recipes_persistence_and_xp"), WandGameTests::registrationRecipesPersistenceAndXp);
            registry.register(BuildWand.id("place_torch_offhand_and_undo"), WandGameTests::placeTorchOffhandAndUndo);
            registry.register(BuildWand.id("replace_break_loot_and_restricted_undo"), WandGameTests::replaceBreakLootAndRestrictedUndo);
            registry.register(BuildWand.id("two_point_creative_fill_and_undo"), WandGameTests::twoPointCreativeFillAndUndo);
            registry.register(BuildWand.id("destroy_fallback_tool_xp_and_undo"), WandGameTests::destroyFallbackToolXpAndUndo);
            registry.register(BuildWand.id("denied_placement_restores_original"), WandGameTests::deniedPlacementRestoresOriginal);
            registry.register(BuildWand.id("event_exception_releases_pending_work"), WandGameTests::eventExceptionReleasesPendingWork);
            registry.register(BuildWand.id("large_fill_runs_across_ticks"), WandGameTests::largeFillRunsAcrossTicks);
            registry.register(BuildWand.id("durability_limit_and_restart"), WandGameTests::durabilityLimitAndRestart);
            registry.register(BuildWand.id("wood_capacity_counts_only_successful_changes_for_all_operations"), WandGameTests::woodCapacityCountsOnlySuccessfulChangesForAllOperations);
            registry.register(BuildWand.id("radius125_sphere_cancel_and_undo"), WandGameTests::radius125SphereCancelAndUndo);
            registry.register(BuildWand.id("active_build_keeps_original_material_settings_and_moved_wand"), WandGameTests::activeBuildKeepsOriginalMaterialSettingsAndMovedWand);
            registry.register(BuildWand.id("fill_skips8500_occupied_and_continues_in_two_passes"), WandGameTests::fillSkips8500OccupiedAndContinuesInTwoPasses);
            registry.register(BuildWand.id("netherite_builds_exactly_one_million_blocks"), WandGameTests::netheriteBuildsExactlyOneMillionBlocks);
            registry.register(BuildWand.id("radius150_hollow_sphere_resumes_and_completes"), WandGameTests::radius150HollowSphereResumesAndCompletes);
            registry.register(BuildWand.id("area_follows_stairs_in_one_plane_for_all_operations"), WandGameTests::areaFollowsStairsInOnePlaneForAllOperations);
            registry.register(BuildWand.id("destroys_only_the_exposed_wall_face_above_the_floor"), WandGameTests::destroysOnlyTheExposedWallFaceAboveTheFloor);
            registry.register(BuildWand.id("destruction_filter_applies_to_every_mode"), WandGameTests::destructionFilterAppliesToEveryMode);
            registry.register(BuildWand.id("survival_filter_snapshot_keeps_tool_wear_and_torch_variants"), WandGameTests::survivalFilterSnapshotKeepsToolWearAndTorchVariants);
            registry.register(BuildWand.id("extension_menu_persists_and_plane_intersections_are_charged_once"), WandGameTests::extensionMenuPersistsAndPlaneIntersectionsAreChargedOnce);
            registry.register(BuildWand.id("geometry_has_both_halves_and_the_preview_reaches_radius150"), WandGameTests::geometryHasBothHalvesAndThePreviewReachesRadius150);
            registry.register(BuildWand.id("clear_pending_selection_without_cancelling_active_work"), WandGameTests::clearPendingSelectionWithoutCancellingActiveWork);
            registry.register(BuildWand.id("selection_survives_menu_edits"), WandGameTests::selectionSurvivesMenuEdits);
            registry.register(BuildWand.id("water_bucket_all_tiers_and_shapes"), WandGameTests::waterBucketAllTiersAndShapes);
            registry.register(BuildWand.id("water_bucket_capacity_and_survival"), WandGameTests::waterBucketCapacityAndSurvival);
            registry.register(BuildWand.id("water_bucket_natural_spread_and_undo"), WandGameTests::waterBucketNaturalSpreadAndUndo);
            registry.register(BuildWand.id("place_through_mobs_but_not_other_blockers"), WandGameTests::placeThroughMobsButNotOtherBlockers);
            registry.register(BuildWand.id("place_through_the_center_of_all_six_faces"), WandGameTests::placeThroughTheCenterOfAllSixFaces);
            registry.register(BuildWand.id("radius75_build_reaches_both_ends_and_preserves_the_clicked_block"), WandGameTests::radius75BuildReachesBothEndsAndPreservesTheClickedBlock);
            registry.register(BuildWand.id("preview_matches_every_operation_and_shape"), WandGameTests::previewMatchesEveryOperationAndShape);
            registry.register(BuildWand.id("preview_tracks_blocked_positions_and_batch_limit"), WandGameTests::previewTracksBlockedPositionsAndBatchLimit);
            registry.register(BuildWand.id("diagonal_endpoint_uses_its_distance_with_the_voxel_margin"), WandGameTests::diagonalEndpointUsesItsDistanceWithTheVoxelMargin);
            registry.register(BuildWand.id("rounded_shapes_have_symmetric_caps_and_the_same_solid_and_hollow_exterior"), WandGameTests::roundedShapesHaveSymmetricCapsAndTheSameSolidAndHollowExterior);
            registry.register(BuildWand.id("geometry_and_nine_directions"), WandGameTests::geometryAndNineDirections);
        });
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GameTestAssertException(Component.literal(message), 0);
    }

    private static ItemStack wand(String tier) {
        return new ItemStack(BuildWand.WANDS.get(tier).get());
    }

    private static ItemStack reload(GameTestHelper test, ItemStack stack) {
        var ops = RegistryOps.create(NbtOps.INSTANCE, test.getLevel().registryAccess());
        return ItemStack.CODEC.parse(ops, ItemStack.CODEC.encodeStart(ops, stack).getOrThrow()).getOrThrow();
    }

    private static WandTools tools(GameTestHelper test, ItemStack stack) {
        return new WandTools(stack, test.getLevel().registryAccess());
    }

    private static final class TestPlayer extends ServerPlayer {
        String lastMessage = "";

        TestPlayer(ServerLevel level) {
            super(level.getServer(), level, new GameProfile(UUID.randomUUID(), "WandGameTest"), ClientInformation.createDefault());
            var connection = new net.minecraft.network.Connection(PacketFlow.SERVERBOUND);
            new EmbeddedChannel(connection);
            this.connection = new ServerGamePacketListenerImpl(level.getServer(), connection, this,
                CommonListenerCookie.createInitial(getGameProfile(), false));
        }

        @Override public void displayClientMessage(Component text, boolean overlay) {
            if (overlay && text.getContents() instanceof TranslatableContents contents) lastMessage = contents.getKey();
        }
    }

    private static TestPlayer player(GameTestHelper test) {
        var player = new TestPlayer(test.getLevel());
        BlockPos pos = test.absolutePos(BASE.offset(-2, 1, -1));
        player.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        player.setGameMode(GameType.SURVIVAL);
        player.getInventory().setItem(0, wand("wooden"));
        return player;
    }

    private static void click(GameTestHelper test, ServerPlayer player, BlockPos relative, Direction face) {
        clickAbsolute(player, test.absolutePos(relative), face);
    }

    private static void clickAbsolute(ServerPlayer player, BlockPos pos, Direction face) {
        Vec3 hit = Vec3.atCenterOf(pos).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
        WandServer.activate(player, new BlockHitResult(hit, face, pos, false));
    }

    private static void select(ServerPlayer player, BlockPos first, BlockPos last) {
        for (BlockPos vertex : new BlockPos[]{first, last}) {
            player.setPos(vertex.getX() + 0.5, vertex.getY() + 1.1, vertex.getZ() + 0.5);
            clickAbsolute(player, vertex, Direction.UP);
        }
    }

    private static List<ChunkPos> loadTestChunks(ServerLevel level, BlockPos min, BlockPos max) {
        List<ChunkPos> added = new ArrayList<>();
        for (int z = min.getZ() >> 4; z <= max.getZ() >> 4; z++) {
            for (int x = min.getX() >> 4; x <= max.getX() >> 4; x++) {
                if (level.setChunkForced(x, z, true)) added.add(new ChunkPos(x, z));
                level.getChunk(x, z);
            }
        }
        return added;
    }

    private static void unloadTestChunks(ServerLevel level, List<ChunkPos> added) {
        for (ChunkPos chunk : added) level.setChunkForced(chunk.x, chunk.z, false);
    }

    private static int countBlocks(ServerLevel level, BlockPos min, BlockPos max, Block block) {
        int count = 0;
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            if (level.getBlockState(pos).is(block)) count++;
        }
        return count;
    }

    private static void settings(ServerPlayer player, Operation operation, ShapeMode mode) {
        new WandSettings(operation, mode, 1, false, 1, Extension.FULL).write(player.getMainHandItem());
    }

    public static void newShapeGeometry(GameTestHelper test) {
        var level = test.getLevel();
        var origin = new BlockPos(6980, 130, 3100);
        var hit = new BlockHitResult(Vec3.atCenterOf(origin.east(5)), Direction.UP, origin.east(5), false);
        var up = new WandSettings(Operation.PLACE, ShapeMode.PYRAMID, 1, false, 1, Extension.UPPER);
        var down = new WandSettings(Operation.PLACE, ShapeMode.PYRAMID, 1, true, 1, Extension.LOWER);
        var solid = geometry(level, origin, hit, up);
        var hollow = geometry(level, origin, hit, down);
        require(solid.size() == 286, "11, 9, 7, 5, 3 and 1 square layers");
        require(solid.contains(BlockPos.ZERO.above(5)) && solid.stream().noneMatch(pos -> pos.getY() < 0), "upright pyramid");
        require(hollow.contains(BlockPos.ZERO.below(5)) && !hollow.contains(BlockPos.ZERO.below(1)), "inverted hollow pyramid");
        require(connected(hollow), "pyramid exterior connected");
        for (int tips : new int[]{4, 5, 6, 8}) {
            for (int plane : new int[]{1, 2, 4}) {
                var edge = plane == 4 ? origin.south(14) : origin.east(14);
                var aim = new BlockHitResult(Vec3.atCenterOf(edge), Direction.UP, edge, false);
                var planar = new WandSettings(Operation.PLACE, ShapeMode.STAR_2D, plane, false, 1, Extension.FULL, tips);
                var volume = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, false, 1, Extension.FULL, tips);
                var shell = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, true, 1, Extension.FULL, tips);
                var outline = new WandSettings(Operation.PLACE, ShapeMode.STAR_2D, plane, true, 1, Extension.FULL, tips);
                var section = geometry(level, origin, aim, planar);
                var border = geometry(level, origin, aim, outline);
                var voxels = geometry(level, origin, aim, volume);
                var surface = geometry(level, origin, aim, shell);
                require(connected(border) && !border.contains(BlockPos.ZERO), "closed planar outline " + tips + "/" + plane);
                require(connected(surface) && !surface.contains(BlockPos.ZERO) && voxels.containsAll(surface),
                    "connected volumetric shell " + tips + "/" + plane);
                var axis = plane == 2 ? Direction.SOUTH : plane == 4 ? Direction.EAST : Direction.UP;
                var depth = new int[2 * StarShape.halfDepth(14) + 1];
                for (var pos : voxels) {
                    int offset = axis.getAxis().choose(pos.getX(), pos.getY(), pos.getZ());
                    require(voxels.contains(pos.relative(axis, -2 * offset)), "front and back symmetry");
                    if (offset == 0) require(section.contains(pos), "central section matches the planar star");
                    depth[offset + depth.length / 2]++;
                }
                require(depth[depth.length / 2] == section.size() && depth[0] == 1 && depth[1] > depth[0],
                    "center identical and progressive taper");
                var upper = geometry(level, origin, aim,
                    new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, false, 1, Extension.UPPER, tips));
                var lower = geometry(level, origin, aim,
                    new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, false, 1, Extension.LOWER, tips));
                require(upper.stream().noneMatch(pos -> pos.getY() < 0)
                    && lower.stream().noneMatch(pos -> pos.getY() > 0)
                    && upper.containsAll(voxels.stream().filter(pos -> pos.getY() >= 0).toList())
                    && lower.containsAll(voxels.stream().filter(pos -> pos.getY() <= 0).toList()),
                    "star halves use the world vertical axis");
            }
        }
        var giant = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, 1, true, 1, Extension.FULL, 8);
        var giantEdge = origin.east(140);
        var footprint = Selection.footprint(level, giant, origin, giantEdge);
        require(footprint.width() == 281 && footprint.height() == 113, "giant dimensions and proportional depth");
        test.succeed();
    }

    public static void starLargeRadiusProfiles(GameTestHelper test) {
        BlockPos origin = new BlockPos(6900, 120, 3500);
        var level = test.getLevel();
        for (int radius : new int[]{25, 75, 125, 150, 180, 400}) {
            for (int tips : new int[]{4, 5, 6, 8}) {
                var star = new StarShape(tips, radius, true);
                int depth = StarShape.halfDepth(radius);
                require(star.extent(0, radius, radius, depth) == 0
                    && star.extent(0, radius + 1, radius, depth) < 0, "exact outer tip at " + radius);
                require(star.extent(0, 0, radius, depth) == depth, "depth scales at " + radius);
                verifyStarOutline(star, radius);
                for (int plane : new int[]{1, 2, 4}) {
                    BlockPos edge = plane == 4 ? origin.south(radius) : origin.east(radius);
                    var aim = new BlockHitResult(Vec3.atCenterOf(edge), Direction.UP, edge, false);
                    for (boolean hollow : new boolean[]{false, true}) {
                        var planar = new WandSettings(Operation.PLACE, ShapeMode.STAR_2D, plane, hollow, 1, Extension.FULL, tips);
                        var volume = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, hollow, 1, Extension.FULL, tips);
                        require(Selection.radius(volume, edge.subtract(origin)) == radius, "radius is not capped");
                        var footprint = Selection.footprint(level, volume, origin, edge);
                        if (radius > 180) continue;
                        for (int u = -radius; u <= radius; u += 3) {
                            for (int v = -radius; v <= radius; v += 5) {
                                int outer = star.extent(u, v, radius, depth);
                                if (outer < 0) continue;
                                var top = starOffset(plane, u, v, outer);
                                var reflected = starOffset(plane, u, v, -outer);
                                require(footprint.includesOffset(top.getX(), top.getY(), top.getZ())
                                    && footprint.includesOffset(reflected.getX(), reflected.getY(), reflected.getZ()),
                                    "both tapered faces contain their boundary voxel");
                            }
                        }
                        if (radius != 25) continue;
                        var center = geometry(level, origin, aim, planar);
                        var sculpture = geometry(level, origin, aim, volume);
                        require(connected(center) && connected(sculpture), "face-connected star for each plane and fill");
                        for (var pos : sculpture) require(footprint.includesOffset(pos.getX(), pos.getY(), pos.getZ()),
                            "column iterator includes only geometry voxels");
                    }
                }
            }
        }
        test.succeed();
    }

    public static void star3DEndpointMatrix(GameTestHelper test) {
        var origin = test.absolutePos(BASE.above(18));
        var level = test.getLevel();
        for (int plane : new int[]{1, 2, 4}) {
            Direction inPlane = plane == 4 ? Direction.SOUTH : Direction.EAST;
            for (int tips : new int[]{4, 5, 6, 8}) {
                for (boolean hollow : new boolean[]{false, true}) {
                    for (Extension extension : Extension.values()) {
                        var settings = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, hollow, 1, extension, tips);
                        var radiusThree = geometry(level, origin, starHit(origin.relative(inPlane, 3)), settings);
                        var radiusFive = geometry(level, origin, starHit(origin.relative(inPlane, 5)), settings);
                        require(!radiusThree.isEmpty() && radiusFive.size() > radiusThree.size(), "star grows with the radius");
                        for (int x = -1; x <= 1; x++) {
                            for (int y = -1; y <= 1; y++) {
                                for (int z = -1; z <= 1; z++) {
                                    int axes = Math.abs(x) + Math.abs(y) + Math.abs(z);
                                    if (axes == 0) continue;
                                    BlockPos delta = switch (axes) {
                                        case 1 -> new BlockPos(5 * x, 5 * y, 5 * z);
                                        case 2 -> new BlockPos(3 * x, (x == 0 ? 3 : 4) * y, 4 * z);
                                        default -> new BlockPos(x, 2 * y, 2 * z);
                                    };
                                    int radius = axes == 3 ? 3 : 5;
                                    var hit = starHit(origin.offset(delta));
                                    String combination = settings + ", second point " + delta;
                                    require(Selection.squaredRadius(settings, delta) == (long) radius * radius,
                                        "all three axes contribute to the radius: " + combination);
                                    require(Selection.footprint(level, settings, origin, hit.getBlockPos()).radius() == radius,
                                        "preview and construction use the same radius: " + combination);
                                    require(geometry(level, origin, hit, settings).equals(radius == 3 ? radiusThree : radiusFive),
                                        "equal distances preserve the same geometry: " + combination);
                                }
                            }
                        }
                    }
                }
            }
        }
        test.succeed();
    }

    private static BlockHitResult starHit(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
    }

    public static void starPerpendicularPreviewAndBuild(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        ItemStack wand = wand("netherite");
        player.setItemInHand(InteractionHand.MAIN_HAND, wand);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        BlockPos origin = new BlockPos(7336, 164, 3832);
        var level = test.getLevel();
        var chunks = loadTestChunks(level, origin.offset(-4, 0, -4), origin.offset(4, 0, 4));
        level.setBlockAndUpdate(origin, Blocks.STONE.defaultBlockState());
        var sequence = test.startSequence();
        for (int plane : new int[]{1, 2, 4}) {
            Direction perpendicular = switch (plane) {
                case 1 -> Direction.UP;
                case 2 -> Direction.NORTH;
                default -> Direction.EAST;
            };
            BlockPos end = origin.relative(perpendicular, 4);
            var expected = new HashSet<BlockPos>();
            sequence.thenExecute(() -> {
                level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());
                var flat = new WandSettings(Operation.PLACE, ShapeMode.STAR_2D, plane, true, 1, Extension.FULL, 5);
                flat.write(wand);
                var planarPreview = preview(player, flat, origin, starHit(end), change -> {});
                require("preview_star_2d_distance".equals(planarPreview.refusal()),
                    "a perpendicular 2D endpoint explains the planar selection rule");
                require(Selection.radius(flat, perpendicular.getAxis().isVertical()
                    ? new BlockPos(3, 4, 0) : new BlockPos(0, 3, 0)) == 3, "2D radius only uses planar displacement");
                select(player, origin, end);
                require(!WandServer.busy(player) && "buildwand.preview_star_2d_distance".equals(player.lastMessage),
                    "server and preview agree on the invalid 2D endpoint in plane " + plane + ": " + player.lastMessage);
                require(origin.equals(WandItem.Anchor.get(wand, level).pos()), "the first point survives 2D refusal");

                var volume = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, plane, plane != 2, 1,
                    plane == 2 ? Extension.UPPER : Extension.FULL, plane == 4 ? 8 : 5);
                volume.write(wand);
                var scan = preview(player, volume, origin, starHit(end), change -> {
                    if (change.scheduled()) expected.add(change.pos());
                });
                require(scan.refusal() == null && !scan.incomplete() && !expected.isEmpty(),
                    "the same endpoint previews a valid star in each plane");
                clickAbsolute(player, end, Direction.UP);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "the perpendicular star finished"))
                .thenExecute(() -> {
                    var placed = new HashSet<BlockPos>();
                    for (BlockPos pos : BlockPos.betweenClosed(origin.offset(-4, -4, -4), origin.offset(4, 4, 4))) {
                        if (level.getBlockState(pos).is(Blocks.GLASS)) placed.add(pos.immutable());
                    }
                    require(placed.equals(expected), "the server changed exactly the previewed positions");
                    require(WandItem.Anchor.get(wand, level) == null, "successful construction closes the selection");
                    WandServer.undo(player);
                }).thenWaitUntil(() -> require(!WandServer.busy(player), "undo finished"))
                .thenExecute(() -> {
                    for (BlockPos pos : expected) require(level.getBlockState(pos).isAir(), "undo restored " + pos);
                    require(level.getBlockState(origin).is(Blocks.STONE) && level.getBlockState(end).is(Blocks.STONE),
                        "undo preserves both original marker blocks");
                    level.setBlockAndUpdate(end, Blocks.AIR.defaultBlockState());
                });
        }
        sequence.thenExecute(() -> unloadTestChunks(level, chunks)).thenSucceed();
    }

    private static BlockPos starOffset(int plane, int u, int v, int w) {
        return switch (plane) {
            case 2 -> new BlockPos(u, v, w);
            case 4 -> new BlockPos(w, v, u);
            default -> new BlockPos(u, w, -v);
        };
    }

    private static void verifyStarOutline(StarShape star, int radius) {
        int width = radius * 2 + 1;
        var outline = new java.util.BitSet(width * width);
        for (int v = -radius; v <= radius; v++) {
            for (int u = -radius; u <= radius; u++) {
                if (star.includes(u, v, 0, radius, 0, true)) outline.set((v + radius) * width + u + radius);
            }
        }
        var pending = new it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue();
        pending.enqueue(outline.nextSetBit(0));
        outline.clear(outline.nextSetBit(0));
        while (!pending.isEmpty()) {
            int pos = pending.dequeueInt();
            int x = pos % width;
            if (pos >= width) visitOutline(outline, pending, pos - width);
            if (pos + width < width * width) visitOutline(outline, pending, pos + width);
            if (x > 0) visitOutline(outline, pending, pos - 1);
            if (x + 1 < width) visitOutline(outline, pending, pos + 1);
        }
        require(outline.isEmpty(), "connected outline at radius " + radius);
    }

    private static void visitOutline(java.util.BitSet outline, it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue pending, int pos) {
        if (outline.get(pos)) {
            outline.clear(pos);
            pending.enqueue(pos);
        }
    }

    public static void paletteSpatialDistribution(GameTestHelper test) {
        var palette = new MaterialPalette(true, List.of(
            new MaterialPalette.Entry(new ItemStack(Items.GLASS), 50),
            new MaterialPalette.Entry(new ItemStack(Items.STONE), 30),
            new MaterialPalette.Entry(new ItemStack(Items.BRICKS), 20)));
        var origin = new BlockPos(-2080, 160, 2120);
        var target = origin.offset(127, 1, 127);
        var hit = new BlockHitResult(Vec3.atCenterOf(target), Direction.UP, target, false);
        var settings = new WandSettings(Operation.PLACE, ShapeMode.FILL, 1, false, 1, Extension.FULL);
        var first = palette.assignment(origin, hit, settings, Direction.NORTH);
        var replay = palette.assignment(origin, hit, settings, Direction.EAST);
        var locations = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (BlockPos pos : BlockPos.betweenClosed(origin, target)) {
            locations.add(pos.asLong());
            first.add(pos.asLong());
            replay.add(pos.asLong());
        }
        first.seal(palette.quotas(locations.size()));
        replay.seal(palette.quotas(locations.size()));
        var entries = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        int[] used = new int[3];
        for (long pos : locations) {
            int material = first.next(pos);
            require(material == replay.next(pos), "identical preview and batch ranking regardless of view");
            entries.put(pos, material);
            used[material]++;
        }
        require(java.util.Arrays.equals(used, palette.quotas(locations.size())), "exact independent layout quotas");
        for (var offset : List.of(new BlockPos(1, 0, 0), new BlockPos(0, 0, 1), new BlockPos(1, 0, 1), new BlockPos(0, 1, 0))) {
            int same = 0, adjacent = 0;
            for (long pos : locations) {
                long neighbor = BlockPos.of(pos).offset(offset).asLong();
                if (!entries.containsKey(neighbor)) continue;
                adjacent++;
                if (entries.get(pos) == entries.get(neighbor)) same++;
            }
            require(Math.abs((double) same / adjacent - 0.38) < 0.025, "no axis, diagonal or depth correlation " + offset);
        }
        test.succeed();
    }

    public static void refusalKeepsFirstPoint(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        settings(player, Operation.PLACE, ShapeMode.FILL);
        var wand = player.getMainHandItem();
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(), Blocks.STONE);
        test.setBlock(BASE.east(2), Blocks.STONE);
        BlockPos first = test.absolutePos(BASE), end = test.absolutePos(BASE.east(2));
        var hit = new BlockHitResult(Vec3.atCenterOf(end).add(0, 0.5, 0), Direction.UP, end, false);
        player.setPos(end.getX() + 0.5, end.getY() + 1.1, end.getZ() + 0.5);
        var scan = preview(player, WandSettings.read(wand), first, hit, change -> {});
        require("preview_no_space".equals(scan.refusal()), "reports an occupied selection before confirmation");
        select(player, first, end);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "occupied plan was refused"))
            .thenExecute(() -> {
                require("buildwand.already_full".equals(player.lastMessage), "refusal reports the reason");
                require(first.equals(WandItem.Anchor.get(wand, player.level()).pos()), "refusal retains first point");
                test.setBlock(BASE.east(), Blocks.AIR);
                clickAbsolute(player, end, Direction.UP);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "adjusted selection finished"))
            .thenExecute(() -> {
                test.assertBlockPresent(Blocks.GLASS, BASE.east());
                require(WandItem.Anchor.get(wand, player.level()) == null, "successful confirmation clears the point");
            }).thenSucceed();
    }

    private static boolean connected(Set<BlockPos> positions) {
        var left = new HashSet<>(positions);
        var pending = new java.util.ArrayDeque<BlockPos>();
        var first = positions.iterator().next();
        left.remove(first);
        pending.add(first);
        while (!pending.isEmpty()) {
            BlockPos next = pending.remove();
            for (Direction side : Direction.values()) {
                BlockPos adjacent = next.relative(side);
                if (left.remove(adjacent)) pending.add(adjacent);
            }
        }
        return left.isEmpty();
    }

    public static void largeStarPalette(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        var wand = wand("netherite");
        player.getInventory().setItem(0, wand);
        var settings = new WandSettings(Operation.PLACE, ShapeMode.STAR_3D, 1, false, 1, Extension.FULL, 8);
        settings.write(wand);
        BlockPos center = new BlockPos(9060, 230, 4120);
        int radius = 45;
        BlockPos edge = center.east(radius);
        var chunks = loadTestChunks(level, center.offset(-radius, 0, -radius), center.offset(radius, 0, radius));
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(edge, Blocks.STONE.defaultBlockState());
        var palette = new MaterialPalette(true, List.of(new MaterialPalette.Entry(new ItemStack(Items.GLASS), 55),
            new MaterialPalette.Entry(new ItemStack(Items.ORANGE_STAINED_GLASS), 45)));
        palette.write(wand, level.registryAccess());
        var hit = new BlockHitResult(Vec3.atCenterOf(edge).add(0, 0.5, 0), Direction.UP, edge, false);
        player.setPos(edge.getX() + 0.5, edge.getY() + 1.1, edge.getZ() + 0.5);
        var predicted = new HashMap<BlockPos, BlockState>();
        var plan = preview(player, settings, center, hit, change -> {
            if (change.scheduled()) predicted.put(change.pos(), change.after());
        });
        require(predicted.size() > 30_000 && java.util.Arrays.equals(plan.needed, palette.quotas(predicted.size())),
            "large star preview with exact shares");
        select(player, center, edge);
        player.setPos(edge.getX() + 0.5, 300, edge.getZ() + 0.5);
        var progress = WandServer.progress(player);
        require(progress != null && progress.processed() < predicted.size(), "large star is scheduled in batches");
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "large star finished"))
            .thenExecute(() -> {
                predicted.forEach((pos, state) -> require(level.getBlockState(pos) == state,
                    "large star follows preview at " + pos));
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "large star undo finished"))
            .thenExecute(() -> {
                for (var pos : predicted.keySet()) require(level.getBlockState(pos).isAir(), "undo restored large star air");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void palettePreviewSurvivalAndUndo(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        var wand = player.getMainHandItem();
        settings(player, Operation.PLACE, ShapeMode.FILL);
        var first = new BlockPos(2020, 200, -4040);
        var end = first.east(9);
        var chunks = loadTestChunks(level, first, end);
        level.setBlockAndUpdate(first, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());
        var glass = new ItemStack(Items.GLASS);
        var limestone = new ItemStack(BuiltInRegistries.ITEM.getValue(FIXTURE_MATERIAL_ID));
        var palette = new MaterialPalette(true, List.of(new MaterialPalette.Entry(glass, 50), new MaterialPalette.Entry(limestone, 50)));
        palette.write(wand, level.registryAccess());
        var saved = reload(test, wand);
        require(MaterialPalette.read(saved, level.registryAccess()).valid(level), "saved and loaded palette");
        require(!MaterialPalette.read(wand("diamond"), level.registryAccess()).enabled(), "palette only affects its own wand");
        require(java.util.Arrays.equals(palette.quotas(7), new int[]{4, 3}), "largest remainders keep the total");
        player.getInventory().setItem(9, new ItemStack(Items.GLASS, 4));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 1));
        player.getInventory().setItem(10, limestone.copyWithCount(2));
        var predicted = new HashMap<BlockPos, BlockState>();
        var hit = new BlockHitResult(Vec3.atCenterOf(end).add(0, 0.5, 0), Direction.UP, end, false);
        player.setPos(first.getX() + 0.5, first.getY() + 1.1, first.getZ() + 0.5);
        clickAbsolute(player, first, Direction.UP);
        var anchor = WandItem.Anchor.get(wand, level);
        var menu = new WandMenu(5, player.getInventory(), 0, true);
        player.containerMenu = menu;
        var refs = new int[9];
        java.util.Arrays.fill(refs, -1);
        refs[0] = 0;
        refs[1] = MaterialPalette.SIZE + 10;
        var weights = new int[9];
        weights[0] = weights[1] = 50;
        require(!menu.savePalette(player, true, refs, new int[9]), "incomplete totals cannot activate the palette");
        require(menu.savePalette(player, true, refs, weights), "valid palette saved");
        require(anchor.equals(WandItem.Anchor.get(wand, level)) && player.getInventory().getItem(10).getCount() == 2,
            "palette edits preserve the anchor and source stacks");
        player.doCloseContainer();

        player.setPos(end.getX() + 0.5, end.getY() + 1.1, end.getZ() + 0.5);
        var plan = preview(player, WandSettings.read(wand), first, hit, change -> {
            if (change.scheduled()) predicted.put(change.pos(), change.after());
        });
        require(java.util.Arrays.equals(plan.needed, new int[]{4, 4})
            && java.util.Arrays.equals(plan.missing, new int[]{0, 2}) && predicted.size() == 6,
            "preview counts each resource and leaves unavailable assignments empty");
        clickAbsolute(player, end, Direction.UP);
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "palette build finished"))
            .thenExecute(() -> {
                for (int i = 1; i < 9; i++) {
                    BlockPos pos = first.east(i);
                    require(level.getBlockState(pos) == predicted.getOrDefault(pos, Blocks.AIR.defaultBlockState()),
                        "world follows preview at " + pos);
                }
                require(Materials.available(player, glass) == 1 && Materials.available(player, limestone) == 0
                    && WandItem.wear(wand) == 6, "spent exactly the placed blocks and durability");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "palette undo finished"))
            .thenExecute(() -> {
                for (int i = 1; i < 9; i++) require(level.getBlockState(first.east(i)).isAir(), "undo restored air");
                require(Materials.available(player, glass) == 5 && Materials.available(player, limestone) == 2,
                    "undo returned the actual two materials");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void paletteCreativeReplaceAndDestroyFilter(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        var wand = player.getMainHandItem();
        var first = new BlockPos(7980, 129, 3110);
        var end = first.east(9);
        var chunks = loadTestChunks(level, first, end);
        for (var pos : BlockPos.betweenClosed(first, end)) level.setBlockAndUpdate(pos, Blocks.DIRT.defaultBlockState());
        var palette = new MaterialPalette(true, List.of(new MaterialPalette.Entry(new ItemStack(Items.GLASS), 70),
            new MaterialPalette.Entry(new ItemStack(Items.GOLD_BLOCK), 20),
            new MaterialPalette.Entry(new ItemStack(Items.STONE), 10)));
        palette.write(wand, level.registryAccess());
        settings(player, Operation.REPLACE, ShapeMode.FILL);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.BRICKS));
        select(player, first, end);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "creative palette replacement finished"))
            .thenExecute(() -> {
                require(countBlocks(level, first, end, Blocks.GLASS) == 7
                    && countBlocks(level, first, end, Blocks.GOLD_BLOCK) == 2
                    && countBlocks(level, first, end, Blocks.STONE) == 1, "creative replacement honors exact quotas without inventory");
                require(player.getOffhandItem().is(Items.BRICKS), "palette takes priority");
                settings(player, Operation.DESTROY, ShapeMode.FILL);
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
                select(player, first, end);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "filtered destruction finished"))
            .thenExecute(() -> {
                require(countBlocks(level, first, end, Blocks.AIR) == 7
                    && countBlocks(level, first, end, Blocks.GOLD_BLOCK) == 2
                    && countBlocks(level, first, end, Blocks.STONE) == 1, "enabled palette leaves destruction filter unchanged");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void newWandDefaultsAndLegacySettings(GameTestHelper test) {
        var player = player(test);
        for (String tier : BuildWand.WANDS.keySet()) {
            ItemStack stack = wand(tier);
            player.getInventory().setItem(0, stack);
            var menu = new WandMenu(1, player.getInventory(), 0, true);
            var first = WandSettings.read(stack);
            require(first.operation() == Operation.PLACE && first.mode() == ShapeMode.FILL, tier + " defaults");
            require(menu.clickMenuButton(player, ShapeMode.SPHERE.ordinal() + 3), "select sphere");
            require(WandSettings.read(stack).hollow() && WandSettings.read(stack).extension() == Extension.FULL,
                "first sphere defaults");
            require(menu.clickMenuButton(player, WandMenu.SOLID), "manual solid sphere");
            require(menu.clickMenuButton(player, WandMenu.UPPER), "manual upper sphere");
            require(menu.clickMenuButton(player, ShapeMode.CUBE.ordinal() + 3), "select cube");
            require(WandSettings.read(stack).hollow() && WandSettings.read(stack).extension() == Extension.FULL,
                "first cube defaults are independent of manually changed sphere");
            require(menu.clickMenuButton(player, WandMenu.LOWER), "manual lower cube");
            require(menu.clickMenuButton(player, ShapeMode.SPHERE.ordinal() + 3), "return to sphere");
            var saved = reload(test, stack);
            require(!WandSettings.read(saved).hollow() && WandSettings.read(saved).extension() == Extension.UPPER,
                "sphere changes survived switches and serialization");
            var cube = WandSettings.forMode(saved, ShapeMode.CUBE);
            require(cube.hollow() && cube.extension() == Extension.LOWER, "cube options stayed saved");
        }

        var legacy = wand("diamond");
        WandItem.updateData(legacy, tag -> {
            tag.putInt("Mode", ShapeMode.CUBE.ordinal());
            tag.putInt("Operation", Operation.DESTROY.ordinal());
            tag.putBoolean("Hollow", false);
            tag.putInt("Extension", Extension.LOWER.ordinal());
        });
        var stored = WandSettings.read(reload(test, legacy));
        require(stored.mode() == ShapeMode.CUBE && stored.operation() == Operation.DESTROY
            && !stored.hollow() && stored.extension() == Extension.LOWER, "legacy options were preserved");
        test.succeed();
    }

    public static void registrationRecipesPersistenceAndXp(GameTestHelper test) {
        require(net.neoforged.fml.ModList.get().getModContainerById("buildwand").orElseThrow()
            .getModInfo().getDisplayName().equals("MagicBuildWand"), "public name with the original internal mod ID");
        int[] capacities = {250, 500, 1_000, 5_000, 10_000, 25_000, 1_000_000};
        int[] legacyDurabilities = {125, 250, 500, 1_250, 2_500, 5_000, 5_000_000};
        int index = 0;
        for (String tier : BuildWand.WANDS.keySet()) {
            ItemStack stack = wand(tier);
            WandItem item = (WandItem) stack.getItem();
            require(item.capacity == capacities[index] && item.durability == capacities[index] * 5, tier);
            require(WandItem.remaining(stack) == item.durability, "new wand has full durability: " + tier);
            int oldMax = legacyDurabilities[index++];
            WandItem.updateData(stack, tag -> tag.putInt("Wear", oldMax * 2 / 5));
            var legacy = reload(test, stack);
            int expectedWear = item.durability * 2 / 5;
            require(WandItem.wear(legacy) == expectedWear, "legacy wear keeps its proportion: " + tier);
            require(!WandItem.data(legacy).contains("WearMax"), "reading legacy NBT leaves it intact");
            WandItem.wear(legacy, expectedWear + 1);
            var migrated = reload(test, legacy);
            require(WandItem.wear(migrated) == expectedWear + 1, "current wear survives a reload exactly: " + tier);
            var recipeKey = ResourceKey.create(Registries.RECIPE, BuildWand.id(tier + "_build_wand"));
            var recipe = test.getLevel().recipeAccess().byKey(recipeKey).orElseThrow().value();
            require(recipe instanceof ShapedRecipe shaped && recipe.getType() == RecipeType.CRAFTING
                && shaped.assemble(CraftingInput.EMPTY, test.getLevel().registryAccess()).getItem() == item, "recipe: " + tier);
        }
        var player = player(test);
        var stack = player.getMainHandItem();
        var tools = tools(test, stack);
        var stored = List.of(Items.IRON_PICKAXE, Items.IRON_SHOVEL, Items.IRON_AXE);
        for (int slot = 0; slot < stored.size(); slot++) tools.setItem(slot, new ItemStack(stored.get(slot)));
        require(!tools.canPlaceItem(0, new ItemStack(Items.DIAMOND_SWORD)), "tool filter");
        WandItem.updateData(stack, tag -> tag.putInt("Wear", 125));
        var options = new WandSettings(Operation.REPLACE, ShapeMode.CIRCLE, 7, true, 25, Extension.FULL);
        options.write(stack);
        WandItem.updateData(stack, tag -> tag.remove("Extension"));
        var reloaded = reload(test, stack);
        require(WandItem.remaining(reloaded) == 0 && !reloaded.isEmpty(), "depleted wand survived save and reload");
        require(WandSettings.read(reloaded).equals(options), "settings persistence");
        for (int slot = 0; slot < stored.size(); slot++) {
            require(tools(test, reloaded).getItem(slot).is(stored.get(slot)), "tool persistence " + slot);
        }
        Experience.change(player, 10);
        Experience.repair(player);
        require(Experience.available(player) == 0 && WandItem.remaining(stack) == 100, "partial XP repair");
        Experience.change(player, 120);
        Experience.repair(player);
        require(Experience.available(player) == 5 && WandItem.remaining(stack) == 1_250, "10 durability per XP");
        test.succeed();
    }

    public static void placeTorchOffhandAndUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.PLACE, ShapeMode.AREA);
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(), Blocks.STONE);
        test.setBlock(BASE.east(2), Blocks.STONE);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.TORCH));
        player.getInventory().setItem(35, new ItemStack(Items.TORCH));
        WandMenu menu = new WandMenu(1, player.getInventory(), 0, true);
        require(menu.slots.size() == 12, "three specialized slots and nine hotbar slots");
        require(menu.slots.stream().noneMatch(slot -> slot.container == player.getInventory()
            && slot.getContainerSlot() >= 9), "backpack slots are absent from the menu");
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(8, () -> {
            test.assertBlockPresent(Blocks.TORCH, TARGET);
            test.assertBlockPresent(Blocks.TORCH, TARGET.east());
            test.assertBlockPresent(Blocks.AIR, TARGET.east(2));
            require(Materials.count(player, new ItemStack(Items.TORCH)) == 0, "consumed offhand and inventory");
            require(WandItem.wear(player.getMainHandItem()) == 2, "partial placement wear");
            require(player.lastMessage.equals("buildwand.stop_materials") && !WandServer.busy(player),
                "materials stop releases the job and reports the cause");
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

    public static void replaceBreakLootAndRestrictedUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.REPLACE, ShapeMode.DIRECTION);
        test.setBlock(BASE, Blocks.DIAMOND_ORE);
        ItemStack pick = new ItemStack(Items.IRON_PICKAXE);
        pick.enchant(test.getLevel().registryAccess().getOrThrow(Enchantments.SILK_TOUCH), 1);
        tools(test, player.getMainHandItem()).setItem(0, pick);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(8, () -> {
            test.assertBlockPresent(Blocks.GLASS, BASE);
            require(WandItem.wear(player.getMainHandItem()) == 1, "replacement uses one durability");
            require(tools(test, player.getMainHandItem()).getItem(0).getDamageValue() == 1, "tool wear");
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

    public static void twoPointCreativeFillAndUndo(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        settings(player, Operation.PLACE, ShapeMode.FILL);
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(2).above(), Blocks.OAK_PLANKS);
        click(test, player, BASE, Direction.UP);
        require(WandItem.Anchor.get(player.getMainHandItem(), player.level()) != null, "first point persisted");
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

    public static void automaticToolsInventoryAndManualSlots(GameTestHelper test) {
        var player = player(test);
        var inventory = player.getInventory();
        var menu = new WandMenu(1, inventory, 0, true);
        player.containerMenu = menu;
        require(menu.clickMenuButton(player, Operation.DESTROY.ordinal()), "empty inventory can select destroy");
        require(menu.tools().isEmpty(), "empty inventory leaves all tool slots empty");
        menu.clickMenuButton(player, Operation.PLACE.ordinal());

        var pick = new ItemStack(BuiltInRegistries.ITEM.getValue(FIXTURE_PICKAXE.identifier()));
        pick.setDamageValue(13);
        pick.enchant(test.getLevel().registryAccess().getOrThrow(Enchantments.SILK_TOUCH), 1);
        var spare = new ItemStack(Items.NETHERITE_PICKAXE);
        var shovel = new ItemStack(Items.IRON_SHOVEL);
        var manual = new ItemStack(Items.GOLDEN_AXE);
        inventory.setItem(15, pick.copy());
        inventory.setItem(17, spare);
        inventory.setItem(31, shovel);
        inventory.setItem(1, manual.copy());
        inventory.setItem(2, new ItemStack(Items.WOODEN_SHOVEL));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.WOODEN_AXE));

        require(menu.slots.get(0).mayPlace(pick) && !menu.slots.get(1).mayPlace(pick)
            && !menu.slots.get(2).mayPlace(pick) && !menu.slots.get(0).mayPlace(shovel), "typed slots use item tags");
        require(!menu.quickMoveStack(player, WandTools.COUNT + 1).isEmpty(), "inserted axe manually");
        menu.clickMenuButton(player, Operation.DESTROY.ordinal());
        require(ItemStack.matches(pick, menu.tools().getItem(0)) && inventory.getItem(15).isEmpty()
            && inventory.getItem(17) == spare, "first main inventory pickaxe wins with components intact");
        require(menu.tools().getItem(1).is(Items.IRON_SHOVEL) && inventory.getItem(31).isEmpty() && inventory.getItem(2).is(Items.WOODEN_SHOVEL),
            "main inventory only, even when a shovel is in the hotbar");
        require(ItemStack.matches(manual, menu.tools().getItem(2)) && player.getOffhandItem().is(Items.WOODEN_AXE),
            "manual and offhand tools were preserved");

        player.doCloseContainer();
        var reopened = new WandMenu(2, inventory, 0, true);
        player.containerMenu = reopened;
        require(ItemStack.matches(pick, reopened.tools().getItem(0)), "closing did not return the automatic tool");
        inventory.setItem(31, new ItemStack(Items.COBBLESTONE));
        reopened.clickMenuButton(player, Operation.REPLACE.ordinal());
        require(ItemStack.matches(pick, inventory.getItem(15)) && inventory.getItem(9).is(Items.IRON_SHOVEL)
            && inventory.getItem(31).is(Items.COBBLESTONE), "original slot takes priority, then first free main slot");
        require(ItemStack.matches(manual, reopened.tools().getItem(2)), "manual tool remains in replace mode");

        reopened.clickMenuButton(player, Operation.DESTROY.ordinal());
        for (int i = 9; i < 36; i++) inventory.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
        reopened.clickMenuButton(player, Operation.PLACE.ordinal());
        require(ItemStack.matches(pick, reopened.tools().getItem(0)) && reopened.tools().getItem(1).is(Items.IRON_SHOVEL),
            "full main inventory leaves automatically loaded tools stored");
        reopened.clicked(0, 0, ClickType.PICKUP, player);
        require(ItemStack.matches(pick, reopened.getCarried()) && reopened.tools().getItem(0).isEmpty(),
            "automatic tool can be withdrawn manually with inventory full");
        reopened.clicked(0, 0, ClickType.PICKUP, player);
        inventory.setItem(15, ItemStack.EMPTY);
        reopened.clickMenuButton(player, Operation.DESTROY.ordinal());
        reopened.clickMenuButton(player, Operation.PLACE.ordinal());
        require(inventory.getItem(15).is(Items.IRON_SHOVEL) && ItemStack.matches(pick, reopened.tools().getItem(0)),
            "manually reinserted tool remains while an automatic tool returns");
        test.succeed();
    }

    public static void legacyNineToolsSurviveFullInventory(GameTestHelper test) {
        var player = player(test);
        var inventory = player.getInventory();
        var wand = player.getMainHandItem();
        var legacy = new SimpleContainer(9);
        var types = List.of(Items.IRON_AXE, Items.IRON_PICKAXE, Items.IRON_SHOVEL, Items.GOLDEN_PICKAXE,
            Items.WOODEN_AXE, Items.DIAMOND_SHOVEL, Items.NETHERITE_AXE, Items.DIAMOND_PICKAXE, Items.GOLDEN_SHOVEL);
        for (int i = 0; i < types.size(); i++) {
            var stack = new ItemStack(types.get(i));
            stack.setDamageValue(i + 1);
            legacy.setItem(i, stack);
        }
        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, test.getLevel().registryAccess());
        ContainerHelper.saveAllItems(output, legacy.getItems());
        WandItem.updateData(wand, tag -> tag.put("Tools", output.buildResult()));
        for (int i = 9; i < 36; i++) inventory.setItem(i, new ItemStack(Items.STONE, 64));

        var menu = new WandMenu(1, inventory, 0, true);
        player.containerMenu = menu;
        require(menu.tools().getItem(0).is(Items.IRON_PICKAXE) && menu.tools().getItem(1).is(Items.IRON_SHOVEL)
            && menu.tools().getItem(2).is(Items.IRON_AXE), "first legacy tool per category placed in specialized slot");
        require(!WandItem.data(wand).contains("Tools") && WandTools.needsRecovery(wand), "migration saved overflow with full inventory");
        player.doCloseContainer();

        var saved = reload(test, wand);
        inventory.setItem(0, saved);
        for (int i = 20; i < 26; i++) inventory.setItem(i, ItemStack.EMPTY);
        var recovered = new WandMenu(2, inventory, 0, true);
        player.containerMenu = recovered;
        require(!WandTools.needsRecovery(saved), "all six overflow tools recovered after saving and reopening");
        for (int i = 3; i < types.size(); i++) {
            var found = inventory.getItem(20 + i - 3);
            require(ItemStack.matches(legacy.getItem(i), found), "recovered exact legacy item #" + i);
        }
        require(ItemStack.matches(legacy.getItem(1), recovered.tools().getItem(0)), "equipped legacy components preserved");
        recovered.clickMenuButton(player, Operation.DESTROY.ordinal());
        recovered.clickMenuButton(player, Operation.PLACE.ordinal());
        require(ItemStack.matches(legacy.getItem(1), recovered.tools().getItem(0)), "migrated tool counts as manually stored");
        test.succeed();
    }

    public static void mixedDestructionDefersToolReturn(GameTestHelper test) {
        var player = player(test);
        var inventory = player.getInventory();
        inventory.setItem(0, wand("iron"));
        settings(player, Operation.PLACE, ShapeMode.FILL);
        inventory.setItem(14, new ItemStack(Items.DIAMOND_PICKAXE));
        inventory.setItem(16, new ItemStack(Items.DIAMOND_SHOVEL));
        inventory.setItem(20, new ItemStack(Items.DIAMOND_AXE));
        var menu = new WandMenu(1, inventory, 0, true);
        player.containerMenu = menu;
        menu.clickMenuButton(player, Operation.DESTROY.ordinal());
        player.doCloseContainer();

        var start = test.absolutePos(BASE);
        var end = start.offset(5, 8, 5);
        var level = test.getLevel();
        var loaded = loadTestChunks(level, start, end);
        var blocks = List.of(Blocks.STONE, Blocks.DIRT, Blocks.OAK_PLANKS);
        for (BlockPos pos : BlockPos.betweenClosed(start, end)) {
            level.setBlock(pos, blocks.get((pos.getY() - start.getY()) % 3).defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        select(player, start, end);
        require(WandServer.busy(player), "324-block survival destruction queued");
        var activeMenu = new WandMenu(2, inventory, 0, true);
        player.containerMenu = activeMenu;
        activeMenu.clickMenuButton(player, Operation.REPLACE.ordinal());
        require(WandTools.returnPending(player.getMainHandItem()) && !activeMenu.tools().isEmpty(),
            "leaving destroy queues tool return while tools are in use");
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "waiting for destruction: " + WandServer.progress(player)))
            .thenExecute(() -> {
                require(activeMenu.tools().isEmpty() && !WandTools.returnPending(player.getMainHandItem()),
                    "completed destruction returned all borrowed tools to their origin slots");
                require(WandItem.wear(player.getMainHandItem()) == 324
                    && inventory.getItem(14).getDamageValue() == 108 && inventory.getItem(16).getDamageValue() == 108
                    && inventory.getItem(20).getDamageValue() == 108, "pickaxe, shovel and axe each mined the right 108 blocks");
                for (BlockPos pos : BlockPos.betweenClosed(start, end)) require(level.getBlockState(pos).isAir(), "removed every block");
                unloadTestChunks(level, loaded);
            }).thenSucceed();
    }

    public static void cancelledDestructionReturnsTools(GameTestHelper test) {
        var player = player(test);
        var inventory = player.getInventory();
        inventory.setItem(12, new ItemStack(Items.IRON_PICKAXE));
        settings(player, Operation.DESTROY, ShapeMode.AREA);
        test.setBlock(BASE, Blocks.STONE);
        click(test, player, BASE, Direction.UP);
        var menu = new WandMenu(1, inventory, 0, true);
        player.containerMenu = menu;
        require(WandServer.busy(player) && inventory.getItem(12).isEmpty(), "destroy moved the reserve tool");
        menu.clickMenuButton(player, Operation.PLACE.ordinal());
        require(WandTools.returnPending(player.getMainHandItem()), "return waits for the active operation");
        require(menu.clickMenuButton(player, WandMenu.CANCEL), "cancelled in the menu");
        require(!WandServer.busy(player) && !WandTools.returnPending(player.getMainHandItem())
            && menu.tools().isEmpty() && inventory.getItem(12).is(Items.IRON_PICKAXE)
            && inventory.getItem(12).getDamageValue() == 0, "cancellation returned the tool intact");
        test.assertBlockPresent(Blocks.STONE, BASE);
        test.succeed();
    }

    public static void destroyFallbackToolXpAndUndo(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.DESTROY, ShapeMode.AREA);
        test.setBlock(BASE, Blocks.DIAMOND_ORE);
        test.setBlock(BASE.east(), Blocks.DIAMOND_ORE);
        var tools = tools(test, player.getMainHandItem());
        ItemStack worn = new ItemStack(Items.IRON_PICKAXE);
        worn.setDamageValue(worn.getMaxDamage() - 1);
        tools.setItem(0, worn);
        player.getInventory().setItem(17, new ItemStack(Items.IRON_PICKAXE));
        var hit = new BlockHitResult(Vec3.atCenterOf(test.absolutePos(BASE)), Direction.UP, test.absolutePos(BASE), false);
        var previewed = new HashSet<BlockPos>();
        preview(player, WandSettings.read(player.getMainHandItem()), hit.getBlockPos(), hit,
            change -> { if (change.scheduled()) previewed.add(change.pos()); });
        require(previewed.contains(test.absolutePos(BASE.east())), "preview uses the next pickaxe after simulated break");
        click(test, player, BASE, Direction.UP);
        WandMenu activeMenu = new WandMenu(1, player.getInventory(), 0, true);
        player.containerMenu = activeMenu;
        require(!activeMenu.slots.get(0).mayPickup(player), "stored tools are locked while the job uses them");
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "waiting for ore destruction"))
            .thenExecute(() -> {
                test.assertBlockPresent(Blocks.AIR, BASE);
                test.assertBlockPresent(Blocks.AIR, BASE.east());
                var stored = tools(test, player.getMainHandItem());
                require(stored.getItem(0).is(Items.IRON_PICKAXE) && stored.getItem(0).getDamageValue() == 1,
                    "worn pickaxe broke and mining continued using the reserve");
                require(player.getInventory().getItem(17).isEmpty(), "reserve was moved from the main inventory");
                require(activeMenu.tools().getItem(0).getDamageValue() == 1 && activeMenu.tools().getItem(1).isEmpty(),
                    "an open menu sees the actual tool after the job uses it");
                require(Materials.count(player, new ItemStack(Items.DIAMOND)) == 2, "collected two diamonds");
                require(Experience.available(player) > 0, "collected ore XP");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "waiting for ore undo"))
            .thenExecute(() -> {
                test.assertBlockPresent(Blocks.DIAMOND_ORE, BASE);
                test.assertBlockPresent(Blocks.DIAMOND_ORE, BASE.east());
                require(Materials.count(player, new ItemStack(Items.DIAMOND)) == 0, "undo reclaimed the drops");
                require(Experience.available(player) == 0, "undo reclaimed the XP");
            }).thenSucceed();
    }

    public static void deniedPlacementRestoresOriginal(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.REPLACE, ShapeMode.DIRECTION);
        test.setBlock(BASE, Blocks.COBBLESTONE);
        tools(test, player.getMainHandItem()).setItem(0, new ItemStack(Items.IRON_PICKAXE));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        Consumer<BlockEvent.EntityPlaceEvent> protect = event -> {
            if (event.getEntity() == player) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(protect);
        click(test, player, BASE, Direction.UP);
        test.runAtTickTime(20, () -> {
            NeoForge.EVENT_BUS.unregister(protect);
            test.assertBlockPresent(Blocks.COBBLESTONE, BASE);
            require(player.getOffhandItem().is(Items.GLASS), "cancelled replacement should not consume glass");
            require(WandItem.wear(player.getMainHandItem()) == 0, "cancelled replacement should not wear wand");
            require(Materials.count(player, new ItemStack(Items.COBBLESTONE)) == 0, "cancelled replacement should not drop loot");
            test.succeed();
        });
    }

    public static void eventExceptionReleasesPendingWork(GameTestHelper test) {
        var player = player(test);
        settings(player, Operation.PLACE, ShapeMode.DIRECTION);
        test.setBlock(BASE, Blocks.STONE);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 2));
        Consumer<BlockEvent.EntityPlaceEvent> throwingListener = event -> {
            if (event.getEntity() == player) throw new IllegalStateException("Regression test placement exception");
        };
        NeoForge.EVENT_BUS.addListener(throwingListener);
        click(test, player, BASE, Direction.DOWN);
        test.runAtTickTime(12, () -> {
            NeoForge.EVENT_BUS.unregister(throwingListener);
            require(!WandServer.busy(player) && player.lastMessage.equals("buildwand.stop_failed"),
                "placement exception reported and removed the active job");
            test.assertBlockPresent(Blocks.AIR, TARGET);
            require(player.getOffhandItem().getCount() == 2 && WandItem.wear(player.getMainHandItem()) == 0,
                "rollback preserved materials and durability");
            click(test, player, BASE, Direction.DOWN);
        });
        test.runAtTickTime(24, () -> {
            test.assertBlockPresent(Blocks.GLASS, TARGET);
            require(!WandServer.busy(player), "another job can finish after an exception");
            test.succeed();
        });
    }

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

    public static void durabilityLimitAndRestart(GameTestHelper test) {
        var player = player(test);
        ItemStack stack = player.getMainHandItem();
        WandItem.wear(stack, ((WandItem) stack.getItem()).durability - 1);
        new WandSettings(Operation.PLACE, ShapeMode.DIRECTION, 1, false, 5, Extension.FULL).write(stack);
        test.setBlock(BASE, Blocks.STONE);
        player.getInventory().setItem(35, new ItemStack(Items.STONE, 5));
        click(test, player, BASE, Direction.DOWN);
        test.runAtTickTime(12, () -> {
            require(!WandServer.busy(player), "durability limit released the queue");
            require(player.lastMessage.equals("buildwand.stop_durability"), "report durability exhaustion");
            require(player.getInventory().getItem(35).getCount() == 4, "only consumed one hidden item");
            test.assertBlockPresent(Blocks.STONE, TARGET);
            test.assertBlockPresent(Blocks.AIR, TARGET.above());
            WandItem.wear(stack, 0);
            click(test, player, TARGET, Direction.DOWN);
            require(WandServer.busy(player), "new operation after interruption");
        });
        test.runAtTickTime(24, () -> {
            require(!WandServer.busy(player), "second operation completed");
            test.assertBlockPresent(Blocks.STONE, TARGET.above());
            test.succeed();
        });
    }

    public static void woodCapacityCountsOnlySuccessfulChangesForAllOperations(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        var level = test.getLevel();
        BlockPos first = test.absolutePos(BASE.above(10));
        BlockPos last = first.offset(5, 5, 7);
        var chunks = loadTestChunks(level, first, last);
        int volume = 288;
        var sequence = test.startSequence();
        for (Operation operation : Operation.values()) {
            sequence.thenExecute(() -> {
                settings(player, operation, ShapeMode.FILL);
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(operation == Operation.DESTROY ? Items.STONE : Items.GLASS));
                boolean place = operation == Operation.PLACE;
                for (BlockPos pos : BlockPos.betweenClosed(first, last)) {
                    level.setBlock(pos, (place ? Blocks.AIR : Blocks.STONE).defaultBlockState(), Block.UPDATE_CLIENTS);
                }
                Block marker = operation == Operation.DESTROY ? Blocks.DIRT : Blocks.STONE;
                level.setBlockAndUpdate(first, marker.defaultBlockState());
                level.setBlockAndUpdate(last, marker.defaultBlockState());
                select(player, first, last);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "operation finished: " + operation))
                .thenExecute(() -> {
                    require(player.lastMessage.equals("buildwand.stop_capacity"), "wood reaches its capacity: " + operation);
                    Block changed = operation == Operation.DESTROY ? Blocks.AIR : Blocks.GLASS;
                    require(countBlocks(level, first, last, changed) == 250, "exactly 250 successful changes: " + operation);
                    Block unchanged = switch (operation) {
                        case PLACE -> Blocks.AIR;
                        case REPLACE, DESTROY -> Blocks.STONE;
                    };
                    int markers = operation == Operation.REPLACE ? 0 : 2;
                    require(countBlocks(level, first, last, unchanged) == volume - 250 - markers,
                        "remaining positions preserved: " + operation);
                    require(WandItem.wear(player.getMainHandItem()) == 0, "creative does not wear the wand");
                });
        }
        sequence.thenExecute(() -> unloadTestChunks(level, chunks)).thenSucceed();
    }

    public static void radius125SphereCancelAndUndo(GameTestHelper test) {
        var player = player(test);
        var level = test.getLevel();
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("netherite"));
        settings(player, Operation.PLACE, ShapeMode.SPHERE);
        BlockPos center = new BlockPos(0, 0, 100);
        BlockPos edge = new BlockPos(125, 0, 100);
        for (BlockPos vertex : new BlockPos[]{center, edge}) {
            level.setChunkForced(vertex.getX() >> 4, vertex.getZ() >> 4, true);
            level.setBlockAndUpdate(vertex, Blocks.GLASS.defaultBlockState());
            player.setPos(vertex.getX() + 0.5, vertex.getY() + 2, vertex.getZ() + 0.5);
            clickAbsolute(player, vertex, Direction.UP);
        }
        // The sphere can start on either side of the chunk boundary. Track a placement
        // confirmed by Forge instead of assuming one particular neighbor is editable.
        var firstPlacement = new java.util.concurrent.atomic.AtomicReference<BlockPos>();
        Consumer<BlockEvent.EntityPlaceEvent> record = event -> {
            if (event.getEntity() == player) firstPlacement.compareAndSet(null, event.getPos().immutable());
        };
        NeoForge.EVENT_BUS.addListener(record);
        var selection = new WandSettings(Operation.PLACE, ShapeMode.SPHERE, 1, false, 1, Extension.FULL);
        require(Selection.radius(selection, edge.subtract(center)) == 125, "exact sphere radius");
        var hit = new BlockHitResult(Vec3.atCenterOf(edge), Direction.UP, edge, false);
        java.util.Iterator<BlockPos> all = Selection.positions(level, selection, center, hit, Direction.NORTH);
        int count = 0;
        while (count <= 1_000_000 && all.hasNext()) {
            if (all.next() != null) count++;
        }
        require(count == 1_000_001, "sphere contains more than the netherite allowance");
        require(WandServer.exhausted(1_000_000, count - 2, 1_000_000) == null
            && WandServer.exhausted(1_000_000, count - 1, 1_000_000) == WandServer.Stop.CAPACITY,
            "same processing limit permits the millionth block and stops afterwards");

        WandMenu menu = new WandMenu(2, player.getInventory(), 0, true);
        player.containerMenu = menu;
        require(menu.stillValid(player) && menu.slots.size() == 12, "valid menu with an active build");
        require(menu.progress().target() == 1_000_000, "menu target is not truncated to 16 bits");
        test.startSequence()
            .thenWaitUntil(() -> {
                require(menu.busy() && menu.progress().processed() > 0, "active sphere progress: " + player.lastMessage);
                require(firstPlacement.get() != null && level.getBlockState(firstPlacement.get()).is(Blocks.GLASS),
                    "placed a block from the radius-125 sphere");
            })
            .thenExecute(() -> {
                NeoForge.EVENT_BUS.unregister(record);
                require(menu.clickMenuButton(player, WandMenu.CANCEL), "menu cancel accepted");
                require(!WandServer.busy(player) && player.lastMessage.equals("buildwand.cancelled"), "cancel releases immediately");
                require(level.getBlockState(firstPlacement.get()).is(Blocks.GLASS), "cancel preserved work");
                require(menu.clickMenuButton(player, WandMenu.UNDO), "partially built sphere can be undone");
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "undo completed"))
            .thenExecute(() -> {
                require(level.getBlockState(firstPlacement.get()).isAir(), "undo reverted the partial sphere");
                require(level.getBlockState(center).is(Blocks.GLASS), "sphere anchor preserved");
                require(menu.stillValid(player), "menu remains available after the operation");
                for (BlockPos vertex : new BlockPos[]{center, edge}) {
                    level.setChunkForced(vertex.getX() >> 4, vertex.getZ() >> 4, false);
                }
            })
            .thenSucceed();
    }

    public static void activeBuildKeepsOriginalMaterialSettingsAndMovedWand(GameTestHelper test) {
        var player = player(test);
        ServerLevel level = test.getLevel();
        BlockPos first = test.absolutePos(new BlockPos(0, 2, 0));
        BlockPos last = first.offset(7, 4, 7);
        var inventory = player.getInventory();
        inventory.setItem(0, wand("diamond"));
        ItemStack initial = player.getMainHandItem();
        settings(player, Operation.PLACE, ShapeMode.FILL);
        WandItem.updateData(initial, tag -> tag.put("UnrelatedData", new CompoundTag()));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 64));
        for (int i = 10; i < 15; i++) inventory.setItem(i, new ItemStack(Items.GLASS, 64));
        level.setBlockAndUpdate(first, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(last, Blocks.OAK_PLANKS.defaultBlockState());
        select(player, first, last);
        require(WandServer.busy(player), "fill registered before changing selection");

        WandMenu menu = new WandMenu(2, inventory, 0, true);
        player.containerMenu = menu;
        require(menu.clickMenuButton(player, 3 + ShapeMode.DIRECTION.ordinal()), "settings for the next operation can be edited");
        require(menu.clickMenuButton(player, Operation.DESTROY.ordinal()), "operation selector stays enabled");
        require(WandSettings.read(initial).operation() == Operation.DESTROY, "future edit was stored");

        player.containerMenu = player.inventoryMenu;
        // Model inventory clicks that copy stacks and then temporarily put them on the cursor.
        ItemStack moved = initial.copy();
        inventory.setItem(0, new ItemStack(Items.STICK));
        player.inventoryMenu.setCarried(moved);
        inventory.setSelectedSlot(1);
        player.setPos(first.getX() + 13, first.getY() + 10, first.getZ() + 13);
        player.setShiftKeyDown(true);
        WandServer.activate(player, new BlockHitResult(Vec3.atCenterOf(last), Direction.UP, last, false));
        player.setShiftKeyDown(false);
        require(WandServer.busy(player), "sneak-right-click cannot cancel active work");
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.COBBLESTONE, 64));

        test.runAtTickTime(4, () -> {
            require(WandItem.wear(moved) > 0, "the operation charges its wand even while it is on the cursor");
            inventory.setItem(21, moved.copy());
            player.inventoryMenu.setCarried(ItemStack.EMPTY);
        });
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "moved-wand operation completed"))
            .thenExecute(() -> {
                ItemStack originalInBackpack = inventory.getItem(21);
                require(countBlocks(level, first, last, Blocks.GLASS) == 318, "entire original fill completed");
                require(WandItem.wear(originalInBackpack) == 318, "only original wand paid and all moved wear persisted");
                require(WandItem.operationId(originalInBackpack) == null, "the finished job released the wand binding");
                require(WandSettings.read(originalInBackpack).mode() == ShapeMode.DIRECTION, "future format persisted");
                require(player.getOffhandItem().getCount() == 64, "changed offhand material was not used");
                require(inventory.getItem(0).is(Items.STICK), "new hotbar item was left intact");
            }).thenSucceed();
    }

    public static void fillSkips8500OccupiedAndContinuesInTwoPasses(GameTestHelper test) {
        var player = player(test);
        var level = test.getLevel();
        var inventory = player.getInventory();
        inventory.setItem(0, wand("iron"));
        settings(player, Operation.PLACE, ShapeMode.FILL);
        for (int slot = 1; slot <= 25; slot++) inventory.setItem(slot, new ItemStack(Items.GLASS, 64));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 64));

        BlockPos first = new BlockPos(320, 190, 320);
        BlockPos last = first.offset(24, 19, 19);
        var chunks = loadTestChunks(level, first, last);
        var hit = new BlockHitResult(Vec3.atCenterOf(last), Direction.UP, last, false);
        var cursors = Selection.positions(level, WandSettings.read(player.getMainHandItem()), first, hit, Direction.NORTH);
        BlockPos slab = first.east().above();
        BlockPos torch = first.above();
        for (int i = 0; cursors.hasNext(); ) {
            BlockPos pos = cursors.next();
            if (pos == null || pos.equals(last)) continue;
            level.setBlock(pos, ++i < 8500 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(),
                Block.UPDATE_CLIENTS);
        }
        level.setBlockAndUpdate(last, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(slab, Blocks.STONE_SLAB.defaultBlockState());
        level.setBlockAndUpdate(torch, Blocks.TORCH.defaultBlockState());
        int initialSupply = Materials.count(player, new ItemStack(Items.GLASS));
        var predicted = new HashSet<BlockPos>();
        preview(player, WandSettings.read(player.getMainHandItem()), first, hit, change -> {
            if (change.scheduled()) predicted.add(change.pos());
        });
        require(predicted.size() == 1000, "preview schedules the first 1,000 free cells");
        select(player, first, last);

        test.startSequence()
            .thenWaitUntil(() -> {
                WandServer.Progress progress = WandServer.progress(player);
                require(progress.scan().occupied() >= 1000 && progress.processed() == 0,
                    "search through the occupied prefix advances without counting placements");
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "first fill stopped at iron capacity"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.stop_capacity"), "capacity ended the first fill");
                require(countBlocks(level, first, last, Blocks.GLASS) == 1000, "first fill placed exactly 1,000");
                require(predicted.stream().allMatch(pos -> level.getBlockState(pos).is(Blocks.GLASS)),
                    "the first 1,000 coordinates matched the preview");
                require(WandItem.wear(player.getMainHandItem()) == 1000, "occupied prefix cost no wear");
                require(Materials.count(player, new ItemStack(Items.GLASS)) == initialSupply - 1000,
                    "occupied prefix cost no materials");
                player.setItemInHand(InteractionHand.OFF_HAND, inventory.removeItemNoUpdate(25));
                predicted.clear();
                preview(player, WandSettings.read(player.getMainHandItem()), first, hit, change -> {
                    if (change.scheduled()) predicted.add(change.pos());
                });
                require(predicted.size() == 500, "the updated preview schedules the remaining 500 free cells");
                select(player, first, last);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "remaining fill completed"))
            .thenExecute(() -> {
                require(countBlocks(level, first, last, Blocks.GLASS) == 1500, "second fill placed just the remaining 500");
                require(predicted.stream().allMatch(pos -> level.getBlockState(pos).is(Blocks.GLASS)),
                    "the remaining 500 coordinates matched the updated preview");
                require(WandItem.wear(player.getMainHandItem()) == 1500, "only the additional 500 used wear");
                require(Materials.count(player, new ItemStack(Items.GLASS)) == initialSupply - 1500,
                    "only the additional 500 used materials");
                require(level.getBlockState(slab).is(Blocks.STONE_SLAB) && level.getBlockState(torch).is(Blocks.TORCH),
                    "non-full and different blocks were preserved");
                Materials.take(player, new ItemStack(Items.GLASS), initialSupply - 1500);
                select(player, first, last);
                require(WandServer.busy(player), "full-area scan registered: " + player.lastMessage);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "completed scan of the filled area"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.already_full"), "fully occupied selection reports that it is filled: " + player.lastMessage);
                require(WandItem.wear(player.getMainHandItem()) == 1500, "full selection cost no wear");
                unloadTestChunks(level, chunks);
            })
            .thenSucceed();
    }

    public static void netheriteBuildsExactlyOneMillionBlocks(GameTestHelper test) {
        var level = test.getLevel();
        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("netherite"));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.STONE));
        settings(player, Operation.PLACE, ShapeMode.FILL);
        BlockPos first = new BlockPos(1100, 24, 0);
        BlockPos last = first.offset(99, 99, 100);
        var chunks = loadTestChunks(level, first, last);
        level.setBlockAndUpdate(first, Blocks.GLASS.defaultBlockState());
        level.setBlockAndUpdate(last, Blocks.GLASS.defaultBlockState());
        var expected = new LongOpenHashSet(1_000_000);
        var hit = new BlockHitResult(Vec3.atCenterOf(last), Direction.UP, last, false);
        var selected = Selection.positions(level, WandSettings.read(player.getMainHandItem()), first, hit, Direction.NORTH);
        while (expected.size() < 1_000_000 && selected.hasNext()) {
            BlockPos pos = selected.next();
            if (pos != null && !pos.equals(first) && !pos.equals(last)) expected.add(pos.asLong());
        }
        select(player, first, last);
        require(WandServer.busy(player), "million-block fill was queued");
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player),
                "Netherite batch still running after " + WandServer.progress(player).processed() + " changes"))
            .thenExecute(() -> {
                int placed = countBlocks(level, first, last, Blocks.STONE);
                require(placed == 1_000_000, "expected exactly 1,000,000 placements, got " + placed);
                require(level.getBlockState(first).is(Blocks.GLASS) && level.getBlockState(last).is(Blocks.GLASS),
                    "capacity-limited fill preserved the two markers");
                require(WandItem.wear(player.getMainHandItem()) == 0 && player.getOffhandItem().getCount() == 1,
                    "creative fill did not spend resources or durability");
                var actual = new LongOpenHashSet(1_000_000);
                for (BlockPos pos : BlockPos.betweenClosed(first, last)) {
                    if (level.getBlockState(pos).is(Blocks.STONE)) actual.add(pos.asLong());
                }
                require(actual.equals(expected), "the million changed positions matched the budgeted selection");
                player.setPos(first.getX() + 1500, 180, first.getZ());
                WandServer.undo(player);
                require(WandServer.progress(player).target() == 1_000_000, "undo kept the complete million-entry history");
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "the million-entry undo completed"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.undo_done"), "undo reported completion");
                for (BlockPos pos : BlockPos.betweenClosed(first, last)) {
                    boolean marker = pos.equals(first) || pos.equals(last);
                    BlockState state = level.getBlockState(pos);
                    if (!(marker ? state.is(Blocks.GLASS) : state.isAir())) {
                        require(false, "the million-entry undo did not restore " + pos);
                    }
                }
                unloadTestChunks(level, chunks);
            })
            .thenSucceed();
    }

    private record GiantShape(ShapeMode mode, int radius, boolean hollow) {
        boolean includes(int x, int y, int z) {
            if (mode == ShapeMode.CUBE) {
                int edge = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
                return hollow ? edge == radius : edge <= radius;
            }
            int square = x * x + y * y + z * z;
            int limit = radius * (radius + 1);
            int outerNeighbor = square + 2 * Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))) + 1;
            return square <= limit && (!hollow || outerNeighbor > limit);
        }
    }

    public static void giantShapesAcrossUnloadedChunksAndUndo(GameTestHelper test) {
        var sequence = test.startSequence();
        List<GiantShape> shapes = List.of(new GiantShape(ShapeMode.SPHERE, 25, false),
            new GiantShape(ShapeMode.SPHERE, 75, true), new GiantShape(ShapeMode.SPHERE, 125, true),
            new GiantShape(ShapeMode.SPHERE, 150, true), new GiantShape(ShapeMode.CUBE, 100, true),
            new GiantShape(ShapeMode.CUBE, 26, false));
        for (int i = 0; i < shapes.size(); i++) {
            checkGiantShape(test, sequence, shapes.get(i), new BlockPos(-11000 + 600 * i, 125, -9500));
        }
        sequence.thenSucceed();
    }

    private static void checkGiantShape(GameTestHelper test, net.minecraft.gametest.framework.GameTestSequence sequence,
                                        GiantShape shape, BlockPos center) {
        ServerLevel level = test.getLevel();
        int radius = shape.radius;
        BlockPos edge = center.east(radius);
        BlockPos remote = center.west(radius);
        int chunkX = remote.getX() >> 4, chunkZ = remote.getZ() >> 4;
        var player = new TestPlayer(level);
        var expected = new LongOpenHashSet();
        var actual = new LongOpenHashSet();
        Consumer<BlockEvent.EntityPlaceEvent> capture = event -> {
            if (event.getEntity() == player && event.getPlacedBlock().is(Blocks.GLASS)) {
                require(actual.add(event.getPos().asLong()), "duplicate placed position for " + shape);
            }
        };
        sequence.thenExecute(() -> {
            for (int z = -radius; z <= radius; z++) {
                for (int y = -radius; y <= radius; y++) {
                    for (int x = -radius; x <= radius; x++) {
                        if (shape.includes(x, y, z)) expected.add(center.offset(x, y, z).asLong());
                    }
                }
            }
            expected.remove(center.asLong());
            expected.remove(edge.asLong());
            require(!expected.isEmpty() && expected.contains(remote.asLong()), "fixture includes opposite cap");
            level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(edge, Blocks.STONE.defaultBlockState());
            require(level.getChunkSource().getChunkNow(chunkX, chunkZ) == null, "opposite cap starts in an unloaded chunk");
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().setItem(0, wand("netherite"));
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
            new WandSettings(Operation.PLACE, shape.mode, 1, shape.hollow, 1, Extension.FULL).write(player.getMainHandItem());
            NeoForge.EVENT_BUS.addListener(capture);
            select(player, center, edge);
            require(WandServer.busy(player), "giant shape entered the queue");
            player.setPos(center.getX() + 2000, 130, center.getZ() + 2000);
            player.getInventory().setSelectedSlot(1);
        }).thenWaitUntil(() -> require(!WandServer.busy(player), "building " + shape + ": "
            + WandServer.progress(player).processed())).thenExecute(() -> {
            NeoForge.EVENT_BUS.unregister(capture);
            require(player.lastMessage.equals("buildwand.completed"), "build completed for " + shape + ": " + player.lastMessage);
            require(actual.equals(expected), "placed coordinates for " + shape + ": expected " + expected.size()
                + ", observed " + actual.size());
            verifyGiantShape(level, expected, center, edge, false);
        }).thenWaitUntil(() -> require(level.getChunkSource().getChunkNow(chunkX, chunkZ) == null,
            "temporary ticket released after building " + shape)).thenExecute(() -> {
            WandServer.undo(player);
            require(WandServer.progress(player).target() == expected.size(), "exact undo size for " + shape);
        }).thenWaitUntil(() -> require(!WandServer.busy(player), "undoing " + shape + ": "
            + WandServer.progress(player).processed())).thenExecute(() -> {
            require(player.lastMessage.equals("buildwand.undo_done"), "undo completed for " + shape);
            verifyGiantShape(level, expected, center, edge, true);
            org.slf4j.LoggerFactory.getLogger(WandGameTests.class).info("Verified {} placements and restorations for {}",
                expected.size(), shape);
            expected.clear();
            actual.clear();
        }).thenWaitUntil(() -> require(level.getChunkSource().getChunkNow(chunkX, chunkZ) == null,
            "temporary ticket released after undoing " + shape));
    }

    private static void verifyGiantShape(ServerLevel level, LongOpenHashSet positions, BlockPos center,
                                         BlockPos edge, boolean restored) {
        for (var it = positions.iterator(); it.hasNext();) {
            BlockPos pos = BlockPos.of(it.nextLong());
            BlockState state = level.getBlockState(pos);
            if (!(restored ? state.isAir() : state.is(Blocks.GLASS))) {
                require(false, "incorrect final state at " + pos + " during " + (restored ? "undo" : "build"));
            }
        }
        require(level.getBlockState(center).is(Blocks.STONE) && level.getBlockState(edge).is(Blocks.STONE),
            "preexisting markers survived the operation");
    }

    public static void radius150HollowSphereResumesAndCompletes(GameTestHelper test) {
        var level = test.getLevel();
        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("netherite"));
        var settings = new WandSettings(Operation.PLACE, ShapeMode.SPHERE, 1, true, 1, Extension.FULL);
        settings.write(player.getMainHandItem());
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        BlockPos center = new BlockPos(500, 120, 0);
        BlockPos edge = center.east(150);
        List<ChunkPos> chunks = loadTestChunks(level, center.offset(-150, 0, -150), center.offset(150, 0, 150));
        var hit = new BlockHitResult(Vec3.atCenterOf(edge), Direction.UP, edge, false);
        var shellPositions = Selection.positions(level, settings, center, hit, Direction.NORTH);
        while (shellPositions.hasNext()) {
            BlockPos pos = shellPositions.next();
            if (pos != null && !level.getBlockState(pos).isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
        // Some GameTest seeds put terrain against the lower cap. Clear the points
        // expected to stay empty so the assertions measure the shape alone.
        for (Direction face : Direction.values()) {
            BlockPos cap = center.relative(face, 150);
            Direction tangent = face.getAxis().isVertical() ? Direction.EAST : Direction.UP;
            level.setBlock(cap.relative(tangent, 13), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(cap.relative(face), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        level.setBlock(center.above(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(edge, Blocks.STONE.defaultBlockState());
        var predicted = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        preview(player, settings, center, hit, change -> {
            if (change.scheduled()) require(predicted.add(change.pos().asLong()), "duplicate radius-150 preview position");
        });
        require(predicted.size() == 235_481, "one occupied block omitted from the radius-150 preview");
        select(player, center, edge);
        player.setPos(center.getX() + 0.5, 300, center.getZ() + 0.5);

        WandMenu menu = new WandMenu(2, player.getInventory(), 0, true);
        player.containerMenu = menu;
        test.startSequence()
            .thenWaitUntil(() -> require(menu.progress().processed() >= 1024, "initial sphere batch built over many ticks"))
            .thenExecute(() -> {
                require(menu.clickMenuButton(player, WandMenu.CANCEL), "manual cancellation used the menu");
                require(!WandServer.busy(player), "cancellation freed the queue immediately");
                player.containerMenu = player.inventoryMenu;
                select(player, center, edge);
                player.setPos(center.getX() + 0.5, 300, center.getZ() + 0.5);
                require(WandServer.busy(player), "same sphere began a continuation immediately");
            })
            .thenWaitUntil(() -> require(WandServer.progress(player).scan().occupied() >= 1000,
                "continuation recognizes the existing shell"))
            .thenWaitUntil(() -> require(!WandServer.busy(player), "reselected sphere completed"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.completed"), "sphere completed without a premature stop");
                var selection = Selection.positions(level, settings, center, hit, Direction.NORTH);
                int shell = 0;
                while (selection.hasNext()) {
                    BlockPos pos = selection.next();
                    if (pos == null) continue;
                    require(!level.getBlockState(pos).isAir(), "unfilled hollow sphere position " + pos);
                    require(level.getBlockState(pos).is(Blocks.GLASS) == predicted.contains(pos.asLong()),
                        "radius-150 change differs from preview at " + pos);
                    shell++;
                }
                require(shell == 235_482 && level.getBlockState(edge).is(Blocks.STONE),
                    "all shell positions filled and occupied marker preserved");
                for (Direction face : Direction.values()) {
                    BlockPos cap = center.relative(face, 150);
                    Direction tangent = face.getAxis().isVertical() ? Direction.EAST : Direction.UP;
                    require(level.getBlockState(cap.relative(tangent, 12)).is(Blocks.GLASS)
                        && level.getBlockState(cap.relative(tangent, 13)).isAir()
                        && level.getBlockState(cap.relative(face)).isAir(), "flat radius-150 cap on " + face);
                }
                require(level.getBlockState(center.above()).isAir(), "hollow sphere interior preserved");
            })
            .thenExecuteAfter(1, () -> {
                select(player, center, edge);
                player.setPos(center.getX() + 0.5, 300, center.getZ() + 0.5);
                require(WandServer.busy(player), "full-sphere scan registered: " + player.lastMessage);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "completed-sphere scan finished"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.already_full"), "the completed sphere reports it is filled: " + player.lastMessage);
                unloadTestChunks(level, chunks);
            })
            .thenSucceed();
    }

    public static void areaFollowsStairsInOnePlaneForAllOperations(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        BlockPos start = new BlockPos(1, 1, 3);
        List<BlockPos> stairs = List.of(start, start.east(), start.east(2),
            start.east(3).above(), start.east(4).above(2), start.east(5).above(3));
        for (BlockPos pos : stairs) test.setBlock(pos, Blocks.STONE);
        BlockPos disconnected = start.above(4);
        BlockPos otherLayer = start.north();
        BlockPos covered = start.west();
        BlockPos obstruction = covered.south();
        test.setBlock(disconnected, Blocks.STONE);
        test.setBlock(otherLayer, Blocks.STONE);
        test.setBlock(covered, Blocks.STONE);
        test.setBlock(obstruction, Blocks.DIRT);

        settings(player, Operation.PLACE, ShapeMode.AREA);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        click(test, player, start, Direction.SOUTH);
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "placement finished"))
            .thenExecute(() -> {
                for (BlockPos pos : stairs) test.assertBlockPresent(Blocks.GLASS, pos.south());
                test.assertBlockPresent(Blocks.DIRT, obstruction);
                test.assertBlockPresent(Blocks.AIR, disconnected.south());
                settings(player, Operation.REPLACE, ShapeMode.AREA);
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.OAK_PLANKS));
                click(test, player, start, Direction.SOUTH);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "replacement finished"))
            .thenExecute(() -> {
                for (BlockPos pos : stairs) test.assertBlockPresent(Blocks.OAK_PLANKS, pos);
                test.assertBlockPresent(Blocks.STONE, covered);
                test.assertBlockPresent(Blocks.STONE, otherLayer);
                test.assertBlockPresent(Blocks.STONE, disconnected);
                settings(player, Operation.DESTROY, ShapeMode.AREA);
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
                click(test, player, start, Direction.SOUTH);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "destruction finished"))
            .thenExecute(() -> {
                for (BlockPos pos : stairs) test.assertBlockPresent(Blocks.AIR, pos);
                test.assertBlockPresent(Blocks.DIRT, obstruction);
                test.assertBlockPresent(Blocks.STONE, covered);
                test.assertBlockPresent(Blocks.STONE, otherLayer);
                test.assertBlockPresent(Blocks.STONE, disconnected);
            }).thenSucceed();
    }

    public static void destroysOnlyTheExposedWallFaceAboveTheFloor(GameTestHelper test) {
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        settings(player, Operation.DESTROY, ShapeMode.AREA);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.STONE));
        BlockPos base = new BlockPos(2, 2, 3);
        List<BlockPos> wall = List.of(base.above(), base.east().above(2), base.east(2).above());
        for (BlockPos pos : wall) test.setBlock(pos, Blocks.STONE);
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) test.setBlock(base.east(x).south(z), Blocks.STONE);
        }
        click(test, player, wall.get(0), Direction.SOUTH);
        test.startSequence()
            .thenWaitUntil(() -> require(!WandServer.busy(player), "wall destruction finished"))
            .thenExecute(() -> {
                for (BlockPos pos : wall) test.assertBlockPresent(Blocks.AIR, pos);
                for (int x = 0; x < 3; x++) {
                    for (int z = 0; z < 3; z++) test.assertBlockPresent(Blocks.STONE, base.east(x).south(z));
                }
                click(test, player, base.south(), Direction.UP);
            })
            .thenWaitUntil(() -> require(!WandServer.busy(player), "floor destruction finished"))
            .thenExecute(() -> {
                for (int x = 0; x < 3; x++) {
                    for (int z = 0; z < 3; z++) test.assertBlockPresent(Blocks.AIR, base.east(x).south(z));
                }
                require(player.getOffhandItem().is(Items.STONE), "offhand filter remained equipped");
            }).thenSucceed();
    }

    public static void destructionFilterAppliesToEveryMode(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        BlockPos start = new BlockPos(356, 200, 356);
        BlockPos middle = start.east(), end = start.east(2);
        var chunks = loadTestChunks(level, start.offset(-3, 0, -3), start.offset(3, 0, 3));
        var sequence = test.startSequence();
        for (ShapeMode mode : WandLayout.FORMAT_ORDER) {
            sequence.thenExecute(() -> {
                level.setBlockAndUpdate(start, Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(middle, Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(end, Blocks.DIRT.defaultBlockState());
                new WandSettings(Operation.DESTROY, mode, 7, false, 3, Extension.FULL).write(player.getMainHandItem());
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.STONE, 16));
                if (mode.twoPoints()) {
                    select(player, start, end);
                } else {
                    boolean direction = mode == ShapeMode.DIRECTION;
                    BlockPos target = direction ? end : start;
                    player.setPos(target.getX() + 0.5, target.getY() + 1.1, target.getZ() + 0.5);
                    clickAbsolute(player, target, direction ? Direction.EAST : Direction.UP);
                }
                require(WandServer.busy(player), "queued " + mode);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "finished " + mode))
                .thenExecute(() -> {
                    require(level.getBlockState(start).isAir() && level.getBlockState(middle).isAir(), "matched stone in " + mode);
                    require(level.getBlockState(end).is(Blocks.DIRT), "unmatched dirt was preserved in " + mode);
                    require(player.getOffhandItem().is(Items.STONE) && player.getOffhandItem().getCount() == 16,
                        "offhand filter was preserved in " + mode);
                });
        }
        sequence.thenExecute(() -> unloadTestChunks(level, chunks)).thenSucceed();
    }

    public static void survivalFilterSnapshotKeepsToolWearAndTorchVariants(GameTestHelper test) {
        var player = player(test);
        var held = player.getMainHandItem();
        var filter = Materials.destructionFilter(new ItemStack(Items.TORCH));
        require(Materials.matchesDestructionFilter(Blocks.TORCH.defaultBlockState(), filter)
            && Materials.matchesDestructionFilter(Blocks.WALL_TORCH.defaultBlockState(), filter)
            && !Materials.matchesDestructionFilter(Blocks.REDSTONE_TORCH.defaultBlockState(), filter),
            "torch filter includes ordinary standing and wall torch only");
        tools(test, held).setItem(0, new ItemStack(Items.IRON_PICKAXE));
        BlockPos last = BASE.east(2);
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(), Blocks.DIRT);
        test.setBlock(last, Blocks.STONE);
        var firstFilter = new ItemStack(Items.STONE, 4);
        player.setItemInHand(InteractionHand.OFF_HAND, firstFilter);
        settings(player, Operation.DESTROY, ShapeMode.FILL);
        select(player, test.absolutePos(BASE), test.absolutePos(last));
        require(WandServer.busy(player), "survival job accepted");
        player.getInventory().setItem(1, firstFilter);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.DIRT, 6));
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "destruction finished"))
            .thenExecute(() -> {
                test.assertBlockPresent(Blocks.AIR, BASE);
                test.assertBlockPresent(Blocks.DIRT, BASE.east());
                test.assertBlockPresent(Blocks.AIR, last);
                require(WandItem.wear(held) == 2 && tools(test, held).getItem(0).getDamageValue() == 2,
                    "only the matched blocks wear the wand and pickaxe");
                require(firstFilter.getCount() == 4 && player.getOffhandItem().getCount() == 6,
                    "neither filter stack was spent");
            }).thenSucceed();
    }

    public static void extensionMenuPersistsAndPlaneIntersectionsAreChargedOnce(GameTestHelper test) {
        var player = player(test);
        var level = test.getLevel();
        player.getInventory().setItem(0, wand("diamond"));
        var stack = player.getMainHandItem();
        var menu = new WandMenu(1, player.getInventory(), 0, true);
        require(!menu.clickMenuButton(player, WandMenu.UPPER), "Area has no extension control");
        settings(player, Operation.PLACE, ShapeMode.SQUARE);
        require(menu.clickMenuButton(player, 11) && menu.clickMenuButton(player, 12), "enable all planes");
        require(menu.clickMenuButton(player, WandMenu.UPPER), "choose the upper extension");
        var shape = WandSettings.read(reload(test, stack));
        require(shape.extension() == Extension.UPPER && shape.planes() == 7, "extension and planes saved per item");
        require(WandSettings.read(wand("diamond")).extension() == Extension.FULL, "another wand uses the default");

        BlockPos center = new BlockPos(344, 210, 344);
        BlockPos last = center.east(2);
        var chunks = loadTestChunks(level, center.offset(-3, 0, -3), center.offset(3, 0, 3));
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-2, -2, -2), center.offset(2, 2, 2))) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(last, Blocks.STONE.defaultBlockState());
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 64));
        select(player, center, last);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "placement finished"))
            .thenExecute(() -> {
                // XZ, XY and YZ contribute 15 blocks each. Their axis intersections reduce the union to 35.
                // Two selection points were occupied already.
                int placed = countBlocks(level, center.offset(-2, -2, -2), center.offset(2, 2, 2), Blocks.GLASS);
                require(placed == 33 && WandItem.wear(stack) == placed, "unique placement and wear for three planes: " + placed);
                require(player.getOffhandItem().getCount() == 64 - placed, "intersections do not spend extra glass");
                require(level.getBlockState(center.below()).isAir() && level.getBlockState(center.north()).is(Blocks.GLASS),
                    "same center with upper Y and north Z");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void geometryHasBothHalvesAndThePreviewReachesRadius150(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos origin = new BlockPos(0, 120, 0);
        BlockPos edge = origin.offset(4, 4, 4);
        var hit = new BlockHitResult(Vec3.atCenterOf(edge), Direction.UP, edge, false);
        for (ShapeMode mode : new ShapeMode[]{ShapeMode.CIRCLE, ShapeMode.SQUARE, ShapeMode.SPHERE, ShapeMode.CUBE}) {
            for (boolean hollow : new boolean[]{false, true}) {
                for (int planes = 1; planes <= 7; planes++) {
                    Set<BlockPos> full = geometry(level, origin, hit,
                        new WandSettings(Operation.PLACE, mode, planes, hollow, 1, Extension.FULL));
                    for (Extension half : new Extension[]{Extension.UPPER, Extension.LOWER}) {
                        Set<BlockPos> expected = new HashSet<>();
                        if (mode.planar()) {
                            for (int plane = 1; plane <= 4; plane *= 2) {
                                if ((planes & plane) == 0) continue;
                                var single = new WandSettings(Operation.PLACE, mode, plane, hollow, 1, Extension.FULL);
                                for (BlockPos pos : geometry(level, origin, hit, single)) {
                                    if (half.includes(plane == 1 ? -pos.getZ() : pos.getY())) expected.add(pos);
                                }
                            }
                        } else {
                            for (BlockPos pos : full) if (half.includes(pos.getY())) expected.add(pos);
                        }
                        var options = new WandSettings(Operation.DESTROY, mode, planes, hollow, 1, half);
                        require(geometry(level, origin, hit, options).equals(expected), "exact extension subset " + options);
                    }
                }
            }
        }
        test.succeed();
    }

    private static Set<BlockPos> geometry(ServerLevel level, BlockPos origin, BlockHitResult hit, WandSettings options) {
        Set<BlockPos> points = new HashSet<>();
        var positions = Selection.positions(level, options, origin, hit, Direction.NORTH);
        while (positions.hasNext()) {
            BlockPos pos = positions.next();
            if (pos != null) require(points.add(pos.subtract(origin)), "duplicate position in " + options + " at " + pos);
        }
        return points;
    }

    private static boolean waterSource(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.is(Blocks.WATER) && state.getFluidState().isSource();
    }

    private static TestPlayer waterPlayer(ServerLevel level, String tier) {
        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand(tier));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.WATER_BUCKET));
        return player;
    }

    private static void checkBucket(ServerPlayer player, String description) {
        require(player.getOffhandItem().is(Items.WATER_BUCKET) && player.getOffhandItem().getCount() == 1
            && Materials.count(player, new ItemStack(Items.WATER_BUCKET)) == 1
            && Materials.count(player, new ItemStack(Items.BUCKET)) == 0, description);
    }

    public static void waterBucketAllTiersAndShapes(GameTestHelper test) {
        var sequence = test.startSequence();
        int tierIndex = 0;
        for (String tier : BuildWand.WANDS.keySet()) {
            for (ShapeMode shape : ShapeMode.values()) {
                var settings = new WandSettings(Operation.PLACE, shape, tierIndex + 1, tierIndex % 2 == 0,
                    3, Extension.values()[tierIndex % 3]);
                var center = new BlockPos(6000 + tierIndex * 16, 120, -4500 + shape.ordinal() * 16);
                checkWaterShape(test.getLevel(), sequence, tier, settings, center);
            }
            tierIndex++;
        }
        sequence.thenSucceed();
    }

    private static void checkWaterShape(ServerLevel level, net.minecraft.gametest.framework.GameTestSequence sequence,
                                        String tier, WandSettings settings, BlockPos center) {
        var player = waterPlayer(level, tier);
        BlockPos last = settings.mode().twoPoints() ? center.offset(2, 1, 2) : center;
        var expected = new HashSet<BlockPos>();
        var placed = new HashSet<BlockPos>();
        var chunks = new ArrayList<ChunkPos>();
        Consumer<BlockEvent.EntityPlaceEvent> capture = event -> {
            if (event.getEntity() == player && event.getPlacedBlock().is(Blocks.WATER)) {
                require(placed.add(event.getPos().immutable()), "source was placed twice");
            }
        };
        sequence.thenExecute(() -> {
            chunks.addAll(loadTestChunks(level, center.offset(-5, 0, -5), center.offset(5, 0, 5)));
            level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(last, Blocks.STONE.defaultBlockState());
            if (settings.mode() == ShapeMode.AREA) level.setBlockAndUpdate(center.east(), Blocks.STONE.defaultBlockState());
            settings.write(player.getMainHandItem());
            player.setPos(last.getX() + 0.5, last.getY() + 1.1, last.getZ() + 0.5);
            var hit = new BlockHitResult(Vec3.atCenterOf(last).add(0, 0.5, 0), Direction.UP, last, false);
            preview(player, settings, center, hit, change -> {
                if (!change.scheduled()) return;
                require(change.after().is(Blocks.WATER) && change.after().getFluidState().isSource(), "preview predicts water sources");
                expected.add(change.pos());
            });
            require(!expected.isEmpty(), "preview has positions for " + tier + " " + settings);
            NeoForge.EVENT_BUS.addListener(capture);
            if (settings.mode().twoPoints()) select(player, center, last);
            else clickAbsolute(player, last, Direction.UP);
            require(WandServer.busy(player), "queued " + tier + " " + settings);
        }).thenWaitUntil(() -> require(!WandServer.busy(player), "finished " + tier + " " + settings))
            .thenExecute(() -> {
                NeoForge.EVENT_BUS.unregister(capture);
                require(expected.equals(placed) && placed.stream().allMatch(pos -> waterSource(level, pos)),
                    "all source coordinates match the preview for " + tier + " " + settings);
                checkBucket(player, "placement preserved the creative water bucket");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "undid " + tier + " " + settings))
            .thenExecute(() -> {
                require(placed.stream().noneMatch(pos -> waterSource(level, pos)), "undid the water sources");
                require(level.getBlockState(center).is(Blocks.STONE) && level.getBlockState(last).is(Blocks.STONE),
                    "kept the selection markers");
                checkBucket(player, "undo preserved exactly one full bucket");
                unloadTestChunks(level, chunks);
            });
    }

    public static void waterBucketCapacityAndSurvival(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        var player = waterPlayer(level, "wooden");
        BlockPos first = new BlockPos(6700, 120, -4500);
        BlockPos last = first.offset(39, 4, 19);
        var chunks = loadTestChunks(level, first.offset(-1, 0, -1), last.offset(1, 0, 1));
        level.setBlockAndUpdate(first, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(last, Blocks.STONE.defaultBlockState());
        select(player, first, last);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "wooden capacity reached"))
            .thenExecute(() -> {
                require(player.lastMessage.equals("buildwand.stop_capacity"), "wooden placement stopped at capacity");
                require(countBlocks(level, first, last, Blocks.WATER) == 250, "wooden wand placed exactly 250 sources");
                checkBucket(player, "wooden placement used no bucket");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "wooden undo finished"))
            .thenExecute(() -> {
                require(countBlocks(level, first, last, Blocks.WATER) == 0, "wooden undo left no water");
                player.getInventory().setItem(0, wand("netherite"));
                select(player, first, last);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "large water placement finished"))
            .thenExecute(() -> {
                int sources = 0;
                for (BlockPos pos : BlockPos.betweenClosed(first, last)) if (waterSource(level, pos)) sources++;
                require(sources == 3998, "large build placed every source, got " + sources);
                checkBucket(player, "large water placement used no buckets");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "large water undo finished"))
            .thenExecute(() -> {
                require(countBlocks(level, first, last, Blocks.WATER) == 0, "large undo left no liquid in the volume");
                checkBucket(player, "large undo kept exactly one full bucket");
                player.setGameMode(GameType.SURVIVAL);
                select(player, first, last);
                require(!WandServer.busy(player) && player.lastMessage.equals("buildwand.invalid_material"),
                    "survival retains the original rejection of buckets as a wand material");
                require(countBlocks(level, first, last, Blocks.WATER) == 0, "survival made no sources");
                checkBucket(player, "survival rejected placement without altering the bucket");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void waterBucketNaturalSpreadAndUndo(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        var player = waterPlayer(level, "diamond");
        BlockPos center = new BlockPos(6900, 120, -4500);
        BlockPos start = center.north(), end = center.south();
        BlockPos originalSource = center.east(2), renews = center.east();
        BlockPos falling = center.below(2);
        var chunks = loadTestChunks(level, center.offset(-6, 0, -6), center.offset(6, 0, 6));
        // Keep the original source behind a temporary barrier until the queued placement finishes.
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-3, -1, -2), center.offset(3, -1, 2))) {
            if (!pos.equals(center.below())) level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        }
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-3, 0, -2), center.offset(3, 0, 2))) {
            if (Math.abs(pos.getZ() - center.getZ()) == 2 || Math.abs(pos.getX() - center.getX()) == 3) {
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            }
        }
        level.setBlockAndUpdate(start, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(renews.north(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(renews.south(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(renews, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(originalSource, Blocks.WATER.defaultBlockState());
        select(player, start, end);
        require(WandServer.busy(player), "queued the flow test: " + player.lastMessage);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "created the central source"))
            .thenExecute(() -> {
                require(waterSource(level, center), "central block is a source: " + level.getBlockState(center));
                level.setBlockAndUpdate(renews, Blocks.AIR.defaultBlockState());
            }).thenWaitUntil(() -> {
                require(waterSource(level, renews), "the spread formed a new source outside the selection: "
                    + level.getBlockState(renews) + ", original " + level.getBlockState(originalSource)
                    + ", waterfall " + level.getBlockState(falling)
                    + ", ticking " + level.isPositionTickingWithEntitiesLoaded(ChunkPos.asLong(center)));
                require(level.getFluidState(falling).is(net.minecraft.tags.FluidTags.WATER), "water flowed into a lower block");
            }).thenExecute(() -> {
                require(waterSource(level, originalSource), "the original source was untouched");
                WandServer.undo(player);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "undo of the source and spread completed"))
            .thenExecute(() -> {
                require(!waterSource(level, center) && !waterSource(level, renews),
                    "undo removed the direct and renewed sources");
                require(level.getBlockState(falling).isAir(), "undo removed the water in the waterfall");
                require(waterSource(level, originalSource), "undo kept the pre-existing source");
                checkBucket(player, "spread and undo did not duplicate buckets");
            }).thenExecuteAfter(12, () -> {
                require(waterSource(level, originalSource) && !waterSource(level, renews),
                    "original water kept behaving normally without regenerating the wand source");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void selectionSurvivesMenuEdits(GameTestHelper test) {
        ServerLevel level = test.getLevel();
        BlockPos center = new BlockPos(3700, 120, -2700);
        BlockPos edge = center.east(3);
        List<ChunkPos> chunks = loadTestChunks(level, center.offset(-4, 0, -4), center.offset(4, 0, 4));
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(edge, Blocks.STONE.defaultBlockState());

        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        ItemStack stack = wand("diamond");
        player.getInventory().setItem(0, stack);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        new WandSettings(Operation.PLACE, ShapeMode.SPHERE, 1, true, 1, Extension.FULL).write(stack);
        player.setPos(center.getX() + 0.5, center.getY(), center.getZ() + 4.25);
        clickAbsolute(player, center, Direction.SOUTH);
        var original = WandItem.Anchor.get(stack, level);
        require(original != null && original.pos().equals(center), "marked the sphere center");

        var other = new TestPlayer(level);
        other.setGameMode(GameType.CREATIVE);
        other.getInventory().setItem(0, wand("diamond"));
        other.setPos(edge.getX() + 0.5, edge.getY(), edge.getZ() + 4.25);
        clickAbsolute(other, edge, Direction.SOUTH);
        var otherPoint = WandItem.Anchor.get(other.getMainHandItem(), level);
        require(otherPoint != null && otherPoint.pos().equals(edge), "second player's independent point");

        player.setPos(edge.getX() + 0.5, edge.getY(), edge.getZ() + 4.25);
        var hit = new BlockHitResult(Vec3.atCenterOf(edge).add(0, 0, 0.5), Direction.SOUTH, edge, false);
        var oldPreview = new HashSet<BlockPos>();
        preview(player, WandSettings.read(stack), center, hit, change -> oldPreview.add(change.pos()));
        require(oldPreview.contains(center.below(3)) && !oldPreview.contains(center.above()), "original hollow sphere preview");

        var menu = new WandMenu(1, player.getInventory(), 0, true);
        player.containerMenu = menu;
        require(original.equals(WandItem.Anchor.get(stack, level)), "opening the menu preserves the point");
        for (Operation operation : Operation.values()) {
            editWithPoint(player, menu, operation.ordinal(), original);
            require(WandSettings.read(stack).operation() == operation, "selected " + operation);
        }
        editWithPoint(player, menu, Operation.PLACE.ordinal(), original);
        for (ShapeMode mode : ShapeMode.values()) {
            int format = mode.ordinal() < ShapeMode.PYRAMID.ordinal() ? mode.ordinal() + 3
                : WandMenu.FIRST_NEW_FORMAT + mode.ordinal() - ShapeMode.PYRAMID.ordinal();
            editWithPoint(player, menu, format, original);
            require(WandSettings.read(stack).mode() == mode, "selected " + mode);
            if (mode.planar()) {
                for (int plane : new int[]{11, 12, 10}) editWithPoint(player, menu, plane, original);
                require(WandSettings.read(stack).planes() == 6, "plane switches applied");
                for (int plane : new int[]{10, 12, 11}) editWithPoint(player, menu, plane, original);
                require(WandSettings.read(stack).planes() == 1, "restored the XZ plane");
            }
            if (mode.geometric()) {
                editWithPoint(player, menu, WandMenu.SOLID, original);
                editWithPoint(player, menu, WandMenu.HOLLOW, original);
                if (mode.extent()) {
                    editWithPoint(player, menu, WandMenu.UPPER, original);
                    editWithPoint(player, menu, WandMenu.LOWER, original);
                    if (mode != ShapeMode.PYRAMID) editWithPoint(player, menu, WandMenu.FULL, original);
                }
                if (mode.star()) editWithPoint(player, menu, WandMenu.TIPS, original);
            }
            if (mode == ShapeMode.DIRECTION) {
                editWithPoint(player, menu, WandMenu.MORE, original);
                require(WandSettings.read(stack).length() == 2, "increased direction quantity");
                editWithPoint(player, menu, WandMenu.LESS, original);
                require(WandSettings.read(stack).length() == 1, "decreased direction quantity");
            }
        }
        player.getInventory().setItem(1, new ItemStack(Items.IRON_PICKAXE));
        require(!menu.quickMoveStack(player, WandTools.COUNT + 1).isEmpty() && menu.tools().getItem(0).is(Items.IRON_PICKAXE),
            "tool slot changed through the menu");
        editWithPoint(player, menu, WandMenu.REPAIR, original);
        player.doCloseContainer();
        require(original.equals(WandItem.Anchor.get(stack, level)), "closing with cube selected preserves the point");
        menu = new WandMenu(2, player.getInventory(), 0, true);
        player.containerMenu = menu;
        editWithPoint(player, menu, ShapeMode.SPHERE.ordinal() + 3, original);
        editWithPoint(player, menu, WandMenu.SOLID, original);
        editWithPoint(player, menu, WandMenu.UPPER, original);
        player.doCloseContainer();

        ItemStack saved = reload(test, stack);
        var marked = WandItem.Anchor.get(saved, level);
        require(original.equals(marked), "the synchronized stack carries the original center");
        var updated = WandSettings.read(saved);
        require(!updated.hollow() && updated.extension() == Extension.UPPER, "the synchronized stack carries the new options");
        var newPreview = new HashSet<BlockPos>();
        preview(player, updated, marked.pos(), hit, change -> newPreview.add(change.pos()));
        require(newPreview.contains(center.above()) && newPreview.stream().noneMatch(pos -> pos.getY() < center.getY()),
            "recalculated the solid upper hemisphere from the same center");

        clickAbsolute(player, edge, Direction.SOUTH);
        require(WandServer.busy(player) && original.equals(WandItem.Anchor.get(stack, level)), "confirmed using the original center");
        require(otherPoint.equals(WandItem.Anchor.get(other.getMainHandItem(), level)), "confirmation left the other player's point");
        var otherMenu = new WandMenu(3, other.getInventory(), 0, true);
        other.containerMenu = otherMenu;
        editWithPoint(other, otherMenu, ShapeMode.AREA.ordinal() + 3, otherPoint);
        other.doCloseContainer();
        WandServer.cancelSelection(other);
        require(WandItem.Anchor.get(other.getMainHandItem(), level) == null && other.lastMessage.equals("buildwand.selection_cancelled"),
            "air-click cancellation also clears a parked point");
        require(WandServer.busy(player), "cancelling the other player's point left the build running");

        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "upper hemisphere completed"))
            .thenExecute(() -> {
                var actual = new HashSet<BlockPos>();
                for (BlockPos pos : BlockPos.betweenClosed(center.offset(-4, -4, -4), center.offset(4, 4, 4))) {
                    if (level.getBlockState(pos).is(Blocks.GLASS)) actual.add(pos.immutable());
                }
                require(actual.equals(newPreview), "built exactly the updated preview");
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    private static void editWithPoint(TestPlayer player, WandMenu menu, int button, WandItem.Anchor original) {
        require(menu.clickMenuButton(player, button), "menu accepted button " + button);
        require(original.equals(WandItem.Anchor.get(menu.wand(), player.level())), "button " + button + " preserved the point");
    }

    public static void clearPendingSelectionWithoutCancellingActiveWork(GameTestHelper test) {
        var player = player(test);
        var wand = player.getMainHandItem();
        test.setBlock(BASE, Blocks.STONE);
        test.setBlock(BASE.east(2), Blocks.STONE);
        for (ShapeMode mode : ShapeMode.values()) {
            if (!mode.twoPoints()) continue;
            settings(player, Operation.PLACE, mode);
            click(test, player, BASE, Direction.UP);
            require(WandItem.Anchor.get(wand, player.level()).pos().equals(test.absolutePos(BASE)), "point marked for " + mode);
            player.setXRot(-90);
            require(WandItem.Anchor.get(wand, player.level()) != null, "looking up leaves the first point");
            WandServer.cancelSelection(player);
            require(WandItem.Anchor.get(wand, player.level()) == null && player.lastMessage.equals("buildwand.selection_cancelled"),
                "air-click action clears only the point for " + mode);
        }
        settings(player, Operation.PLACE, ShapeMode.FILL);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 12));
        click(test, player, BASE, Direction.UP);
        WandServer.dimensionChanged(new net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent(
            player, net.minecraft.world.level.Level.OVERWORLD, net.minecraft.world.level.Level.NETHER));
        require(WandItem.Anchor.get(wand, player.level()) == null, "dimension transition clears a saved point");
        click(test, player, BASE, Direction.UP);
        click(test, player, BASE.east(2), Direction.UP);
        require(WandItem.Anchor.get(wand, player.level()) != null && WandServer.busy(player), "confirmed selection is active");
        WandServer.cancelSelection(player);
        require(WandServer.busy(player), "air click leaves the confirmed operation active");
        test.runAtTickTime(12, () -> {
            test.assertBlockPresent(Blocks.GLASS, BASE.east());
            require(!WandServer.busy(player), "operation completed");
            test.succeed();
        });
    }

    public static void placeThroughMobsButNotOtherBlockers(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 12));
        settings(player, Operation.PLACE, ShapeMode.FILL);
        BlockPos start = test.absolutePos(BASE);
        BlockPos end = start.east(5);
        level.setBlockAndUpdate(start, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(start.east(4), Blocks.GOLD_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());

        var villager = EntityType.VILLAGER.create(level, EntitySpawnReason.COMMAND);
        var zombie = EntityType.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
        var stand = EntityType.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
        var entities = List.of(villager, zombie, stand);
        for (int i = 0; i < entities.size(); i++) {
            var entity = entities.get(i);
            Vec3 center = Vec3.atBottomCenterOf(start.east(i + 1));
            entity.setPos(center.x, center.y, center.z);
            entity.setNoGravity(true);
            entity.invulnerableTime = 120;
            entity.blocksBuilding = true;
            level.addFreshEntity(entity);
        }
        villager.setNoAi(true);
        zombie.setNoAi(true);

        select(player, start, end);
        test.runAtTickTime(12, () -> {
            require(level.getBlockState(start.east()).is(Blocks.GLASS) && level.getBlockState(start.east(2)).is(Blocks.GLASS),
                "normal placements through both mobs");
            require(level.getBlockState(start.east(3)).isAir(), "non-mob collision is still blocked");
            require(level.getBlockState(start.east(4)).is(Blocks.GOLD_BLOCK), "existing block is preserved");
            require(villager.isAlive() && zombie.isAlive() && villager.blocksBuilding && zombie.blocksBuilding,
                "neither mob was removed and both collision flags were restored");
            require(player.getOffhandItem().getCount() == 10 && WandItem.wear(player.getMainHandItem()) == 2,
                "charged only for the two placed blocks");
            entities.forEach(net.minecraft.world.entity.Entity::discard);
            test.succeed();
        });
    }

    public static void placeThroughTheCenterOfAllSixFaces(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setGameMode(GameType.CREATIVE);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        new WandSettings(Operation.PLACE, ShapeMode.DIRECTION, 1, false, 25, Extension.FULL).write(player.getMainHandItem());
        BlockPos center = new BlockPos(700, 180, 700);
        var chunks = loadTestChunks(level, center.offset(-25, 0, -25), center.offset(25, 0, 25));
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        var sequence = test.startSequence();
        for (Direction face : Direction.values()) {
            sequence.thenExecute(() -> {
                for (int i = 1; i <= 25; i++) {
                    level.setBlock(center.relative(face.getOpposite(), i), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
                player.setPos(center.getX() + 0.5, center.getY() + 1.1, center.getZ() + 0.5);
                clickAbsolute(player, center, face);
                require(WandServer.busy(player), "direction queued " + face);
            }).thenWaitUntil(() -> require(!WandServer.busy(player), "direction finished " + face))
                .thenExecute(() -> {
                    for (int i = 1; i <= 25; i++) {
                        require(level.getBlockState(center.relative(face.getOpposite(), i)).is(Blocks.GLASS),
                            "full center path " + face + " step " + i);
                    }
                    require(level.getBlockState(center).is(Blocks.STONE), "clicked block remained intact");
                });
        }
        sequence.thenExecute(() -> unloadTestChunks(level, chunks)).thenSucceed();
    }

    public static void radius75BuildReachesBothEndsAndPreservesTheClickedBlock(GameTestHelper test) {
        var level = test.getLevel();
        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("netherite"));
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS));
        var settings = new WandSettings(Operation.PLACE, ShapeMode.SPHERE, 1, true, 1, Extension.FULL);
        settings.write(player.getMainHandItem());
        BlockPos center = new BlockPos(240, 120, 0);
        BlockPos clicked = center.south(75);
        var hit = new BlockHitResult(Vec3.atCenterOf(clicked), Direction.UP, clicked, false);
        var chunks = loadTestChunks(level, center.offset(-76, 0, -76), center.offset(76, 0, 76));
        var positions = Selection.positions(level, settings, center, hit, Direction.NORTH);
        int shell = 0;
        while (positions.hasNext()) {
            BlockPos pos = positions.next();
            if (pos == null) continue;
            shell++;
            if (!level.getBlockState(pos).isAir()) level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        int expected = shell;
        level.setBlockAndUpdate(center, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(clicked, Blocks.GOLD_BLOCK.defaultBlockState());
        var predicted = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        preview(player, settings, center, hit, change -> {
            if (change.scheduled()) require(predicted.add(change.pos().asLong()), "duplicate radius-75 preview position");
        });
        require(predicted.size() == expected - 1, "one occupied block omitted from the radius-75 preview");
        select(player, center, clicked);
        player.setPos(center.getX() + 0.5, 240, 0.5);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "finished radius-75 shell"))
            .thenExecute(() -> {
                var check = Selection.positions(level, settings, center, hit, Direction.NORTH);
                int placed = 0;
                while (check.hasNext()) {
                    BlockPos pos = check.next();
                    if (pos == null) continue;
                    boolean hasGlass = level.getBlockState(pos).is(Blocks.GLASS);
                    require(hasGlass == predicted.contains(pos.asLong()), "radius-75 change differs from preview at " + pos);
                    if (hasGlass) placed++;
                }
                require(expected == 59_010 && placed == expected - 1, "complete shell except for occupied gold marker");
                for (Direction face : Direction.values()) {
                    BlockPos outer = center.relative(face, 75);
                    require(level.getBlockState(outer).is(face == Direction.SOUTH ? Blocks.GOLD_BLOCK : Blocks.GLASS),
                        "radius 75 is inclusive toward " + face);
                    require(level.getBlockState(center.relative(face, 76)).isAir(), "no growth past radius 75");
                    Direction tangent = face.getAxis().isVertical() ? Direction.EAST : Direction.UP;
                    require(level.getBlockState(outer.relative(tangent, 8)).is(Blocks.GLASS)
                        && level.getBlockState(outer.relative(tangent, 9)).isAir(), "flat radius-75 cap on " + face);
                }
                unloadTestChunks(level, chunks);
            }).thenSucceed();
    }

    public static void previewMatchesEveryOperationAndShape(GameTestHelper test) {
        var level = test.getLevel();
        var player = new TestPlayer(level);
        player.setGameMode(GameType.CREATIVE);
        player.getInventory().setItem(0, wand("wooden"));
        BlockPos origin = new BlockPos(2300, 200, 2500);
        BlockPos low = origin.offset(-3, -3, -3), high = origin.offset(3, 3, 3);
        var chunks = loadTestChunks(level, low, high);
        var sequence = test.startSequence();
        for (Operation operation : Operation.values()) {
            for (ShapeMode mode : ShapeMode.values()) {
                if (!mode.geometric()) {
                    checkPreviewCase(sequence, player, origin, low, high,
                        new WandSettings(operation, mode, 1, false, 3, Extension.FULL));
                    continue;
                }
                for (int planes = 1; planes <= (mode.planar() ? 7 : 1); planes++) {
                    for (boolean hollow : new boolean[]{false, true}) {
                        for (Extension extension : Extension.values()) {
                            checkPreviewCase(sequence, player, origin, low, high,
                                new WandSettings(operation, mode, planes, hollow, 3, extension));
                        }
                    }
                }
            }
        }
        sequence.thenExecute(() -> unloadTestChunks(level, chunks)).thenSucceed();
    }

    private static void checkPreviewCase(net.minecraft.gametest.framework.GameTestSequence sequence, TestPlayer player,
                                         BlockPos origin, BlockPos low, BlockPos high, WandSettings settings) {
        var level = player.level();
        var before = new HashMap<BlockPos, BlockState>();
        var predicted = new HashMap<BlockPos, BlockState>();
        sequence.thenExecute(() -> {
            settings.write(player.getMainHandItem());
            boolean place = settings.operation() == Operation.PLACE;
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(
                settings.operation() == Operation.DESTROY ? Items.STONE : Items.GLASS));
            for (BlockPos pos : BlockPos.betweenClosed(low, high)) {
                int mix = pos.getX() + 2 * pos.getY() + 3 * pos.getZ();
                Block material = place ? mix % 7 == 0 ? Blocks.GOLD_BLOCK : Blocks.AIR
                    : mix % 7 == 0 ? Blocks.GOLD_BLOCK : mix % 5 == 0 ? Blocks.AIR : Blocks.STONE;
                if (settings.mode() == ShapeMode.AREA) {
                    material = pos.getY() == origin.getY() && pos.getX() < origin.getX() + 2
                        ? material == Blocks.GOLD_BLOCK ? material : Blocks.STONE : Blocks.AIR;
                }
                level.setBlock(pos, material.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            BlockPos end = settings.mode().twoPoints() ? origin.offset(2, 1, 2) : origin;
            level.setBlockAndUpdate(origin, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());
            for (BlockPos pos : BlockPos.betweenClosed(low, high)) before.put(pos.immutable(), level.getBlockState(pos));
            var face = settings.mode() == ShapeMode.DIRECTION ? Direction.NORTH : Direction.UP;
            Vec3 point = Vec3.atCenterOf(end).add(face == Direction.NORTH ? new Vec3(0.3, 0, -0.5) : new Vec3(0, 0.5, 0));
            var hit = new BlockHitResult(point, face, end, false);
            if (settings.mode().twoPoints()) {
                player.setPos(origin.getX() + 0.5, origin.getY() + 1.1, origin.getZ() + 0.5);
                clickAbsolute(player, origin, Direction.UP);
            }
            player.setPos(end.getX() + 0.5, end.getY() + 1.1, end.getZ() + 0.5);
            preview(player, settings, origin, hit, change -> {
                if (change.scheduled()) {
                    require(predicted.put(change.pos(), change.after() == null ? Blocks.AIR.defaultBlockState() : change.after()) == null,
                        "preview emitted a duplicated block for " + settings + " at " + change.pos());
                }
            });
            require(!predicted.isEmpty(), "fixture exposes blocks for " + settings);
            WandServer.activate(player, hit);
            require(WandServer.busy(player), "queued " + settings);
        }).thenWaitUntil(() -> require(!WandServer.busy(player), "completed " + settings)).thenExecute(() -> {
            var actual = new HashMap<BlockPos, BlockState>();
            before.forEach((pos, state) -> {
                if (level.getBlockState(pos) != state) actual.put(pos, level.getBlockState(pos));
            });
            require(actual.equals(predicted), "preview differs from the actual coordinates or states for " + settings
                + ": predicted=" + predicted.keySet() + ", actual=" + actual.keySet());
        });
    }

    public static void previewTracksBlockedPositionsAndBatchLimit(GameTestHelper test) {
        var level = test.getLevel();
        var player = player(test);
        player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.GLASS, 2));
        BlockPos first = test.absolutePos(BASE), end = first.east(5);
        level.setBlockAndUpdate(first, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(end, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(first.east(), Blocks.STONE.defaultBlockState());
        var settings = new WandSettings(Operation.PLACE, ShapeMode.FILL, 1, false, 1, Extension.FULL);
        settings.write(player.getMainHandItem());
        var hit = new BlockHitResult(Vec3.atCenterOf(end).add(0, 0.5, 0), Direction.UP, end, false);
        var old = preview(player, settings, first, hit, change -> {});
        require(old.processable == 2 && old.eligible == 3, "observed the requested cells outside the available batch");
        level.setBlockAndUpdate(first.east(), Blocks.AIR.defaultBlockState());
        require(old.inputsChanged(512), "a previously occupied position invalidates the cached plan");
        var scheduled = new HashSet<BlockPos>();
        var deferred = new HashSet<BlockPos>();
        preview(player, settings, first, hit, change -> (change.scheduled() ? scheduled : deferred).add(change.pos()));
        require(scheduled.size() == 2 && deferred.size() == 2, "the updated preview distinguishes the current batch");
        select(player, first, end);
        test.startSequence().thenWaitUntil(() -> require(!WandServer.busy(player), "completed material-limited build"))
            .thenExecute(() -> {
                for (BlockPos pos : scheduled) require(level.getBlockState(pos).is(Blocks.GLASS), "built " + pos);
                for (BlockPos pos : deferred) require(level.getBlockState(pos).isAir(), "deferred " + pos);
            }).thenSucceed();
    }

    private static PreviewPlan preview(TestPlayer player, WandSettings settings, BlockPos origin,
                                       BlockHitResult hit, Consumer<PreviewPlan.Change> emit) {
        var wand = player.getMainHandItem();
        var material = settings.operation() == Operation.DESTROY || MaterialPalette.active(player, wand, settings.operation()).enabled()
            ? ItemStack.EMPTY
            : Materials.choose(player, player.level().getBlockState(hit.getBlockPos()), settings.operation());
        int limit = Materials.batchLimit(player, wand, ((WandItem) wand.getItem()).capacity, material);
        var plan = new PreviewPlan(player, settings, origin, hit, wand, material, limit, Materials.Orientation.capture(player), false);
        while (!plan.done) plan.advance(65_536, Long.MAX_VALUE, emit);
        return plan;
    }

    public static void diagonalEndpointUsesItsDistanceWithTheVoxelMargin(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos origin = new BlockPos(0, 120, 0);
        for (ShapeMode mode : new ShapeMode[]{ShapeMode.CIRCLE, ShapeMode.SPHERE, ShapeMode.SQUARE, ShapeMode.CUBE}) {
            for (int plane : new int[]{1, 2, 4, 7}) {
                BlockPos delta = plane == 2 ? new BlockPos(8, 3, 0)
                    : plane == 4 ? new BlockPos(0, 3, 8) : new BlockPos(8, 0, -3);
                BlockPos end = origin.offset(delta);
                var hit = new BlockHitResult(Vec3.atCenterOf(end), Direction.UP, end, false);
                for (boolean hollow : new boolean[]{false, true}) {
                    var full = new WandSettings(Operation.PLACE, mode, plane, hollow, 1, Extension.FULL);
                    Set<BlockPos> points = geometry(level, origin, hit, full);
                    require(points.contains(delta) && points.contains(delta.multiply(-1)), "inclusive symmetric endpoints " + full);
                    boolean rounded = mode == ShapeMode.CIRCLE || mode == ShapeMode.SPHERE;
                    int edge = rounded ? (int) (Math.sqrt(73) + 0.5) : 8;
                    Direction axis = plane == 4 ? Direction.SOUTH : Direction.EAST;
                    require(points.contains(BlockPos.ZERO.relative(axis, edge))
                        && !points.contains(BlockPos.ZERO.relative(axis, edge + 1)), "exact axial extent " + full);
                    var upper = new WandSettings(Operation.PLACE, mode, plane, hollow, 1, Extension.UPPER);
                    var lower = new WandSettings(Operation.PLACE, mode, plane, hollow, 1, Extension.LOWER);
                    var combined = geometry(level, origin, hit, upper);
                    combined.addAll(geometry(level, origin, hit, lower));
                    require(combined.equals(points), "halves preserve the exact full boundary " + full);
                }
            }
        }
        test.succeed();
    }

    public static void roundedShapesHaveSymmetricCapsAndTheSameSolidAndHollowExterior(GameTestHelper test) {
        var level = test.getLevel();
        BlockPos origin = new BlockPos(0, 120, 0);
        for (ShapeMode mode : new ShapeMode[]{ShapeMode.CIRCLE, ShapeMode.SPHERE}) {
            boolean planar = mode == ShapeMode.CIRCLE;
            for (int radius : new int[]{1, 2, 3, 7, 16, planar ? 75 : 20}) {
                BlockPos end = origin.east(radius);
                var hit = new BlockHitResult(Vec3.atCenterOf(end), Direction.UP, end, false);
                var filled = new WandSettings(Operation.PLACE, mode, 2, false, 1, Extension.FULL);
                var hollow = new WandSettings(Operation.PLACE, mode, 2, true, 1, Extension.FULL);
                Set<BlockPos> solid = geometry(level, origin, hit, filled);
                Set<BlockPos> shell = geometry(level, origin, hit, hollow);
                for (int x = -radius - 1; x <= radius + 1; x++) {
                    for (int y = -radius - 1; y <= radius + 1; y++) {
                        int depth = planar ? 0 : radius + 1;
                        for (int z = -depth; z <= depth; z++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            boolean expected = x*x + y*y + z*z <= (radius + 0.5) * (radius + 0.5);
                            require(solid.contains(pos) == expected, "voxel-center margin and symmetry");
                            boolean boundary = expected && java.util.Arrays.stream(Direction.values())
                                .filter(face -> !planar || face.getAxis() != Direction.Axis.Z)
                                .anyMatch(face -> !solid.contains(pos.relative(face)));
                            require(shell.contains(pos) == boundary, "hollow shape shares the filled boundary");
                        }
                    }
                }
                int width = (int) Math.sqrt(radius);
                require(shell.contains(new BlockPos(radius, width, 0)) && shell.contains(new BlockPos(-radius, -width, 0)),
                    "both caps have connected blocks along the axial plane");
            }
        }
        test.succeed();
    }

    public static void geometryAndNineDirections(GameTestHelper test) {
        BlockPos origin = test.absolutePos(BASE);
        require(WandLayout.FORMAT_ORDER.equals(java.util.List.of(ShapeMode.FILL, ShapeMode.AREA, ShapeMode.DIRECTION,
            ShapeMode.CIRCLE, ShapeMode.SPHERE, ShapeMode.SQUARE, ShapeMode.CUBE)), "visual format order");
        for (ShapeMode mode : new ShapeMode[]{ShapeMode.CIRCLE, ShapeMode.SQUARE, ShapeMode.SPHERE, ShapeMode.CUBE}) {
            for (boolean hollow : new boolean[]{false, true}) {
                for (int planes : new int[]{1, 2, 4, 7}) {
                    var settings = new WandSettings(Operation.PLACE, mode, planes, hollow, 1, Extension.FULL);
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
            Vec3 n = Vec3.atLowerCornerOf(face.getUnitVec3i());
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
