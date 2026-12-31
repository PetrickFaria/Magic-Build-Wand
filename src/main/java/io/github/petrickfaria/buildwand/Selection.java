package io.github.petrickfaria.buildwand;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

final class Selection {
    private Selection() {}

    static Iterator<BlockPos> positions(Level level, WandSettings settings, BlockPos anchor,
                                        BlockHitResult hit, Direction facing) {
        return positions(level, settings, anchor, hit, facing, null);
    }

    static Iterator<BlockPos> positions(Level level, WandSettings settings, BlockPos anchor,
                                        BlockHitResult hit, Direction facing, Consumer<BlockPos> observeSurface) {
        return positions(level, settings, anchor, hit, facing, observeSurface, null);
    }

    static Iterator<BlockPos> positions(Level level, WandSettings settings, BlockPos anchor,
                                        BlockHitResult hit, Direction facing, Consumer<BlockPos> observeSurface,
                                        Predicate<BlockPos> loadSurface) {
        boolean place = settings.operation() == Operation.PLACE;
        BlockPos end = hit.getBlockPos();
        return switch (settings.mode()) {
            case AREA -> new Surface(level, end, hit.getDirection(), place, observeSurface, loadSurface);
            case DIRECTION -> line(hit, facing, place, settings.length()).iterator();
            default -> {
                Footprint footprint = footprint(level, settings, anchor, end);
                if (settings.mode() == ShapeMode.SPHERE && settings.hollow()) {
                    yield new HollowSphere(anchor, footprint.bounds, footprint.radius, footprint.limit);
                }
                if (settings.mode() == ShapeMode.STAR_3D) yield new StarVolume(footprint);
                yield new Volume(footprint);
            }
        };
    }

    static boolean starBoundsClipped(Level level, WandSettings settings, BlockPos anchor, BlockPos end) {
        return footprint(level, settings, anchor, end, false).worldClipped;
    }

    static Footprint footprint(Level level, WandSettings settings, BlockPos anchor, BlockPos end) {
        return footprint(level, settings, anchor, end, true);
    }

    private static Footprint footprint(Level level, WandSettings settings, BlockPos anchor, BlockPos end, boolean cache) {
        BlockPos delta = end.subtract(anchor);
        if (settings.mode() == ShapeMode.FILL) {
            return new Footprint(anchor, Box.between(BlockPos.ZERO, delta).clipHeight(level, anchor), settings, 0, 0, null, false);
        }
        long limit = voxelLimit(settings, squaredRadius(settings, delta));
        int radius = (int) Math.sqrt(limit);
        StarShape star = settings.mode().star() ? new StarShape(settings.tips(), radius, cache) : null;
        Box requested;
        if (star == null) requested = new Box(-radius, -radius, -radius, radius, radius, radius);
        else {
            int u = star.horizontalExtent(radius);
            int down = star.lowerExtent(radius);
            int depth = settings.mode() == ShapeMode.STAR_3D ? StarShape.halfDepth(radius) : 0;
            requested = null;
            if ((settings.planes() & 1) != 0) requested = new Box(-u, -depth, -radius, u, depth, down);
            if ((settings.planes() & 2) != 0) {
                Box xy = new Box(-u, -down, -depth, u, radius, depth);
                requested = requested == null ? xy : requested.union(xy);
            }
            if ((settings.planes() & 4) != 0) {
                Box yz = new Box(-depth, -down, -u, depth, radius, u);
                requested = requested == null ? yz : requested.union(yz);
            }
        }
        requested = requested.clipExtension(settings.extension());
        Box bounds = requested.clipHeight(level, anchor);
        if (star != null) bounds = bounds.clipBorder(level, anchor);
        return new Footprint(anchor, bounds, settings, radius, limit, star, !bounds.equals(requested));
    }

