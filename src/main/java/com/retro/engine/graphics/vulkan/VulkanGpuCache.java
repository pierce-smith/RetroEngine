package com.retro.engine.graphics.vulkan;

import com.retro.engine.graphics.DirectionalShadowFrustum;
import com.retro.engine.graphics.HandleRegistry;
import com.retro.engine.graphics.IRenderBackend;
import com.retro.engine.graphics.RenderCommand;
import com.retro.engine.graphics.RenderEnvironment;
import com.retro.engine.graphics.RenderQueue;
import com.retro.engine.graphics.SceneLights;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Queue;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Service Registry & VRAM Coordinator (SRP Pattern matching EditorWorkspace):
 * Coordinates static VBO mesh buffers, the Light UBO, ground shadow quad VBOs, the directional shadow map, bone
 * palettes and the bindless material descriptor set, and delegates texture creation to VulkanTextureRegistry,
 * staging uploads to VulkanUploadRing and dynamic geometry buffering to VulkanRingBuffer.
 * Registered meshes and textures are owned by opaque-handle tables; command recording resolves them by handle.
 *
 * <p>Bindless model: each frame slot has a persistent descriptor set (set 0) holding its light UBO, the shared material
 * sampler, the shadow map, its bone palette buffer and a partially bound table of every registered texture. Draws
 * select their material channels and bone palette through push constant slot indices, so the set is bound once per
 * pass and never rewritten per draw. Texture registrations (any thread) only queue table writes; the render thread
 * applies them to a slot's set in {@link #beginFrame} after that slot's fence wait, so a set is never updated while
 * the GPU reads it.
 */
public class VulkanGpuCache {

    // Each frame slot owns a bindless set, light UBO and bone palette buffer, reused once its fence signals
    private static final int FRAMES = VulkanQueueSubmitter.FRAMES_IN_FLIGHT;
    // Deferred disposal latency in frames; ticks once per frame after the slot's fence wait. Something retired during
    // frame N can still be read by frame N, and that frame's fence is waited on FRAMES frames later
    private static final int DISPOSAL_LATENCY = FRAMES;

    // Bone palettes: SkinningLimits.MAX_BONES column-major mat4 per skinned entity packed into a storage buffer at
    // binding 3, one buffer per frame slot. Palette slot 0 is the identity pose for skinned meshes without a palette, so
    // a buffer of capacity C holds C + 1 palettes. Each slot's buffer grows on demand (SkinningLimits.capacityFor).
    public static final int MAX_PALETTE_BONES = com.retro.engine.graphics.SkinningLimits.MAX_BONES;
    public static final long BONE_PALETTE_STRIDE = com.retro.engine.graphics.SkinningLimits.PALETTE_STRIDE;

    // Directional shadow map: persistent 2048x2048 depth target sampled through binding 2 with a comparison sampler
    public static final int SHADOW_MAP_SIZE = DirectionalShadowFrustum.SHADOW_MAP_SIZE;
    public static final int SHADOW_MAP_FORMAT = VK_FORMAT_D32_SFLOAT;

    // LightBuffer (binding 0) std140 layout as float indices: dirLight at 0, pointLights[MAX_POINT_LIGHTS] (12 floats
    // each) at 8, spotLights[MAX_SPOT_LIGHTS] (16 floats each) at 392, then numLights, viewPos, view, proj,
    // lightSpaceMatrix, previewViewProj, previewViewPos, then the ProjectSettings render environment (ambientColor,
    // fogColorDensity, fogParams). 2432 bytes total.
    public static final int LIGHT_UBO_POINT_LIGHTS_FLOAT_INDEX = 8;
    public static final int LIGHT_UBO_POINT_LIGHT_FLOATS = 12;
    public static final int LIGHT_UBO_SPOT_LIGHTS_FLOAT_INDEX = LIGHT_UBO_POINT_LIGHTS_FLOAT_INDEX + SceneLights.MAX_POINT_LIGHTS * LIGHT_UBO_POINT_LIGHT_FLOATS;
    public static final int LIGHT_UBO_SPOT_LIGHT_FLOATS = 16;
    public static final int LIGHT_UBO_NUM_LIGHTS_FLOAT_INDEX = LIGHT_UBO_SPOT_LIGHTS_FLOAT_INDEX + SceneLights.MAX_SPOT_LIGHTS * LIGHT_UBO_SPOT_LIGHT_FLOATS;
    public static final int LIGHT_UBO_VIEW_POS_FLOAT_INDEX = LIGHT_UBO_NUM_LIGHTS_FLOAT_INDEX + 4;
    public static final int LIGHT_UBO_VIEW_FLOAT_INDEX = LIGHT_UBO_VIEW_POS_FLOAT_INDEX + 4;
    public static final int LIGHT_UBO_PROJ_FLOAT_INDEX = LIGHT_UBO_VIEW_FLOAT_INDEX + 16;
    public static final int LIGHT_UBO_LIGHT_SPACE_FLOAT_INDEX = LIGHT_UBO_PROJ_FLOAT_INDEX + 16;
    public static final int LIGHT_UBO_PREVIEW_VIEW_PROJ_FLOAT_INDEX = LIGHT_UBO_LIGHT_SPACE_FLOAT_INDEX + 16;
    public static final int LIGHT_UBO_PREVIEW_VIEW_POS_FLOAT_INDEX = LIGHT_UBO_PREVIEW_VIEW_PROJ_FLOAT_INDEX + 16;
    public static final int LIGHT_UBO_AMBIENT_FLOAT_INDEX = LIGHT_UBO_PREVIEW_VIEW_POS_FLOAT_INDEX + 4;
    public static final int LIGHT_UBO_FOG_COLOR_FLOAT_INDEX = LIGHT_UBO_AMBIENT_FLOAT_INDEX + 4;
    public static final int LIGHT_UBO_FOG_PARAMS_FLOAT_INDEX = LIGHT_UBO_FOG_COLOR_FLOAT_INDEX + 4;
    public static final int LIGHT_UBO_FLOATS = LIGHT_UBO_FOG_PARAMS_FLOAT_INDEX + 4;
    public static final long LIGHT_UBO_SIZE = LIGHT_UBO_FLOATS * 4L;

    // std140 guard: every LightBuffer member is a vec4 / mat4 / vec4-only struct, so each must start on a 16-byte
    // (4-float) boundary, and the totals must match the array sizes compiled into the blinn_phong shaders
    static {
        int[] vec4Aligned = { LIGHT_UBO_POINT_LIGHTS_FLOAT_INDEX, LIGHT_UBO_POINT_LIGHT_FLOATS, LIGHT_UBO_SPOT_LIGHTS_FLOAT_INDEX,
                LIGHT_UBO_SPOT_LIGHT_FLOATS, LIGHT_UBO_NUM_LIGHTS_FLOAT_INDEX, LIGHT_UBO_VIEW_POS_FLOAT_INDEX, LIGHT_UBO_VIEW_FLOAT_INDEX,
                LIGHT_UBO_PROJ_FLOAT_INDEX, LIGHT_UBO_LIGHT_SPACE_FLOAT_INDEX, LIGHT_UBO_PREVIEW_VIEW_PROJ_FLOAT_INDEX,
                LIGHT_UBO_PREVIEW_VIEW_POS_FLOAT_INDEX, LIGHT_UBO_AMBIENT_FLOAT_INDEX, LIGHT_UBO_FOG_COLOR_FLOAT_INDEX,
                LIGHT_UBO_FOG_PARAMS_FLOAT_INDEX, LIGHT_UBO_FLOATS };
        for (int index : vec4Aligned) {
            if (index % 4 != 0) throw new ExceptionInInitializerError("LightBuffer member at float " + index + " breaks std140 16-byte alignment");
        }
        if (SceneLights.MAX_POINT_LIGHTS != 32 || SceneLights.MAX_SPOT_LIGHTS != 8 || LIGHT_UBO_SIZE != 2432L) {
            throw new ExceptionInInitializerError("LightBuffer layout (" + LIGHT_UBO_SIZE + " bytes) no longer matches blinn_phong.vert/.frag");
        }
    }

    // Set 0 bindings shared by every 3D pipeline (see blinn_phong.vert/.frag, blinn_phong_skinned.vert, shadow_depth.frag)
    public static final int BINDING_LIGHT_UBO = 0;
    public static final int BINDING_MATERIAL_SAMPLER = 1;
    public static final int BINDING_SHADOW_MAP = 2;
    public static final int BINDING_BONE_PALETTES = 3;
    public static final int BINDING_TEXTURE_TABLE = 4;
    public static final int BINDING_SCREEN_SAMPLER = 5;

