package io.github.petrickfaria.buildwand;

/** One star profile shared by the planar and tapered selections. */
final class StarShape {
    private final double sector;
    private final double normalAngle;
    private final double support;
    private final int cachedRadius;
    private final int stride;
    private final double[] radii;

    StarShape(int tips, int radius, boolean cache) {
        sector = Math.PI * 2 / tips;
        // Each sector has a radius-one tip and a valley halfway to the next tip.
        double inner = 0.48;
        double valleyU = inner * Math.cos(sector / 2);
        double valleyV = inner * Math.sin(sector / 2);
        normalAngle = Math.atan2(1 - valleyU, valleyV);
        support = Math.cos(normalAngle);
        // Mirrored angular samples are reused across the entire depth of the sculpture.
        cachedRadius = cache && radius <= 384 ? radius + 1 : -1;
        stride = cachedRadius + 1;
        radii = new double[stride * (2 * cachedRadius + 1)];
    }

    static int halfDepth(int radius) {
        return (int) Math.round(radius * 0.4);
    }

    boolean solid(int u, int v, int w, int radius, int depth) {
        int layer = Math.abs(w);
        if (layer > depth) return false;
        double section = depth == 0 ? radius : radius * (1.0 - (double) layer / depth);
        if (Math.abs(u) > section + 0.5 || Math.abs(v) > section + 0.5) return false;
        if (inProfile(u, v, section)) return true;
        // Join diagonal voxels through their shared neighbors so each tip remains face-connected.
        return (inProfile(u - 1, v, section) || inProfile(u + 1, v, section))
            && (inProfile(u, v - 1, section) || inProfile(u, v + 1, section));
    }

    private boolean inProfile(int u, int v, double section) {
        return Math.abs(u) <= section + 0.5 && Math.abs(v) <= section + 0.5
            && radialRequirement(Math.abs(u), v) <= section;
    }

    private double radialRequirement(int u, int v) {
        boolean canCache = cachedRadius >= 0 && u <= cachedRadius && Math.abs(v) <= cachedRadius;
        int index = canCache ? (v + cachedRadius) * stride + u : -1;
        if (canCache && radii[index] != 0) return radii[index];
        double phase = Math.atan2(u, v) / sector;
        double local = Math.abs(phase - Math.rint(phase)) * sector;
        // Half a voxel keeps the tips of small stars legible on the block grid.
        double required = (Math.hypot(u, v) * Math.cos(normalAngle - local) - 0.5) / support - 1e-9;
        if (canCache) radii[index] = required;
        return required;
    }

    boolean includes(int u, int v, int w, int radius, int depth, boolean hollow) {
        if (!solid(u, v, w, radius, depth)) return false;
        if (!hollow) return true;
        // A taper is nested: only the outermost neighboring layer needs testing.
        // Diagonal-facing boundary voxels join the contour along its slanted edges.
        int outside = depth == 0 ? 0 : Math.abs(w) + 1;
        for (int dv = -1; dv <= 1; dv++) {
            for (int du = -1; du <= 1; du++) {
                if (!solid(u + du, v + dv, outside, radius, depth)) return true;
            }
        }
        return false;
    }
}
