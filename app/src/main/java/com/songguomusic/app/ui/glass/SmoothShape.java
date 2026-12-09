package com.songguomusic.app.ui.glass;


import java.util.ArrayList;
import java.util.List;

/**
 * Continuous-corner geometry ported from @lisse/core 0.7.2 (MIT,
 * Copyright (c) 2026 Jace Attard) and Glass HQ's shape.ts (MIT,
 * Copyright (c) 2026 Glass HQ). The shader and visible outline share it.
 */
public final class SmoothShape {
    private static final double SMOOTHING = 0.8125;
    private static final int STEPS = 32;

    public static final class Geometry {
        public final float[] segments = new float[128 * 4];
        public final int count;
        
        private Geometry(List<double[]> quadrant, float width, float height) {
            // Match upstream's normalization of four-decimal SVG residue.
            for (double[] p : quadrant) {
                for (double bound : new double[] {0, width / 2.0, width})
                    if (Math.abs(p[0] - bound) < 0.0002) p[0] = bound;
                for (double bound : new double[] {0, height / 2.0, height})
                    if (Math.abs(p[1] - bound) < 0.0002) p[1] = bound;
            }
            int active = 0;
            for (int i = 1; i < quadrant.size(); i++) {
                double[] a = quadrant.get(i - 1), b = quadrant.get(i);
                if (Math.hypot(b[0] - a[0], b[1] - a[1]) < 1e-6) continue;
                if (active >= 128) throw new IllegalArgumentException("Smooth shape exceeds 128 segments");
                segments[active * 4] = (float) a[0];
                segments[active * 4 + 1] = (float) a[1];
                segments[active * 4 + 2] = (float) b[0];
                segments[active * 4 + 3] = (float) b[1];
                active++;
            }
            count = active;

        }
    }

    private static final class Corner {
        double a, b, c, d, p, arc, r;
    }

    private SmoothShape() {}

    public static Geometry create(float width, float height, float radius) { return create(width, height, radius, (float) SMOOTHING); }
    public static Geometry create(float width, float height, float radius, float smoothing) {
        if (!Float.isFinite(radius) || !Float.isFinite(smoothing) || smoothing < 0f || smoothing > 1f || radius < -2f) throw new IllegalArgumentException("Invalid continuous corner parameters");
        if (width <= 0 || height <= 0 || !Float.isFinite(width) || !Float.isFinite(height))
            throw new IllegalArgumentException("Glass dimensions must be positive and finite");
        double budget = Math.min(width, height) * 0.5;
        boolean circle = radius == -1f;
        double r = radius < 0 ? budget : Math.min(radius, budget);
        List<double[]> q;
        if (circle) {
            q = circularQuadrant(width, height, r);
        } else if (Math.abs(r - budget) < 1e-9 && r > 0) {
            if (width >= height) q = horizontalCapsule(width, height, smoothing);
            else {
                List<double[]> rotated = horizontalCapsule(height, width, smoothing);
                q = new ArrayList<>();
                for (int i = rotated.size() - 1; i >= 0; i--) {
                    double[] p = rotated.get(i);
                    q.add(new double[] { width - p[1], height - p[0] });
                }
            }
        } else {
            q = cornerQuadrant(width, height, r, smoothing);
        }
        return new Geometry(q, width, height);
    }

    private static Corner parameters(double r, double smoothing, double budget) {
        Corner v = new Corner(); v.r = r;
        if (r <= 0) return v;
        double p = (1 + smoothing) * r;
        double arcAngle = 90 * (1 - smoothing);
        double arc = Math.sin(Math.toRadians(arcAngle / 2)) * r * Math.sqrt(2);
        double angleAlpha = (90 - arcAngle) / 2;
        double tangent = r * Math.tan(Math.toRadians(angleAlpha / 2));
        double theta = Math.toRadians(45 * smoothing);
        double c = tangent * Math.cos(theta);
        double d = c * Math.tan(theta);
        double b = (p - arc - c - d) / 3;
        double a = 2 * b;
        if (p > budget) {
            double total = budget - d - arc - c;
            b = Math.min(b, total - total / 6);
            a = total - b;
            p = Math.min(p, budget);
        }
        v.a = a; v.b = b; v.c = c; v.d = d; v.p = p; v.arc = arc;
        return v;
    }