    // Material channels, in push constant order: texIndices.xyzw then texIndices2.x
    public static final int CHANNEL_ALBEDO = 0;
    public static final int CHANNEL_NORMAL = 1;
    public static final int CHANNEL_SPECULAR = 2;
    public static final int CHANNEL_LIGHTMAP = 3;
    public static final int CHANNEL_EMISSIVE = 4;
    public static final int CHANNEL_COUNT = 5;

    /** Push constant slot value for an absent channel; the shaders substitute the channel's neutral value. */
    public static final int NO_TEXTURE = -1;
    /** Table slot permanently holding the 1x1 white texture; released slots are pointed back at it. */
    public static final int WHITE_TEXTURE_SLOT = 0;

    public static class VulkanBuffer {
        public long bufferHandle;
        public long memoryHandle;
        public int vertexCount;
        public int floatStride;
        // Optional index buffer; indexBufferHandle == 0L means the mesh is drawn non-indexed
        public long indexBufferHandle;
        public long indexMemoryHandle;
        public int indexCount;
        public int indexType = VK_INDEX_TYPE_UINT32;
        // Local-space bounding sphere radius around the mesh origin, used to fit the shadow frustum
        public float boundsRadius = 1.0f;
        // Timeline value of the mesh's last staging upload; the buffers outlive it
        public long uploadValue = 0L;

        public VulkanBuffer(long bufferHandle, long memoryHandle, int vertexCount) {
            this.bufferHandle = bufferHandle;
            this.memoryHandle = memoryHandle;
            this.vertexCount = vertexCount;
        }
    }

    public static class VulkanTexture {
        public long imageHandle;
        public long memoryHandle;
        public long imageViewHandle;
        public long samplerHandle;
        /** Timeline value of VulkanUploadRing that signals when the texels have landed (0 = no pending upload). */
        public long uploadValue;
        /** Slot in the bindless texture table, or NO_TEXTURE when the table is full. */
        public int bindlessSlot = NO_TEXTURE;
        /** Set by the render thread once the table write for bindlessSlot has been applied. */
        public volatile boolean resident;

        public VulkanTexture(long imageHandle, long memoryHandle, long imageViewHandle, long samplerHandle) {
            this.imageHandle = imageHandle;
            this.memoryHandle = memoryHandle;
            this.imageViewHandle = imageViewHandle;
            this.samplerHandle = samplerHandle;
        }
    }

    public static class DeferredVulkanResource {
        public final long bufferHandle;
        public final long memoryHandle;
        public final long imageHandle;
        public final long imageViewHandle;
        public final long samplerHandle;
        public final int frameEnqueued;
        /** Upload timeline value that must have completed before the resource can be destroyed. */
        public final long uploadValue;
        /** Bindless table slot to recycle once the resource is gone, or NO_TEXTURE. */
        public final int bindlessSlot;

        public DeferredVulkanResource(long bufferHandle, long memoryHandle, int frameEnqueued) {
            this(bufferHandle, memoryHandle, 0L, 0L, 0L, frameEnqueued, 0L, NO_TEXTURE);
        }

        public DeferredVulkanResource(long bufferHandle, long memoryHandle, long imageHandle,
                                      long imageViewHandle, long samplerHandle, int frameEnqueued) {
            this(bufferHandle, memoryHandle, imageHandle, imageViewHandle, samplerHandle, frameEnqueued, 0L, NO_TEXTURE);
        }

        public DeferredVulkanResource(long bufferHandle, long memoryHandle, long imageHandle, long imageViewHandle,
                                      long samplerHandle, int frameEnqueued, long uploadValue, int bindlessSlot) {
            this.bufferHandle = bufferHandle;
            this.memoryHandle = memoryHandle;
            this.imageHandle = imageHandle;
            this.imageViewHandle = imageViewHandle;
            this.samplerHandle = samplerHandle;
            this.frameEnqueued = frameEnqueued;
            this.uploadValue = uploadValue;
            this.bindlessSlot = bindlessSlot;
        }
    }

    /** Texture table write queued by registration/disposal and applied on the render thread. */
    private record PendingTableWrite(int slot, long imageView, VulkanTexture texture, boolean releaseSlot) {}

    // Subsystem Domain Managers
    private final VulkanTextureRegistry textureRegistry = new VulkanTextureRegistry();
    private final VulkanUploadRing uploadRing = new VulkanUploadRing();
    private final VulkanRingBuffer uiRingBuffer = new VulkanRingBuffer();
    private final VulkanRingBuffer pickOverlayRingBuffer = new VulkanRingBuffer();
    private final VulkanRingBuffer gridRingBuffer = new VulkanRingBuffer();
    private final VulkanRingBuffer particleRingBuffer = new VulkanRingBuffer();

    // Opaque handle tables for registered assets; written from any thread, resolved lock-free during recording
    private final HandleRegistry<VulkanBuffer> meshHandles = new HandleRegistry<>();
    private final HandleRegistry<VulkanTexture> textureHandles = new HandleRegistry<>();
    private final Queue<DeferredVulkanResource> deferredDisposalQueue = new ArrayDeque<>();

    private final VulkanBuffer[] lightUniformBuffers = new VulkanBuffer[FRAMES];
    private VulkanBuffer groundQuadBuffer = null;
    private final VulkanBuffer[] bonePaletteBuffers = new VulkanBuffer[FRAMES];
    private final long[] bonePaletteMapped = new long[FRAMES];
    // Animated characters each slot's palette buffer holds (excluding the identity palette in slot 0)
    private final int[] paletteCapacity = new int[FRAMES];
    private final com.retro.engine.graphics.PaletteSlots paletteSlots = new com.retro.engine.graphics.PaletteSlots();
    private VulkanBuffer dummyBonePaletteBuffer = null;
    // Frame slot being recorded; selects the set, light UBO and palette buffer above
    private int frameSlot = 0;

    private long shadowMapImage = 0L;
    private long shadowMapMemory = 0L;
    private long shadowMapImageView = 0L;
    private long shadowMapSampler = 0L;

    // Bindless descriptor state: one set per frame slot from a dedicated pool that is never reset. A set is written
    // only while its own frame is current (after its fence wait), since the texture table binding is not
    // update-after-bind and another slot's set may still be in use by the GPU.
    private long materialSampler = 0L;
    private long materialLinearSampler = 0L;
    private final com.retro.engine.graphics.TextureFiltering[] boundFiltering = new com.retro.engine.graphics.TextureFiltering[FRAMES];
    private long screenSampler = 0L;
    private long bindlessPool = 0L;
    private final long[] bindlessSets = new long[FRAMES];
    private int bindlessCapacity = 0;
    private final Queue<PendingTableWrite> pendingTableWrites = new ArrayDeque<>();
    // Table writes drained from pendingTableWrites, kept in order until every set has them (render thread only).
    // tableLogBase is the sequence number of tableLog[0]; tableApplied[k] is the next one set k still needs
    private final java.util.ArrayList<PendingTableWrite> tableLog = new java.util.ArrayList<>();
    private long tableLogBase = 0L;
    private final long[] tableApplied = new long[FRAMES];
    // Slot allocator: recycled slots first, then never-used ones; guarded by slotLock
    private final Object slotLock = new Object();
    private int[] freeSlots = new int[64];
    private int freeSlotCount = 0;
    private int nextUnusedSlot = WHITE_TEXTURE_SLOT + 1;
    private boolean tableFullLogged = false;

    private volatile int totalFrameCount = 0;

    // Per-frame draw state built by prepareScene before recording; reused to keep frames allocation-free

    /** Texture handle of the editor UI's SDF font atlas, or 0L when the UI uses its bitmap font. */
    private volatile long uiFontTexture = 0L;

    public long getUiFontTexture() { return uiFontTexture; }
    public void setUiFontTexture(long textureHandle) { this.uiFontTexture = textureHandle; }

    public long getUiVertexBuffer() { return uiRingBuffer.getCurrentBufferHandle(); }
    public int getUiVertexCount() { return uiRingBuffer.getVertexCount(); }
    public long getPickOverlayVertexBuffer() { return pickOverlayRingBuffer.getCurrentBufferHandle(); }
    public int getPickOverlayVertexCount() { return pickOverlayRingBuffer.getVertexCount(); }

    public long getGridVertexBuffer() { return gridRingBuffer.getCurrentBufferHandle(); }
    public int getGridVertexCount() { return gridRingBuffer.getVertexCount(); }

    public VulkanUploadRing getUploadRing() { return uploadRing; }