    record Footprint(BlockPos origin, Box bounds, WandSettings settings, int radius, long limit, StarShape star,
                     boolean worldClipped) {
        boolean contains(int x, int y, int z) {
            x -= origin.getX();
            y -= origin.getY();
            z -= origin.getZ();
            return bounds.contains(x, y, z) && includesOffset(x, y, z);
        }

        boolean includesOffset(int x, int y, int z) {
            return includes(settings, limit, star, radius, x, y, z);
        }

        long width() { return (long) bounds.x1 - bounds.x0 + 1; }
        long height() { return (long) bounds.y1 - bounds.y0 + 1; }
        long depth() { return (long) bounds.z1 - bounds.z0 + 1; }

        // Solid 3D shapes are convex. Their farthest box corner is sufficient for testing a whole section.
        boolean containsSection(BlockPos section) {
            int x = section.getX() - origin.getX(), y = section.getY() - origin.getY(), z = section.getZ() - origin.getZ();
            if (!bounds.contains(x, y, z) || !bounds.contains(x + 15, y + 15, z + 15)) return false;
            return switch (settings.mode()) {
                case FILL -> true;
                case CUBE -> !settings.hollow();
                case SPHERE -> !settings.hollow() && norm(farthest(x), farthest(y), farthest(z)) <= limit;
                default -> false;
            };
        }

        boolean intersectsSection(BlockPos section) {
            int x = section.getX() - origin.getX(), y = section.getY() - origin.getY(), z = section.getZ() - origin.getZ();
            if (x > bounds.x1 || x + 15 < bounds.x0 || y > bounds.y1 || y + 15 < bounds.y0
                || z > bounds.z1 || z + 15 < bounds.z0) return false;
            if (settings.mode() == ShapeMode.SPHERE) {
                if (norm(nearest(x), nearest(y), nearest(z)) > limit) return false;
                return !settings.hollow() || norm(farthest(x) + 1, farthest(y), farthest(z)) > limit
                    || norm(farthest(x), farthest(y) + 1, farthest(z)) > limit
                    || norm(farthest(x), farthest(y), farthest(z) + 1) > limit;
            }
            return true;
        }

        private static int nearest(int offset) {
            return Math.max(0, Math.max(offset, -offset - 15));
        }

        private static int farthest(int offset) {
            return Math.max(Math.abs(offset), Math.abs(offset + 15));
        }
    }

    static int targetUpperBound(Iterator<BlockPos> positions, WandSettings settings, int limit) {
        return switch (settings.mode()) {
            case DIRECTION -> Math.min(limit, settings.length());
            case AREA -> limit;
            case STAR_3D -> ((StarVolume) positions).upperBound(limit);
            default -> positions instanceof HollowSphere sphere ? sphere.upperBound(limit) : ((Volume) positions).upperBound(limit);
        };
    }

    static void skipUnloadedRun(Iterator<BlockPos> positions, BlockPos pos) {
        if (positions instanceof Volume volume) volume.skipUnloadedRun(pos);
        else if (positions instanceof HollowSphere sphere) sphere.skipUnloadedRun(pos);
        else if (positions instanceof StarVolume star) star.skipUnloadedRun(pos);
    }

    static List<BlockPos> line(BlockHitResult hit, Direction facing, boolean place, int length) {
        int[] cell = cell(hit, facing);
        BlockPos delta = lineStep(hit.getDirection(), facing, place, cell[0], cell[1]);
        return java.util.stream.IntStream.range(0, length)
            .mapToObj(i -> hit.getBlockPos().offset(delta.multiply(i + (place ? 1 : 0)))).toList();
    }

    static BlockPos lineStep(Direction face, Direction facing, boolean place, int column, int row) {
        Vec3 normal = Vec3.atLowerCornerOf(face.getUnitVec3i());
        Vec3 up = up(face, facing);
        Vec3 step = normal.scale(place && (column != 0 || row != 0) ? 1 : -1)
            .add(up.cross(normal).scale(column)).add(up.scale(row));
        return BlockPos.containing(step.x, step.y, step.z);
    }

    static int[] cell(BlockHitResult hit, Direction facing) {
        Vec3 normal = Vec3.atLowerCornerOf(hit.getDirection().getUnitVec3i());
        Vec3 up = up(hit.getDirection(), facing);
        Vec3 right = up.cross(normal);
        Vec3 local = hit.getLocation().subtract(Vec3.atCenterOf(hit.getBlockPos()));
        return new int[]{third(local.dot(right)), third(local.dot(up))};
    }

    static Vec3 up(Direction face, Direction facing) {
        return face.getAxis().isVertical() ? Vec3.atLowerCornerOf(facing.getUnitVec3i()) : new Vec3(0, 1, 0);
    }

    private static int third(double coordinate) {
        return coordinate < -1.0 / 6 ? -1 : coordinate > 1.0 / 6 ? 1 : 0;
    }

    static int radius(WandSettings settings, BlockPos delta) {
        return (int) Math.sqrt(voxelLimit(settings, squaredRadius(settings, delta)));
    }