    private static List<double[]> cornerQuadrant(double w, double h, double r, double smoothing) {
        Builder b = new Builder(w / 2, 0);
        if (r <= 0) { b.line(w, 0); b.line(w, h / 2); return b.points; }
        double budget = Math.min(w, h) / 2;
        // Lisse's anisotropic budget-preserving transition between a box and cap.
        if (budget > r + 1e-9 && budget < (1 + smoothing) * r - 1e-9) {
            double sx = Math.max(0, Math.min(w / (2 * r) - 1, smoothing));
            double sy = Math.max(0, Math.min(h / (2 * r) - 1, smoothing));
            Corner x = parameters(r, sx, w / 2), y = parameters(r, sy, h / 2);
            double tx = Math.toRadians(45 * sx), ty = Math.toRadians(45 * sy);
            double ax = w - r + r * Math.sin(tx), ay = r - r * Math.cos(tx);
            double bx = w - r + r * Math.cos(ty), by = r - r * Math.sin(ty);
            b.line(round(w - x.p), 0);
            b.cubic(round(x.a), 0, round(x.a + x.b), 0, round(ax - (w - x.p)), round(ay));
            if (Math.hypot(bx - ax, by - ay) > 1e-6) b.arc(round(r), round(bx - ax), round(by - ay));
            double endX = Math.hypot(bx - ax, by - ay) > 1e-6 ? bx : ax;
            double endY = Math.hypot(bx - ax, by - ay) > 1e-6 ? by : ay;
            b.cubic(round(w - endX), round(y.p - (y.a + y.b) - endY),
                    round(w - endX), round(y.p - y.a - endY), round(w - endX), round(y.p - endY));
        } else {
            Corner v = parameters(r, smoothing, budget);
            b.line(round(w - v.p), 0);
            b.cubic(round(v.a), 0, round(v.a + v.b), 0, round(v.a + v.b + v.c), round(v.d));
            b.arc(round(r), round(v.arc), round(v.arc));
            b.cubic(round(v.d), round(v.c), round(v.d), round(v.b + v.c), round(v.d), round(v.a + v.b + v.c));
            b.line(w, round(v.p));
        }
        b.line(w, h / 2);
        return b.points;
    }

    private static List<double[]> horizontalCapsule(double w, double h, double smoothing) {
        double r = h / 2;
        // Paired corners preserve the horizontal budget while sharing one cap.
        double s = Math.min(smoothing, w / (2 * r) - 1);
        Corner v = parameters(r, s, w / 2);
        double e = v.a + v.b + v.c;
        double ax = v.p - e, ay = r - v.d;
        Builder b = new Builder(w / 2, 0);
        b.line(round(w - v.p), 0);
        b.cubic(round(v.a), 0, round(v.a + v.b), 0, round(e), round(v.d));
        b.arc(round(r), round(ax), round(ay));
        // Avoid SVG's 4-decimal residual at a symmetry axis.
        b.points.set(b.points.size() - 1, new double[] {w, h / 2});
        return b.points;
    }

    private static List<double[]> circularQuadrant(double w, double h, double r) {
        Builder b = new Builder(w / 2, 0);
        b.line(round(w - r), 0);
        if (r > 0) b.arc(round(r), round(r), round(r));
        b.line(w, h / 2);
        return b.points;
    }

    private static double round(double x) { return Math.round(x * 10000) / 10000.0; }

    private static final class Builder {
        final List<double[]> points = new ArrayList<>();
        double x, y;
        Builder(double x, double y) { line(x, y); }
        void line(double nx, double ny) { x = nx; y = ny; points.add(new double[] {x, y}); }
        void cubic(double ax, double ay, double bx, double by, double ex, double ey) {
            double ox = x, oy = y;
            for (int step = 1; step <= STEPS; step++) {
                double t = step / (double) STEPS, u = 1 - t;
                line(ox + 3*u*u*t*ax + 3*u*t*t*bx + t*t*t*ex,
                        oy + 3*u*u*t*ay + 3*u*t*t*by + t*t*t*ey);
            }
        }
        void arc(double r, double dx, double dy) {
            double ox = x, oy = y, chord = Math.hypot(dx, dy);
            if (chord < 1e-8) return;
            double offset = Math.sqrt(Math.max(0, r*r - chord*chord/4));
            double cx = ox + dx/2 - dy/chord*offset;
            double cy = oy + dy/2 + dx/chord*offset;
            double start = Math.atan2(oy - cy, ox - cx);
            double extent = 2*Math.asin(Math.min(1, chord/(2*r)));
            for (int step = 1; step <= STEPS; step++) {
                double angle = start + extent*step/STEPS;
                line(cx + r*Math.cos(angle), cy + r*Math.sin(angle));
            }
        }
    }
}

