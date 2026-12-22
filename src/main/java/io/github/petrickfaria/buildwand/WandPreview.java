package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.joml.Matrix4f;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.items.ItemStackHandler;

import java.util.Iterator;
import java.util.List;
import java.util.Objects;

final class WandPreview {
    private static Scan scan;
    private static Component hint;

    private record PlacementKey(Direction face, List<Direction> nearest, int half, int rotation) {
        static PlacementKey of(ItemStack material, BlockHitResult hit, Materials.Orientation orientation) {
            if (!(material.getItem() instanceof BlockItem block) || block.getClass() == BlockItem.class
                && block.getBlock().getClass() == Block.class) return null;
            Vec3 local = hit.getLocation().subtract(Vec3.atCenterOf(hit.getBlockPos()));
            int half = (local.x > 0 ? 1 : 0) | (local.y > 0 ? 2 : 0) | (local.z > 0 ? 4 : 0);
            boolean rotates = block.getBlock().getStateDefinition().getProperty("rotation") != null;
            int rotation = rotates ? Mth.floor(orientation.rotation() / 22.5F + 0.5F) & 15 : 0;
            return new PlacementKey(hit.getDirection(), List.of(orientation.nearest()), half, rotation);
        }
    }

    private record Key(Level level, BlockPos origin, BlockPos end, long radiusLimit, Direction surfaceFace,
                       BlockPos step, PlacementKey placement, WandSettings settings, int limit,
                       ItemStack material, boolean creative, CompoundTag tools, BlockItem filter) {
        boolean matches(Key key) {
            return canReuse(key) && Objects.equals(placement, key.placement) && sameGeometry(key);
        }

        boolean sameGeometry(Key key) {
            return Objects.equals(end, key.end) && radiusLimit == key.radiusLimit
                && surfaceFace == key.surfaceFace && Objects.equals(step, key.step);
        }

        boolean canReuse(Key key) {
            return level == key.level && Objects.equals(origin, key.origin)
                && settings.equals(key.settings) && limit == key.limit && creative == key.creative && filter == key.filter
                && ItemStack.matches(material, key.material) && Objects.equals(tools, key.tools);
        }

        Key snapshot() {
            return new Key(level, origin, end, radiusLimit, surfaceFace, step, placement, settings, limit, material,
                creative, tools == null ? null : tools.copy(), filter);
        }
    }

    static void reset() {
        if (scan != null) scan.mesh.close();
        scan = null;
        hint = null;
    }

    private static WandItem.Anchor anchor(Player player, ItemStack wand, WandSettings settings) {
        if (!settings.mode().twoPoints()) return null;
        WandItem.Anchor anchor = WandItem.Anchor.get(wand, player.level());
        return anchor != null && anchor.valid(player.level()) ? anchor : null;
    }

    static BlockHitResult validTarget(Minecraft game) {
        if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos pos = hit.getBlockPos();
        return game.level.hasChunkAt(pos) && !game.level.isOutsideBuildHeight(pos)
            && game.level.getWorldBorder().isWithinBounds(pos) && !game.level.getBlockState(pos).isAir() ? hit : null;
    }