    public long getGroundQuadBuffer(VulkanDevice device) {
        if (groundQuadBuffer != null) return groundQuadBuffer.bufferHandle;
        if (device == null || device.getLogicalDevice() == null) return 0L;

        // 22-float stride (88 bytes) ground quad VBO for dynamic shadow blob projection
        float[] groundVerts = new float[] {
            -1.0f, 0.005f, -1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  0.0f, 0.0f,  0.0f, 0.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f,
            -1.0f, 0.005f,  1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  0.0f, 1.0f,  0.0f, 1.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f,
             1.0f, 0.005f,  1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  1.0f, 1.0f,  1.0f, 1.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f,

            -1.0f, 0.005f, -1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  0.0f, 0.0f,  0.0f, 0.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f,
             1.0f, 0.005f,  1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  1.0f, 1.0f,  1.0f, 1.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f,
             1.0f, 0.005f, -1.0f,  0.0f, 1.0f, 0.0f,  1.0f, 1.0f, 1.0f, 1.0f,  1.0f, 0.0f,  1.0f, 0.0f,  1.0f, 0.0f, 0.0f,  0.0f, 0.0f, 1.0f,  1.0f, 0.0f
        };

        groundQuadBuffer = createHostVisibleBuffer(device, groundVerts, 22);
        return (groundQuadBuffer != null) ? groundQuadBuffer.bufferHandle : 0L;
    }

    public void updateUiMesh(VulkanDevice device, float[] vertices, int count) {
        uiRingBuffer.updateBuffer(device, vertices, count, 8, deferredDisposalQueue, totalFrameCount);
    }

    public void updatePickOverlay(VulkanDevice device, float[] vertices, int count) {
        pickOverlayRingBuffer.updateBuffer(device, vertices, count, IRenderBackend.PICK_OVERLAY_VERTEX_FLOATS, deferredDisposalQueue, totalFrameCount);
    }

    public long getParticleVertexBuffer() { return particleRingBuffer.getCurrentBufferHandle(); }
    public int getParticleVertexCount() { return particleRingBuffer.getVertexCount(); }

    public void updateParticleMesh(VulkanDevice device, float[] vertices, int count) {
        particleRingBuffer.updateBuffer(device, vertices, count, com.retro.engine.graphics.ParticleDrawList.FLOATS_PER_VERTEX, deferredDisposalQueue, totalFrameCount);
    }

    public void updateGridMesh(VulkanDevice device, float[] vertices, int count) {
        gridRingBuffer.updateBuffer(device, vertices, count, 9, deferredDisposalQueue, totalFrameCount);
    }

    /**
     * Render-thread frame prologue; must run after the slot's fence wait and before command recording. Advances the
     * disposal clock, destroys resources no in-flight work can reference, and applies queued texture table writes,
     * so neither destruction nor descriptor updates ever land between recording and submission.
     */
    public void beginFrame(VulkanDevice device, int slot) {
        frameSlot = slot;
        totalFrameCount++;
        // Flush before the disposals: a queued write can name a view they're about to destroy, and it has to reach
        // every set while that view still exists. The second flush applies the slot releases they queue
        flushTextureTableWrites(device);
        processDeferredDisposals(device);
        flushTextureTableWrites(device);
    }

    /** Frame slot being recorded, as passed to {@link #beginFrame}. */
    int getFrameSlot() { return frameSlot; }

    private void processDeferredDisposals(VulkanDevice device) {
        if (device == null || device.getLogicalDevice() == null) return;
        VkDevice vkDevice = device.getLogicalDevice();

        synchronized (deferredDisposalQueue) {
            while (!deferredDisposalQueue.isEmpty()) {
                DeferredVulkanResource res = deferredDisposalQueue.peek();
                if (totalFrameCount - res.frameEnqueued < DISPOSAL_LATENCY || !uploadRing.isComplete(res.uploadValue)) break;
                deferredDisposalQueue.poll();
                destroyDeferred(device, res);
                // The slot still names the destroyed view; repoint it at white before it can be handed out again
                if (res.bindlessSlot != NO_TEXTURE) queueTableWrite(new PendingTableWrite(res.bindlessSlot, 0L, null, true));
            }
        }
    }

    private static void destroyDeferred(VulkanDevice device, DeferredVulkanResource res) {
        VkDevice vkDevice = device.getLogicalDevice();
        if (res.imageViewHandle != 0L) vkDestroyImageView(vkDevice, res.imageViewHandle, null);
        if (res.samplerHandle != 0L) vkDestroySampler(vkDevice, res.samplerHandle, null);
        if (res.imageHandle != 0L) vkDestroyImage(vkDevice, res.imageHandle, null);
        if (res.bufferHandle != 0L) vkDestroyBuffer(vkDevice, res.bufferHandle, null);
        device.getAllocator().free(res.memoryHandle);
    }

    /** Uploads a static VBO once (or returns the live handle for assetKey). Thread-safe. */
    public long registerMesh(VulkanDevice device, String assetKey, float[] vertices, int vertexCount) {
        return registerMesh(device, assetKey, vertices, vertexCount, null, 0);
    }

    /** Uploads a static VBO plus an optional IBO once (or returns the live handle for assetKey). Thread-safe. */
    public long registerMesh(VulkanDevice device, String assetKey, float[] vertices, int vertexCount, int[] indices, int indexCount) {
        if (vertices == null || vertexCount <= 0 || vertices.length < vertexCount) return HandleRegistry.NULL_HANDLE;
        return meshHandles.register(assetKey, () -> {
            VulkanBuffer buf = uploadVertices(device, vertices, vertices.length / vertexCount);
            if (buf != null) buf.boundsRadius = DirectionalShadowFrustum.computeLocalBoundsRadius(vertices, buf.floatStride, vertexCount);
            if (buf == null || indices == null || indexCount <= 0) return buf;
            if (!attachIndexBuffer(device, buf, indices, Math.min(indexCount, indices.length))) {
                deferMeshDisposal(buf); // Its vertex upload may still be in flight
                return null;
            }
            return buf;
        });
    }

