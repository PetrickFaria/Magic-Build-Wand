package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import org.joml.Matrix4f;
import com.mojang.blaze3d.pipeline.RenderTarget;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/** A mesh cache for every planned position. Only occluded faces are omitted. */
final class PreviewMesh implements AutoCloseable {
    static final float MODEL_OPACITY = 0.75F;
    private static final RenderType OUTLINES = PreviewRenderTypes.OUTLINES;
    private static final Direction[] FACES = Direction.values();

    private final Level level;
    private final Operation operation;
    private final RenderType modelLayer;
    private final Long2ObjectLinkedOpenHashMap<Region> regions = new Long2ObjectLinkedOpenHashMap<>();
    private final ArrayDeque<Region> dirty = new ArrayDeque<>();
    private final List<Region> visible = new ArrayList<>();
    private final ByteBufferBuilder modelStorage = new ByteBufferBuilder(262_144);
    private final ByteBufferBuilder lineStorage = new ByteBufferBuilder(65_536);
    private final List<BlockStateModelPart> parts = new ArrayList<>();
    private final QuadInstance instance = new QuadInstance();
    private BufferBuilder modelBuffer;
    private BufferBuilder lineBuffer;
    private final RandomSource random = RandomSource.create();
    private final PoseStack bakePose = new PoseStack();
    private final View view = new View();
    private Region building;
    private int buildRevision;
    private int buildIndex;

    PreviewMesh(Level level, Operation operation) {
        this.level = level;
        this.operation = operation;
        modelLayer = operation == Operation.DESTROY ? PreviewRenderTypes.DESTRUCTION : PreviewRenderTypes.GHOSTS;
    }

    void add(PreviewPlan.Change change) {
        BlockPos pos = change.pos();
        long key = SectionPos.asLong(pos);
        Region region = regions.computeIfAbsent(key, id -> new Region(SectionPos.of(id).origin()));
        int index = SectionStates.index(pos);
        region.cells.set(index);
        region.scheduled.set(index, change.scheduled());
        region.states.put(index, change.after() == null ? change.before() : change.after());
        if (operation != Operation.PLACE) region.oldStates.put(index, change.before());
        invalidate(region);
        invalidateAdjacent(pos, key);
    }

    private void invalidateAdjacent(BlockPos pos, long key) {
        if (onSectionEdge(pos.getX()) || onSectionEdge(pos.getY()) || onSectionEdge(pos.getZ())) {
            for (Direction face : FACES) {
                long neighbor = SectionPos.asLong(pos.relative(face));
                Region adjacent = neighbor == key ? null : regions.get(neighbor);
                if (adjacent != null && !adjacent.queued) invalidate(adjacent);
            }
        }
    }

    private static boolean onSectionEdge(int coordinate) {
        return (coordinate & 15) == 0 || (coordinate & 15) == 15;
    }

    private void invalidate(Region region) {
        region.revision++;
        if (!region.queued) {
            region.queued = true;
            dirty.addLast(region);
        }
    }

    void bake(Minecraft game) {
        // Give the waiting sections a larger share of the frame while the preview is changing.
        long deadline = System.nanoTime() + (dirty.size() > 4 ? 6_000_000 : 3_000_000);
        int budget = 8192;
        while (budget > 0 && System.nanoTime() < deadline) {
            if (building == null) {
                building = dirty.pollFirst();
                if (building == null) return;
                building.queued = false;
                buildRevision = building.revision;
                buildIndex = 0;
                modelBuffer = new BufferBuilder(modelStorage, modelLayer.primitiveTopology(), modelLayer.format());
                lineBuffer = new BufferBuilder(lineStorage, OUTLINES.primitiveTopology(), OUTLINES.format());
            }
            int next = building.cells.nextSetBit(buildIndex);
            if (next < 0) {
                building.models = PreviewRenderTypes.upload(modelBuffer, building.models);
                building.lines = PreviewRenderTypes.upload(lineBuffer, building.lines);
                building.drawable = true;
                if (building.revision != buildRevision && !building.queued) invalidate(building);
                building = null;
            } else {
                tessellate(game, building, next);
                buildIndex = next + 1;
                budget--;
            }
        }
    }

    private void tessellate(Minecraft game, Region region, int index) {
        BlockPos pos = SectionStates.position(region.origin, index);
        BlockState state = region.states.get(index);
        boolean scheduled = region.scheduled.get(index);
        view.scheduled = scheduled;
        if (state.isSolidRender() && buried(pos, state)) return;

        bakePose.pushPose();
        bakePose.translate(pos.getX() - region.origin.getX(), pos.getY() - region.origin.getY(),
            pos.getZ() - region.origin.getZ());
        BlockState before = operation == Operation.PLACE ? Blocks.AIR.defaultBlockState() : region.oldStates.get(index);
        if (!before.isAir()) {
            bakePose.translate(-0.002, -0.002, -0.002);
            bakePose.scale(1.004F, 1.004F, 1.004F);
        }
        if (scheduled) {
            var model = game.getModelManager().getBlockStateModelSet().get(state);
            random.setSeed(state.getSeed(pos));
            parts.clear();
            model.collectParts(random, parts);
            for (BlockStateModelPart part : parts) {
                for (Direction face : FACES) {
                    BlockPos neighbor = pos.relative(face);
                    if (!Block.shouldRenderFace(state, view.getBlockState(neighbor), face)) continue;
                    for (BakedQuad quad : part.getQuads(face)) putQuad(game, quad, state, pos, neighbor);
                }
                for (BakedQuad quad : part.getQuads(null)) putQuad(game, quad, state, pos, pos);
            }
        }
        if (operation != Operation.PLACE || !scheduled) {
            var shape = operation == Operation.REPLACE ? before.getShape(level, pos) : state.getShape(view, pos);
            WandPreview.drawShape(bakePose, lineBuffer, shape,
                scheduled ? 1F : 0.66F, scheduled ? (operation == Operation.DESTROY ? 0.15F : 0.95F) : 0.73F,
                scheduled ? 0.18F : 1F, scheduled ? 3F : 2F);
        }
        bakePose.popPose();
    }

