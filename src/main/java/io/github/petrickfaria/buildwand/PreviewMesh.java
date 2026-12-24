package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import com.mojang.blaze3d.pipeline.RenderTarget;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DynamicUniforms;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/** A mesh cache for every planned position. Only occluded faces are omitted. */
final class PreviewMesh implements AutoCloseable {
    static final float MODEL_OPACITY = 0.75F;
    private static final RenderPipeline OUTLINES = PreviewRenderTypes.OUTLINES;
    private static final Direction[] FACES = Direction.values();

    private final Level level;
    private final Operation operation;
    private final RenderPipeline modelLayer;
    private final Long2ObjectLinkedOpenHashMap<Region> regions = new Long2ObjectLinkedOpenHashMap<>();
    private final ArrayDeque<Region> dirty = new ArrayDeque<>();
    private final List<Region> visible = new ArrayList<>();
    private final ByteBufferBuilder modelStorage = new ByteBufferBuilder(262_144);
    private final ByteBufferBuilder lineStorage = new ByteBufferBuilder(65_536);
    private final List<BlockModelPart> parts = new ArrayList<>();
    private BufferBuilder modelBuffer;
    private final VertexConsumer fluidBuffer = new VertexConsumer() {
        @Override public VertexConsumer addVertex(float x, float y, float z) { modelBuffer.addVertex(x, y, z); return this; }
        @Override public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            modelBuffer.setColor(red, green, blue, Math.round(alpha * MODEL_OPACITY));
            return this;
        }
        @Override public VertexConsumer setColor(int argb) {
            return setColor(argb >> 16 & 255, argb >> 8 & 255, argb & 255, argb >>> 24);
        }
        @Override public VertexConsumer setUv(float u, float v) { modelBuffer.setUv(u, v); return this; }
        @Override public VertexConsumer setUv1(int u, int v) { modelBuffer.setUv1(u, v); return this; }
        @Override public VertexConsumer setUv2(int u, int v) { modelBuffer.setUv2(u, v); return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { modelBuffer.setNormal(x, y, z); return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    };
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
                modelBuffer = new BufferBuilder(modelStorage, modelLayer.getVertexFormatMode(), modelLayer.getVertexFormat());
                lineBuffer = new BufferBuilder(lineStorage, OUTLINES.getVertexFormatMode(), OUTLINES.getVertexFormat());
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
        if (scheduled && operation == Operation.PLACE && state.is(Blocks.WATER)) {
            // The liquid renderer already emits coordinates relative to this section.
            game.getBlockRenderer().renderLiquid(pos, view, fluidBuffer, state, state.getFluidState());
        } else if (scheduled) {
            var model = game.getBlockRenderer().getBlockModel(state);
            random.setSeed(state.getSeed(pos));
            parts.clear();
            model.collectParts(random, parts);
            for (BlockModelPart part : parts) {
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
        int color = quad.isTinted() ? game.getBlockColors().getColor(state, view, pos, quad.tintIndex()) : 0xFFFFFFFF;
        float shade = view.getShade(quad.direction(), quad.shade());
        modelBuffer.putBulkData(bakePose.last(), quad, (color >> 16 & 255) / 255F * shade,
            (color >> 8 & 255) / 255F * shade, (color & 255) / 255F * shade, MODEL_OPACITY,
            PreviewRenderTypes.light(level, lightPos), OverlayTexture.NO_OVERLAY);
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

    void draw(RenderTarget target, Vec3 camera, Matrix4fc view, Frustum frustum) {
        visible.clear();
        for (Region region : regions.values()) {
            if (region.drawable && (region.models != null || region.lines != null)
                && level.isLoaded(region.origin) && (frustum == null || frustum.isVisible(region.bounds))) {
                region.distance = region.center.distanceToSqr(camera);
                visible.add(region);
            }
        }
        if (visible.isEmpty()) return;
        visible.sort(Comparator.comparingDouble((Region region) -> region.distance).reversed());
        // OpenGL requires uploads to finish before a render pass opens.
        var transforms = new DynamicUniforms.Transform[visible.size()];
        for (int i = 0; i < visible.size(); i++) {
            BlockPos origin = visible.get(i).origin;
            transforms[i] = PreviewRenderTypes.transform(new Matrix4f(view).translate(
                (float) (origin.getX() - camera.x), (float) (origin.getY() - camera.y), (float) (origin.getZ() - camera.z)));
        }
        var uniforms = RenderSystem.getDynamicUniforms().writeTransforms(transforms);
        drawLayer(target, modelLayer, true, uniforms);
        drawLayer(target, OUTLINES, false, uniforms);
    }

    private void drawLayer(RenderTarget target, RenderPipeline layer, boolean models, GpuBufferSlice[] uniforms) {
        int indexCount = 0;
        for (Region region : visible) {
            var buffer = models ? region.models : region.lines;
            if (buffer != null) indexCount = Math.max(indexCount, buffer.count());
        }
        if (indexCount == 0) return;
        try (var pass = PreviewRenderTypes.begin(target, layer, indexCount)) {
            for (int i = 0; i < visible.size(); i++) {
                Region region = visible.get(i);
                var buffer = models ? region.models : region.lines;
                if (buffer != null) buffer.draw(pass, uniforms[i]);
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
        @Override public float getShade(Direction face, boolean shade) { return ((BlockAndTintGetter) level).getShade(face, shade); }
        @Override public LevelLightEngine getLightEngine() { return level.getLightEngine(); }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return ((BlockAndTintGetter) level).getBlockTint(pos, resolver); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinY() { return level.getMinY(); }
    }

}