    private static void update(Minecraft game, WandItem tier, BlockHitResult target, WandSettings settings,
                               WandItem.Anchor marker) {
        hint = null;
        if (settings.mode().twoPoints() && marker == null) {
            reset();
            hint = BuildWand.tr("first");
            return;
        }
        if (target == null) return;
        Player player = game.player;
        ItemStack wand = player.getMainHandItem();
        BlockPos origin = marker == null ? target.getBlockPos() : marker.pos();
        boolean destroy = settings.operation() == Operation.DESTROY;
        boolean place = settings.operation() == Operation.PLACE;
        ItemStack material = destroy ? ItemStack.EMPTY
            : Materials.choose(player, player.level().getBlockState(target.getBlockPos()));
        if (!destroy && material.isEmpty()) hint = BuildWand.tr("invalid_material");
        int limit = player.isCreative() ? tier.capacity : Math.min(tier.capacity, WandItem.remaining(wand));
        if (limit <= 0) hint = BuildWand.tr("depleted");
        if (!player.isCreative() && !destroy) limit = Math.min(limit, Materials.count(player, material));

        var orientation = Materials.Orientation.capture(player);
        var mode = settings.mode();
        BlockPos pos = target.getBlockPos();
        BlockPos step = null;
        if (mode == ShapeMode.DIRECTION) {
            int[] cell = Selection.cell(target, orientation.horizontal());
            step = Selection.lineStep(target.getDirection(), orientation.horizontal(), place, cell[0], cell[1]);
        }
        long radiusLimit = mode.geometric() ? Selection.voxelLimit(settings, Selection.squaredRadius(settings,
            pos.subtract(origin))) : 0;
        Key key = new Key(player.level(), origin, mode.geometric() ? null : pos, radiusLimit,
            mode == ShapeMode.AREA ? target.getDirection() : null, step, PlacementKey.of(material, target, orientation),
            settings, limit, material, player.isCreative(), !place ? WandItem.data(wand).getCompound("Tools").orElse(null) : null,
            destroy ? Materials.destructionFilter(player.getOffhandItem()) : null);
        int chunks = game.level.getChunkSource().getLoadedChunksCount();
        boolean changed = scan != null && scan.key.level == key.level && scan.worldChanged();
        boolean loadedMore = scan != null && scan.done && scan.unknown && scan.chunks != chunks;
        if (scan == null || !scan.key.matches(key) || changed || loadedMore
            || scan.done && scan.eligible == 0 && player.level().getLevelData().getGameTime() >= scan.startTick + 40) {
            PreviewMesh reuse = null;
            if (scan != null) {
                if (!changed && mode.twoPoints() && scan.key.canReuse(key)) {
                    reuse = scan.mesh;
                    if (!scan.key.sameGeometry(key)) reuse.retain(Selection.footprint(player.level(), settings, origin, pos));
                } else {
                    scan.mesh.close();
                }
            }
            scan = new Scan(player, target, key.snapshot(), wand, orientation, chunks, reuse);
        }
        scan.advance(player);
        scan.mesh.bake(game);
    }

    private static final class Scan {
        final Key key;
        final BlockHitResult target;
        final Iterator<BlockPos> positions;
        final List<PreviewGeometry.Edge> guide;
        final MaterialPlan plan;
        final PreviewMesh mesh;
        final boolean recheckPlacement;
        final int chunks;
        final long startTick;
        private long lastValidation;
        long selected;
        long eligible;
        int processable;
        boolean done;
        boolean unknown;

        Scan(Player player, BlockHitResult target, Key key, ItemStack wand, Materials.Orientation orientation,
             int chunks, PreviewMesh reuse) {
            this.key = key;
            this.target = target;
            this.chunks = chunks;
            startTick = lastValidation = player.level().getLevelData().getGameTime();
            positions = Selection.positions(player.level(), key.settings, key.origin, target, orientation.horizontal());
            guide = PreviewGeometry.guide(key.settings, key.origin, target.getBlockPos(), player.level().getMinY(),
                player.level().getMaxY() + 1, key.limit);
            plan = new MaterialPlan(wand, key, orientation);
            mesh = reuse == null ? new PreviewMesh(player.level(), key.settings.operation()) : reuse;
            recheckPlacement = reuse != null && key.placement != null;
        }

        boolean worldChanged() {
            long tick = key.level.getLevelData().getGameTime();
            if (tick == lastValidation) return false;
            lastValidation = tick;
            return mesh.changed(512, key.surfaceFace, key.origin);
        }

