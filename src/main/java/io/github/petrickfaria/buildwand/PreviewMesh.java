package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.model.data.ModelData;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/** A mesh cache for every planned position. Only occluded faces are omitted. */
final class PreviewMesh implements AutoCloseable {
    static final float MODEL_OPACITY = 0.75F;
    private static final RenderType MODELS = RenderType.translucentMovingBlock();
    private static final RenderType OUTLINES = RenderType.lines();
    private static final Direction[] FACES = Direction.values();

    private final Level level;
    private final Operation operation;
    private final RenderType modelLayer;
    private final Long2ObjectLinkedOpenHashMap<Region> regions = new Long2ObjectLinkedOpenHashMap<>();
    private final ArrayDeque<Region> dirty = new ArrayDeque<>();
    private final List<Region> visible = new ArrayList<>();
    private final List<Region> validation = new ArrayList<>();
    private final BufferBuilder modelBuffer;
    private final BufferBuilder lineBuffer;
    private final RandomSource random = RandomSource.create();
    private final PoseStack bakePose = new PoseStack();
    private final View view = new View();
    private Region building;
    private int buildRevision;
    private int buildIndex;
    private int verifyRegion;
    private int verifyIndex;

    PreviewMesh(Level level, Operation operation, BufferBuilder modelBuffer, BufferBuilder lineBuffer) {
        this.level = level;
        this.operation = operation;
        modelLayer = operation == Operation.DESTROY ? PreviewRenderTypes.DESTRUCTION : MODELS;
        this.modelBuffer = modelBuffer;
        this.lineBuffer = lineBuffer;
    }

    void add(BlockPos pos, BlockState before, BlockState after, boolean scheduled) {
        long key = SectionPos.asLong(pos);
        Region region = regions.computeIfAbsent(key, id -> {
            Region created = new Region(SectionPos.of(id).origin());
            validation.add(created);
            return created;
        });
        int index = index(pos);
        BlockState state = after == null ? before : after;
        if (region.cells.get(index) && region.states.get(index) == state && region.scheduled.get(index) == scheduled
            && (operation == Operation.PLACE || region.oldStates.get(index) == before)) return;
        if (region.scheduled.get(index) && !scheduled) region.drawable = false;
        region.cells.set(index);
        region.scheduled.set(index, scheduled);
        region.states.put(index, state);
        if (operation != Operation.PLACE) region.oldStates.put(index, before);
        invalidate(region);
        invalidateAdjacent(pos, key);
    }

