package com.songguomusic.app.ui.glass;

/** Once-per-geometry conservative boxes for original ordered groups of eight segments. */
public final class DemoGlassSegmentBounds {
    private static final int GROUP_SIZE = 8;
    private static final float COORDINATE_LIMIT = 65536f;
    private DemoGlassSegmentBounds() {}

    /** Null means the shader must keep its original full ordered scan. No source/pixel data. */
    public static float[] create(SmoothShape.Geometry geometry) {
        if (geometry == null || geometry.count < 1 || geometry.count > 128 ||
                geometry.segments == null || geometry.segments.length < geometry.count * 4) return null;
        float[] input = geometry.segments;
        float[] result = new float[16 * 4];
        int groups = (geometry.count + GROUP_SIZE - 1) / GROUP_SIZE;
        for (int group = 0; group < groups; group++) {
            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
            for (int i = group * GROUP_SIZE; i < Math.min(geometry.count, (group + 1) * GROUP_SIZE); i++) {
                int j = i * 4;
                float x = input[j], y = input[j + 1], nextX = input[j + 2], nextY = input[j + 3];
                if (!supported(x) || !supported(y) || !supported(nextX) || !supported(nextY)) return null;
                // fl(a + fl(b-a)) can differ from b; both strict and FMA interpolation
                // with clamped t are monotone between a and this reconstructed endpoint.
                float reconstructedX = x + (nextX - x), reconstructedY = y + (nextY - y);
                if (!supported(reconstructedX) || !supported(reconstructedY)) return null;
                minX = Math.min(minX, Math.min(x, reconstructedX));
                minY = Math.min(minY, Math.min(y, reconstructedY));
                maxX = Math.max(maxX, Math.max(x, reconstructedX));
                maxY = Math.max(maxY, Math.max(y, reconstructedY));
            }
            int at = group * 4;
            result[at] = Math.nextDown(minX); result[at + 1] = Math.nextDown(minY);
            result[at + 2] = Math.nextUp(maxX); result[at + 3] = Math.nextUp(maxY);
        }
        return result;
    }

    private static boolean supported(float value) {
        return Float.isFinite(value) && Math.abs(value) <= COORDINATE_LIMIT;
    }
}