        void advance(Player player) {
            if (done) return;
            Level level = player.level();
            int budget = 65_536;
            long deadline = System.nanoTime() + 4_000_000;
            Operation operation = key.settings.operation();
            boolean place = operation == Operation.PLACE;
            boolean areaDestroy = operation == Operation.DESTROY && key.settings.mode() == ShapeMode.AREA;
            while (budget-- > 0 && System.nanoTime() < deadline && positions.hasNext()) {
                BlockPos pos = positions.next();
                if (pos == null || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) continue;
                if (!level.hasChunkAt(pos)) {
                    unknown = true;
                    Selection.skipUnloadedRun(positions, pos);
                    continue;
                }
                selected++;
                BlockState current = level.getBlockState(pos);
                if (place != current.isAir() || !Materials.supported(current)
                    || !Materials.matchesDestructionFilter(current, key.filter)) continue;

                boolean scheduled = processable < key.limit;
                int tool = -1;
                if (!place && !key.creative) {
                    if (current.getDestroySpeed(level, pos) < 0) continue;
                    if (scheduled) tool = Materials.tool(plan.tools, current, level, pos);
                    scheduled &= tool >= 0;
                    if (!scheduled && Materials.tool(plan.originalTools, current, level, pos) < 0) continue;
                }
                BlockState after = null;
                if (operation != Operation.DESTROY) {
                    if (!recheckPlacement) after = mesh.placementAt(pos, current);
                    if (after == null) {
                        after = Materials.placement(Materials.context(player, pos, target, key.material, plan.orientation), place);
                    }
                    if (after == null || after == current) {
                        if (recheckPlacement) mesh.remove(pos);
                        continue;
                    }
                }
                eligible++;
                if (scheduled) {
                    processable++;
                    if (tool >= 0 && current.getDestroySpeed(level, pos) != 0) plan.useTool(tool);
                }
                if (!areaDestroy || scheduled) mesh.add(pos, current, after, scheduled);
            }
            done = !positions.hasNext();
        }
    }

    private static final class MaterialPlan {
        final Materials.Orientation orientation;
        final ItemStackHandler tools;
        final ItemStackHandler originalTools;
        final int[] uses = new int[9];

        MaterialPlan(ItemStack wand, Key key, Materials.Orientation orientation) {
            this.orientation = orientation;
            tools = WandItem.tools(wand.copy(), key.level.registryAccess());
            originalTools = key.creative || key.settings.operation() == Operation.PLACE
                ? tools : WandItem.tools(wand.copy(), key.level.registryAccess());
            for (int i = 0; i < tools.getSlots(); i++) {
                ItemStack tool = tools.getStackInSlot(i);
                uses[i] = tool.isDamageableItem() ? tool.getMaxDamage() - tool.getDamageValue() : Integer.MAX_VALUE;
            }
        }

        void useTool(int slot) {
            if (--uses[slot] == 0) tools.setStackInSlot(slot, ItemStack.EMPTY);
        }
    }

    static void hud(GuiGraphicsExtractor graphics) {
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        Minecraft game = Minecraft.getInstance();
        if (game.gui.screen() != null || game.gui.hud.isHidden() || game.player == null) return;
        Component text = hint;
        if (text == null && scan != null && validTarget(game) != null) {
            String pending = scan.done ? "" : "+";
            String possible = scan.processable < scan.key.limit ? pending : "";
            text = BuildWand.tr("preview", scan.selected + pending, scan.processable + possible);
            if (scan.eligible > scan.processable && !areaDestroy(scan.key.settings)) {
                graphics.centeredText(game.font, BuildWand.tr("preview_deferred"),
                    width / 2, height - 86, 0xFFBDCDFF);
            }
        }
        if (text != null) graphics.centeredText(game.font, text, width / 2, height - 76, 0xFFFFFFFF);
    }

