package com.retro.engine.graphics;

import com.retro.engine.ecs.components.AnimatorComponent;

/**
 * GPU skinning limits shared by both backends.
 *
 * <p>Each animated character on screen uploads its bone palette (a column-major 4x4 matrix per bone, 64 bytes each)
 * into a per-frame buffer; decals on a rig share its entry. The buffers start at {@link #INITIAL_CHARACTERS} and double
 * whenever a frame needs more, up to {@link #MAX_CHARACTERS}. Characters past that draw in their bind pose, with one
 * warning.
 *
 * <p>128 bones is 8 KB per character per frame, so 256 characters cost 2 MB a frame and the ceiling 16 MB, times the
 * frames in flight. CPU animation and culling give out long before that.
 */
public final class SkinningLimits {

    /** Bones per skeleton the GPU palette holds; bones past it can't deform a mesh. Must be a power of two. */
    public static final int MAX_BONES = AnimatorComponent.MAX_BONES;
    /** Bytes of one character's palette. */
    public static final long PALETTE_STRIDE = MAX_BONES * 64L;
    /** Animated characters a frame's palette buffer holds before its first growth. */
    public static final int INITIAL_CHARACTERS = 256;
    /** Most animated characters one frame can skin. */
    public static final int MAX_CHARACTERS = 2048;

    static {
        if (Integer.bitCount(MAX_BONES) != 1) throw new ExceptionInInitializerError("MAX_BONES must be a power of two");
    }

    private SkinningLimits() {}

    /** Palette entries to allocate for {@code characters}: the next power of two, clamped to [INITIAL, MAX]. */
    public static int capacityFor(int characters) {
        if (characters <= INITIAL_CHARACTERS) return INITIAL_CHARACTERS;
        if (characters >= MAX_CHARACTERS) return MAX_CHARACTERS;
        return Integer.highestOneBit(characters - 1) << 1;
    }

    /** Bones to upload: the skeleton's own count when known (> 0), else the whole array; never past MAX_BONES. */
    public static int bonesToUpload(float[][] palette, int boneCount) {
        if (palette == null) return 0;
        int n = boneCount > 0 ? Math.min(boneCount, palette.length) : palette.length;
        return Math.min(n, MAX_BONES);
    }

    /** Warns once that a frame had more animated characters than {@link #MAX_CHARACTERS}. */
    public static void warnOverCapacity() {
        RenderLimits.warnOverCapacity("animated characters", MAX_CHARACTERS, "The extra ones are drawn in their bind pose.");
    }
}
