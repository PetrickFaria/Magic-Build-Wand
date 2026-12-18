package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiComponent;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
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
    private static final int MODEL_BUDGET = 128;
    private static final int OUTLINE_BUDGET = 1024;
    private static final List<Section> VISIBLE_SECTIONS = new ArrayList<>();
    private static final List<Ghost> VISIBLE_GHOSTS = new ArrayList<>();
    private static final RenderType GHOST_LAYER = Sheets.translucentCullBlockSheet();
    private static Key key;
    private static Scan scan;
    private static BlockHitResult aim;
    private static Component hint;
    private static long refreshTick;

    private record Key(Level level, BlockPos pos, BlockPos anchor, Direction face, Direction orientation,
                       int cursor, int pitch, WandSettings settings, int limit, ItemStack material, int supply,
                       boolean creative, CompoundTag tools, BlockItem destructionFilter) {
        @Override public boolean equals(Object other) {
            if (!(other instanceof Key k)) return false;
            return level == k.level && pos.equals(k.pos) && Objects.equals(anchor, k.anchor)
                && face == k.face && orientation == k.orientation && cursor == k.cursor && pitch == k.pitch
                && settings.equals(k.settings) && limit == k.limit && supply == k.supply && creative == k.creative
                && destructionFilter == k.destructionFilter
                && ItemStack.matches(material, k.material) && Objects.equals(tools, k.tools);
        }

        @Override public int hashCode() {
            return Objects.hash(level, pos, anchor, face, orientation, cursor, pitch, settings, limit,
                material.getItem(), material.getTag(), supply, creative, tools, destructionFilter);
        }
    }

    private record Ghost(BlockPos pos, BlockState oldState, BlockState newState, boolean scheduled) {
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
        int cursor = (local.x >= 0.5 ? 1 : 0) | (local.y >= 0.5 ? 2 : 0) | (local.z >= 0.5 ? 4 : 0);
        if (settings.mode() == ShapeMode.DIRECTION) {
            int[] cell = Selection.cell(target, player.getDirection());
            cursor = cursor * 9 + 3 * (cell[0] + 1) + cell[1] + 1;
        }
        BlockItem filter = settings.operation() == Operation.DESTROY
            ? Materials.destructionFilter(player.getOffhandItem()) : null;
        Key next = new Key(player.level, target.getBlockPos(), anchor, target.getDirection(), player.getDirection(),
            cursor, (int) (player.getXRot() / 15), settings, limit, material, supply, player.isCreative(),
            wand.hasTag() && settings.operation() != Operation.PLACE ? wand.getTag().getCompound("Tools").copy() : null,
            filter);
        long now = player.level.getGameTime();
        int loadedChunks = game.level.getChunkSource().getLoadedChunksCount();
        if (!next.equals(key) || scan == null || now >= refreshTick
            && (scan.stale || scan.done && (scan.sections.isEmpty() || loadedChunks != scan.loadedChunks))) {
            key = next;
            scan = new Scan(player, target, next, wand, loadedChunks);
            refreshTick = now + 40;
        }
        scan.advance(player);
    }

    // Keep sparse selections exact and bound dense sections by sampling each octant in both stages.
    private static final class Section {
        private static final int EXACT_LIMIT = 24;
        private final AABB bounds;
        private final List<Ghost> samples = new ArrayList<>();
        private boolean dense;
        private int sampledOctants;

        Section(BlockPos position) {
            int x = position.getX() & ~15, y = position.getY() & ~15, z = position.getZ() & ~15;
            bounds = new AABB(x, y, z, x + 16, y + 16, z + 16);
        }

        void add(BlockPos pos, BlockState before, BlockState after, boolean scheduled) {
            if (!dense && samples.size() == EXACT_LIMIT) {
                dense = true;
                samples.removeIf(sample -> !recordOctant(sample.pos, sample.scheduled));
            }
            if (!dense || recordOctant(pos, scheduled)) samples.add(new Ghost(pos, before, after, scheduled));
        }

        private boolean recordOctant(BlockPos pos, boolean scheduled) {
            int slot = ((pos.getX() & 8) >> 1) | ((pos.getY() & 8) >> 2) | ((pos.getZ() & 8) >> 3);
            if (!scheduled) slot += 8;
            int bit = 1 << slot;
            boolean first = (sampledOctants & bit) == 0;
            sampledOctants |= bit;
            return first;
        }
    }

    private static final class Scan {
        final Key key;
        final BlockHitResult target;
        final BlockPos origin;
        final Iterator<BlockPos> positions;
        final List<PreviewGeometry.Edge> guide;
        final Long2ObjectLinkedOpenHashMap<Section> sections = new Long2ObjectLinkedOpenHashMap<>();
        final Long2ObjectLinkedOpenHashMap<Section> guideSections = new Long2ObjectLinkedOpenHashMap<>();
        final Materials.Orientation orientation;
        final ItemStackHandler availableTools;
        final ItemStackHandler tools;
        final int[] expectedToolUses = new int[9];
        final int loadedChunks;
        final int limit;
        final int radius;
        final boolean wholeSelectionFits;
        int guideEdge;
        int guideStep;
        long selected;
        int processable;
        boolean done;
        boolean stale;

        Scan(Player player, BlockHitResult target, Key key, ItemStack wand, int loadedChunks) {
            this.key = key;
            this.target = target;
            this.loadedChunks = loadedChunks;
            limit = Math.min(key.limit, key.supply);
            origin = key.anchor == null ? key.pos : key.anchor;
            positions = Selection.positions(player.level, key.settings, origin, target, key.orientation);
            guide = PreviewGeometry.guide(key.settings, origin, key.pos, player.level.getMinBuildHeight(),
                player.level.getMaxBuildHeight(), limit);
            radius = key.settings.mode().geometric() ? Selection.radius(key.settings, key.pos.subtract(origin)) : 0;
            wholeSelectionFits = key.creative && !guide.isEmpty()
                && Selection.targetUpperBound(positions, key.settings, limit + 1) <= limit;
            orientation = Materials.Orientation.capture(player);
            availableTools = WandItem.tools(wand.copy());
            tools = WandItem.tools(wand.copy());
            for (int i = 0; i < tools.getSlots(); i++) {
                ItemStack tool = tools.getStackInSlot(i);
                expectedToolUses[i] = tool.isDamageableItem() ? tool.getMaxDamage() - tool.getDamageValue() : Integer.MAX_VALUE;
            }
        }

        void advance(Player player) {
            if (done) return;
            Level level = player.level;
            int budget = 2_048;
            long start = System.nanoTime();
            long deadline = start + 1_750_000;
            for (int probes = 0; probes < 160 && guideEdge < guide.size()
                && System.nanoTime() < start + 500_000; probes++) {
                sampleGuide(player);
            }
            while (budget-- > 0 && System.nanoTime() < deadline && positions.hasNext()) {
                BlockPos pos = positions.next();
                if (pos == null || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) continue;
                if (!level.hasChunkAt(pos)) {
                    Selection.skipUnloadedRun(positions, pos);
                    continue;
                }
                selected++;
                BlockState current = level.getBlockState(pos);
                boolean destroy = key.settings.operation() != Operation.PLACE;
                if (destroy == current.isAir() || !Materials.supported(current)
                    || !Materials.matchesDestructionFilter(current, key.destructionFilter)) continue;
                boolean scheduled = processable < limit;
                int slot = -1;
                if (destroy && !key.creative) {
                    if (current.getDestroySpeed(level, pos) < 0) continue;
                    if (scheduled) slot = Materials.tool(tools, current, level, pos);
                    scheduled &= slot >= 0;
                    if (!scheduled && Materials.tool(availableTools, current, level, pos) < 0) continue;
                }
                BlockState planned = null;
                if (key.settings.operation() != Operation.DESTROY) {
                    planned = Materials.placement(Materials.context(player, pos, target, key.material, orientation));
                    if (planned == null || planned == current) continue;
                }
                if (scheduled) {
                    processable++;
                    if (slot >= 0 && current.getDestroySpeed(level, pos) != 0 && --expectedToolUses[slot] == 0) {
                        tools.setStackInSlot(slot, ItemStack.EMPTY);
                    }
                }
                sections.computeIfAbsent(SectionPos.asLong(pos), ignored -> new Section(pos))
                    .add(pos, current, planned, scheduled);
            }
            done = !positions.hasNext();
            if (done) guideSections.clear();
        }

        private void sampleGuide(Player player) {
            PreviewGeometry.Edge edge = guide.get(guideEdge);
            int steps = Math.min(16, Math.max(1, (int) Math.ceil(edge.from().distanceTo(edge.to()) / 8)));
            var point = edge.from().lerp(edge.to(), (double) guideStep / steps);
            if (++guideStep > steps) {
                guideStep = 0;
                guideEdge++;
            }
            BlockPos pos = onSelection(point);
            Level level = player.level;
            if (pos == null || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)
                || !level.hasChunkAt(pos)) return;
            long section = SectionPos.asLong(pos);
            if (sections.containsKey(section) || guideSections.containsKey(section)) return;
            BlockState current = level.getBlockState(pos);
            boolean destroy = key.settings.operation() != Operation.PLACE;
            if (destroy == current.isAir() || !Materials.supported(current)
                || !Materials.matchesDestructionFilter(current, key.destructionFilter)) return;
            if (destroy && !key.creative && (current.getDestroySpeed(level, pos) < 0
                || Materials.tool(availableTools, current, level, pos) < 0)) return;
            BlockState planned = key.settings.operation() == Operation.DESTROY ? null
                : Materials.placement(Materials.context(player, pos, target, key.material, orientation));
            if (key.settings.operation() != Operation.DESTROY && (planned == null || planned == current)) return;
            Section preview = new Section(pos);
            preview.add(pos, current, planned, wholeSelectionFits);
            guideSections.put(section, preview);
        }

        private BlockPos onSelection(Vec3 point) {
            BlockPos pos = new BlockPos(point);
            if (key.settings.mode() == ShapeMode.FILL) {
                return new BlockPos(clamp(pos.getX(), origin.getX(), key.pos.getX()),
                    clamp(pos.getY(), origin.getY(), key.pos.getY()), clamp(pos.getZ(), origin.getZ(), key.pos.getZ()));
            }
            BlockPos relative = pos.subtract(origin);
            BlockPos candidate = new BlockPos(clamp(relative.getX(), -radius, radius),
                clamp(relative.getY(), -radius, radius), clamp(relative.getZ(), -radius, radius));
            if (includes(candidate)) return origin.offset(candidate);
            for (Direction direction : Direction.values()) {
                BlockPos neighbor = candidate.relative(direction);
                if (includes(neighbor)) return origin.offset(neighbor);
            }
            return null;
        }

        private boolean includes(BlockPos relative) {
            return Selection.includes(key.settings, radius, relative.getX(), relative.getY(), relative.getZ());
        }

        private static int clamp(int value, int a, int b) {
            return Math.max(Math.min(a, b), Math.min(value, Math.max(a, b)));
        }
    }

    static void hud(PoseStack pose, int width, int height) {
        Minecraft game = Minecraft.getInstance();
        if (game.screen != null || game.options.hideGui) return;
        Component text = hint;
        if (text == null && scan != null) {
            String suffix = scan.done ? "" : "+";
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
            double viewDistance = (game.options.getEffectiveRenderDistance() + 1) * 16.0;
            collectVisible(event, game.level, camera, viewDistance);
            drawModels(game, pose, buffers);
        }
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        if (scan != null) {
            for (PreviewGeometry.Edge edge : scan.guide) {
                segment(pose, lines, edge.from(), edge.to(), 0.80F, 0.85F, 0.95F);
            }
            float red = settings.operation() == Operation.PLACE ? 0.15F : 1F;
            float green = settings.operation() == Operation.DESTROY ? 0.15F : 0.95F;
            for (Ghost ghost : VISIBLE_GHOSTS) {
                float r = ghost.scheduled ? red : 0.66F;
                float g = ghost.scheduled ? green : 0.73F;
                float b = ghost.scheduled ? 0.18F : 0.86F;
                BlockState state = ghost.newState == null ? ghost.oldState : ghost.newState;
                var shape = state.getShape(game.level, ghost.pos);
                if (shape.isEmpty()) {
                    LevelRenderer.renderLineBox(pose, lines, new AABB(ghost.pos).inflate(0.003), r, g, b, 1);
                } else {
                    Vec3 base = Vec3.atLowerCornerOf(ghost.pos);
                    shape.forAllEdges((x1, y1, z1, x2, y2, z2) -> segment(pose, lines,
                        base.add(x1, y1, z1), base.add(x2, y2, z2), r, g, b));
                }
            }
        }
        if (settings.mode() == ShapeMode.DIRECTION) {
            grid(pose, lines, aim, game.player.getDirection());
        }
        buffers.endBatch(RenderType.lines());
        pose.popPose();
    }

    private static void collectVisible(RenderLevelStageEvent event, Level level, Vec3 camera, double viewDistance) {
        VISIBLE_SECTIONS.clear();
        VISIBLE_GHOSTS.clear();
        double distanceSquared = viewDistance * viewDistance;
        for (var entry : scan.guideSections.long2ObjectEntrySet()) {
            if (!scan.sections.containsKey(entry.getLongKey())) addVisible(entry.getValue(), event, camera, distanceSquared);
        }
        for (Section section : scan.sections.values()) addVisible(section, event, camera, distanceSquared);
        int totalSamples = 0;
        for (Section section : VISIBLE_SECTIONS) totalSamples += section.samples.size();

        // Spread the render budget over the visible regions, even when the camera is far from the anchor.
        int sectionCount = VISIBLE_SECTIONS.size();
        int drawnSections = Math.min(sectionCount, OUTLINE_BUDGET);
        for (int i = 0; i < drawnSections; i++) {
            Section section = VISIBLE_SECTIONS.get(i * sectionCount / drawnSections);
            int count = section.samples.size();
            int quota = totalSamples <= OUTLINE_BUDGET ? count : Math.min(count, OUTLINE_BUDGET / drawnSections);
            for (int j = 0; j < quota; j++) {
                Ghost ghost = section.samples.get(j * count / quota);
                if (ghost.matches(level)) VISIBLE_GHOSTS.add(ghost);
                else scan.stale = true;
            }
        }
    }

    private static void addVisible(Section section, RenderLevelStageEvent event, Vec3 camera, double distanceSquared) {
        Vec3 center = section.bounds.getCenter();
        double dx = center.x - camera.x, dz = center.z - camera.z;
        if (dx * dx + dz * dz <= distanceSquared && event.getFrustum().isVisible(section.bounds)) VISIBLE_SECTIONS.add(section);
    }

    private static void drawModels(Minecraft game, PoseStack pose,
                                   net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers) {
        VertexConsumer vertices = new TranslucentVertex(buffers.getBuffer(GHOST_LAYER));
        int count = VISIBLE_GHOSTS.size();
        int modelSlots = Math.min(MODEL_BUDGET, count);
        for (int i = 0; i < modelSlots; i++) {
            Ghost ghost = VISIBLE_GHOSTS.get(i * count / modelSlots);
            if (ghost.newState == null || !ghost.scheduled) continue;
            pose.pushPose();
            pose.translate(ghost.pos.getX(), ghost.pos.getY(), ghost.pos.getZ());
            if (!ghost.oldState.isAir()) {
                pose.translate(-0.001, -0.001, -0.001);
                pose.scale(1.002F, 1.002F, 1.002F);
            }
            int light = LevelRenderer.getLightColor(game.level, ghost.pos);
            game.getBlockRenderer().renderSingleBlock(ghost.newState, pose, type -> vertices, light, OverlayTexture.NO_OVERLAY);
            pose.popPose();
        }
        buffers.endBatch(GHOST_LAYER);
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