    /** Uploads indices as uint16 when every index fits, uint32 otherwise, and records them on the mesh. */
    private boolean attachIndexBuffer(VulkanDevice device, VulkanBuffer mesh, int[] indices, int indexCount) {
        int maxIndex = 0;
        for (int i = 0; i < indexCount; i++) {
            int idx = indices[i];
            if (idx < 0 || idx >= mesh.vertexCount) return false;
            if (idx > maxIndex) maxIndex = idx;
        }
        boolean use16 = maxIndex <= 0xFFFF;
        long bufferSize = (long) indexCount * (use16 ? Short.BYTES : Integer.BYTES);

        long[] handles = allocateBuffer(device, bufferSize, VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (handles == null) return false;

        long uploadValue = uploadRing.uploadBuffer(handles[0], bufferSize, dst -> {
            if (use16) {
                for (int i = 0; i < indexCount; i++) MemoryUtil.memPutShort(dst + (long) i * Short.BYTES, (short) indices[i]);
            } else {
                MemoryUtil.memIntBuffer(dst, indexCount).put(indices, 0, indexCount);
            }
        });
        if (uploadValue < 0L) {
            vkDestroyBuffer(device.getLogicalDevice(), handles[0], null);
            device.getAllocator().free(handles[1]);
            return false;
        }

        mesh.uploadValue = uploadValue;
        mesh.indexBufferHandle = handles[0];
        mesh.indexMemoryHandle = handles[1];
        mesh.indexCount = indexCount;
        mesh.indexType = use16 ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32;
        return true;
    }

    /**
     * Creates a VkImage + VkImageView, queues its texel upload on the staging ring without waiting for it, and reserves
     * a bindless table slot (or returns the live handle for assetKey). Thread-safe. The texture becomes visible to
     * shaders on the first frame whose prologue applies its table write.
     */
    public long registerTexture(VulkanDevice device, String assetKey, byte[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height * 4) return HandleRegistry.NULL_HANDLE;
        return textureHandles.register(assetKey, () -> {
            VulkanTexture tex = textureRegistry.createTextureFromPixels(device, uploadRing, pixels, width, height);
            if (tex == null) return null;
            if (tex.imageViewHandle == 0L) {
                // The upload is already in flight, so the image must outlive it
                deferTextureDisposal(tex);
                return null;
            }
            tex.bindlessSlot = allocateTableSlot();
            if (tex.bindlessSlot != NO_TEXTURE) {
                queueTableWrite(new PendingTableWrite(tex.bindlessSlot, tex.imageViewHandle, tex, false));
            }
            return tex;
        });
    }

    public void unregisterMesh(long meshHandle) {
        VulkanBuffer buf = meshHandles.remove(meshHandle);
        if (buf != null) deferMeshDisposal(buf);
    }

    private void deferMeshDisposal(VulkanBuffer buf) {
        synchronized (deferredDisposalQueue) {
            deferredDisposalQueue.add(new DeferredVulkanResource(buf.bufferHandle, buf.memoryHandle, 0L, 0L, 0L, totalFrameCount, buf.uploadValue, NO_TEXTURE));
            if (buf.indexBufferHandle != 0L || buf.indexMemoryHandle != 0L) {
                deferredDisposalQueue.add(new DeferredVulkanResource(buf.indexBufferHandle, buf.indexMemoryHandle, 0L, 0L, 0L, totalFrameCount, buf.uploadValue, NO_TEXTURE));
            }
        }
    }

    public void unregisterTexture(long textureHandle) {
        VulkanTexture tex = textureHandles.remove(textureHandle);
        if (tex != null) deferTextureDisposal(tex);
    }

    private void deferTextureDisposal(VulkanTexture tex) {
        synchronized (deferredDisposalQueue) {
            deferredDisposalQueue.add(new DeferredVulkanResource(0L, tex.memoryHandle, tex.imageHandle, tex.imageViewHandle,
                    tex.samplerHandle, totalFrameCount, tex.uploadValue, tex.bindlessSlot));
        }
    }

    /** Allocation-free handle lookup for command recording; null for 0L, stale, or unregistered handles. */
    public VulkanBuffer getMesh(long meshHandle) { return meshHandles.get(meshHandle); }

    public VulkanTexture getTexture(long textureHandle) { return textureHandles.get(textureHandle); }

    /** Bindless slot for a texture handle, or NO_TEXTURE when the handle is 0L/stale or its table write is still pending. */
    public int resolveTextureSlot(long textureHandle) {
        if (textureHandle == 0L) return NO_TEXTURE;
        VulkanTexture tex = textureHandles.get(textureHandle);
        return (tex != null && tex.resident) ? tex.bindlessSlot : NO_TEXTURE;
    }

    public VulkanTexture getDefaultWhiteTexture(VulkanDevice device) {
        return textureRegistry.getDefaultWhiteTexture(device, uploadRing);
    }

    // ---------------------------------------------------------------------------------
    // Bindless texture table
    // ---------------------------------------------------------------------------------

    private int allocateTableSlot() {
        synchronized (slotLock) {
            if (freeSlotCount > 0) return freeSlots[--freeSlotCount];
            if (nextUnusedSlot < bindlessCapacity) return nextUnusedSlot++;
            if (!tableFullLogged) {
                tableFullLogged = true;
                System.err.println("[VulkanGpuCache] WARNING: Bindless texture table full (" + bindlessCapacity
                        + " slots); further textures render with their channel's fallback until slots are released.");
            }
            return NO_TEXTURE;
        }
    }

    private void releaseTableSlot(int slot) {
        synchronized (slotLock) {
            if (freeSlotCount == freeSlots.length) {
                int[] grown = new int[freeSlots.length * 2];
                System.arraycopy(freeSlots, 0, grown, 0, freeSlotCount);
                freeSlots = grown;
            }
            freeSlots[freeSlotCount++] = slot;
        }
    }

    private void queueTableWrite(PendingTableWrite write) {
        synchronized (pendingTableWrites) {
            pendingTableWrites.add(write);
        }
    }

    /**
     * Applies every table write queued so far to the current slot's set, in FIFO order so a slot's release always
     * lands before its reuse. Runs on the render thread after the slot's fence wait, when no GPU work uses that set.
     * A write takes effect (texture resident, slot released) as soon as one set has it. That's safe because every
     * frame catches its own set up before recording, so no draw can reach a slot its set is missing.
     */
    private void flushTextureTableWrites(VulkanDevice device) {
        long set = bindlessSets[frameSlot];
        if (set == 0L || device == null || device.getLogicalDevice() == null) return;
        VulkanTexture white = textureRegistry.peekDefaultWhiteTexture();
        if (white == null || white.imageViewHandle == 0L) return;

        synchronized (pendingTableWrites) {
            PendingTableWrite w;
            while ((w = pendingTableWrites.poll()) != null) {
                tableLog.add(w);
                if (w.texture() != null) w.texture().resident = true;
                if (w.releaseSlot()) releaseTableSlot(w.slot());
            }
        }

        long end = tableLogBase + tableLog.size();
        long from = tableApplied[frameSlot];
        while (from < end) {
            int count = (int) Math.min(64L, end - from);
            try (MemoryStack stack = stackPush()) {
                VkDescriptorImageInfo.Buffer imageInfos = VkDescriptorImageInfo.calloc(count, stack);
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(count, stack);
                for (int i = 0; i < count; i++) {
                    PendingTableWrite w = tableLog.get((int) (from + i - tableLogBase));
                    long view = (w.imageView() != 0L) ? w.imageView() : white.imageViewHandle;
                    imageInfos.get(i).imageView(view).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(set)
                            .dstBinding(BINDING_TEXTURE_TABLE)
                            .dstArrayElement(w.slot())
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE)
                            .pImageInfo(VkDescriptorImageInfo.create(imageInfos.address(i), 1));
                }
                vkUpdateDescriptorSets(device.getLogicalDevice(), writes, null);
            }
            from += count;
        }
        tableApplied[frameSlot] = end;

        // Drop what every set has applied
        long minApplied = end;
        for (long applied : tableApplied) minApplied = Math.min(minApplied, applied);
        int done = (int) (minApplied - tableLogBase);
        if (done > 0) {
            tableLog.subList(0, done).clear();
            tableLogBase = minApplied;
        }
    }

    /**
     * Publishes a backend-owned image view (a render target) in the bindless texture table and returns its slot, or
     * NO_TEXTURE when the table is unavailable or full. The write lands at the next beginFrame; the owner must keep the
     * image in SHADER_READ_ONLY_OPTIMAL whenever a draw samples the slot.
     */
    public int registerRenderTargetView(long imageView) {
        if (imageView == 0L || bindlessSets[0] == 0L) return NO_TEXTURE;
        int slot = allocateTableSlot();
        if (slot != NO_TEXTURE) queueTableWrite(new PendingTableWrite(slot, imageView, null, false));
        return slot;
    }

    /**
     * Re-points a {@link #registerRenderTargetView} slot at a new image view (e.g. after a target resize). Render thread
     * only, with the device idle.
     */
    public void rebindRenderTargetView(int slot, long imageView) {
        if (slot == NO_TEXTURE || imageView == 0L || bindlessSets[0] == 0L) return;
        // A write still queued for this slot, or logged but not yet in every set, names the view the caller just
        // destroyed. Point those at white; the new write follows them
        synchronized (pendingTableWrites) {
            pendingTableWrites.removeIf(w -> w.slot() == slot);
        }
        for (int i = 0; i < tableLog.size(); i++) {
            PendingTableWrite w = tableLog.get(i);
            if (w.slot() == slot && w.imageView() != 0L) tableLog.set(i, new PendingTableWrite(slot, 0L, w.texture(), w.releaseSlot()));
        }
        queueTableWrite(new PendingTableWrite(slot, imageView, null, false));
    }

    /** The current frame slot's bindless set 0, shared by every 3D pipeline; 0L if initialization failed. */
    public long getBindlessDescriptorSet() { return bindlessSets[frameSlot]; }

