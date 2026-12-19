package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.items.ItemStackHandler;

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

final class WandPreview {
    private static final BufferBuilder MODELS = new BufferBuilder(262_144);
    private static final BufferBuilder LINES = new BufferBuilder(65_536);
    private static Scan scan;
    private static Component hint;

    private record Key(Level level, BlockPos pos, BlockPos anchor, Direction face, Direction orientation,
                       int cursor, int pitch, WandSettings settings, int limit, ItemStack material,
                       boolean creative, CompoundTag tools, BlockItem filter) {
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key k)) return false;
            return level == k.level && pos.equals(k.pos) && Objects.equals(anchor, k.anchor)
                && face == k.face && orientation == k.orientation && cursor == k.cursor && pitch == k.pitch
                && settings.equals(k.settings) && limit == k.limit && creative == k.creative
                && filter == k.filter && ItemStack.matches(material, k.material) && Objects.equals(tools, k.tools);
        }

        @Override public int hashCode() {
            return Objects.hash(level, pos, anchor, face, orientation, cursor, pitch, settings, limit,
                material.getItem(), material.getTag(), creative, tools, filter);
        }
    }

    static void reset() {
        if (scan != null) scan.mesh.close();
        scan = null;
        hint = null;
    }

    private static WandItem.Anchor anchor(Player player, ItemStack wand, WandSettings settings) {
        if (!settings.mode().twoPoints()) return null;
        WandItem.Anchor anchor = WandItem.Anchor.get(wand, player.level);
        return anchor != null && anchor.valid(player.level) ? anchor : null;
    }

    static BlockHitResult validTarget(Minecraft game) {
        if (!(game.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos pos = hit.getBlockPos();
        return game.level.hasChunkAt(pos) && !game.level.isOutsideBuildHeight(pos)
            && game.level.getWorldBorder().isWithinBounds(pos) && !game.level.getBlockState(pos).isAir() ? hit : null;
    }

    static void tick() {
        Minecraft game = Minecraft.getInstance();
        hint = null;
        if (game.screen != null || game.player == null || game.player.isSpectator()
            || !(game.player.getMainHandItem().getItem() instanceof WandItem tier)) {
            reset();
            return;
        }
        Player player = game.player;
        ItemStack wand = player.getMainHandItem();
        WandSettings settings = WandSettings.read(wand);
        var marker = anchor(player, wand, settings);
        if (settings.mode().twoPoints() && marker == null) {
            reset();
            hint = BuildWand.tr("first");
            return;
        }
        BlockHitResult target = validTarget(game);
        if (target == null) return;
        BlockPos origin = marker == null ? null : marker.pos();
        ItemStack material = settings.operation() == Operation.DESTROY ? ItemStack.EMPTY
            : Materials.choose(player, player.level.getBlockState(target.getBlockPos()));
        if (settings.operation() != Operation.DESTROY && material.isEmpty()) hint = BuildWand.tr("invalid_material");
        int limit = player.isCreative() ? tier.capacity : Math.min(tier.capacity, WandItem.remaining(wand));
        if (limit <= 0) hint = BuildWand.tr("depleted");
        if (!player.isCreative() && settings.operation() != Operation.DESTROY) {
            limit = Math.min(limit, Materials.count(player, material));
        }
        Vec3 local = target.getLocation().subtract(Vec3.atLowerCornerOf(target.getBlockPos()));
        int cursor = (local.x >= 0.5 ? 1 : 0) | (local.y >= 0.5 ? 2 : 0) | (local.z >= 0.5 ? 4 : 0);
        if (settings.mode() == ShapeMode.DIRECTION) {
            int[] cell = Selection.cell(target, player.getDirection());
            cursor = cursor * 9 + 3 * (cell[0] + 1) + cell[1] + 1;
        }
        BlockItem filter = settings.operation() == Operation.DESTROY
            ? Materials.destructionFilter(player.getOffhandItem()) : null;
        Key key = new Key(player.level, target.getBlockPos(), origin, target.getDirection(), player.getDirection(),
            cursor, (int) (player.getXRot() / 15), settings, limit, material, player.isCreative(),
            wand.hasTag() && settings.operation() != Operation.PLACE ? wand.getTag().getCompound("Tools").copy() : null, filter);
        int chunks = game.level.getChunkSource().getLoadedChunksCount();
        if (scan == null || !key.equals(scan.key) || scan.mesh.changed(512) || scan.done && scan.chunks != chunks
            || scan.done && scan.eligible == 0 && player.level.getGameTime() >= scan.startTick + 40) {
            if (scan != null) scan.mesh.close();
            scan = new Scan(player, target, key, wand, chunks);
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
        final int chunks;
        final long startTick;
        long selected;
        long eligible;
        int processable;
        boolean done;
        boolean unknown;

        Scan(Player player, BlockHitResult target, Key key, ItemStack wand, int chunks) {
            this.key = key;
            this.target = target;
            this.chunks = chunks;
            startTick = player.level.getGameTime();
            BlockPos origin = key.anchor == null ? key.pos : key.anchor;
            positions = Selection.positions(player.level, key.settings, origin, target, key.orientation);
            guide = PreviewGeometry.guide(key.settings, origin, key.pos, player.level.getMinBuildHeight(),
                player.level.getMaxBuildHeight(), key.limit);
            plan = new MaterialPlan(player, wand, key);
            mesh = new PreviewMesh(player.level, key.settings.operation(), MODELS, LINES);
        }

        void advance(Player player) {
            if (done) return;
            Level level = player.level;
            int budget = 8_192;
            long deadline = System.nanoTime() + 2_500_000;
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
                boolean place = key.settings.operation() == Operation.PLACE;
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
                if (key.settings.operation() != Operation.DESTROY) {
                    after = Materials.placement(Materials.context(player, pos, target, key.material, plan.orientation), place);
                    if (after == null || after == current) continue;
                }
                eligible++;
                if (scheduled) {
                    processable++;
                    if (tool >= 0 && current.getDestroySpeed(level, pos) != 0) plan.useTool(tool);
                }
                mesh.add(pos, current, after, scheduled);
            }
            done = !positions.hasNext();
        }
    }

    private static final class MaterialPlan {
        final Materials.Orientation orientation;
        final ItemStackHandler tools;
        final ItemStackHandler originalTools;
        final int[] uses = new int[9];

        MaterialPlan(Player player, ItemStack wand, Key key) {
            orientation = Materials.Orientation.capture(player);
            tools = WandItem.tools(wand.copy());
            originalTools = key.creative || key.settings.operation() == Operation.PLACE
                ? tools : WandItem.tools(wand.copy());
            for (int i = 0; i < tools.getSlots(); i++) {
                ItemStack tool = tools.getStackInSlot(i);
                uses[i] = tool.isDamageableItem() ? tool.getMaxDamage() - tool.getDamageValue() : Integer.MAX_VALUE;
            }
        }

        void useTool(int slot) {
            if (--uses[slot] == 0) tools.setStackInSlot(slot, ItemStack.EMPTY);
        }
    }

    static void hud(PoseStack pose, int width, int height) {
        Minecraft game = Minecraft.getInstance();
        if (game.screen != null || game.options.hideGui || game.player == null) return;
        Component text = hint;
        if (text == null && scan != null && validTarget(game) != null) {
            String pending = scan.done ? "" : "+";
            String possible = scan.processable < scan.key.limit ? pending : "";
            text = BuildWand.tr("preview", scan.selected + pending, scan.processable + possible);
            if (scan.eligible > scan.processable) {
                GuiComponent.drawCenteredString(pose, game.font, BuildWand.tr("preview_deferred"),
                    width / 2, height - 86, 0xBDCDFF);
            }
        }
        if (text != null) GuiComponent.drawCenteredString(pose, game.font, text, width / 2, height - 76, 0xFFFFFF);
    }

    static void draw(RenderLevelStageEvent event) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.player.isSpectator() || game.screen != null || game.options.hideGui
            || !(game.player.getMainHandItem().getItem() instanceof WandItem)) return;
        Player player = game.player;
        ItemStack wand = player.getMainHandItem();
        WandSettings settings = WandSettings.read(wand);
        BlockHitResult aim = validTarget(game);
        var marker = anchor(player, wand, settings);
        Vec3 camera = event.getCamera().getPosition();
        boolean showMesh = scan != null && aim != null && scan.key.pos.equals(aim.getBlockPos())
            && scan.key.face == aim.getDirection() && scan.key.settings.equals(settings)
            && Objects.equals(scan.key.anchor, marker == null ? null : marker.pos());
        if (showMesh && settings.mode() == ShapeMode.DIRECTION) {
            Direction facing = player.getDirection();
            showMesh = scan.key.orientation == facing
                && Arrays.equals(Selection.cell(scan.target, facing), Selection.cell(aim, facing));
        }
        if (showMesh) scan.mesh.draw(event, (game.options.getEffectiveRenderDistance() + 1) * 16.0);

        PoseStack pose = event.getPoseStack();
        var buffers = game.renderBuffers().bufferSource();
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        if (showMesh && (scan.eligible > scan.processable || scan.unknown)) {
            pose.pushPose();
            pose.translate(-camera.x, -camera.y, -camera.z);
            for (PreviewGeometry.Edge edge : scan.guide) {
                segment(pose, lines, edge.from(), edge.to(), 0.75F, 0.82F, 1F);
            }
            pose.popPose();
        }
        if (aim != null) {
            BlockPos pos = aim.getBlockPos();
            if (marker == null || !marker.pos().equals(pos)) outline(pose, lines, player, pos, camera, false);
            if (settings.mode() == ShapeMode.DIRECTION) {
                pose.pushPose();
                pose.translate(-camera.x, -camera.y, -camera.z);
                grid(pose, lines, aim, player.getDirection(), settings.operation() == Operation.PLACE);
                pose.popPose();
            }
        }
        if (marker != null) outline(pose, lines, player, marker.pos(), camera, true);
        buffers.endBatch(RenderType.lines());
    }

    private static void outline(PoseStack pose, VertexConsumer lines, Player player, BlockPos pos, Vec3 camera, boolean first) {
        Level level = player.level;
        var shape = level.hasChunkAt(pos)
            ? level.getBlockState(pos).getShape(level, pos, CollisionContext.of(player)) : Shapes.block();
        double inset = first ? 0.004 : 0.002;
        pose.pushPose();
        pose.translate(pos.getX() - camera.x - inset, pos.getY() - camera.y - inset, pos.getZ() - camera.z - inset);
        pose.scale((float) (1 + 2 * inset), (float) (1 + 2 * inset), (float) (1 + 2 * inset));
        drawShape(pose, lines, shape, first ? 1F : 0.12F, first ? 0.84F : 1F, 0.13F);
        pose.popPose();
    }

    static void drawShape(PoseStack pose, VertexConsumer lines, VoxelShape shape, float red, float green, float blue) {
        (shape.isEmpty() ? Shapes.block() : shape).forAllEdges((x1, y1, z1, x2, y2, z2) ->
            segment(pose, lines, new Vec3(x1, y1, z1), new Vec3(x2, y2, z2), red, green, blue));
    }

    private static void grid(PoseStack pose, VertexConsumer lines, BlockHitResult hit, Direction facing, boolean place) {
        Direction face = hit.getDirection();
        Vec3 normal = Vec3.atLowerCornerOf(face.getNormal());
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
        segment(pose, lines, a, b, selected ? 1F : 0.85F, selected ? 0.90F : 0.85F, selected ? 0.12F : 0.85F);
    }

    private static void segment(PoseStack pose, VertexConsumer lines, Vec3 a, Vec3 b, float r, float g, float blue) {
        Vec3 normal = b.subtract(a).normalize();
        var transform = pose.last();
        lines.vertex(transform.pose(), (float) a.x, (float) a.y, (float) a.z).color(r, g, blue, 1F)
            .normal(transform.normal(), (float) normal.x, (float) normal.y, (float) normal.z).endVertex();
        lines.vertex(transform.pose(), (float) b.x, (float) b.y, (float) b.z).color(r, g, blue, 1F)
            .normal(transform.normal(), (float) normal.x, (float) normal.y, (float) normal.z).endVertex();
    }
}
