package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4fc;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;
import java.util.Objects;

final class WandPreview {
    private static Scan scan;
    private static Component hint;
    private static Level paletteLevel;
    private static CompoundTag paletteData;
    private static MaterialPalette cachedPalette = MaterialPalette.EMPTY;

    private record PlacementKey(Direction face, Direction horizontal, Direction vertical, List<Direction> nearest,
                                int half, int rotation) {
        static PlacementKey of(ItemStack material, BlockHitResult hit, Materials.Orientation orientation) {
            if (!(material.getItem() instanceof BlockItem block) || block.getClass() == BlockItem.class
                && block.getBlock().getClass() == Block.class) return null;
            Vec3 local = hit.getLocation().subtract(Vec3.atCenterOf(hit.getBlockPos()));
            int half = (local.x > 0 ? 1 : 0) | (local.y > 0 ? 2 : 0) | (local.z > 0 ? 4 : 0);
            boolean rotates = block.getBlock().getStateDefinition().getProperty("rotation") != null;
            int rotation = rotates ? Mth.floor(orientation.rotation() / 22.5F + 0.5F) & 15 : 0;
            return new PlacementKey(hit.getDirection(), orientation.horizontal(), orientation.vertical(),
                List.of(orientation.nearest()), half, rotation);
        }
    }

