package io.github.petrickfaria.buildwand;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import org.joml.Matrix4f;
import com.mojang.blaze3d.pipeline.RenderTarget;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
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
    private final List<Region> validation = new ArrayList<>();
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
    private int verifyRegion;
    private int verifyIndex;

    PreviewMesh(Level level, Operation operation) {
        this.level = level;
        this.operation = operation;
        modelLayer = operation == Operation.DESTROY ? PreviewRenderTypes.DESTRUCTION : PreviewRenderTypes.GHOSTS;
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
                    || !Block.shouldRenderFace(sourceState, level.getBlockState(source.relative(surfaceFace)), surfaceFace)) {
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
        BlockPos pos = at(region, index);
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
        if (operation != Operation.DESTROY || scheduled) {
            var model = game.getModelManager().getBlockStateModelSet().get(state);
            random.setSeed(state.getSeed(pos));
            parts.clear();
            model.collectParts(random, parts);
            for (BlockStateModelPart part : parts) {
                for (Direction face : FACES) {
                    BlockPos neighbor = pos.relative(face);
                    if (!Block.shouldRenderFace(state, view.getBlockState(neighbor), face)) continue;
                    for (BakedQuad quad : part.getQuads(face)) putQuad(game, quad, state, pos, neighbor, scheduled);
                }
                for (BakedQuad quad : part.getQuads(null)) putQuad(game, quad, state, pos, pos, scheduled);
            }
        }
        if (operation != Operation.PLACE || !scheduled) {
            var shape = state.getShape(view, pos);
            WandPreview.drawShape(bakePose, lineBuffer, shape,
                scheduled ? 1F : 0.66F, scheduled ? (operation == Operation.DESTROY ? 0.15F : 0.95F) : 0.73F,
                scheduled ? 0.18F : 0.86F, 2F);
        }
        bakePose.popPose();
    }

    private void putQuad(Minecraft game, BakedQuad quad, BlockState state, BlockPos pos, BlockPos lightPos,
                         boolean scheduled) {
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
        if (!scheduled) color = ARGB.multiply(color, 0xFF99B8E6);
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
            int index = index(neighbor);
            if (region == null || !region.cells.get(index) || region.scheduled.get(index) != view.scheduled
                || Block.shouldRenderFace(state, view.getBlockState(neighbor), direction)) return false;
        }
        return true;
    }

    void draw(RenderTarget target, CameraRenderState cameraState, double distance) {
        Vec3 camera = cameraState.pos;
        visible.clear();
        for (Region region : regions.values()) {
            double dx = region.center.x - camera.x, dz = region.center.z - camera.z;
            if (region.drawable && (region.models != null || region.lines != null) && dx * dx + dz * dz <= distance * distance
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
        final States states = new States();
        final States oldStates = new States();
        int revision;
        boolean queued;
        boolean drawable;
        boolean discarded;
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
        @Override public CardinalLighting cardinalLighting() { return ((BlockAndTintGetter) level).cardinalLighting(); }
        @Override public LevelLightEngine getLightEngine() { return level.getLightEngine(); }
        @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) { return ((BlockAndTintGetter) level).getBlockTint(pos, resolver); }
        @Override public int getHeight() { return level.getHeight(); }
        @Override public int getMinY() { return level.getMinY(); }
    }

}
