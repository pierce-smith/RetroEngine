package com.retro.engine.graphics;

import com.retro.engine.ecs.components.AnimatorComponent;
import com.retro.engine.editor.gizmos.GizmoRenderer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Skinning limits: 128 bones per skeleton, palette buffers that grow from 256 to 2048 characters, shared slots. */
class SkinningLimitsTest {

    @Test
    void bonesPerSkeletonFitModernRigs() {
        assertEquals(128, SkinningLimits.MAX_BONES);
        assertEquals(AnimatorComponent.MAX_BONES, SkinningLimits.MAX_BONES);
        assertEquals(128 * 64L, SkinningLimits.PALETTE_STRIDE);
    }

    @Test
    void paletteCapacityGrowsInPowersOfTwoWithinTheCeiling() {
        assertEquals(256, SkinningLimits.capacityFor(0));
        assertEquals(256, SkinningLimits.capacityFor(256));
        assertEquals(512, SkinningLimits.capacityFor(257));
        assertEquals(1024, SkinningLimits.capacityFor(1000));
        assertEquals(2048, SkinningLimits.capacityFor(2048));
        assertEquals(2048, SkinningLimits.capacityFor(50_000));
    }

    @Test
    void onlyTheSkeletonsOwnBonesAreUploaded() {
        float[][] palette = new float[AnimatorComponent.MAX_BONES][16];
        assertEquals(65, SkinningLimits.bonesToUpload(palette, 65));
        assertEquals(128, SkinningLimits.bonesToUpload(palette, 0), "unknown count uploads the whole array");
        assertEquals(128, SkinningLimits.bonesToUpload(palette, 300), "never past the GPU palette");
        assertEquals(10, SkinningLimits.bonesToUpload(new float[10][16], 65), "never past the array");
        assertEquals(0, SkinningLimits.bonesToUpload(null, 65));
    }

    @Test
    void paletteSlotsMatchByIdentityAcrossThousandsOfCharacters() {
        PaletteSlots slots = new PaletteSlots();
        float[][][] palettes = new float[3000][][];
        for (int i = 0; i < palettes.length; i++) {
            palettes[i] = new float[1][16];
            assertEquals(-1, slots.get(palettes[i]));
            slots.put(palettes[i], i);
        }
        assertEquals(3000, slots.size());
        for (int i = 0; i < palettes.length; i++) assertEquals(i, slots.get(palettes[i]));
        // Equal contents but a different array is a different character
        assertEquals(-1, slots.get(new float[1][16]));

        slots.clear();
        assertEquals(0, slots.size());
        for (float[][] p : palettes) assertEquals(-1, slots.get(p));
    }

    @Test
    void bonePickIdsHaveRoomForEveryBone() {
        assertEquals(AnimatorComponent.MAX_BONES - 1, GizmoRenderer.BONE_PICK_INDEX_MASK);
        assertTrue(GizmoRenderer.BONE_PICK_MAX_SLOTS >= 64, "enough skeleton slots for joint picking");
        // Slot and bone bits stay below the flag
        assertEquals(0, (GizmoRenderer.BONE_PICK_MAX_SLOTS - 1) << GizmoRenderer.BONE_PICK_SLOT_SHIFT & GizmoRenderer.BONE_PICK_FLAG);
    }
}