    static void draw(CameraRenderState cameraState, RenderTarget target) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.player.isSpectator() || game.gui.screen() != null || game.gui.hud.isHidden()
            || !(game.player.getMainHandItem().getItem() instanceof WandItem tier)) {
            reset();
            return;
        }
        Player player = game.player;
        WandSettings settings = WandSettings.read(player.getMainHandItem());
        BlockHitResult aim = validTarget(game);
        var marker = anchor(player, player.getMainHandItem(), settings);
        update(game, tier, aim, settings, marker);
        boolean showMesh = scan != null && aim != null;
        Vec3 camera = cameraState.pos;
        if (showMesh) scan.mesh.draw(target, cameraState, (game.options.getEffectiveRenderDistance() + 1) * 16.0);
        if (areaDestroy(settings)) return;

        var layer = PreviewRenderTypes.OUTLINES;
        PoseStack pose = new PoseStack();
        try (var storage = new ByteBufferBuilder(8192)) {
            BufferBuilder lines = new BufferBuilder(storage, layer.primitiveTopology(), layer.format());
            if (showMesh && (scan.eligible > scan.processable || scan.unknown)) {
                pose.pushPose();
                pose.translate(-camera.x, -camera.y, -camera.z);
                for (PreviewGeometry.Edge edge : scan.guide) {
                    segment(pose, lines, edge.from(), edge.to(), 0.75F, 0.82F, 1F, 2F);
                }
                pose.popPose();
            }
            if (aim != null && settings.mode() == ShapeMode.DIRECTION) {
                pose.pushPose();
                pose.translate(-camera.x, -camera.y, -camera.z);
                grid(pose, lines, aim, player.getDirection(), settings.operation() == Operation.PLACE);
                pose.popPose();
            }
            if (aim != null && (marker == null || !marker.pos().equals(aim.getBlockPos()))) {
                outline(pose, lines, player, aim.getBlockPos(), camera, marker == null ? tier.outlineColor : 0xFFFFFF);
            }
            if (marker != null) outline(pose, lines, player, marker.pos(), camera, tier.outlineColor);
            try (var buffer = PreviewRenderTypes.upload(lines, null)) {
                if (buffer == null) return;
                try (var pass = PreviewRenderTypes.begin(target, layer, buffer.count())) {
                    buffer.draw(pass, layer, new Matrix4f(cameraState.viewRotationMatrix));
                }
            }
        }
    }

    private static boolean areaDestroy(WandSettings settings) {
        return settings.mode() == ShapeMode.AREA && settings.operation() == Operation.DESTROY;
    }

    private static void outline(PoseStack pose, VertexConsumer lines, Player player, BlockPos pos, Vec3 camera, int rgb) {
        Level level = player.level();
        var shape = level.hasChunkAt(pos)
            ? level.getBlockState(pos).getShape(level, pos, CollisionContext.of(player)) : Shapes.block();
        double inset = 0.004;
        pose.pushPose();
        pose.translate(pos.getX() - camera.x - inset, pos.getY() - camera.y - inset, pos.getZ() - camera.z - inset);
        pose.scale((float) (1 + 2 * inset), (float) (1 + 2 * inset), (float) (1 + 2 * inset));
        drawShape(pose, lines, shape, (rgb >> 16 & 255) / 255F, (rgb >> 8 & 255) / 255F, (rgb & 255) / 255F, 5F);
        pose.popPose();
    }

    static void drawShape(PoseStack pose, VertexConsumer lines, VoxelShape shape, float red, float green, float blue, float width) {
        (shape.isEmpty() ? Shapes.block() : shape).forAllEdges((x1, y1, z1, x2, y2, z2) ->
            segment(pose, lines, new Vec3(x1, y1, z1), new Vec3(x2, y2, z2), red, green, blue, width));
    }

    private static void grid(PoseStack pose, VertexConsumer lines, BlockHitResult hit, Direction facing, boolean place) {
        Direction face = hit.getDirection();
        Vec3 normal = Vec3.atLowerCornerOf(face.getUnitVec3i());
        Vec3 up = Selection.up(face, facing);
        Vec3 right = up.cross(normal);
        Vec3 center = Vec3.atCenterOf(hit.getBlockPos()).add(normal.scale(0.508));
        for (int i = 1; i < 3; i++) {
            double k = -0.5 + i / 3.0;
            gridLine(pose, lines, center.add(up.scale(k)).subtract(right.scale(0.5)),
                center.add(up.scale(k)).add(right.scale(0.5)), false);
            gridLine(pose, lines, center.add(right.scale(k)).subtract(up.scale(0.5)),
                center.add(right.scale(k)).add(up.scale(0.5)), false);
        }
        int[] cell = Selection.cell(hit, facing);
        for (int column = -1; column <= 1; column++) {
            for (int row = -1; row <= 1; row++) {
                Vec3 middle = center.add(right.scale(column / 3.0)).add(up.scale(row / 3.0));
                boolean selected = cell[0] == column && cell[1] == row;
                Vec3 step = Vec3.atLowerCornerOf(Selection.lineStep(face, facing, place, column, row));
                Vec3 direction = step.subtract(normal.scale(step.dot(normal)));
                if (direction.lengthSqr() == 0) {
                    // The cross in a diamond denotes a path into the face.
                    frame(pose, lines, middle, right.add(up).normalize(), up.subtract(right).normalize(), 0.064, selected);
                    gridLine(pose, lines, middle.subtract(right.add(up).scale(0.033)),
                        middle.add(right.add(up).scale(0.033)), selected);
                    gridLine(pose, lines, middle.subtract(right.subtract(up).scale(0.033)),
                        middle.add(right.subtract(up).scale(0.033)), selected);
                } else {
                    Vec3 axis = direction.normalize();
                    Vec3 tip = middle.add(axis.scale(0.089));
                    Vec3 back = tip.subtract(axis.scale(0.054));
                    Vec3 side = axis.cross(normal).scale(0.041);
                    gridLine(pose, lines, middle.subtract(axis.scale(0.081)), tip, selected);
                    gridLine(pose, lines, tip, back.add(side), selected);
                    gridLine(pose, lines, tip, back.subtract(side), selected);
                }
                if (selected) frame(pose, lines, middle, right, up, 0.161, true);
            }
        }
    }

    private static void frame(PoseStack pose, VertexConsumer lines, Vec3 center, Vec3 u, Vec3 v,
                              double radius, boolean selected) {
        Vec3 a = u.scale(radius), b = v.scale(radius);
        Vec3 first = center.subtract(a).subtract(b);
        Vec3 second = center.add(a).subtract(b);
        Vec3 third = center.add(a).add(b);
        Vec3 fourth = center.subtract(a).add(b);
        gridLine(pose, lines, first, second, selected);
        gridLine(pose, lines, second, third, selected);
        gridLine(pose, lines, third, fourth, selected);
        gridLine(pose, lines, fourth, first, selected);
    }

    private static void gridLine(PoseStack pose, VertexConsumer lines, Vec3 a, Vec3 b, boolean selected) {
        segment(pose, lines, a, b, selected ? 1F : 0.85F, selected ? 0.90F : 0.85F, selected ? 0.12F : 0.85F, 2F);
    }

    private static void segment(PoseStack pose, VertexConsumer lines, Vec3 a, Vec3 b, float r, float g, float blue, float width) {
        Vec3 normal = b.subtract(a).normalize();
        var transform = pose.last();
        lines.addVertex(transform.pose(), (float) a.x, (float) a.y, (float) a.z).setColor(r, g, blue, 1F)
            .setNormal(transform, (float) normal.x, (float) normal.y, (float) normal.z).setLineWidth(width);
        lines.addVertex(transform.pose(), (float) b.x, (float) b.y, (float) b.z).setColor(r, g, blue, 1F)
            .setNormal(transform, (float) normal.x, (float) normal.y, (float) normal.z).setLineWidth(width);
    }
}
