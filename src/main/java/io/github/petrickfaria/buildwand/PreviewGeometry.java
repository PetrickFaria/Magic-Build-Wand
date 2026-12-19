package io.github.petrickfaria.buildwand;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** A lightweight guide to the selection, independent of charges, materials, and loaded chunks. */
final class PreviewGeometry {
    private static final Vec3 X = new Vec3(1, 0, 0), Y = new Vec3(0, 1, 0), Z = new Vec3(0, 0, 1);
    private static final int CIRCLE_STEPS = 48;

    record Edge(Vec3 from, Vec3 to) {}

    private PreviewGeometry() {}

    static List<Edge> guide(WandSettings settings, BlockPos first, BlockPos last, int minY, int maxY, int limit) {
        List<Edge> edges = new ArrayList<>();
        if (settings.mode() == ShapeMode.FILL) {
            long width = Math.abs((long) first.getX() - last.getX()) + 1;
            long height = Math.abs((long) first.getY() - last.getY()) + 1;
            long depth = Math.abs((long) first.getZ() - last.getZ()) + 1;
            if (width * height * depth > Math.min(limit, 256)) {
                box(edges, new Vec3(Math.min(first.getX(), last.getX()), Math.min(first.getY(), last.getY()),
                    Math.min(first.getZ(), last.getZ())), new Vec3(Math.max(first.getX(), last.getX()) + 1,
                    Math.max(first.getY(), last.getY()) + 1, Math.max(first.getZ(), last.getZ()) + 1),
                    Extension.FULL);
            }
        } else if (settings.mode().geometric()) {
            double radius = Math.sqrt(Selection.squaredRadius(settings, last.subtract(first)));
            if (radius >= 4 || radius > 0 && limit < 25) {
                Vec3 center = Vec3.atCenterOf(first);
                switch (settings.mode()) {
                    case SPHERE -> sphere(edges, center, radius, settings.extension());
                    case CUBE -> {
                        double size = radius + 0.5;
                        box(edges, center.subtract(size, size, size), center.add(size, size, size), settings.extension());
                    }
                    case CIRCLE, SQUARE -> {
                        if ((settings.planes() & 1) != 0) planar(edges, settings, center, X, Z.reverse(), radius);
                        if ((settings.planes() & 2) != 0) planar(edges, settings, center, X, Y, radius);
                        if ((settings.planes() & 4) != 0) planar(edges, settings, center, Z, Y, radius);
                    }
                    default -> throw new IllegalStateException("Unexpected geometric format");
                }
            }
        }
        return edges.stream().map(edge -> clip(edge, minY, maxY)).filter(java.util.Objects::nonNull).toList();
    }

    private static void planar(List<Edge> edges, WandSettings settings, Vec3 center, Vec3 u, Vec3 v, double radius) {
        Extension extension = settings.extension();
        double size = radius + 0.5;
        if (settings.mode() == ShapeMode.CIRCLE) {
            arc(edges, center, u, v, radius, extension);
            if (!settings.hollow() && extension != Extension.FULL) {
                edges.add(new Edge(center.subtract(u.scale(radius)), center.add(u.scale(radius))));
            }
            return;
        }
        Vec3 left = center.subtract(u.scale(size));
        Vec3 right = center.add(u.scale(size));
        Vec3 bottom = extension == Extension.UPPER ? Vec3.ZERO : v.scale(-size);
        Vec3 top = extension == Extension.LOWER ? Vec3.ZERO : v.scale(size);
        edges.add(new Edge(left.add(bottom), left.add(top)));
        edges.add(new Edge(right.add(bottom), right.add(top)));
        if (!settings.hollow() || extension != Extension.UPPER) {
            edges.add(new Edge(left.add(bottom), right.add(bottom)));
        }
        if (!settings.hollow() || extension != Extension.LOWER) {
            edges.add(new Edge(left.add(top), right.add(top)));
        }
    }

    private static void sphere(List<Edge> edges, Vec3 center, double radius, Extension extension) {
        // Meridians describe the outline from any viewing direction.
        for (int i = 0; i < 8; i++) {
            double angle = Math.PI * i / 8;
            arc(edges, center, new Vec3(Math.cos(angle), 0, Math.sin(angle)), Y, radius, extension);
        }
        for (int i = -3; i <= 3; i++) {
            if (!extension.includes(i)) continue;
            double y = radius * i / 4.0;
            arc(edges, center.add(0, y, 0), X, Z, Math.sqrt(radius * radius - y * y), Extension.FULL);
        }
    }

    private static void arc(List<Edge> edges, Vec3 center, Vec3 u, Vec3 v, double radius, Extension extension) {
        int start = extension == Extension.LOWER ? CIRCLE_STEPS / 2 : 0;
        int end = extension == Extension.UPPER ? CIRCLE_STEPS / 2 : CIRCLE_STEPS;
        Vec3 previous = null;
        for (int i = start; i <= end; i++) {
            double angle = 2 * Math.PI * i / CIRCLE_STEPS;
            Vec3 point = center.add(u.scale(radius * Math.cos(angle))).add(v.scale(radius * Math.sin(angle)));
            if (previous != null) edges.add(new Edge(previous, point));
            previous = point;
        }
    }

    private static void box(List<Edge> edges, Vec3 low, Vec3 high, Extension extension) {
        double center = (low.y + high.y) / 2;
        double bottom = extension == Extension.UPPER ? center : low.y;
        double top = extension == Extension.LOWER ? center : high.y;
        Vec3[] base = {new Vec3(low.x, bottom, low.z), new Vec3(high.x, bottom, low.z),
            new Vec3(high.x, bottom, high.z), new Vec3(low.x, bottom, high.z)};
        Vec3 rise = new Vec3(0, top - bottom, 0);
        for (int i = 0; i < 4; i++) {
            Vec3 a = base[i];
            Vec3 b = base[(i + 1) % 4];
            edges.add(new Edge(a, b));
            edges.add(new Edge(a.add(rise), b.add(rise)));
            edges.add(new Edge(a, a.add(rise)));
        }
    }

    private static Edge clip(Edge edge, int minY, int maxY) {
        Vec3 low = edge.from.y <= edge.to.y ? edge.from : edge.to;
        Vec3 high = edge.from.y <= edge.to.y ? edge.to : edge.from;
        if (high.y < minY || low.y > maxY) return null;
        double dy = high.y - low.y;
        if (dy == 0 || low.y >= minY && high.y <= maxY) return edge;
        Vec3 from = low.lerp(high, Math.max(0, (minY - low.y) / dy));
        Vec3 to = low.lerp(high, Math.min(1, (maxY - low.y) / dy));
        return from.distanceToSqr(to) > 1e-10 ? new Edge(from, to) : null;
    }
}
