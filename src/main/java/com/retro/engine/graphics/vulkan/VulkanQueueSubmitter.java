package com.retro.engine.graphics.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

/**
 * SRP Domain Manager: Encapsulates Command Pool creation, the per-frame primary Command Buffers and frame
 * synchronization primitives (VkSemaphore, VkFence). The CPU records up to {@link #FRAMES_IN_FLIGHT} frames ahead of
 * the GPU, as on Metal. Frame slot {@code k} owns command buffer, acquire semaphore and fence {@code k}, and isn't
 * reused until that fence signals.
 */
public class VulkanQueueSubmitter {

    /** Frames the CPU may record ahead of the GPU; matches MetalBackend.MAX_FRAMES_IN_FLIGHT. */
    public static final int FRAMES_IN_FLIGHT = 3;

    private long commandPool = 0L;
    private final VkCommandBuffer[] commandBuffers = new VkCommandBuffer[FRAMES_IN_FLIGHT];
    private final long[] imageAvailableSemaphores = new long[FRAMES_IN_FLIGHT];
    private final long[] inFlightFences = new long[FRAMES_IN_FLIGHT];
    // One per swapchain image: a present may still be holding the semaphore of an earlier frame, and the image index
    // is what proves that present has finished
    private long[] renderFinishedSemaphores = new long[0];
    private int frameSlot = 0;

    /** Slot of the frame being recorded, 0 to FRAMES_IN_FLIGHT - 1. */
    public int getFrameSlot() { return frameSlot; }
    /** Moves to the next frame slot; call before waiting on its fence. */
    public int advanceFrameSlot() { frameSlot = (frameSlot + 1) % FRAMES_IN_FLIGHT; return frameSlot; }

    public VkCommandBuffer getCommandBuffer() { return commandBuffers[frameSlot]; }
    public long getImageAvailableSemaphore() { return imageAvailableSemaphores[frameSlot]; }
    public long getInFlightFence() { return inFlightFences[frameSlot]; }
    public long getInFlightFence(int slot) { return inFlightFences[slot]; }
    public long getRenderFinishedSemaphore(int imageIndex) { return renderFinishedSemaphores[imageIndex]; }

    /** Grows the render-finished set to cover {@code imageCount} swapchain images. Spares are kept for a later resize. */
    public boolean ensureRenderFinishedSemaphores(VulkanDevice deviceManager, int imageCount) {
        if (renderFinishedSemaphores.length < imageCount) {
            renderFinishedSemaphores = java.util.Arrays.copyOf(renderFinishedSemaphores, imageCount);
        }
        try (MemoryStack stack = stackPush()) {
            VkSemaphoreCreateInfo semaphoreInfo = VkSemaphoreCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            LongBuffer handle = stack.mallocLong(1);
            for (int i = 0; i < imageCount; i++) {
                if (renderFinishedSemaphores[i] != 0L) continue;
                if (vkCreateSemaphore(deviceManager.getDevice(), semaphoreInfo, null, handle) != VK_SUCCESS) return false;
                renderFinishedSemaphores[i] = handle.get(0);
            }
        }
        return true;
    }

    /**
     * Waits for every frame slot's fence: afterwards no submitted frame can still use a pipeline, buffer or set.
     * Returns false if the device was lost or hung.
     */
    public boolean waitAllFrames(VulkanDevice device, String what) {
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            if (inFlightFences[i] != 0L && !device.waitForFence(inFlightFences[i], what)) return false;
        }
        return true;
    }

    /**
     * Waits for every frame slot's fence except the current one. Use this inside beginFrame: the current slot's fence
     * has already been waited on and reset, and won't signal until this frame is submitted, so waiting on it hangs.
     */
    public boolean waitOtherFrames(VulkanDevice device, String what) {
        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            if (i == frameSlot || inFlightFences[i] == 0L) continue;
            if (!device.waitForFence(inFlightFences[i], what)) return false;
        }
        return true;
    }

    public boolean initialize(VulkanDevice device) {
        if (device == null || device.getLogicalDevice() == null) return false;

        VkDevice vkDevice = device.getLogicalDevice();
        int queueFamily = device.getGraphicsQueueFamilyIndex();

        try (MemoryStack stack = stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(queueFamily);

            LongBuffer pCmdPool = stack.mallocLong(1);
            if (vkCreateCommandPool(vkDevice, poolInfo, null, pCmdPool) != VK_SUCCESS) return false;
            commandPool = pCmdPool.get(0);

            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAMES_IN_FLIGHT);

            PointerBuffer pCmdBuffers = stack.mallocPointer(FRAMES_IN_FLIGHT);
            if (vkAllocateCommandBuffers(vkDevice, allocInfo, pCmdBuffers) != VK_SUCCESS) return false;

            VkSemaphoreCreateInfo semaphoreInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            // Signaled, so each slot's first wait returns at once
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO)
                    .flags(VK_FENCE_CREATE_SIGNALED_BIT);
            LongBuffer handle = stack.mallocLong(1);

            for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
                commandBuffers[i] = new VkCommandBuffer(pCmdBuffers.get(i), vkDevice);
                if (vkCreateSemaphore(vkDevice, semaphoreInfo, null, handle) != VK_SUCCESS) return false;
                imageAvailableSemaphores[i] = handle.get(0);
                if (vkCreateFence(vkDevice, fenceInfo, null, handle) != VK_SUCCESS) return false;
                inFlightFences[i] = handle.get(0);
            }
            return true;
        }
    }

    public void cleanup(VulkanDevice device) {
        if (device == null || device.getLogicalDevice() == null) return;
        VkDevice vkDevice = device.getLogicalDevice();

        vkDeviceWaitIdle(vkDevice);

        for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
            if (inFlightFences[i] != 0L) vkDestroyFence(vkDevice, inFlightFences[i], null);
            if (imageAvailableSemaphores[i] != 0L) vkDestroySemaphore(vkDevice, imageAvailableSemaphores[i], null);
            inFlightFences[i] = 0L;
            imageAvailableSemaphores[i] = 0L;
        }
        for (long semaphore : renderFinishedSemaphores) {
            if (semaphore != 0L) vkDestroySemaphore(vkDevice, semaphore, null);
        }
        renderFinishedSemaphores = new long[0];
        if (commandPool != 0L) {
            // Destroying the pool frees its command buffers
            vkDestroyCommandPool(vkDevice, commandPool, null);
            commandPool = 0L;
            java.util.Arrays.fill(commandBuffers, null);
        }
    }
}
