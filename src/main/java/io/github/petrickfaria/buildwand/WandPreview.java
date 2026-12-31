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

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

final class WandPreview {
    private static Scan scan;
    private static Component hint;
    private static boolean refused;
    private static String language;
    private static NumberFormat numbers;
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
        refused = false;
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
        refused = false;
        if (settings.mode().twoPoints() && marker == null) {
            reset();
            hint = BuildWand.tr("first");
            return;
        }
        if (target == null) {
            if (game.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                && !game.level.getWorldBorder().isWithinBounds(hit.getBlockPos())) {
                hint = BuildWand.tr("preview_outside_world");
                refused = true;
            }
            return;
        }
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
        String problem = null;
        if (!destroy && !palette.enabled() && !Materials.validForLevel(material, player.level())) problem = "invalid_material";
        if (!player.isCreative() && WandItem.remaining(wand) == 0) problem = "depleted";
        if (problem != null) {
            hint = BuildWand.tr(problem);
            refused = true;
        }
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
        // A zero planar radius can mean either the original block or a different block perpendicular to the plane.
        BlockPos keyedEnd = !mode.geometric() || (mode == ShapeMode.STAR_2D && radiusLimit == 0) ? pos : null;
        Key key = new Key(player.level(), origin, keyedEnd, radiusLimit,
            mode == ShapeMode.AREA ? target.getDirection() : null, step, placement,
            settings, limit, material, player.isCreative(), !place ? WandTools.snapshot(wand) : null,
            destroy ? Materials.destructionFilter(player.getOffhandItem()) : null, paletteKey);
        if (scan == null || !scan.key.matches(key) || scan.inputsChanged()) {
            if (scan != null) scan.mesh.close();
            scan = new Scan(key, new PreviewPlan(player, settings, origin, target, wand, material, limit, orientation,
                key.placement != null));
            if (mode.star()) scan.plan.worldClipped = Selection.starBoundsClipped(player.level(), settings, origin, pos);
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

    private static final int WHITE = 0xFFFFFFFF, GREEN = 0xFFA5E395, RED = 0xFFFF7777, AMBER = 0xFFFFD980;
    private static final Component DIVIDER = Component.literal("  ·  ");

    static void hud(GuiGraphics graphics) {
        Minecraft game = Minecraft.getInstance();
        if (game.screen != null || game.options.hideGui || game.player == null
            || !(game.player.getMainHandItem().getItem() instanceof WandItem tier)) return;
        int height = graphics.guiHeight(), width = graphics.guiWidth(), center = width / 2;
        int bars = Math.max(game.gui.leftHeight, game.gui.rightHeight);
        int offset = Math.max(40, bars - 8) + 3;
        if (game.gui.overlayMessageTime > 0) offset = Math.max(offset, Math.max(68, bars + 9) + 8);
        if (game.gui.toolHighlightTimer > 0) {
            offset = Math.max(offset, Math.max(59, bars) + (game.player.isCreative() ? -14 : 0) + 4);
        }
        int y = height - offset - game.font.lineHeight;
        if (hint != null) {
            hudLine(graphics, game, hint, center, y, refused ? RED : WHITE);
            return;
        }
        if (scan == null || validTarget(game) == null) return;

        var plan = scan.plan;
        var settings = scan.key.settings;
        var rows = new ArrayList<Component>();
        String selectedLanguage = game.getLanguageManager().getSelected();
        if (!selectedLanguage.equals(language)) {
            language = selectedLanguage;
            numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag(language.replace('_', '-')));
        }
        Component format = BuildWand.tr(settings.mode().name().toLowerCase(Locale.ROOT));
        var heading = new ArrayList<Component>();
        heading.add(format);
        heading.add(BuildWand.tr(settings.operation().name().toLowerCase(Locale.ROOT)));
        if (settings.mode().geometric()) {
            heading.add(BuildWand.tr(settings.hollow() ? "hollow" : "solid"));
            if (settings.mode().extent()) heading.add(BuildWand.tr("extent_" + settings.extension().name().toLowerCase(Locale.ROOT)));
            heading.add(BuildWand.tr("preview_radius", number((int) Math.sqrt(scan.key.radiusLimit))));
            if (settings.mode().star()) heading.add(BuildWand.tr("tips", settings.tips()));
        }
        wrap(rows, heading, game, width);
        var counts = new ArrayList<Component>();
        BlockPos size = plan.dimensions();
        if (size.getX() > 0) counts.add(BuildWand.tr("preview_dimensions", number(size.getX()), number(size.getY()), number(size.getZ())));
        String pending = plan.incomplete() ? "+" : "";
        counts.add(BuildWand.tr("preview", number(plan.selected) + pending,
            number(plan.processable) + (plan.processable < scan.key.limit ? pending : "")));
        wrap(rows, counts, game, width);
        String refusal = plan.refusal();
        boolean showCosts = !scan.key.creative && refusal == null && !plan.paletteWaitingForChunks;
        if (showCosts) {
            var resources = new ArrayList<Component>();
            if (settings.operation() != Operation.DESTROY && !plan.palette.enabled()) {
                int have = Materials.available(game.player, scan.key.material);
                int budget = Math.min(tier.capacity, WandItem.remaining(game.player.getMainHandItem()));
                long needed = Math.min(plan.eligible, budget);
                long missing = Math.max(0, needed - have);
                resources.add(colored(missing > 0 ? RED : GREEN, "preview_resources", number(needed), number(have), number(missing)));
            }
            resources.add(colored(AMBER, "preview_wear", number(plan.processable)));
            wrap(rows, resources, game, width);
        }

        if (refusal != null) rows.add(colored(RED, refusal));
        else if (plan.paletteWaitingForChunks) rows.add(colored(AMBER, "preview_palette_loading"));
        else if (plan.worldClipped) rows.add(colored(AMBER, "preview_world_clip"));
        else if (plan.eligible > plan.processable) rows.add(colored(AMBER, "preview_partial"));
        else if (plan.done && plan.incomplete()) rows.add(colored(AMBER, "preview_chunks"));

        if (showCosts && plan.palette.enabled()) {
            y = paletteRows(graphics, game, plan, y);
        }
        for (int i = rows.size() - 1; i >= 0 && y > height / 2 + 8; i--, y -= 11) {
            hudLine(graphics, game, rows.get(i), center, y, WHITE);
        }
    }

