package com.songguomusic.app.ui.glass;

/** Once-per-geometry proofs for the optical shader's unchanged straight-segment arithmetic. */
public final class DemoGlassStraightEdgeProof {
    public static final int HORIZONTAL = 1;
    public static final int VERTICAL = 2;

    private DemoGlassStraightEdgeProof() {}

    /**
     * Returns only shortcuts proven by the actual finite, active segment endpoints.
     * Rounded SVG residues can reverse a neighbouring endpoint, so a straight first/last
     * segment alone is insufficient. No size quantization, background state or allocation.
     */
    public static int flags(SmoothShape.Geometry geometry) {
        if (geometry == null) return 0;
        int count = geometry.count;
        float[] segments = geometry.segments;
        if (count <= 0 || count > 128 || segments == null || segments.length < count * 4) return 0;

        float tailMinX = Float.POSITIVE_INFINITY;
        float headMaxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int offset = i * 4;
            float x = segments[offset];
            float y = segments[offset + 1];
            float nextX = segments[offset + 2];
            float nextY = segments[offset + 3];
            if (!Float.isFinite(x) || !Float.isFinite(y) ||
                    !Float.isFinite(nextX) || !Float.isFinite(nextY)) return 0;
            if (i > 0) tailMinX = Math.min(tailMinX, Math.min(x, nextX));
            if (i < count - 1) headMaxY = Math.max(headMaxY, Math.max(y, nextY));
        }

        int result = 0;
        if (segments[1] == segments[3] && segments[2] > segments[0] &&
                tailMinX >= segments[2]) result |= HORIZONTAL;
        int last = (count - 1) * 4;
        if (segments[last] == segments[last + 2] && segments[last + 3] > segments[last + 1] &&
                headMaxY <= segments[last + 1]) result |= VERTICAL;
        return result;
    }
}