    static long voxelLimit(WandSettings settings, long squared) {
        return switch (settings.mode()) {
            // Squared voxel-center distances are integral. At integer R this is exactly R² + R.
            case CIRCLE, SPHERE -> squared + (long) (Math.sqrt(squared) + 0.25);
            default -> squared;
        };
    }

    static long squaredRadius(WandSettings settings, BlockPos delta) {
        int x = Math.abs(delta.getX());
        int y = Math.abs(delta.getY());
        int z = Math.abs(delta.getZ());
        if (settings.mode() == ShapeMode.PYRAMID) return square(Math.max(x, z));
        if (settings.mode() == ShapeMode.CUBE) return square(Math.max(x, Math.max(y, z)));
        if (settings.mode() == ShapeMode.SPHERE || settings.mode() == ShapeMode.STAR_3D) return norm(x, y, z);
        long radius = 0;
        if ((settings.planes() & 1) != 0) radius = projectedRadius(settings.mode(), x, z);
        if ((settings.planes() & 2) != 0) radius = Math.max(radius, projectedRadius(settings.mode(), x, y));
        if ((settings.planes() & 4) != 0) radius = Math.max(radius, projectedRadius(settings.mode(), y, z));
        return radius;
    }

    static boolean needsInPlaneDistance(WandSettings settings, BlockPos origin, BlockPos end) {
        return settings.mode() == ShapeMode.STAR_2D && !origin.equals(end)
            && squaredRadius(settings, end.subtract(origin)) == 0;
    }

    private static long projectedRadius(ShapeMode mode, int a, int b) {
        return (mode == ShapeMode.CIRCLE || mode == ShapeMode.STAR_2D) ? norm(a, b, 0) : square(Math.max(a, b));
    }

    private static long square(int value) { return (long) value * value; }

    private static long norm(int x, int y, int z) {
        return (long) x * x + (long) y * y + (long) z * z;
    }

    private static boolean disk(int x, int y, long limit, boolean hollow) {
        return norm(x, y, 0) <= limit && (!hollow || norm(Math.abs(x) + 1, y, 0) > limit
            || norm(x, Math.abs(y) + 1, 0) > limit);
    }

    static boolean includes(WandSettings settings, int radius, int x, int y, int z) {
        return includes(settings, voxelLimit(settings, square(radius)),
            settings.mode().star() ? new StarShape(settings.tips(), radius, false) : null, radius, x, y, z);
    }

    private static boolean includes(WandSettings settings, long limit, StarShape star, int radius, int x, int y, int z) {
        int a = Math.abs(x), b = Math.abs(y), c = Math.abs(z);
        int edge = Math.max(a, Math.max(b, c));
        Extension extension = settings.extension();
        boolean xz = y == 0 && (settings.planes() & 1) != 0 && extension.includes(-z);
        boolean xy = z == 0 && (settings.planes() & 2) != 0 && extension.includes(y);
        boolean yz = x == 0 && (settings.planes() & 4) != 0 && extension.includes(y);
        return switch (settings.mode()) {
            case FILL -> true;
            case CUBE -> extension.includes(y) && square(edge) <= limit && (!settings.hollow() || square(edge) == limit);
            case SPHERE -> {
                yield extension.includes(y) && norm(a, b, c) <= limit && (!settings.hollow() ||
                    norm(a + 1, b, c) > limit || norm(a, b + 1, c) > limit || norm(a, b, c + 1) > limit);
            }
            case CIRCLE -> (xz && disk(x, z, limit, settings.hollow()))
                || (xy && disk(x, y, limit, settings.hollow()))
                || (yz && disk(y, z, limit, settings.hollow()));
            case SQUARE -> square(edge) <= limit && (!settings.hollow() || square(edge) == limit) && (xz || xy || yz);
            case PYRAMID -> {
                int side = radius - b;
                int horizontal = Math.max(a, c);
                yield extension.includes(y) && horizontal <= side
                    && (!settings.hollow() || b == 0 || horizontal >= side - 1);
            }
            case STAR_2D -> (xz && star.includes(x, -z, 0, radius, 0, settings.hollow()))
                || (xy && star.includes(x, y, 0, radius, 0, settings.hollow()))
                || (yz && star.includes(z, y, 0, radius, 0, settings.hollow()));
            case STAR_3D -> {
                int depth = StarShape.halfDepth(radius);
                yield extension.includes(y) && switch (settings.planes()) {
                    case 2 -> star.includes(x, y, z, radius, depth, settings.hollow());
                    case 4 -> star.includes(z, y, x, radius, depth, settings.hollow());
                    default -> star.includes(x, -z, y, radius, depth, settings.hollow());
                };
            }
            default -> false;
        };
    }