    private static String number(long value) { return numbers.format(value); }

    private static Component colored(int rgb, String key, Object... args) {
        return BuildWand.tr(key, args).withColor(rgb);
    }

    private static void wrap(List<Component> rows, List<Component> parts, Minecraft game, int width) {
        var line = Component.empty();
        for (var part : parts) {
            if (!line.getSiblings().isEmpty()) {
                if (game.font.width(line) + game.font.width(DIVIDER) + game.font.width(part) <= width - 12) {
                    line.append(DIVIDER);
                } else {
                    rows.add(line);
                    line = Component.empty();
                }
            }
            line.append(part);
        }
        if (!line.getSiblings().isEmpty()) rows.add(line);
    }

    private static int paletteRows(GuiGraphics graphics, Minecraft game, PreviewPlan plan, int y) {
        int width = graphics.guiWidth();
        int end = plan.palette.entries().size();
        while (end > 0 && y > graphics.guiHeight() / 2 + 8) {
            int start = end, span = 0;
            while (start > 0) {
                int length = paletteWidth(game, plan, start - 1);
                if (span > 0 && length + span > width - 12) break;
                span += length;
                start--;
            }
            int x = (width - span) / 2;
            for (int i = start; i < end; i++) {
                graphics.pose().pushMatrix();
                graphics.pose().translate(x, y - 2);
                graphics.pose().scale(0.75F, 0.75F);
                graphics.renderItem(plan.palette.entry(i).stack(), 0, 0);
                graphics.pose().popMatrix();
                Component counts = Component.literal(paletteCounts(plan, i));
                graphics.drawStringWithBackdrop(game.font, counts, x + 14, y, game.font.width(counts),
                    plan.missing[i] > 0 ? RED : GREEN);
                x += paletteWidth(game, plan, i);
            }
            end = start;
            y -= 13;
        }
        hudLine(graphics, game, BuildWand.tr("preview_palette_counts"), width / 2, y, WHITE);
        return y - 11;
    }

    private static int paletteWidth(Minecraft game, PreviewPlan plan, int i) {
        return 23 + game.font.width(paletteCounts(plan, i));
    }

    private static String paletteCounts(PreviewPlan plan, int i) {
        return number(plan.needed[i]) + "/" + number(plan.missing[i]);
    }

    private static void hudLine(GuiGraphics graphics, Minecraft game, Component line, int center, int y, int color) {
        if (y < 4) return;
        int maxWidth = graphics.guiWidth() - 12;
        if (game.font.width(line) > maxWidth) {
            line = Component.literal(game.font.substrByWidth(line, maxWidth).getString()).withStyle(line.getStyle());
        }
        int width = game.font.width(line);
        graphics.drawStringWithBackdrop(game.font, line, center - width / 2, y, width, color);
    }

    static void draw(CameraRenderState cameraState, RenderTarget target, Matrix4fc view, Frustum frustum) {
        Minecraft game = Minecraft.getInstance();
        if (game.player == null || game.player.isSpectator() || game.screen != null || game.options.hideGui
            || game.gameMode == null || game.gameMode.getPlayerMode() == GameType.ADVENTURE
            || !(game.player.getMainHandItem().getItem() instanceof WandItem tier)
            || WandItem.operationId(game.player.getMainHandItem()) != null) {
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