    void remove(BlockPos pos) {
        long key = SectionPos.asLong(pos);
        Region region = regions.get(key);
        if (region == null) return;
        int index = index(pos);
        if (!region.cells.get(index)) return;
        if (building == region) abortBake();
        region.cells.clear(index);
        region.scheduled.clear(index);
        region.drawable = false;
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

    BlockState placementAt(BlockPos pos, BlockState before) {
        Region region = regions.get(SectionPos.asLong(pos));
        int index = index(pos);
        return region != null && region.cells.get(index)
            && (operation == Operation.PLACE || region.oldStates.get(index) == before)
            ? region.states.get(index) : null;
    }

    void retain(Selection.Footprint footprint) {
        if (building != null) {
            Region pending = building;
            abortBake();
            invalidate(pending);
        }
        for (var iterator = regions.long2ObjectEntrySet().fastIterator(); iterator.hasNext();) {
            Region region = iterator.next().getValue();
            if (footprint.containsSection(region.origin)) continue;
            boolean removed = false;
            if (footprint.intersectsSection(region.origin)) {
                for (int i = region.cells.nextSetBit(0); i >= 0; i = region.cells.nextSetBit(i + 1)) {
                    if (footprint.contains(region.origin.getX() + (i & 15), region.origin.getY() + ((i >> 4) & 15),
                        region.origin.getZ() + (i >> 8))) continue;
                    region.cells.clear(i);
                    region.scheduled.clear(i);
                    removed = true;
                }
            } else {
                region.cells.clear();
                removed = true;
            }
            if (!removed) continue;
            region.drawable = false;
            if (region.cells.isEmpty()) {
                region.close();
                region.discarded = true;
                iterator.remove();
            } else {
                invalidate(region);
            }
            for (Direction face : FACES) {
                Region adjacent = regions.get(SectionPos.asLong(region.origin.relative(face, 16)));
                if (adjacent != null && !adjacent.queued) invalidate(adjacent);
            }
        }
        validation.removeIf(region -> region.discarded);
        verifyRegion = verifyIndex = 0;
    }

    private void invalidate(Region region) {
        region.revision++;
        if (!region.queued) {
            region.queued = true;
            dirty.addLast(region);
        }
    }

    private static int index(BlockPos pos) {
        return (pos.getX() & 15) | (pos.getY() & 15) << 4 | (pos.getZ() & 15) << 8;
    }

    private static BlockPos at(Region region, int index) {
        return region.origin.offset(index & 15, (index >> 4) & 15, index >> 8);
    }

    boolean changed(int budget, Direction surfaceFace, BlockPos seed) {
        if (validation.isEmpty()) return false;
        for (int probes = 0; probes < budget; probes++) {
            Region region = validation.get(verifyRegion);
            int next = region.cells.nextSetBit(verifyIndex);
            if (next < 0) {
                verifyIndex = 0;
                if (++verifyRegion >= validation.size()) {
                    verifyRegion = 0;
                    return false;
                }
                continue;
            }
            verifyIndex = next + 1;
            BlockPos pos = at(region, next);
            if (!level.hasChunkAt(pos)) return true;
            BlockState state = level.getBlockState(pos);
            if (operation == Operation.PLACE ? !state.isAir() : region.oldStates.get(next) != state) return true;
            if (surfaceFace != null) {
                boolean place = operation == Operation.PLACE;
                BlockPos source = place ? pos.relative(surfaceFace.getOpposite()) : pos;
                BlockState sourceState = place ? level.getBlockState(source) : state;
                if (!level.hasChunkAt(source) || !sourceState.is(level.getBlockState(seed).getBlock())
                    || !Block.shouldRenderFace(sourceState, level, source, surfaceFace, source.relative(surfaceFace))) {
                    return true;
                }
            }
        }
        return false;
    }

    void bake(Minecraft game) {
        // Give the waiting sections a larger share of the frame while the preview is changing.
        long deadline = System.nanoTime() + (dirty.size() > 4 ? 6_000_000 : 3_000_000);
        int budget = 8192;
        while (budget > 0 && System.nanoTime() < deadline) {
            if (building == null) {
                building = dirty.pollFirst();
                if (building == null) return;
                if (building.discarded) {
                    building = null;
                    continue;
                }
                building.queued = false;
                buildRevision = building.revision;
                buildIndex = 0;
                modelBuffer.begin(modelLayer.mode(), modelLayer.format());
                lineBuffer.begin(OUTLINES.mode(), OUTLINES.format());
            }
            int next = building.cells.nextSetBit(buildIndex);
            if (next < 0) {
                building.models = upload(modelBuffer, building.models);
                building.lines = upload(lineBuffer, building.lines);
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

    private static VertexBuffer upload(BufferBuilder builder, VertexBuffer previous) {
        var data = builder.endOrDiscardIfEmpty();
        if (data == null) {
            if (previous != null) previous.close();
            return null;
        }
        VertexBuffer buffer = previous == null ? new VertexBuffer() : previous;
        buffer.bind();
        buffer.upload(data);
        VertexBuffer.unbind();
        return buffer;
    }

    private void tessellate(Minecraft game, Region region, int index) {
        BlockPos pos = at(region, index);
        BlockState state = region.states.get(index);
        boolean scheduled = region.scheduled.get(index);
        view.scheduled = scheduled;
        // Minecraft can cull all model faces of a buried full block without tessellating it.
        if (state.isSolidRender(view, pos) && buried(pos, state)) return;

        bakePose.pushPose();
        bakePose.translate(pos.getX() - region.origin.getX(), pos.getY() - region.origin.getY(),
            pos.getZ() - region.origin.getZ());
        BlockState before = operation == Operation.PLACE ? Blocks.AIR.defaultBlockState() : region.oldStates.get(index);
        if (!before.isAir()) {
            bakePose.translate(-0.002, -0.002, -0.002);
            bakePose.scale(1.004F, 1.004F, 1.004F);
        }
        if (operation == Operation.DESTROY) {
            if (scheduled) destructionFaces(game, state, pos);
        } else {
            var dispatcher = game.getBlockRenderer();
            var model = dispatcher.getBlockModel(state);
            long seed = state.getSeed(pos);
            VertexConsumer vertices = scheduled ? modelBuffer : new TintedVertex(modelBuffer);
            if (state.getBlock().getClass() == Block.class && state.isSolidRender(view, pos)) {
                cubeFaces(game, model, state, pos, seed, vertices);
            } else {
                random.setSeed(seed);
                for (RenderType layer : model.getRenderTypes(state, random, ModelData.EMPTY)) {
                    dispatcher.getModelRenderer().tesselateBlock(view, model, state, pos, bakePose,
                        vertices, true, random, seed, OverlayTexture.NO_OVERLAY, ModelData.EMPTY, layer);
                }
            }
        }
        // A blue outline identifies deferred blocks even when the material texture has no blue channel.
        if (operation != Operation.PLACE || !scheduled) {
            var shape = state.getShape(view, pos);
            WandPreview.drawShape(bakePose, lineBuffer, shape,
                scheduled ? 1F : 0.66F, scheduled ? (operation == Operation.DESTROY ? 0.15F : 0.95F) : 0.73F,
                scheduled ? 0.18F : 0.86F);
        }
        bakePose.popPose();
    }

    // Ordinary solid blocks use the same baked quads with flat face lighting in the preview.
    private void cubeFaces(Minecraft game, BakedModel model, BlockState state, BlockPos pos, long seed, VertexConsumer vertices) {
        random.setSeed(seed);
        for (RenderType layer : model.getRenderTypes(state, random, ModelData.EMPTY)) {
            for (Direction face : FACES) {
                BlockPos neighbor = pos.relative(face);
                if (!Block.shouldRenderFace(state, view, pos, face, neighbor)) continue;
                random.setSeed(seed);
                for (BakedQuad quad : model.getQuads(state, face, random, ModelData.EMPTY, layer)) {
                    putQuad(game, vertices, quad, state, pos, neighbor);
                }
            }
            random.setSeed(seed);
            for (BakedQuad quad : model.getQuads(state, null, random, ModelData.EMPTY, layer)) {
                putQuad(game, vertices, quad, state, pos, pos);
            }
        }
    }

    private void putQuad(Minecraft game, VertexConsumer vertices, BakedQuad quad, BlockState state, BlockPos pos, BlockPos lightPos) {
        float shade = level.getShade(quad.getDirection(), quad.isShade()) / 255F;
        int rgb = quad.isTinted() ? game.getBlockColors().getColor(state, view, pos, quad.getTintIndex()) : 0xFFFFFF;
        int light = LevelRenderer.getLightColor(level, lightPos);
        vertices.putBulkData(bakePose.last(), quad, (rgb >> 16 & 255) * shade, (rgb >> 8 & 255) * shade,
            (rgb & 255) * shade, light, OverlayTexture.NO_OVERLAY);
    }

    private void destructionFaces(Minecraft game, BlockState state, BlockPos pos) {
        var model = game.getBlockRenderer().getBlockModel(state);
        long seed = state.getSeed(pos);
        random.setSeed(seed);
        for (RenderType layer : model.getRenderTypes(state, random, ModelData.EMPTY)) {
            for (Direction face : FACES) {
                if (!Block.shouldRenderFace(state, level, pos, face, pos.relative(face))) continue;
                random.setSeed(seed);
                for (BakedQuad quad : model.getQuads(state, face, random, ModelData.EMPTY, layer)) addRedFace(quad);
            }
            random.setSeed(seed);
            for (BakedQuad quad : model.getQuads(state, null, random, ModelData.EMPTY, layer)) addRedFace(quad);
        }
    }

    private void addRedFace(BakedQuad quad) {
        int[] vertices = quad.getVertices();
        int stride = vertices.length / 4;
        var transform = bakePose.last().pose();
        var normal = quad.getDirection().getNormal();
        for (int i = 0; i < vertices.length; i += stride) {
            modelBuffer.vertex(transform, Float.intBitsToFloat(vertices[i]) + 0.002F * normal.getX(),
                Float.intBitsToFloat(vertices[i + 1]) + 0.002F * normal.getY(),
                Float.intBitsToFloat(vertices[i + 2]) + 0.002F * normal.getZ())
                .color(1F, 0F, 0F, 0.5F).endVertex();
        }
    }

    private boolean buried(BlockPos pos, BlockState state) {
        for (Direction direction : FACES) {
            BlockPos neighbor = pos.relative(direction);
            Region region = regions.get(SectionPos.asLong(neighbor));
            int index = index(neighbor);
            if (region == null || !region.cells.get(index) || region.scheduled.get(index) != view.scheduled
                || Block.shouldRenderFace(state, view, pos, direction, neighbor)) return false;
        }
        return true;
    }

    void draw(RenderLevelStageEvent event, double distance) {
        Vec3 camera = event.getCamera().getPosition();
        visible.clear();
        for (Region region : regions.values()) {
            double dx = region.center.x - camera.x, dz = region.center.z - camera.z;
            if (region.drawable && (region.models != null || region.lines != null) && dx * dx + dz * dz <= distance * distance
                && level.hasChunkAt(region.origin) && event.getFrustum().isVisible(region.bounds)) {
                region.distance = region.center.distanceToSqr(camera);
                visible.add(region);
            }
        }
        if (visible.isEmpty()) return;
        visible.sort(Comparator.comparingDouble((Region region) -> region.distance).reversed());
        drawLayer(event, camera, modelLayer, true);
        drawLayer(event, camera, OUTLINES, false);
    }

    private void drawLayer(RenderLevelStageEvent event, Vec3 camera, RenderType layer, boolean models) {
        float[] color = RenderSystem.getShaderColor().clone();
        layer.setupRenderState();
        boolean ghost = models && operation != Operation.DESTROY;
        if (ghost) {
            RenderSystem.setShaderColor(1F, 1F, 1F, MODEL_OPACITY);
            // The real world still occludes the preview. Ghosts must not occlude the point markers.
            RenderSystem.depthMask(false);
        }
        try {
            PoseStack pose = event.getPoseStack();
            for (Region region : visible) {
                VertexBuffer buffer = models ? region.models : region.lines;
                if (buffer == null) continue;
                pose.pushPose();
                pose.translate(region.origin.getX() - camera.x, region.origin.getY() - camera.y,
                    region.origin.getZ() - camera.z);
                buffer.bind();
                buffer.drawWithShader(pose.last().pose(), event.getProjectionMatrix(), RenderSystem.getShader());
                pose.popPose();
            }
        } finally {
            VertexBuffer.unbind();
            layer.clearRenderState();
            if (ghost) {
                RenderSystem.depthMask(true);
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            }
        }
    }

    @Override public void close() {
        abortBake();
        for (Region region : regions.values()) region.close();
    }

    private void abortBake() {
        if (building == null) return;
        var models = modelBuffer.endOrDiscardIfEmpty();
        if (models != null) models.release();
        var lines = lineBuffer.endOrDiscardIfEmpty();
        if (lines != null) lines.release();
        building = null;
    }

    private static final class Region {
        final BlockPos origin;
        final AABB bounds;
        final Vec3 center;
        final BitSet cells = new BitSet();
        final BitSet scheduled = new BitSet();
        final States states = new States();
        final States oldStates = new States();
        int revision;
        boolean queued;
        boolean drawable;
        boolean discarded;
        double distance;
        VertexBuffer models;
        VertexBuffer lines;

        Region(BlockPos origin) {
            this.origin = origin;
            bounds = new AABB(origin, origin.offset(16, 16, 16));
            center = bounds.getCenter();
        }

        void close() {
            if (models != null) models.close();
            if (lines != null) lines.close();
        }
    }

    // Filled sections generally use one block state. Store the exceptions only.
    private static final class States {
        private BlockState common;
        private Int2ObjectOpenHashMap<BlockState> exceptions;

        void put(int index, BlockState state) {
            if (common == null) common = state;
            if (state != common) {
                if (exceptions == null) exceptions = new Int2ObjectOpenHashMap<>();
                exceptions.put(index, state);
            } else if (exceptions != null) exceptions.remove(index);
        }

        BlockState get(int index) {
            return exceptions == null ? common : exceptions.getOrDefault(index, common);
        }
    }

    private final class View implements BlockAndTintGetter {
        boolean scheduled;

        @Override public BlockState getBlockState(BlockPos pos) {
            if (operation == Operation.DESTROY) return level.getBlockState(pos);
            Region region = regions.get(SectionPos.asLong(pos));
            int index = index(pos);
            if (region != null && region.cells.get(index)) {
                return region.scheduled.get(index) == scheduled ? region.states.get(index) : Blocks.AIR.defaultBlockState();
            }
            return level.getBlockState(pos);
        }

        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return level.getBlockEntity(pos); }
        @Override public float getShade(Direction face, boolean shade) { return level.getShade(face, shade); }
        @Override public LevelLightEngine getLightEngine() { return level.getLightEngine(); }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return level.getBlockTint(pos, resolver); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinBuildHeight() { return level.getMinBuildHeight(); }
    }

    private record TintedVertex(VertexConsumer delegate) implements VertexConsumer {
        @Override public VertexConsumer vertex(double x, double y, double z) { delegate.vertex(x, y, z); return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) {
            delegate.color(r * 60 / 100, g * 72 / 100, b * 90 / 100, a);
            return this;
        }
        @Override public VertexConsumer uv(float u, float v) { delegate.uv(u, v); return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { delegate.uv2(u, v); return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { delegate.normal(x, y, z); return this; }
        @Override public void endVertex() { delegate.endVertex(); }
        @Override public void defaultColor(int r, int g, int b, int a) { delegate.defaultColor(r, g, b, a); }
        @Override public void unsetDefaultColor() { delegate.unsetDefaultColor(); }
    }
}