    private static final class Surface implements Iterator<BlockPos> {
        private static final int[][] NEIGHBORS = {
            {-1, 0}, {1, 0}, {0, -1}, {0, 1}, {-1, -1}, {-1, 1}, {1, -1}, {1, 1}
        };
        private final Level level;
        private final Direction face;
        private final boolean place;
        private final Block block;
        private final Consumer<BlockPos> observe;
        private final Predicate<BlockPos> load;
        private final LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        private final LongOpenHashSet visited = new LongOpenHashSet();

        Surface(Level level, BlockPos start, Direction face, boolean place, Consumer<BlockPos> observe, Predicate<BlockPos> load) {
            this.level = level;
            this.face = face;
            this.place = place;
            this.observe = observe;
            this.load = load;
            this.block = level.getBlockState(start).getBlock();
            queue.enqueue(start.asLong());
            visited.add(start.asLong());
        }

        @Override public boolean hasNext() { return !queue.isEmpty(); }

        @Override public BlockPos next() {
            BlockPos pos = BlockPos.of(queue.firstLong());
            if (observe != null) observe.accept(pos);
            if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
                queue.dequeueLong();
                return null;
            }
            if (!ready(pos)) {
                if (load == null) queue.dequeueLong();
                return null;
            }
            var state = level.getBlockState(pos);
            BlockPos front = pos.relative(face);
            if (state.is(block) && !level.isOutsideBuildHeight(front)) {
                if (observe != null) observe.accept(front);
                if (!ready(front)) {
                    if (load == null) queue.dequeueLong();
                    return null;
                }
            }
            queue.dequeueLong();
            if (!state.is(block) || !Block.shouldRenderFace(state, level.getBlockState(front), face)) return null;
            for (int[] offset : NEIGHBORS) {
                int a = offset[0], b = offset[1];
                long neighbor = switch (face.getAxis()) {
                    case X -> pos.offset(0, a, b).asLong();
                    case Y -> pos.offset(a, 0, b).asLong();
                    case Z -> pos.offset(a, b, 0).asLong();
                };
                if (visited.add(neighbor)) queue.enqueue(neighbor);
            }
            return place ? front : pos;
        }

