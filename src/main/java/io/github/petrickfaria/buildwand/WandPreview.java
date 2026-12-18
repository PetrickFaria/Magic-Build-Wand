package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.items.ItemStackHandler;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

final class WandPreview {
    private static final int MAX_MODELS = 96;
    private static final int MAX_OUTLINES = 192;
    private static final RenderType GHOST_LAYER = Sheets.translucentCullBlockSheet();
    private static Key key;
    private static Scan scan;
    private static BlockHitResult aim;
    private static Component hint;
    private static long refreshTick;

    private record Key(Level level, BlockPos pos, BlockPos anchor, Direction face, Direction orientation,
                       int cursor, int pitch, WandSettings settings, int limit, ItemStack material, int supply,
                       boolean creative, CompoundTag tools) {
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key k)) return false;
            return level == k.level && pos.equals(k.pos) && Objects.equals(anchor, k.anchor)
                && face == k.face && orientation == k.orientation && cursor == k.cursor && pitch == k.pitch
                && settings.equals(k.settings) && limit == k.limit && supply == k.supply && creative == k.creative
                && ItemStack.matches(material, k.material) && Objects.equals(tools, k.tools);
        }

        @Override public int hashCode() {
            return Objects.hash(level, pos, anchor, face, orientation, cursor, pitch, settings, limit, supply, creative, tools);
        }
    }

    private record Ghost(BlockPos pos, BlockState oldState, BlockState newState) {
        boolean matches(Level level) {
            return level.hasChunkAt(pos) && level.getBlockState(pos) == oldState;
        }
    }

    static void tick() {
        Minecraft game = Minecraft.getInstance();
        hint = null;
        if (game.screen != null || game.player == null || game.player.isSpectator()
            || !(game.player.getMainHandItem().getItem() instanceof WandItem tier)
            || !(game.hitResult instanceof BlockHitResult target) || target.getType() == HitResult.Type.MISS) {
            key = null;
            scan = null;
            aim = null;
            return;
        }
        Player player = game.player;
        ItemStack wand = player.getMainHandItem();
        WandSettings settings = WandSettings.read(wand);
        WandItem.Anchor marker = WandItem.Anchor.get(wand, player.level);
        aim = target;
        if (settings.mode().twoPoints() && marker == null) {
            hint = BuildWand.tr("first");
            key = null;
            scan = null;
            return;
        }
        BlockPos anchor = marker == null ? null : marker.pos();
        ItemStack material = settings.operation() == Operation.DESTROY ? ItemStack.EMPTY
            : Materials.choose(player, player.level.getBlockState(target.getBlockPos()));
        if (settings.operation() != Operation.DESTROY && material.isEmpty()) hint = BuildWand.tr("invalid_material");
        int supply = settings.operation() == Operation.DESTROY || player.isCreative() ? tier.capacity
            : Materials.count(player, material);
        int limit = player.isCreative() ? tier.capacity : Math.min(tier.capacity, WandItem.remaining(wand));
        if (limit <= 0) hint = BuildWand.tr("depleted");
        Vec3 local = target.getLocation().subtract(Vec3.atLowerCornerOf(target.getBlockPos()));
        int cursor = (int) (local.x * 12) + 32 * (int) (local.y * 12) + 1024 * (int) (local.z * 12);
        int[] cell = Selection.cell(target, player.getDirection());
        cursor = cursor * 9 + 3 * (cell[0] + 1) + cell[1] + 1;
        Key next = new Key(player.level, target.getBlockPos(), anchor, target.getDirection(), player.getDirection(),
            cursor, (int) (player.getXRot() / 15), settings, limit, material, supply, player.isCreative(),
            wand.hasTag() ? wand.getTag().getCompound("Tools").copy() : null);
        long now = player.level.getGameTime();
        if (!next.equals(key) || scan == null || (now >= refreshTick && (
            scan.ghosts.stream().anyMatch(ghost -> !ghost.matches(player.level))
            || scan.done && scan.ghosts.isEmpty()))) {
            key = next;
            scan = new Scan(player, target, next, wand);
            refreshTick = now + 40;
        }
        scan.advance(player, target);
    }

    private static final class Scan {
        final Key key;
        final Iterator<BlockPos> positions;
        final List<Ghost> ghosts = new ArrayList<>();
        final ItemStackHandler tools;
        final int[] expectedToolUses = new int[9];
        AABB bounds;
        long selected;
        int processable;
        boolean done;
        boolean truncated;

        Scan(Player player, BlockHitResult target, Key key, ItemStack wand) {
            this.key = key;
            positions = Selection.positions(player.level, key.settings, key.anchor == null ? key.pos : key.anchor, target, key.orientation);
            tools = WandItem.tools(wand.copy());
            for (int i = 0; i < tools.getSlots(); i++) {
                ItemStack tool = tools.getStackInSlot(i);
                expectedToolUses[i] = tool.isDamageableItem() ? tool.getMaxDamage() - tool.getDamageValue() : Integer.MAX_VALUE;
            }
        }

        void advance(Player player, BlockHitResult target) {
            if (done) return;
            Level level = player.level;
            int budget = 1_536;
            long deadline = System.nanoTime() + 1_750_000;
            int limit = Math.min(key.limit, key.supply);
            while (budget-- > 0 && processable < limit && System.nanoTime() < deadline && positions.hasNext()) {
                BlockPos pos = positions.next();
                if (pos == null || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) continue;
                if (!level.hasChunkAt(pos)) {
                    Selection.skipUnloadedRun(positions, pos);
                    continue;
                }
                selected++;
                BlockState current = level.getBlockState(pos);
                boolean destroy = key.settings.operation() != Operation.PLACE;
                if (destroy == current.isAir() || !Materials.supported(current)) continue;
                int slot = -1;
                if (destroy && !key.creative) {
                    if (current.getDestroySpeed(level, pos) < 0) continue;
                    slot = Materials.tool(tools, current, level, pos);
                    if (slot < 0) continue;
                }
                BlockState planned = null;
                if (key.settings.operation() != Operation.DESTROY) {
                    planned = Materials.placement(Materials.context(player, pos, target, key.material));
                    if (planned == null || planned == current) continue;
                }
                if (slot >= 0 && current.getDestroySpeed(level, pos) != 0 && --expectedToolUses[slot] == 0) {
                    tools.setStackInSlot(slot, ItemStack.EMPTY);
                }
                processable++;
                if (key.settings.operation() != Operation.PLACE) {
                    AABB cube = new AABB(pos);
                    bounds = bounds == null ? cube : bounds.minmax(cube);
                }
                if (ghosts.size() < MAX_OUTLINES) ghosts.add(new Ghost(pos, current, planned));
            }
            truncated = processable >= limit && positions.hasNext();
            done = truncated || !positions.hasNext();
        }
    }

    static void hud(PoseStack pose, int width, int height) {
        Minecraft game = Minecraft.getInstance();
        if (game.screen != null || game.options.hideGui) return;
        Component text = hint;
        if (text == null && scan != null) {
            String suffix = scan.done && !scan.truncated ? "" : "+";
            String possibleSuffix = scan.processable < Math.min(scan.key.limit, scan.key.supply) ? suffix : "";
            text = BuildWand.tr("preview", scan.selected + suffix, scan.processable + possibleSuffix);
        }
        if (text != null) GuiComponent.drawCenteredString(pose, game.font, text, width / 2, height - 64, 0xFFFFFF);
    }

    static void draw(RenderLevelStageEvent event) {
        Minecraft game = Minecraft.getInstance();
        if (aim == null || game.player == null || game.screen != null || game.options.hideGui) return;
        WandSettings settings = WandSettings.read(game.player.getMainHandItem());
        if (scan == null && settings.mode() != ShapeMode.DIRECTION) return;
        PoseStack pose = event.getPoseStack();
        Vec3 camera = event.getCamera().getPosition();
        pose.pushPose();
        pose.translate(-camera.x, -camera.y, -camera.z);
        var buffers = game.renderBuffers().bufferSource();
        if (scan != null) {
            VertexConsumer ghosts = new TranslucentVertex(buffers.getBuffer(GHOST_LAYER));
            int models = 0;
            for (Ghost ghost : scan.ghosts) {
                if (ghost.newState == null || models >= MAX_MODELS
                    || ghost.pos.distToCenterSqr(camera.x, camera.y, camera.z) > 576 || !ghost.matches(game.level)) continue;
                pose.pushPose();
                pose.translate(ghost.pos.getX(), ghost.pos.getY(), ghost.pos.getZ());
                if (!ghost.oldState.isAir()) {
                    pose.translate(-0.001, -0.001, -0.001);
                    pose.scale(1.002F, 1.002F, 1.002F);
                }
                int light = LevelRenderer.getLightColor(game.level, ghost.pos);
                game.getBlockRenderer().renderSingleBlock(ghost.newState, pose, type -> ghosts, light, OverlayTexture.NO_OVERLAY);
                pose.popPose();
                models++;
            }
            buffers.endBatch(GHOST_LAYER);
        }
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        if (scan != null) {
            float red = settings.operation() == Operation.PLACE ? 0.15F : 1F;
            float green = settings.operation() == Operation.DESTROY ? 0.15F : 0.95F;
            for (Ghost ghost : scan.ghosts) {
                if (!ghost.matches(game.level)) continue;
                BlockState state = ghost.newState == null ? ghost.oldState : ghost.newState;
                var shape = state.getShape(game.level, ghost.pos);
                if (shape.isEmpty()) LevelRenderer.renderLineBox(pose, lines, new AABB(ghost.pos).inflate(0.003), red, green, 0.18F, 1);
                else {
                    Vec3 base = Vec3.atLowerCornerOf(ghost.pos);
                    shape.forAllEdges((x1, y1, z1, x2, y2, z2) -> segment(pose, lines,
                        base.add(x1, y1, z1), base.add(x2, y2, z2), red, green, 0.18F));
                }
            }
            if (scan.bounds != null && scan.processable > scan.ghosts.size()) {
                LevelRenderer.renderLineBox(pose, lines, scan.bounds.inflate(0.004), red, green, 0.18F, 0.6F);
            }
        }
        if (settings.mode() == ShapeMode.DIRECTION) {
            grid(pose, lines, aim, game.player.getDirection());
        }
        buffers.endBatch(RenderType.lines());
        pose.popPose();
    }

    private static void grid(PoseStack pose, VertexConsumer lines, BlockHitResult hit, Direction facing) {
        Vec3 normal = Vec3.atLowerCornerOf(hit.getDirection().getNormal());
        Vec3 up = Selection.up(hit.getDirection(), facing);
        Vec3 right = up.cross(normal);
        Vec3 center = Vec3.atCenterOf(hit.getBlockPos()).add(normal.scale(0.505));
        for (int i = 0; i <= 3; i++) {
            double k = -0.5 + i / 3.0;
            segment(pose, lines, center.add(up.scale(k)).subtract(right.scale(0.5)),
                center.add(up.scale(k)).add(right.scale(0.5)), 0.85F, 0.85F, 0.85F);
            segment(pose, lines, center.add(right.scale(k)).subtract(up.scale(0.5)),
                center.add(right.scale(k)).add(up.scale(0.5)), 0.85F, 0.85F, 0.85F);
        }
        int[] cell = Selection.cell(hit, facing);
        Vec3 start = center.add(right.scale(cell[0] / 3.0 - 1.0 / 6)).add(up.scale(cell[1] / 3.0 - 1.0 / 6));
        Vec3 a = right.scale(1.0 / 3), b = up.scale(1.0 / 3);
        segment(pose, lines, start, start.add(a), 1, 0.9F, 0.2F);
        segment(pose, lines, start, start.add(b), 1, 0.9F, 0.2F);
        segment(pose, lines, start.add(a), start.add(a).add(b), 1, 0.9F, 0.2F);
        segment(pose, lines, start.add(b), start.add(a).add(b), 1, 0.9F, 0.2F);
    }

    private static void segment(PoseStack pose, VertexConsumer lines, Vec3 a, Vec3 b, float r, float g, float blue) {
        Vec3 normal = b.subtract(a).normalize();
        for (Vec3 end : List.of(a, b)) {
            lines.vertex(pose.last().pose(), (float) end.x, (float) end.y, (float) end.z)
                .color(r, g, blue, 1F).normal(pose.last().normal(), (float) normal.x, (float) normal.y, (float) normal.z).endVertex();
        }
    }

    private record TranslucentVertex(VertexConsumer delegate) implements VertexConsumer {
        @Override public VertexConsumer vertex(double x, double y, double z) { delegate.vertex(x, y, z); return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { delegate.color(r, g, b, a / 2); return this; }
        @Override public VertexConsumer uv(float u, float v) { delegate.uv(u, v); return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { delegate.overlayCoords(u, v); return this; }
        @Override public VertexConsumer uv2(int u, int v) { delegate.uv2(u, v); return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { delegate.normal(x, y, z); return this; }
        @Override public void endVertex() { delegate.endVertex(); }
        @Override public void defaultColor(int r, int g, int b, int a) { delegate.defaultColor(r, g, b, a / 2); }
        @Override public void unsetDefaultColor() { delegate.unsetDefaultColor(); }
    }
}
