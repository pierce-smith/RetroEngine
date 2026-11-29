package com.retro.engine.graphics;

/**
 * A full mip chain for a tightly packed RGBA8 image, every level stored back to back in {@link #pixels}. Both backends
 * upload this same data, so a texture filters identically on Metal and Vulkan.
 */
public final class MipChain {

    /** Every level, largest first. */
    public final byte[] pixels;
    public final int[] widths, heights;
    /** Byte offset of each level inside {@link #pixels}. */
    public final int[] offsets;

    private MipChain(byte[] pixels, int[] widths, int[] heights, int[] offsets) {
        this.pixels = pixels;
        this.widths = widths;
        this.heights = heights;
        this.offsets = offsets;
    }

    public int levels() {
        return widths.length;
    }

    /** Number of levels down to 1x1, which is what Metal's mipmapped textures always allocate. */
    public static int levelCountFor(int width, int height) {
        return 32 - Integer.numberOfLeadingZeros(Math.max(width, height));
    }

    public static MipChain generate(byte[] rgba, int width, int height) {
        int levels = levelCountFor(width, height);
        int[] widths = new int[levels], heights = new int[levels], offsets = new int[levels];
        long total = 0;
        for (int i = 0, w = width, h = height; i < levels; i++) {
            widths[i] = w;
            heights[i] = h;
            offsets[i] = (int) total;
            total += (long) w * h * 4L;
            w = Math.max(1, w / 2);
            h = Math.max(1, h / 2);
        }
        if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("Texture too large: " + width + "x" + height);

        byte[] pixels = new byte[(int) total];
        System.arraycopy(rgba, 0, pixels, 0, width * height * 4);
        for (int i = 1; i < levels; i++) {
            downsample(pixels, offsets[i - 1], widths[i - 1], heights[i - 1], offsets[i], widths[i], heights[i]);
        }
        return new MipChain(pixels, widths, heights, offsets);
    }

    /** Separable [1 3 3 1] tent over each output texel's 4x4 source neighbourhood. */
    private static final int[] TENT = { 1, 3, 3, 1 };

    /**
     * 4x4 tent filter. A 2x2 box kept a one-texel checker at full contrast in the level just above gray, which
     * no sampler can show without moiré; the tent leaves it at half contrast. Color is weighted by alpha, so the
     * invisible texels around a cutout don't bleed a dark or colored fringe into it. Edges clamp to the last row and
     * column.
     */
    private static void downsample(byte[] p, int src, int srcW, int srcH, int dst, int dstW, int dstH) {
        int[] rows = new int[4], cols = new int[4];
        for (int y = 0; y < dstH; y++) {
            for (int k = 0; k < 4; k++) rows[k] = Math.max(0, Math.min(y * 2 - 1 + k, srcH - 1));
            for (int x = 0; x < dstW; x++) {
                for (int k = 0; k < 4; k++) cols[k] = Math.max(0, Math.min(x * 2 - 1 + k, srcW - 1));
                long r = 0, g = 0, b = 0, plainR = 0, plainG = 0, plainB = 0, alphaSum = 0;
                for (int ky = 0; ky < 4; ky++) {
                    int rowBase = src + rows[ky] * srcW * 4;
                    for (int kx = 0; kx < 4; kx++) {
                        int at = rowBase + cols[kx] * 4;
                        int w = TENT[ky] * TENT[kx];
                        int a = p[at + 3] & 0xFF;
                        int wa = w * a;
                        int cr = p[at] & 0xFF, cg = p[at + 1] & 0xFF, cb = p[at + 2] & 0xFF;
                        r += (long) cr * wa;
                        g += (long) cg * wa;
                        b += (long) cb * wa;
                        plainR += (long) cr * w;
                        plainG += (long) cg * w;
                        plainB += (long) cb * w;
                        alphaSum += wa;
                    }
                }
                int out = dst + (y * dstW + x) * 4;
                if (alphaSum > 0) {
                    p[out] = (byte) ((r + alphaSum / 2) / alphaSum);
                    p[out + 1] = (byte) ((g + alphaSum / 2) / alphaSum);
                    p[out + 2] = (byte) ((b + alphaSum / 2) / alphaSum);
                } else {
                    p[out] = (byte) ((plainR + 32) / 64);
                    p[out + 1] = (byte) ((plainG + 32) / 64);
                    p[out + 2] = (byte) ((plainB + 32) / 64);
                }
                p[out + 3] = (byte) ((alphaSum + 32) / 64);
            }
        }
    }
}