        private boolean ready(BlockPos pos) {
            return load == null ? level.isLoaded(pos) : load.test(pos);
        }
    }

    private record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean contains(int x, int y, int z) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1;
        }

        Box clipExtension(Extension extension) {
            return switch (extension) {
                case FULL -> this;
                case UPPER -> new Box(x0, Math.max(y0, 0), z0, x1, y1, z1);
                case LOWER -> new Box(x0, y0, z0, x1, Math.min(y1, 0), z1);
            };
        }

        Box clipHeight(Level level, BlockPos origin) {
            return new Box(x0, Math.max(y0, level.getMinY() - origin.getY()), z0,
                x1, Math.min(y1, level.getMaxY() - origin.getY()), z1);
        }

        Box union(Box other) {
            return new Box(Math.min(x0, other.x0), Math.min(y0, other.y0), Math.min(z0, other.z0),
                Math.max(x1, other.x1), Math.max(y1, other.y1), Math.max(z1, other.z1));
        }

        Box clipBorder(Level level, BlockPos origin) {
            var border = level.getWorldBorder();
            return new Box(
                Math.max(x0, (int) Math.ceil(border.getMinX()) - origin.getX()),
                y0,
                Math.max(z0, (int) Math.ceil(border.getMinZ()) - origin.getZ()),
                Math.min(x1, (int) Math.ceil(border.getMaxX()) - 1 - origin.getX()),
                y1,
                Math.min(z1, (int) Math.ceil(border.getMaxZ()) - 1 - origin.getZ()));
        }

        long size() {
            if (x1 < x0 || y1 < y0 || z1 < z0) return 0;
            long horizontal = ((long) x1 - x0 + 1) * ((long) z1 - z0 + 1);
            long height = (long) y1 - y0 + 1;
            return horizontal > Long.MAX_VALUE / height ? Long.MAX_VALUE : horizontal * height;
        }

        static Box between(BlockPos a, BlockPos b) {
            return new Box(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
                Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        }
    }

    // In a fixed Y/Z row the sphere shell consists of at most two intervals of X.
    // Derive those intervals directly, so a hollow sphere never scans its solid interior.
    private static final class HollowSphere implements Iterator<BlockPos> {
        private final BlockPos origin;
        private final Box limits;
        private final int radius;
        private final long squaredRadius;
        private int ring;
        private int row;
        private int y;
        private int z;
        private int x = 1;
        private int end;
        private int outer;
        private int nextStart;
        private boolean hasPositiveInterval;

        HollowSphere(BlockPos origin, Box limits, int radius, long squaredRadius) {
            this.origin = origin;
            this.limits = limits;
            this.radius = radius;
            this.squaredRadius = squaredRadius;
            if (limits.size() == 0) ring = radius + 1;
        }

        int upperBound(int limit) {
            if (radius > 16) return (int) Math.min(limit, 6L * (2L * radius + 1) * (2L * radius + 1));
            var count = new HollowSphere(origin, limits, radius, squaredRadius);
            int total = 0;
            while (total < limit && count.hasNext()) {
                if (count.next() != null) total++;
            }
            return total;
        }

        @Override public boolean hasNext() {
            return x <= end || hasPositiveInterval || ring <= radius;
        }

        @Override public BlockPos next() {
            if (!hasNext()) throw new java.util.NoSuchElementException();
            if (x > end) {
                if (hasPositiveInterval) {
                    x = nextStart;
                    end = outer;
                    hasPositiveInterval = false;
                } else if (!nextRow()) return null;
            }
            return origin.offset(x++, y, z);
        }

        void skipUnloadedRun(BlockPos last) {
            if (x <= end) x = Math.min(end, (last.getX() | 15) - origin.getX()) + 1;
        }

        private boolean nextRow() {
            if (ring == 0) {
                y = z = 0;
                ring = 1;
            } else {
                int edge = 2 * ring;
                int offset = row % edge;
                switch (row / edge) {
                    case 0 -> { y = -ring; z = -ring + offset; }
                    case 1 -> { y = -ring + offset; z = ring; }
                    case 2 -> { y = ring; z = ring - offset; }
                    case 3 -> { y = ring - offset; z = -ring; }
                    default -> throw new IllegalStateException("Invalid sphere row");
                }
                if (++row == 4 * edge) {
                    row = 0;
                    ring++;
                }
            }

            if (y < limits.y0 || y > limits.y1) return false;
            outer = extent(squaredRadius - norm(0, y, z));
            if (outer < 0) return false;
            int inner = Math.min(outer - 1, Math.min(
                extent(squaredRadius - norm(0, Math.abs(y) + 1, z)),
                extent(squaredRadius - norm(0, y, Math.abs(z) + 1))));
            x = -outer;
            end = inner < 0 ? outer : -inner - 1;
            hasPositiveInterval = inner >= 0;
            nextStart = inner + 1;
            return true;
        }

        private static int extent(long square) {
            if (square < 0) return -1;
            int root = (int) Math.sqrt(square);
            return (long) root * root > square ? root - 1 : root;
        }
    }

    // A tapered star has one solid interval or two shell intervals per planar column.
    private static final class StarVolume implements Iterator<BlockPos> {
        private final Footprint footprint;
        private final Box bounds;
        private final int plane, radius, depth;
        private int ring, cell, u, v;
        private int w = 1, end, opposite = 1, outer;
        private boolean ready;

        StarVolume(Footprint footprint) {
            this.footprint = footprint;
            bounds = footprint.bounds;
            plane = footprint.settings.planes();
            radius = footprint.radius;
            depth = StarShape.halfDepth(radius);
            if (bounds.size() == 0) ring = radius + 1;
        }

        int upperBound(int limit) {
            if (radius <= 16) {
                StarVolume counter = new StarVolume(footprint);
                int total = 0;
                while (total < limit && counter.hasNext()) if (counter.next() != null) total++;
                return total;
            }
            return (int) Math.min(limit, bounds.size());
        }

        @Override public boolean hasNext() {
            return w <= end || ready || ring <= radius;
        }

        @Override public BlockPos next() {
            if (!hasNext()) throw new java.util.NoSuchElementException();
            if (w > end) {
                if (ready) {
                    setRun(opposite, outer);
                    ready = false;
                } else {
                    nextColumn();
                    int extent = footprint.star.extent(u, v, radius, depth);
                    if (extent < 0) return null;
                    int inside = footprint.settings.hollow()
                        ? footprint.star.interiorExtent(u, v, radius, depth, extent) : -1;
                    if (inside < 0) setRun(-extent, extent);
                    else {
                        setRun(-extent, -inside - 1);
                        opposite = inside + 1;
                        outer = extent;
                        ready = true;
                    }
                }
                if (w > end) return null;
            }
            int layer = w++;
            return switch (plane) {
                case 2 -> footprint.origin.offset(u, v, layer);
                case 4 -> footprint.origin.offset(layer, v, u);
                default -> footprint.origin.offset(u, layer, -v);
            };
        }

        private void setRun(int first, int last) {
            switch (plane) {
                case 2 -> {
                    w = Math.max(first, bounds.z0);
                    end = Math.min(last, bounds.z1);
                    if (u < bounds.x0 || u > bounds.x1 || v < bounds.y0 || v > bounds.y1) end = w - 1;
                }
                case 4 -> {
                    w = Math.max(first, bounds.x0);
                    end = Math.min(last, bounds.x1);
                    if (u < bounds.z0 || u > bounds.z1 || v < bounds.y0 || v > bounds.y1) end = w - 1;
                }
                default -> {
                    w = Math.max(first, bounds.y0);
                    end = Math.min(last, bounds.y1);
                    if (u < bounds.x0 || u > bounds.x1 || -v < bounds.z0 || -v > bounds.z1) end = w - 1;
                }
            }
        }

        private void nextColumn() {
            if (ring == 0) {
                u = v = 0;
                ring++;
                return;
            }
            int side = 2 * ring;
            int offset = cell % side;
            switch (cell / side) {
                case 0 -> { u = -ring; v = -ring + offset; }
                case 1 -> { u = -ring + offset; v = ring; }
                case 2 -> { u = ring; v = ring - offset; }
                case 3 -> { u = ring - offset; v = -ring; }
            }
            if (++cell == side * 4) {
                cell = 0;
                ring++;
            }
        }

        void skipUnloadedRun(BlockPos pos) {
            if (plane == 1) {
                w = end + 1;
                ready = false;
            } else {
                int origin = plane == 2 ? footprint.origin.getZ() : footprint.origin.getX();
                int axis = plane == 2 ? pos.getZ() : pos.getX();
                w = Math.max(w, (axis | 15) - origin + 1);
            }
        }
    }

    // Iterate clipped Chebyshev shells around the first point. Each call examines at most one voxel.
    private static final class Volume implements Iterator<BlockPos> {
        private final ArrayDeque<Box> slices = new ArrayDeque<>();
        private final BlockPos origin;
        private final Box limits;
        private final WandSettings settings;
        private final int radius;
        private final Footprint footprint;
        private final int end;
        private int shell;
        private Box slice;
        private int x, y, z;
        private boolean canSkipRun;

        Volume(Footprint footprint) {
            origin = footprint.origin;
            limits = footprint.bounds;
            settings = footprint.settings;
            this.footprint = footprint;
            radius = footprint.radius;
            this.end = limits.size() == 0 ? -1 : Math.max(Math.max(-limits.x0, limits.x1),
                Math.max(Math.max(-limits.y0, limits.y1), Math.max(-limits.z0, limits.z1)));
            if (settings.hollow() && (settings.mode() == ShapeMode.CUBE || settings.mode() == ShapeMode.SQUARE)) {
                shell = radius;
            } else if (settings.hollow() && settings.mode() == ShapeMode.CIRCLE && radius > 0) {
                shell = (int) ((radius - 1) / Math.sqrt(settings.mode() == ShapeMode.SPHERE ? 3 : 2));
            }
        }

        int upperBound(int limit) {
            if (limits.size() == 0) return 0;
            if (settings.mode() == ShapeMode.FILL) return (int) Math.min(limit, limits.size());
            // Count small selections exactly. Scanning large shapes must stay in the tick budget.
            if (radius <= 16) {
                int count = 0;
                for (int y = limits.y0; y <= limits.y1; y++) {
                    for (int z = limits.z0; z <= limits.z1; z++) {
                        for (int x = limits.x0; x <= limits.x1; x++) {
                        if (footprint.includesOffset(x, y, z) && ++count >= limit) return limit;
                        }
                    }
                }
                return count;
            }
            if (settings.mode().planar()) {
                long width = 2L * radius + 1;
                return (int) Math.min(limit, width * width * Integer.bitCount(settings.planes()));
            }
            return (int) Math.min(limit, limits.size());
        }

        private void offer(Box box) {
            int x0 = Math.max(limits.x0, box.x0), x1 = Math.min(limits.x1, box.x1);
            int y0 = Math.max(limits.y0, box.y0), y1 = Math.min(limits.y1, box.y1);
            int z0 = Math.max(limits.z0, box.z0), z1 = Math.min(limits.z1, box.z1);
            if (x0 <= x1 && y0 <= y1 && z0 <= z1) slices.add(new Box(x0, y0, z0, x1, y1, z1));
        }

        private void layer(int r) {
            if (r == 0) {
                offer(new Box(0, 0, 0, 0, 0, 0));
                return;
            }
            int i = r - 1;
            if (settings.mode().planar()) {
                if ((settings.planes() & 1) != 0) ring(r, false, true, false);
                if ((settings.planes() & 2) != 0) ring(r, true, false, (settings.planes() & 1) != 0);
                if ((settings.planes() & 4) != 0) {
                    boolean skipZ = (settings.planes() & 1) != 0;
                    boolean skipY = (settings.planes() & 2) != 0;
                    planarSide(0, -r, -i, 0, -r, i, skipY);
                    planarSide(0, r, -i, 0, r, i, skipY);
                    planarSide(0, -r, -r, 0, r, -r, skipZ);
                    planarSide(0, -r, r, 0, r, r, skipZ);
                }
                return;
            }
            offer(new Box(-r, -r, -r, -r, r, r));
            offer(new Box(r, -r, -r, r, r, r));
            offer(new Box(-i, -r, -r, i, -r, r));
            offer(new Box(-i, r, -r, i, r, r));
            offer(new Box(-i, -i, -r, i, i, -r));
            offer(new Box(-i, -i, r, i, i, r));
        }

        private void ring(int r, boolean yAxis, boolean zAxis, boolean skipX) {
            int y = yAxis ? r : 0, z = zAxis ? r : 0;
            int innerY = yAxis ? r - 1 : 0, innerZ = zAxis ? r - 1 : 0;
            planarSide(-r, -innerY, -innerZ, -r, innerY, innerZ, skipX);
            planarSide(r, -innerY, -innerZ, r, innerY, innerZ, skipX);
            offer(new Box(-r, -y, -z, r, -y, -z));
            offer(new Box(-r, y, z, r, y, z));
        }

        private void planarSide(int x0, int y0, int z0, int x1, int y1, int z1, boolean split) {
            if (!split) offer(new Box(x0, y0, z0, x1, y1, z1));
            else if (y0 != y1) {
                offer(new Box(x0, y0, z0, x1, -1, z1));
                offer(new Box(x0, 1, z0, x1, y1, z1));
            } else if (z0 != z1) {
                offer(new Box(x0, y0, z0, x1, y1, -1));
                offer(new Box(x0, y0, 1, x1, y1, z1));
            }
        }

        @Override public boolean hasNext() {
            while (slice == null) {
                if (slices.isEmpty()) {
                    if (shell > end) return false;
                    layer(shell++);
                } else {
                    slice = slices.removeFirst();
                    x = slice.x0;
                    y = slice.y0;
                    z = slice.z0;
                }
            }
            return true;
        }

        @Override public BlockPos next() {
            if (!hasNext()) throw new java.util.NoSuchElementException();
            BlockPos pos = footprint.includesOffset(x, y, z) ? origin.offset(x, y, z) : null;
            canSkipRun = x < slice.x1;
            advanceX();
            return pos;
        }

        void skipUnloadedRun(BlockPos last) {
            if (!canSkipRun || slice == null) return;
            // A run shares Y and Z. Negative coordinates use the same 16-block chunk boundaries.
            int chunkEnd = last.getX() | 15;
            x = Math.min(slice.x1, chunkEnd - origin.getX());
            advanceX();
            canSkipRun = false;
        }

        private void advanceX() {
            if (++x <= slice.x1) return;
            x = slice.x0;
            if (++z <= slice.z1) return;
            z = slice.z0;
            if (++y > slice.y1) slice = null;
        }
    }
}
