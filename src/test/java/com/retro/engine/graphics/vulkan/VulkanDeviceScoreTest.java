package com.retro.engine.graphics.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_CPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;

class VulkanDeviceScoreTest {

    @Test
    void capableIntegratedGpuBeatsDiscreteGpuThatLacksVulkan13() {
        // A Windows laptop with a 1.3-capable iGPU and a discrete GPU whose driver stops at Vulkan 1.2
        long igpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, "Intel(R) Iris(R) Xe Graphics", true, 2048);
        long oldDgpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "NVIDIA GeForce GTX 780", false, 3072);
        assertTrue(igpu > oldDgpu);
    }

    @Test
    void discreteBeatsIntegratedWhenBothQualify() {
        long dgpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "NVIDIA GeForce RTX 4060 Laptop GPU", true, 8192);
        long igpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, "AMD Radeon(TM) Graphics", true, 16384);
        assertTrue(dgpu > igpu, "a shared-memory iGPU can report a bigger heap; type must still win");
    }

    @Test
    void nativeDriverBeatsTheD3D12CompatibilityLayerForTheSameGpu() {
        long nativeDriver = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "NVIDIA GeForce RTX 4080", true, 16000);
        long dozen = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "Microsoft Direct3D12 (NVIDIA GeForce RTX 4080)", true, 16000);
        assertTrue(nativeDriver > dozen);
    }

    @Test
    void moreVideoMemoryBreaksATie() {
        long big = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "GPU A", true, 16000);
        long small = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "GPU B", true, 8000);
        assertTrue(big > small);
    }

    @Test
    void withNoQualifyingGpuTheRankingIsByTypeAsBefore() {
        long dgpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, "Old GPU", false, 1024);
        long igpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, "Old iGPU", false, 4096);
        long cpu = VulkanDevice.deviceScore(VK_PHYSICAL_DEVICE_TYPE_CPU, "llvmpipe", false, 0);
        assertTrue(dgpu > igpu && igpu > cpu);
    }
}