    private record Key(Level level, BlockPos origin, BlockPos end, long radiusLimit, Direction surfaceFace,
                       BlockPos step, PlacementKey placement, WandSettings settings, int limit, ItemStack material,
                       boolean creative, CompoundTag tools, BlockItem filter, CompoundTag palette) {
        boolean matches(Key key) {
            return level == key.level && origin.equals(key.origin)
                && Objects.equals(end, key.end) && radiusLimit == key.radiusLimit && surfaceFace == key.surfaceFace
                && Objects.equals(step, key.step) && Objects.equals(placement, key.placement)
                && settings.equals(key.settings) && limit == key.limit && creative == key.creative && filter == key.filter
                && ItemStack.matches(material, key.material) && Objects.equals(tools, key.tools)
                && Objects.equals(palette, key.palette);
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
        return game.level.isLoaded(pos) && !game.level.isOutsideBuildHeight(pos)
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
        CompoundTag paletteKey = destroy ? null : WandItem.data(wand).getCompound("MaterialPalette").orElse(null);
        if (paletteLevel != player.level() || !Objects.equals(paletteData, paletteKey)) {
            paletteLevel = player.level();
            paletteData = paletteKey;
            cachedPalette = MaterialPalette.active(player, wand, settings.operation());
        }
        MaterialPalette palette = destroy ? MaterialPalette.EMPTY : cachedPalette;
        ItemStack material = destroy || palette.enabled() ? ItemStack.EMPTY
            : Materials.choose(player, player.level().getBlockState(target.getBlockPos()), settings.operation());
        if (!destroy && !palette.enabled() && !Materials.validMaterial(material)) hint = BuildWand.tr("invalid_material");
        if (!player.isCreative() && WandItem.remaining(wand) == 0) hint = BuildWand.tr("depleted");
        int limit = Materials.batchLimit(player, wand, tier.capacity, material);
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
        PlacementKey placement = PlacementKey.of(material, target, orientation);
        if (palette.enabled()) {
            for (var entry : palette.entries()) {
                PlacementKey candidate = PlacementKey.of(entry.stack(), target, orientation);
                if (candidate != null && (placement == null || candidate.rotation() != 0)) placement = candidate;
            }
        }
        Key key = new Key(player.level(), origin, mode.geometric() ? null : pos, radiusLimit,
            mode == ShapeMode.AREA ? target.getDirection() : null, step, placement,
            settings, limit, material, player.isCreative(), !place ? WandTools.snapshot(wand) : null,
            destroy ? Materials.destructionFilter(player.getOffhandItem()) : null, paletteKey);
        if (scan == null || !scan.key.matches(key) || scan.inputsChanged()) {
            if (scan != null) scan.mesh.close();
            scan = new Scan(key, new PreviewPlan(player, settings, origin, target, wand, material, limit, orientation,
                key.placement != null));
        }
        if (!scan.plan.done) scan.plan.advance(65_536, System.nanoTime() + 4_000_000, scan.mesh::add);
        scan.mesh.bake(game);
    }

    private static final class Scan {
        final Key key;
        final PreviewPlan plan;
        final PreviewMesh mesh;
        long lastValidation;

        Scan(Key key, PreviewPlan plan) {
            this.key = key;
            this.plan = plan;
            mesh = new PreviewMesh(key.level, key.settings.operation());
            lastValidation = key.level.getGameTime();
        }

        boolean inputsChanged() {
            if (plan.playerCollisionChanged()) return true;
            long tick = key.level.getGameTime();
            if (tick == lastValidation) return false;
            lastValidation = tick;
            return plan.inputsChanged(8192);
        }
    }

    static void hud(GuiGraphics graphics) {
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        Minecraft game = Minecraft.getInstance();
        if (game.screen != null || game.options.hideGui || game.player == null) return;
        // Follow the action bar when extra health, armor or air rows push it upwards.
        int barOffset = Math.max(68, Math.max(game.gui.leftHeight, game.gui.rightHeight) + 9);
        int textY = height - barOffset - 16;
        Component text = hint;
        if (text == null && scan != null && validTarget(game) != null) {
            String pending = scan.plan.incomplete() ? "+" : "";
            String possible = scan.plan.processable < scan.key.limit ? pending : "";
            text = BuildWand.tr("preview", scan.plan.selected + pending, scan.plan.processable + possible);
            if (WandItem.previewInfo(game.player.getMainHandItem())) {
                drawDetails(graphics, game, scan, textY - 11);
            } else if (scan.plan.eligible > scan.plan.processable) {
                graphics.drawCenteredString(game.font, BuildWand.tr("preview_deferred"),
                    width / 2, textY - 10, 0xFFBDCDFF);
            }
        }
        if (text != null) graphics.drawCenteredString(game.font, text, width / 2, textY, 0xFFFFFFFF);
    }

    private static void drawDetails(GuiGraphics graphics, Minecraft game, Scan scan, int y) {
        var plan = scan.plan;
        var settings = scan.key.settings;
        int center = graphics.guiWidth() / 2;
        if (plan.paletteWaitingForChunks) {
            hudLine(graphics, game, BuildWand.tr("preview_palette_loading"), center, y, 0xFFFFD980);
            y -= 11;
        } else if (!scan.key.creative) {
            if (settings.operation() != Operation.DESTROY && !plan.palette.enabled()) {
                int have = Materials.available(game.player, scan.key.material);
                int budget = Math.min(((WandItem) game.player.getMainHandItem().getItem()).capacity,
                    WandItem.remaining(game.player.getMainHandItem()));
                long needed = Math.min(plan.eligible, budget);
                long missing = Math.max(0, needed - have);
                if (Materials.validMaterial(scan.key.material)) {
                    hudLine(graphics, game, BuildWand.tr("preview_resources", needed, have, missing), center, y,
                        missing > 0 ? 0xFFFF7777 : 0xFFA5E395);
                    y -= 11;
                }
            }
            hudLine(graphics, game, BuildWand.tr("preview_wear", plan.processable), center, y, 0xFFFFD980);
            y -= 11;
            if (plan.palette.enabled()) {
                int columns = Math.min(3, plan.palette.entries().size());
                int cell = Math.min(104, (graphics.guiWidth() - 8) / columns);
                int start = center - (columns * cell) / 2;
                for (int i = plan.palette.entries().size() - 1; i >= 0; i--) {
                    int x = start + (i % columns) * cell;
                    int rowY = y - (i / columns) * 13;
                    graphics.pose().pushMatrix();
                    graphics.pose().translate(x, rowY - 2);
                    graphics.pose().scale(0.75F, 0.75F);
                    graphics.renderItem(plan.palette.entry(i).stack(), 0, 0);
                    graphics.pose().popMatrix();
                    graphics.drawString(game.font, plan.needed[i] + "/" + plan.missing[i], x + 14, rowY,
                        plan.missing[i] > 0 ? 0xFFFF7777 : 0xFFA5E395);
                }
                y -= 13 * ((plan.palette.entries().size() + columns - 1) / columns);
                hudLine(graphics, game, BuildWand.tr("preview_palette_counts"), center, y, 0xFFFFFFFF);
                y -= 11;
            }
        }
        BlockPos size = plan.dimensions();
        if (size.getX() > 0) {
            Component dimensions = BuildWand.tr("preview_dimensions", size.getX(), size.getY(), size.getZ());
            if (settings.mode().geometric()) {
                int radius = (int) Math.sqrt(scan.key.radiusLimit);
                dimensions = dimensions.copy().append(" · ").append(BuildWand.tr("preview_radius", radius));
                if (settings.mode().star()) dimensions = dimensions.copy().append(" · ").append(BuildWand.tr("tips", settings.tips()));
            }
            hudLine(graphics, game, dimensions, center, y, 0xFFFFFFFF);
            y -= 11;
        }
        Component summary = BuildWand.tr(settings.mode().name().toLowerCase(java.util.Locale.ROOT)).append(" · ")
            .append(BuildWand.tr(settings.operation().name().toLowerCase(java.util.Locale.ROOT)));
        if (settings.mode().geometric()) {
            summary = summary.copy().append(" · ").append(BuildWand.tr(settings.hollow() ? "hollow" : "solid"));
            if (settings.mode().extent()) summary = summary.copy().append(" · ")
                .append(BuildWand.tr("extent_" + settings.extension().name().toLowerCase(java.util.Locale.ROOT)));
        }
        hudLine(graphics, game, summary, center, y, 0xFFFFFFFF);
    }

    private static void hudLine(GuiGraphics graphics, Minecraft game, Component line, int center, int y, int color) {
        if (y < 4) return;
        var fitted = game.font.substrByWidth(line, graphics.guiWidth() - 12);
        graphics.drawCenteredString(game.font, fitted.getString(), center, y, color);
    }

    static void draw(CameraRenderState cameraState, RenderTarget target, Matrix4fc view, Frustum frustum) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.player.isSpectator() || game.screen != null || game.options.hideGui
            || game.gameMode == null || game.gameMode.getPlayerMode() == GameType.ADVENTURE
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
        if (showMesh) scan.mesh.draw(target, camera, view, frustum);
        if (settings.mode() == ShapeMode.AREA && settings.operation() == Operation.DESTROY) return;

        var layer = PreviewRenderTypes.OUTLINES;
        PoseStack pose = new PoseStack();
        try (var storage = new ByteBufferBuilder(8192)) {
            BufferBuilder lines = new BufferBuilder(storage, layer.getVertexFormatMode(), layer.getVertexFormat());
            if (aim != null && settings.mode() == ShapeMode.DIRECTION) {
                grid(pose, lines, aim, player.getDirection(), settings.operation() == Operation.PLACE, camera);
            }
            if (aim != null && (marker == null || !marker.pos().equals(aim.getBlockPos()))) {
                outline(pose, lines, player, aim.getBlockPos(), camera, marker == null ? tier.outlineColor : 0xFFFFFF);
            }
            if (marker != null) outline(pose, lines, player, marker.pos(), camera, tier.outlineColor);
            try (var buffer = PreviewRenderTypes.upload(lines, null)) {
                if (buffer == null) return;
                var transform = PreviewRenderTypes.transform(view);
                var uniform = RenderSystem.getDynamicUniforms().writeTransforms(new DynamicUniforms.Transform[]{transform})[0];
                try (var pass = PreviewRenderTypes.begin(target, layer, buffer.count())) {
                    buffer.draw(pass, uniform);
                }
            }
        }
    }

    private static void outline(PoseStack pose, VertexConsumer lines, Player player, BlockPos pos, Vec3 camera, int rgb) {
        Level level = player.level();
        var shape = level.isLoaded(pos)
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

    private static void grid(PoseStack pose, VertexConsumer lines, BlockHitResult hit, Direction facing, boolean place,
                             Vec3 camera) {
        Direction face = hit.getDirection();
        Vec3 normal = Vec3.atLowerCornerOf(face.getUnitVec3i());
        Vec3 up = Selection.up(face, facing);
        Vec3 right = up.cross(normal);
        Vec3 center = Vec3.atCenterOf(hit.getBlockPos()).subtract(camera).add(normal.scale(0.508));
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
