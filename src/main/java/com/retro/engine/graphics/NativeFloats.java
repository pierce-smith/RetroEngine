package com.retro.engine.graphics;

import com.retro.engine.api.Internal;
import org.lwjgl.system.MemoryUtil;

/**
 * Copies floats into mapped GPU memory without wrapping the address in a {@code FloatBuffer}. Each
 * {@code MemoryUtil.memFloatBuffer} call allocates a buffer object, and once per draw that was most of the garbage a
 * large scene made each frame.
 */
@Internal
public final class NativeFloats {
    private NativeFloats() {}

    /** Writes {@code count} floats from {@code src[offset..]} to {@code address}. */
    public static void put(long address, float[] src, int offset, int count) {
        for (int i = 0; i < count; i++) MemoryUtil.memPutFloat(address + (long) i * Float.BYTES, src[offset + i]);
    }

    /** Writes a 4x4 matrix (16 floats). */
    public static void putMatrix(long address, float[] matrix) {
        put(address, matrix, 0, 16);
    }
}
