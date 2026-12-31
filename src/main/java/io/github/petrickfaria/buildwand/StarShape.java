package io.github.petrickfaria.buildwand;

/** Rasterizes nested sections of one regular star polygon. */
final class StarShape {
    private static final double EPSILON = 1e-9;
    private final double sector;
    private final double normalAngle;
    private final double support;
    private final double[] rayU;
    private final double[] rayV;
    private final int cacheRadius;
    private final int stride;
    private final double[] requirements;

    StarShape(int tips, int radius, boolean cache) {
        sector = Math.PI * 2 / tips;
        double valleyU = 0.48 * Math.sin(sector / 2);
        double valleyV = 0.48 * Math.cos(sector / 2);
        normalAngle = Math.atan2(1 - valleyV, valleyU);
        support = Math.cos(normalAngle);
        // Reflection across the V axis makes the other half of the rays redundant.
        rayU = new double[tips + 1];
        rayV = new double[tips + 1];
        for (int i = 0; i <= tips; i++) {
            rayU[i] = Math.sin(i * sector / 2);
            rayV[i] = Math.cos(i * sector / 2);
        }
        cacheRadius = cache && radius <= 384 ? radius + 1 : -1;
        stride = cacheRadius + 1;
        requirements = stride == 0 ? new double[0] : new double[stride * (2 * cacheRadius + 1)];
    }

    static int halfDepth(int radius) {
        return (int) Math.round(radius * 0.4);
    }

    int horizontalExtent(int radius) {
        double maximum = 0;
        for (int i = 0; i < rayU.length; i += 2) maximum = Math.max(maximum, rayU[i]);
        return (int) Math.floor(maximum * radius + 0.5 - EPSILON);
    }

    int lowerExtent(int radius) {
        int lastTip = (rayV.length - 1) & ~1;
        return (int) Math.floor(-rayV[lastTip] * radius + 0.5 - EPSILON);
    }

    /** Largest absolute perpendicular layer for this column, or -1 outside the profile. */
    int extent(int u, int v, int radius, int depth) {
        if (u == 0 && v == 0) return depth;
        if (Math.abs(u) > radius || Math.abs(v) > radius || radius == 0) return -1;
        double required = requiredRadius(Math.abs(u), v);
        // Edge-only contact has no area inside a voxel and must not add a block.
        if (required + EPSILON >= radius) return -1;
        if (depth == 0) return 0;
        return Math.min(depth - 1, (int) Math.floor(depth * (1 - (required + EPSILON) / radius)));
    }

    int interiorExtent(int u, int v, int radius, int depth, int outside) {
        int inside = depth == 0 ? outside : outside - 1;
        for (int dv = -1; dv <= 1 && inside >= 0; dv++) {
            for (int du = -1; du <= 1 && inside >= 0; du++) {
                int neighbor = extent(u + du, v + dv, radius, depth);
                inside = Math.min(inside, depth == 0 ? neighbor : neighbor - 1);
            }
        }
        return inside;
    }

    boolean includes(int u, int v, int w, int radius, int depth, boolean hollow) {
        int outside = extent(u, v, radius, depth);
        return Math.abs(w) <= outside
            && (!hollow || Math.abs(w) > interiorExtent(u, v, radius, depth, outside));
    }

    private double requiredRadius(int u, int v) {
        boolean cached = cacheRadius >= u && cacheRadius >= Math.abs(v);
        int index = cached ? (v + cacheRadius) * stride + u : -1;
        if (cached && requirements[index] != 0) return requirements[index];

        double loU = Math.max(0, u - 0.5), hiU = u + 0.5;
        double loV = v - 0.5, hiV = v + 0.5;
        // Between consecutive rays the required scale is linear. A minimum over the voxel
        // lies at a corner or where a ray intersects a side of the square.
        double required = Math.min(Math.min(gauge(loU, loV), gauge(loU, hiV)),
            Math.min(gauge(hiU, loV), gauge(hiU, hiV)));
        for (int i = 0; i < rayU.length; i++) {
            double a = rayU[i], b = rayV[i];
            double first = a < EPSILON ? (loU == 0 ? 0 : Double.POSITIVE_INFINITY) : loU / a;
            double last = a < EPSILON ? Double.POSITIVE_INFINITY : hiU / a;
            if (b > EPSILON) {
                first = Math.max(first, loV / b);
                last = Math.min(last, hiV / b);
            } else if (b < -EPSILON) {
                first = Math.max(first, hiV / b);
                last = Math.min(last, loV / b);
            } else if (loV > 0 || hiV < 0) continue;
            if (first <= last) required = Math.min(required, (i & 1) == 0 ? first : first / 0.48);
        }
        if (cached) requirements[index] = required;
        return required;
    }

    private double gauge(double u, double v) {
        double phase = Math.atan2(u, v) / sector;
        double local = Math.abs(phase - Math.rint(phase)) * sector;
        return Math.hypot(u, v) * Math.cos(normalAngle - local) / support;
    }
}
