package com.retro.engine.graphics;

/**
 * Maps a bone palette array, by identity, to the slot it was uploaded to this frame, so decals on a character reuse its
 * slot instead of uploading the palette again. Open addressing on identity hashes keeps lookups constant time with
 * thousands of characters, and once the table has grown to fit the scene it allocates nothing. Render thread only.
 */
public final class PaletteSlots {

    private float[][][] keys = new float[512][][];
    private int[] values = new int[512];
    private int size = 0;

    /** The slot {@code palette} was given this frame, or -1. */
    public int get(float[][] palette) {
        int mask = keys.length - 1;
        for (int i = hash(palette) & mask; ; i = (i + 1) & mask) {
            float[][] k = keys[i];
            if (k == null) return -1;
            if (k == palette) return values[i];
        }
    }

    /** Records that {@code palette} (not already present) was uploaded to {@code slot}. */
    public void put(float[][] palette, int slot) {
        if ((size + 1) * 2 > keys.length) grow();
        insert(palette, slot);
        size++;
    }

    public int size() { return size; }

    /** Forgets every palette; call once per frame. */
    public void clear() {
        if (size == 0) return;
        java.util.Arrays.fill(keys, null);
        size = 0;
    }

    private void insert(float[][] palette, int slot) {
        int mask = keys.length - 1;
        int i = hash(palette) & mask;
        while (keys[i] != null) i = (i + 1) & mask;
        keys[i] = palette;
        values[i] = slot;
    }

    private void grow() {
        float[][][] oldKeys = keys;
        int[] oldValues = values;
        keys = new float[oldKeys.length * 2][][];
        values = new int[oldKeys.length * 2];
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != null) insert(oldKeys[i], oldValues[i]);
        }
    }

    private static int hash(Object o) {
        int h = System.identityHashCode(o);
        return h ^ (h >>> 16);
    }
}