    /** Puts a mesh's vertices in device-local memory through the staging ring, so the GPU isn't reading them over the bus. */
    private VulkanBuffer uploadVertices(VulkanDevice device, float[] vertices, int floatStride) {
        if (floatStride <= 0) return null;
        long bufferSize = (long) vertices.length * Float.BYTES;
        long[] handles = allocateBuffer(device, bufferSize, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        if (handles == null) return null;

        long uploadValue = uploadRing.uploadBuffer(handles[0], bufferSize, dst -> MemoryUtil.memFloatBuffer(dst, vertices.length).put(vertices));
        if (uploadValue < 0L) {
            vkDestroyBuffer(device.getLogicalDevice(), handles[0], null);
            device.getAllocator().free(handles[1]);
            return null;
        }
        VulkanBuffer created = new VulkanBuffer(handles[0], handles[1], vertices.length / floatStride);
        created.floatStride = floatStride;
        created.uploadValue = uploadValue;
        return created;
    }

    public VulkanBuffer createHostVisibleBuffer(VulkanDevice device, float[] vertices, int floatStride) {
        if (device == null || device.getLogicalDevice() == null || vertices == null || vertices.length == 0 || floatStride <= 0) return null;

        VkDevice vkDevice = device.getLogicalDevice();
        long bufferSize = (long) vertices.length * Float.BYTES;

        long[] handles = allocateHostVisibleBuffer(device, bufferSize, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (handles == null) return null;
        long buffer = handles[0];
        long bufferMemory = handles[1];

        MemoryUtil.memFloatBuffer(device.getAllocator().mappedAddress(bufferMemory), vertices.length).put(vertices);

        VulkanBuffer created = new VulkanBuffer(buffer, bufferMemory, vertices.length / floatStride);
        created.floatStride = floatStride;
        return created;
    }

    /**
     * Creates a host-visible, coherent buffer with bound memory; returns {buffer, allocation} or null on failure. The
     * memory stays mapped: write through {@code device.getAllocator().mappedAddress(allocation)}.
     */
    static long[] allocateHostVisibleBuffer(VulkanDevice device, long bufferSize, int usage) {
        return allocateBuffer(device, bufferSize, usage, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    }

    static long[] allocateBuffer(VulkanDevice device, long bufferSize, int usage, int memoryProperties) {
        if (device == null || device.getLogicalDevice() == null || bufferSize <= 0) return null;
        VkDevice vkDevice = device.getLogicalDevice();

        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(bufferSize)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            if (vkCreateBuffer(vkDevice, bufferInfo, null, pBuffer) != VK_SUCCESS) return null;
            long buffer = pBuffer.get(0);

            // Streamed meshes land here at runtime, so a failed allocation must not orphan the buffer
            long allocation = device.getAllocator().bindBuffer(buffer, memoryProperties);
            if (allocation == 0L) {
                vkDestroyBuffer(vkDevice, buffer, null);
                return null;
            }
            return new long[] { buffer, allocation };
        }
    }

    /** The current frame slot's palette buffer (created in {@link #initialize}); null if it couldn't be allocated. */
    public VulkanBuffer getOrCreateBonePaletteBuffer(VulkanDevice device) {
        return bonePaletteBuffers[frameSlot];
    }

    private VulkanBuffer createBonePaletteBuffer(VulkanDevice device, int slot) {
        if (bonePaletteBuffers[slot] != null) return bonePaletteBuffers[slot];
        int capacity = com.retro.engine.graphics.SkinningLimits.INITIAL_CHARACTERS;
        long[] mapped = new long[1];
        bonePaletteBuffers[slot] = createIdentityPaletteBuffer(device, capacity + 1, mapped);
        bonePaletteMapped[slot] = mapped[0];
        if (bonePaletteBuffers[slot] != null) paletteCapacity[slot] = capacity;
        return bonePaletteBuffers[slot];
    }

    /**
     * Grows the current slot's palette buffer to hold {@code characters}, rounded up and capped by SkinningLimits. Runs
     * in prepareScene after this slot's fence wait. Nothing pending reads this slot's buffer or set, and the other
     * slots have their own, so the old buffer goes at once and binding 3 is rewritten in place. If the allocation
     * fails the old buffer stays and the extra characters draw in their bind pose.
     */
    private void ensurePaletteCapacity(VulkanDevice device, int characters) {
        int slot = frameSlot;
        VulkanBuffer old = bonePaletteBuffers[slot];
        if (old == null || characters <= paletteCapacity[slot]) return;
        int capacity = com.retro.engine.graphics.SkinningLimits.capacityFor(characters);
        if (capacity <= paletteCapacity[slot]) return;

        long[] mapped = new long[1];
        VulkanBuffer grown = createIdentityPaletteBuffer(device, capacity + 1, mapped);
        if (grown == null) return;

        try (MemoryStack stack = stackPush()) {
            VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack).buffer(grown.bufferHandle).offset(0).range(VK_WHOLE_SIZE);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(bindlessSets[slot]).dstBinding(BINDING_BONE_PALETTES)
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(info);
            vkUpdateDescriptorSets(device.getLogicalDevice(), write, null);
        }
        vkDestroyBuffer(device.getLogicalDevice(), old.bufferHandle, null);
        device.getAllocator().free(old.memoryHandle);
        bonePaletteBuffers[slot] = grown;
        bonePaletteMapped[slot] = mapped[0];
        paletteCapacity[slot] = capacity;
        System.out.println("[VulkanGpuCache] Scene has " + characters + " animated characters; frame " + slot
                + " palette buffer grown to " + capacity + ".");
    }

    /**
     * Permanent one-slot identity palette bound to binding 3 whenever the real palette buffer is unavailable, so the
     * bindless set always has a valid storage buffer there (every draw then uses palette slot 0).
     */
    public VulkanBuffer getOrCreateDummyBonePaletteBuffer(VulkanDevice device) {
        if (dummyBonePaletteBuffer != null) return dummyBonePaletteBuffer;
        dummyBonePaletteBuffer = createIdentityPaletteBuffer(device, 1, null);
        return dummyBonePaletteBuffer;
    }

    /**
     * Creates every long-lived resource set 0 references and writes the bindless set. Call once after the logical
     * device and VulkanPipeline (which owns the set layout and sizes the texture table) exist.
     */
    public boolean initialize(VulkanDevice device, long setLayout, int textureTableCapacity) {
        if (device == null || device.getLogicalDevice() == null || setLayout == 0L || textureTableCapacity <= WHITE_TEXTURE_SLOT) return false;

        if (!uploadRing.initialize(device)) {
            System.err.println("[VulkanGpuCache] ERROR: Failed to create the staging upload ring.");
            return false;
        }
        if (!createShadowMap(device)) {
            System.err.println("[VulkanGpuCache] ERROR: Failed to allocate the " + SHADOW_MAP_SIZE + "x" + SHADOW_MAP_SIZE + " directional shadow map.");
            return false;
        }
        if (!createSetSamplers(device)) {
            System.err.println("[VulkanGpuCache] ERROR: Failed to create the shared material sampler.");
            return false;
        }

        VulkanTexture white = getDefaultWhiteTexture(device);
        VulkanBuffer[] lightUbos = new VulkanBuffer[FRAMES];
        VulkanBuffer[] palettes = new VulkanBuffer[FRAMES];
        for (int i = 0; i < FRAMES; i++) {
            lightUbos[i] = createLightUniformBuffer(device, i);
            palettes[i] = createBonePaletteBuffer(device, i);
            if (palettes[i] == null) palettes[i] = getOrCreateDummyBonePaletteBuffer(device);
            if (lightUbos[i] == null || palettes[i] == null) {
                System.err.println("[VulkanGpuCache] ERROR: Failed to create resources required by the bindless descriptor set.");
                return false;
            }
        }
        if (white == null || white.imageViewHandle == 0L) {
            System.err.println("[VulkanGpuCache] ERROR: Failed to create resources required by the bindless descriptor set.");
            return false;
        }

        this.bindlessCapacity = textureTableCapacity;
        if (!createBindlessSets(device, setLayout, white, lightUbos, palettes)) {
            System.err.println("[VulkanGpuCache] ERROR: Failed to allocate the bindless descriptor set (" + textureTableCapacity + " texture slots).");
            return false;
        }
        white.bindlessSlot = WHITE_TEXTURE_SLOT;
        white.resident = true;
        System.out.println("[VulkanGpuCache] Bindless material table ready (" + textureTableCapacity + " texture slots).");
        return true;
    }

    /**
     * Rewrites the current slot's material sampler when the project's filtering changes. Called after the slot's fence
     * wait and before recording, when nothing pending uses that set; that's what makes writing a binding that isn't
     * update-after-bind legal.
     */
    private void applyTextureFiltering(VkDevice vkDevice, com.retro.engine.graphics.TextureFiltering filtering) {
        long bindlessSet = bindlessSets[frameSlot];
        if (filtering == boundFiltering[frameSlot] || bindlessSet == 0L) return;
        boundFiltering[frameSlot] = filtering;
        try (MemoryStack stack = stackPush()) {
            long sampler = filtering == com.retro.engine.graphics.TextureFiltering.BILINEAR ? materialLinearSampler : materialSampler;
            VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack).sampler(sampler);
            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(bindlessSet).dstBinding(BINDING_MATERIAL_SAMPLER)
                    .descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER).pImageInfo(info);
            vkUpdateDescriptorSets(vkDevice, write, null);
        }
    }

    /**
     * Scene textures stay blocky up close by default (Nearest magnification), but shrinking always blends within and
     * between mips. Nearest minification and snapped mips made far floors crawl, as on Metal (MetalTexture).
     */
    private boolean createSetSamplers(VulkanDevice device) {
        materialSampler = createRepeatSampler(device, VK_FILTER_NEAREST, VK_FILTER_LINEAR, VK_SAMPLER_MIPMAP_MODE_LINEAR);
        materialLinearSampler = createRepeatSampler(device, VK_FILTER_LINEAR, VK_FILTER_LINEAR, VK_SAMPLER_MIPMAP_MODE_LINEAR);
        screenSampler = createRepeatSampler(device, VK_FILTER_LINEAR, VK_FILTER_LINEAR, VK_SAMPLER_MIPMAP_MODE_LINEAR);
        return materialSampler != 0L && materialLinearSampler != 0L && screenSampler != 0L;
    }

    private long createRepeatSampler(VulkanDevice device, int magFilter, int minFilter, int mipmapMode) {
        try (MemoryStack stack = stackPush()) {
            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(magFilter)
                    .minFilter(minFilter)
                    .mipmapMode(mipmapMode)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_REPEAT)
                    .anisotropyEnable(false)
                    .maxAnisotropy(1.0f)
                    .compareEnable(false)
                    .compareOp(VK_COMPARE_OP_ALWAYS)
                    .minLod(0.0f)
                    .maxLod(VK_LOD_CLAMP_NONE)
                    .borderColor(VK_BORDER_COLOR_INT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);

            LongBuffer pSampler = stack.mallocLong(1);
            return vkCreateSampler(device.getLogicalDevice(), samplerInfo, null, pSampler) == VK_SUCCESS ? pSampler.get(0) : 0L;
        }
    }

    /**
     * Allocates one set 0 per frame slot from a dedicated pool and writes each one's static bindings (its own light UBO
     * and palette buffer) plus the white texture in table slot 0.
     */
    private boolean createBindlessSets(VulkanDevice device, long setLayout, VulkanTexture white, VulkanBuffer[] lightUbos, VulkanBuffer[] palettes) {
        VkDevice vkDevice = device.getLogicalDevice();
        try (MemoryStack stack = stackPush()) {
            VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(5, stack);
            poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(FRAMES);
            poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_SAMPLER).descriptorCount(2 * FRAMES);
            poolSizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(FRAMES);
            poolSizes.get(3).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(FRAMES);
            poolSizes.get(4).type(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).descriptorCount(bindlessCapacity * FRAMES);

            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(FRAMES)
                    .pPoolSizes(poolSizes);

            LongBuffer pPool = stack.mallocLong(1);
            if (vkCreateDescriptorPool(vkDevice, poolInfo, null, pPool) != VK_SUCCESS) return false;
            bindlessPool = pPool.get(0);

            LongBuffer layouts = stack.mallocLong(FRAMES);
            for (int i = 0; i < FRAMES; i++) layouts.put(i, setLayout);
            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(bindlessPool)
                    .pSetLayouts(layouts);

            LongBuffer pSets = stack.mallocLong(FRAMES);
            if (vkAllocateDescriptorSets(vkDevice, allocInfo, pSets) != VK_SUCCESS) return false;

            VkDescriptorImageInfo.Buffer samplerInfo = VkDescriptorImageInfo.calloc(1, stack).sampler(materialSampler);
            VkDescriptorImageInfo.Buffer screenSamplerInfo = VkDescriptorImageInfo.calloc(1, stack).sampler(screenSampler);
            VkDescriptorImageInfo.Buffer shadowInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).imageView(shadowMapImageView).sampler(shadowMapSampler);
            VkDescriptorImageInfo.Buffer whiteInfo = VkDescriptorImageInfo.calloc(1, stack)
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL).imageView(white.imageViewHandle);

            for (int f = 0; f < FRAMES; f++) {
                long set = pSets.get(f);
                bindlessSets[f] = set;
                boundFiltering[f] = com.retro.engine.graphics.TextureFiltering.NEAREST;
                VkDescriptorBufferInfo.Buffer lightInfo = VkDescriptorBufferInfo.calloc(1, stack).buffer(lightUbos[f].bufferHandle).offset(0).range(LIGHT_UBO_SIZE);
                VkDescriptorBufferInfo.Buffer paletteInfo = VkDescriptorBufferInfo.calloc(1, stack).buffer(palettes[f].bufferHandle).offset(0).range(VK_WHOLE_SIZE);

                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(6, stack);
                writes.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_LIGHT_UBO).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(lightInfo);
                writes.get(1).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_MATERIAL_SAMPLER).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER).pImageInfo(samplerInfo);
                writes.get(2).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_SHADOW_MAP).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(shadowInfo);
                writes.get(3).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_BONE_PALETTES).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(paletteInfo);
                writes.get(4).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_TEXTURE_TABLE).dstArrayElement(WHITE_TEXTURE_SLOT).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE).pImageInfo(whiteInfo);
                writes.get(5).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(set).dstBinding(BINDING_SCREEN_SAMPLER).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_SAMPLER).pImageInfo(screenSamplerInfo);
                vkUpdateDescriptorSets(vkDevice, writes, null);
            }
            return true;
        }
    }

    /** Device-local D32 depth image + view + comparison sampler for the directional shadow map. */
    private boolean createShadowMap(VulkanDevice device) {
        if (device == null || device.getLogicalDevice() == null) return false;
        VkDevice vkDevice = device.getLogicalDevice();

        try (MemoryStack stack = stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(SHADOW_MAP_FORMAT)
                    .extent(e -> e.width(SHADOW_MAP_SIZE).height(SHADOW_MAP_SIZE).depth(1))
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);

            LongBuffer pImage = stack.mallocLong(1);
            if (vkCreateImage(vkDevice, imageInfo, null, pImage) != VK_SUCCESS) return false;
            shadowMapImage = pImage.get(0);

            shadowMapMemory = device.getAllocator().bindImage(shadowMapImage, true);
            if (shadowMapMemory == 0L) {
                destroyShadowMap(device);
                return false;
            }

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(shadowMapImage)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(SHADOW_MAP_FORMAT);
            viewInfo.subresourceRange().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);

            LongBuffer pView = stack.mallocLong(1);
            if (vkCreateImageView(vkDevice, viewInfo, null, pView) != VK_SUCCESS) {
                destroyShadowMap(device);
                return false;
            }
            shadowMapImageView = pView.get(0);

            // Hardware 2x2 comparison filtering under each PCF tap when the format supports linear filtering
            VkFormatProperties formatProps = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(device.getPhysicalDevice(), SHADOW_MAP_FORMAT, formatProps);
            int filter = (formatProps.optimalTilingFeatures() & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0 ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;

            // Outside the map the opaque white border reads as depth 1.0, so everything there stays lit
            VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(filter)
                    .minFilter(filter)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE)
                    .compareEnable(true)
                    .compareOp(VK_COMPARE_OP_LESS_OR_EQUAL)
                    .minLod(0.0f)
                    .maxLod(0.0f)
                    .maxAnisotropy(1.0f);

            LongBuffer pSampler = stack.mallocLong(1);
            if (vkCreateSampler(vkDevice, samplerInfo, null, pSampler) != VK_SUCCESS) {
                destroyShadowMap(device);
                return false;
            }
            shadowMapSampler = pSampler.get(0);
            return true;
        }
    }

    private void destroyShadowMap(VulkanDevice device) {
        VkDevice vkDevice = device.getLogicalDevice();
        if (shadowMapSampler != 0L) { vkDestroySampler(vkDevice, shadowMapSampler, null); shadowMapSampler = 0L; }
        if (shadowMapImageView != 0L) { vkDestroyImageView(vkDevice, shadowMapImageView, null); shadowMapImageView = 0L; }
        if (shadowMapImage != 0L) { vkDestroyImage(vkDevice, shadowMapImage, null); shadowMapImage = 0L; }
        if (shadowMapMemory != 0L) { device.getAllocator().free(shadowMapMemory); shadowMapMemory = 0L; }
    }

    public long getShadowMapImage() { return shadowMapImage; }
    public long getShadowMapImageView() { return shadowMapImageView; }
    public boolean hasShadowMap() { return shadowMapImageView != 0L && shadowMapSampler != 0L; }

    /**
     * Host-visible storage buffer of {@code slots} identity-seeded palettes. When {@code mappedOut} is non-null the
     * memory stays persistently mapped and its address is returned there; otherwise it is unmapped after seeding.
     */
    private VulkanBuffer createIdentityPaletteBuffer(VulkanDevice device, int slots, long[] mappedOut) {
        if (device == null || device.getLogicalDevice() == null) return null;

        long bufferSize = BONE_PALETTE_STRIDE * slots;
        long[] handles = allocateHostVisibleBuffer(device, bufferSize, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        if (handles == null) return null;
        long mapped = device.getAllocator().mappedAddress(handles[1]);

        // Seed every slot with identity matrices so an unwritten slot never skins with garbage
        FloatBuffer fb = MemoryUtil.memFloatBuffer(mapped, (int) (bufferSize / Float.BYTES));
        for (int m = 0; m < MAX_PALETTE_BONES * slots; m++) {
            for (int i = 0; i < 16; i++) fb.put((i % 5 == 0) ? 1.0f : 0.0f);
        }

        // Persistently mapped palettes are rewritten every frame after the slot's fence wait
        if (mappedOut != null) mappedOut[0] = mapped;
        return new VulkanBuffer(handles[0], handles[1], 0);
    }

    /**
     * Copies a palette's first {@code bones} column-major 4x4 matrices (see SkinningLimits.bonesToUpload) into a palette
     * slot (1 to the slot's capacity) of the current frame's palette buffer.
     */
    public void writeBonePalette(int skinnedIndex, float[][] palette, int bones) {
        long mapped = bonePaletteMapped[frameSlot];
        if (mapped == 0L || palette == null || skinnedIndex <= 0 || skinnedIndex > paletteCapacity[frameSlot]) return;
        FloatBuffer fb = MemoryUtil.memFloatBuffer(mapped + skinnedIndex * BONE_PALETTE_STRIDE, MAX_PALETTE_BONES * 16);
        int count = com.retro.engine.graphics.SkinningLimits.bonesToUpload(palette, bones);
        for (int b = 0; b < count; b++) {
            fb.put(palette[b], 0, 16);
        }
    }

    /**
     * Resolves {@code queue}'s commands, in key order, into {@code draws}: raw vertex/index buffers, bindless material
     * slots and bone palette slots (writing the palettes). Commands whose mesh is 0L, stale or empty are dropped.
     * Nothing here touches descriptors: draws hand these slots to the shaders as push constants.
     * Must run after {@link #beginFrame} so freshly flushed textures are already resident.
     */
    void prepareScene(VulkanDevice device, RenderQueue queue, VulkanDrawBuffers draws) {
        int n = (queue != null) ? queue.size() : 0;
        draws.reset(n);
        if (n == 0) return;

        RenderCommand[] commands = queue.commands();
        // Grow before writing anything. This overcounts (a decal and its character count twice), which is fine
        int palettes = 0;
        for (int i = 0; i < n; i++) if (commands[queue.sortedIndex(i)].bonePalette != null) palettes++;
        if (palettes > paletteCapacity[frameSlot]) ensurePaletteCapacity(device, palettes);
        VulkanBuffer bonePaletteBuf = getOrCreateBonePaletteBuffer(device);
        int capacity = paletteCapacity[frameSlot];
        int skinnedIndex = 0;
        paletteSlots.clear();
        for (int i = 0; i < n; i++) {
            int index = queue.sortedIndex(i);
            RenderCommand cmd = commands[index];
            VulkanBuffer mesh = getMesh(cmd.meshHandle);
            if (mesh == null || mesh.bufferHandle == 0L || mesh.vertexCount <= 0) continue;

            int d = draws.count++;
            draws.commandIndex[d] = index;
            draws.vertexBuffer[d] = mesh.bufferHandle;
            draws.vertexCount[d] = mesh.vertexCount;
            boolean indexed = mesh.indexBufferHandle != 0L && mesh.indexCount > 0;
            draws.indexBuffer[d] = indexed ? mesh.indexBufferHandle : 0L;
            draws.indexCount[d] = indexed ? mesh.indexCount : 0;
            draws.indexType[d] = mesh.indexType;
            draws.skinnedLayout[d] = mesh.floatStride >= 30;

            int base = d * CHANNEL_COUNT;
            draws.textureSlots[base + CHANNEL_ALBEDO] = resolveTextureSlot(cmd.albedoTexture);
            draws.textureSlots[base + CHANNEL_NORMAL] = resolveTextureSlot(cmd.normalTexture);
            draws.textureSlots[base + CHANNEL_SPECULAR] = resolveTextureSlot(cmd.specularTexture);
            draws.textureSlots[base + CHANNEL_LIGHTMAP] = resolveTextureSlot(cmd.lightmapTexture);
            draws.textureSlots[base + CHANNEL_EMISSIVE] = resolveTextureSlot(cmd.emissiveTexture);

            // slot 0 stays identity for palette-less skinned meshes
            draws.paletteSlot[d] = 0;
            if (draws.skinnedLayout[d] && bonePaletteBuf != null && cmd.bonePalette != null) {
                // Decals on a character share its palette, so a bloodied rig still costs one slot
                int shared = paletteSlots.get(cmd.bonePalette);
                if (shared > 0) {
                    draws.paletteSlot[d] = shared;
                } else if (skinnedIndex < capacity) {
                    int paletteSlot = ++skinnedIndex;
                    writeBonePalette(paletteSlot, cmd.bonePalette, cmd.bonePaletteCount);
                    paletteSlots.put(cmd.bonePalette, paletteSlot);
                    draws.paletteSlot[d] = paletteSlot;
                } else {
                    com.retro.engine.graphics.SkinningLimits.warnOverCapacity();
                }
            }
        }
        paletteSlots.clear();
    }

    private final FloatBuffer[] lightUniformViews = new FloatBuffer[FRAMES]; // each light UBO's mapped memory

    /** The current frame slot's light UBO (created in {@link #initialize}). */
    public VulkanBuffer getOrCreateLightUniformBuffer(VulkanDevice device) {
        return lightUniformBuffers[frameSlot];
    }

    private VulkanBuffer createLightUniformBuffer(VulkanDevice device, int slot) {
        if (lightUniformBuffers[slot] != null) return lightUniformBuffers[slot];
        if (device == null || device.getLogicalDevice() == null) return null;

        long[] handles = allocateHostVisibleBuffer(device, LIGHT_UBO_SIZE, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        if (handles == null) return null;
        FloatBuffer view = MemoryUtil.memFloatBuffer(device.getAllocator().mappedAddress(handles[1]), LIGHT_UBO_FLOATS);
        view.put(0, new float[]{-0.5f, -1.0f, -0.5f, 0.0f, 1.0f, 0.95f, 0.85f, 1.2f});
        lightUniformViews[slot] = view;

        lightUniformBuffers[slot] = new VulkanBuffer(handles[0], handles[1], 0);
        return lightUniformBuffers[slot];
    }

    public void updateLightUniformBuffer(VulkanDevice device, SceneLights lights,
                                        float camX, float camY, float camZ, float groundY,
                                        float[] viewMatrix, float[] projMatrix, float[] lightSpaceMatrix,
                                        float[] previewViewProj, float previewX, float previewY, float previewZ) {
        VulkanBuffer buf = getOrCreateLightUniformBuffer(device);
        if (buf == null || device == null || device.getLogicalDevice() == null) return;

        VkDevice vkDevice = device.getLogicalDevice();
        RenderEnvironment env = lights.environment();
        applyTextureFiltering(vkDevice, env.textureFiltering);

        // Persistently mapped and coherent: this slot's buffer, written after its fence wait, read by the next submit
        FloatBuffer floatBuf = lightUniformViews[frameSlot];
        if (floatBuf != null) {
            // Only the first pointCount / spotCount array entries are written; the shader loops stop at those counts
            boolean hasDir = lights.hasDirectional();
            SceneLights.Light dir = lights.directional();
            floatBuf.put(0, dir.dirX); floatBuf.put(1, dir.dirY); floatBuf.put(2, dir.dirZ); floatBuf.put(3, 0.0f);
            if (hasDir) {
                putLightColor(floatBuf, 4, dir, env);
            } else {
                floatBuf.put(4, 0.0f); floatBuf.put(5, 0.0f); floatBuf.put(6, 0.0f); floatBuf.put(7, 0.0f);
            }

            int pointCount = lights.pointCount();
            for (int i = 0; i < pointCount; i++) {
                SceneLights.Light point = lights.point(i);
                int base = LIGHT_UBO_POINT_LIGHTS_FLOAT_INDEX + i * LIGHT_UBO_POINT_LIGHT_FLOATS;
                floatBuf.put(base, point.posX); floatBuf.put(base + 1, point.posY); floatBuf.put(base + 2, point.posZ); floatBuf.put(base + 3, 0.0f);
                putLightColor(floatBuf, base + 4, point, env);
                floatBuf.put(base + 8, 1.0f); floatBuf.put(base + 9, 0.09f); floatBuf.put(base + 10, 0.032f); floatBuf.put(base + 11, 0.0f);
            }

            int spotCount = lights.spotCount();
            for (int i = 0; i < spotCount; i++) {
                SceneLights.Light spot = lights.spot(i);
                int base = LIGHT_UBO_SPOT_LIGHTS_FLOAT_INDEX + i * LIGHT_UBO_SPOT_LIGHT_FLOATS;
                floatBuf.put(base, spot.posX); floatBuf.put(base + 1, spot.posY); floatBuf.put(base + 2, spot.posZ); floatBuf.put(base + 3, 0.93f);
                floatBuf.put(base + 4, spot.dirX); floatBuf.put(base + 5, spot.dirY); floatBuf.put(base + 6, spot.dirZ); floatBuf.put(base + 7, 0.82f);
                putLightColor(floatBuf, base + 8, spot, env);
                floatBuf.put(base + 12, 1.0f); floatBuf.put(base + 13, 0.09f); floatBuf.put(base + 14, 0.032f); floatBuf.put(base + 15, 0.0f);
            }

            int counts = LIGHT_UBO_NUM_LIGHTS_FLOAT_INDEX;
            floatBuf.put(counts, hasDir ? 1.0f : 0.0f);
            floatBuf.put(counts + 1, pointCount);
            floatBuf.put(counts + 2, spotCount);
            floatBuf.put(counts + 3, DirectionalShadowFrustum.SHADOW_BIAS);

            int viewPos = LIGHT_UBO_VIEW_POS_FLOAT_INDEX;
            floatBuf.put(viewPos, camX); floatBuf.put(viewPos + 1, camY); floatBuf.put(viewPos + 2, camZ); floatBuf.put(viewPos + 3, groundY);

            // Camera matrices live here rather than in push constants, which carry material slots
            putMatrixOrIdentity(floatBuf, LIGHT_UBO_VIEW_FLOAT_INDEX, viewMatrix);
            putMatrixOrIdentity(floatBuf, LIGHT_UBO_PROJ_FLOAT_INDEX, projMatrix);
            putMatrixOrIdentity(floatBuf, LIGHT_UBO_LIGHT_SPACE_FLOAT_INDEX, lightSpaceMatrix);
            putMatrixOrIdentity(floatBuf, LIGHT_UBO_PREVIEW_VIEW_PROJ_FLOAT_INDEX, previewViewProj);
            int pos = LIGHT_UBO_PREVIEW_VIEW_POS_FLOAT_INDEX;
            floatBuf.put(pos, previewX); floatBuf.put(pos + 1, previewY); floatBuf.put(pos + 2, previewZ); floatBuf.put(pos + 3, 0.0f);

            // Project render environment: premultiplied ambient with the color space in its last float (LightBuffer.ambientColor.w:
            // 0 = Gamma, 1 = Linear), fog color + opacity (0 = off), fog start / end / ramp exponent, and the shading model in
            // the fog params' last float (LightBuffer.shadingModel: 0 = Blinn-Phong, 1 = Gouraud). Colors are converted for the
            // color space here, so the shaders receive them ready to light with.
            int amb = LIGHT_UBO_AMBIENT_FLOAT_INDEX;
            float ambientScale = env.ambientIntensity;
            floatBuf.put(amb, env.toShading(env.ambientR) * ambientScale); floatBuf.put(amb + 1, env.toShading(env.ambientG) * ambientScale);
            floatBuf.put(amb + 2, env.toShading(env.ambientB) * ambientScale); floatBuf.put(amb + 3, env.colorSpaceShaderValue());
            int fog = LIGHT_UBO_FOG_COLOR_FLOAT_INDEX;
            floatBuf.put(fog, env.toShading(env.fogR)); floatBuf.put(fog + 1, env.toShading(env.fogG)); floatBuf.put(fog + 2, env.toShading(env.fogB));
            floatBuf.put(fog + 3, env.fogOpacity());
            int fogParams = LIGHT_UBO_FOG_PARAMS_FLOAT_INDEX;
            floatBuf.put(fogParams, env.safeFogStart()); floatBuf.put(fogParams + 1, env.safeFogEnd());
            floatBuf.put(fogParams + 2, env.fogCurveExponent()); floatBuf.put(fogParams + 3, env.shadingModelShaderValue());
        }
    }

    /** Light color converted for the project color space; intensity is a plain multiplier and is never converted. */
    private static void putLightColor(FloatBuffer dst, int index, SceneLights.Light light, RenderEnvironment env) {
        dst.put(index, env.toShading(light.r)); dst.put(index + 1, env.toShading(light.g));
        dst.put(index + 2, env.toShading(light.b)); dst.put(index + 3, light.intensity);
    }

    private static void putMatrixOrIdentity(FloatBuffer dst, int index, float[] matrix) {
        boolean valid = matrix != null && matrix.length == 16;
        for (int i = 0; i < 16; i++) dst.put(index + i, valid ? matrix[i] : ((i % 5 == 0) ? 1.0f : 0.0f));
    }

    public void cleanup(VulkanDevice device) {
        if (device == null || device.getLogicalDevice() == null) return;
        VkDevice vkDevice = device.getLogicalDevice();

        VulkanMemoryAllocator memory = device.getAllocator();

        // Waits for outstanding uploads before anything they write is destroyed
        uploadRing.cleanup(vkDevice);

        if (bindlessPool != 0L) {
            vkDestroyDescriptorPool(vkDevice, bindlessPool, null);
            bindlessPool = 0L;
            java.util.Arrays.fill(bindlessSets, 0L);
        }
        if (materialSampler != 0L) {
            vkDestroySampler(vkDevice, materialSampler, null);
            materialSampler = 0L;
        }
        if (materialLinearSampler != 0L) {
            vkDestroySampler(vkDevice, materialLinearSampler, null);
            materialLinearSampler = 0L;
        }
        if (screenSampler != 0L) {
            vkDestroySampler(vkDevice, screenSampler, null);
            screenSampler = 0L;
        }

        textureRegistry.cleanup(device);
        destroyShadowMap(device);
        uiRingBuffer.cleanup(device);
        pickOverlayRingBuffer.cleanup(device);
        gridRingBuffer.cleanup(device);
        particleRingBuffer.cleanup(device);

        meshHandles.clear(buf -> {
            if (buf.bufferHandle != 0L) vkDestroyBuffer(vkDevice, buf.bufferHandle, null);
            memory.free(buf.memoryHandle);
            if (buf.indexBufferHandle != 0L) vkDestroyBuffer(vkDevice, buf.indexBufferHandle, null);
            memory.free(buf.indexMemoryHandle);
        });
        textureHandles.clear(tex -> {
            if (tex.imageViewHandle != 0L) vkDestroyImageView(vkDevice, tex.imageViewHandle, null);
            if (tex.samplerHandle != 0L) vkDestroySampler(vkDevice, tex.samplerHandle, null);
            if (tex.imageHandle != 0L) vkDestroyImage(vkDevice, tex.imageHandle, null);
            memory.free(tex.memoryHandle);
        });

        // Device is idle at shutdown, so anything still awaiting deferred disposal can be destroyed now
        synchronized (deferredDisposalQueue) {
            DeferredVulkanResource res;
            while ((res = deferredDisposalQueue.poll()) != null) {
                destroyDeferred(device, res);
            }
        }
        synchronized (pendingTableWrites) {
            pendingTableWrites.clear();
        }
        tableLog.clear();

        for (int i = 0; i < FRAMES; i++) {
            VulkanBuffer light = lightUniformBuffers[i];
            if (light != null) {
                if (light.bufferHandle != 0L) vkDestroyBuffer(vkDevice, light.bufferHandle, null);
                memory.free(light.memoryHandle);
                lightUniformBuffers[i] = null;
                lightUniformViews[i] = null;
            }
            VulkanBuffer palette = bonePaletteBuffers[i];
            if (palette != null) {
                if (palette.bufferHandle != 0L) vkDestroyBuffer(vkDevice, palette.bufferHandle, null);
                memory.free(palette.memoryHandle);
                bonePaletteBuffers[i] = null;
                bonePaletteMapped[i] = 0L;
            }
        }

        if (dummyBonePaletteBuffer != null) {
            if (dummyBonePaletteBuffer.bufferHandle != 0L) vkDestroyBuffer(vkDevice, dummyBonePaletteBuffer.bufferHandle, null);
            memory.free(dummyBonePaletteBuffer.memoryHandle);
            dummyBonePaletteBuffer = null;
        }

        if (groundQuadBuffer != null) {
            if (groundQuadBuffer.bufferHandle != 0L) vkDestroyBuffer(vkDevice, groundQuadBuffer.bufferHandle, null);
            memory.free(groundQuadBuffer.memoryHandle);
            groundQuadBuffer = null;
        }
    }
}