    private void putQuad(Minecraft game, BakedQuad quad, BlockState state, BlockPos pos, BlockPos lightPos) {
        if (operation == Operation.DESTROY) {
            var transform = bakePose.last().pose();
            var normal = quad.direction().getUnitVec3i();
            for (int i = 0; i < BakedQuad.VERTEX_COUNT; i++) {
                var vertex = quad.position(i);
                modelBuffer.addVertex(transform, vertex.x() + 0.002F * normal.getX(),
                    vertex.y() + 0.002F * normal.getY(), vertex.z() + 0.002F * normal.getZ())
                    .setColor(1F, 0F, 0F, 0.5F);
            }
            return;
        }
        var colorSource = quad.materialInfo().isTinted()
            ? game.getBlockColors().getTintSource(state, quad.materialInfo().tintIndex()) : null;
        int color = colorSource == null ? 0xFFFFFFFF : colorSource.colorInWorld(state, view, pos);
        instance.setColor(ARGB.color((int) (MODEL_OPACITY * 255), color));
        instance.setBrightness((short) (view.cardinalLighting().byFace(quad.direction()) * 255));
        instance.setLightCoords(PreviewRenderTypes.light(level, lightPos));
        instance.setOverlayCoords(OverlayTexture.NO_OVERLAY);
        modelBuffer.putBakedQuad(bakePose.last(), quad, instance);
    }

    private boolean buried(BlockPos pos, BlockState state) {
        for (Direction direction : FACES) {
            BlockPos neighbor = pos.relative(direction);
            Region region = regions.get(SectionPos.asLong(neighbor));
            int index = SectionStates.index(neighbor);
            if (region == null || !region.cells.get(index) || region.scheduled.get(index) != view.scheduled
                || Block.shouldRenderFace(state, view.getBlockState(neighbor), direction)) return false;
        }
        return true;
    }

    void draw(RenderTarget target, CameraRenderState cameraState) {
        Vec3 camera = cameraState.pos;
        visible.clear();
        for (Region region : regions.values()) {
            if (region.drawable && (region.models != null || region.lines != null)
                && level.hasChunkAt(region.origin) && cameraState.cullFrustum.isVisible(region.bounds)) {
                region.distance = region.center.distanceToSqr(camera);
                visible.add(region);
            }
        }
        if (visible.isEmpty()) return;
        visible.sort(Comparator.comparingDouble((Region region) -> region.distance).reversed());
        drawLayer(target, cameraState, modelLayer, true);
        drawLayer(target, cameraState, OUTLINES, false);
    }

    private void drawLayer(RenderTarget target, CameraRenderState state, RenderType layer, boolean models) {
        int indexCount = 0;
        for (Region region : visible) {
            var buffer = models ? region.models : region.lines;
            if (buffer != null) indexCount = Math.max(indexCount, buffer.count());
        }
        if (indexCount == 0) return;
        try (var pass = PreviewRenderTypes.begin(target, layer, indexCount)) {
            Matrix4f transform = new Matrix4f();
            for (Region region : visible) {
                var buffer = models ? region.models : region.lines;
                if (buffer == null) continue;
                transform.set(state.viewRotationMatrix).translate((float) (region.origin.getX() - state.pos.x),
                    (float) (region.origin.getY() - state.pos.y), (float) (region.origin.getZ() - state.pos.z));
                buffer.draw(pass, layer, transform);
            }
        }
    }

    @Override public void close() {
        abortBake();
        for (Region region : regions.values()) region.close();
        modelStorage.close();
        lineStorage.close();
    }

    private void abortBake() {
        if (building == null) return;
        modelStorage.discard();
        lineStorage.discard();
        modelBuffer = null;
        lineBuffer = null;
        building = null;
    }

    private static final class Region {
        final BlockPos origin;
        final AABB bounds;
        final Vec3 center;
        final BitSet cells = new BitSet();
        final BitSet scheduled = new BitSet();
        final SectionStates states = new SectionStates();
        final SectionStates oldStates = new SectionStates();
        int revision;
        boolean queued;
        boolean drawable;
        double distance;
        PreviewRenderTypes.Buffer models;
        PreviewRenderTypes.Buffer lines;

        Region(BlockPos origin) {
            this.origin = origin;
            bounds = new AABB(Vec3.atLowerCornerOf(origin), Vec3.atLowerCornerOf(origin.offset(16, 16, 16)));
            center = bounds.getCenter();
        }

        void close() {
            if (models != null) models.close();
            if (lines != null) lines.close();
        }
    }

    private final class View implements BlockAndTintGetter {
        boolean scheduled;

        @Override public BlockState getBlockState(BlockPos pos) {
            if (operation == Operation.DESTROY) return level.getBlockState(pos);
            Region region = regions.get(SectionPos.asLong(pos));
            int index = SectionStates.index(pos);
            if (region != null && region.cells.get(index)) {
                return region.scheduled.get(index) == scheduled ? region.states.get(index) : Blocks.AIR.defaultBlockState();
            }
            return level.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return level.getBlockEntity(pos); }
        @Override public CardinalLighting cardinalLighting() { return ((BlockAndTintGetter) level).cardinalLighting(); }
        @Override public LevelLightEngine getLightEngine() { return level.getLightEngine(); }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return ((BlockAndTintGetter) level).getBlockTint(pos, resolver); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinY() { return level.getMinY(); }
    }

}
