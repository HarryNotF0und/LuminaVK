package com.luminavk.vulkan;

import com.luminavk.LuminaVkClient;
import com.luminavk.nativehook.LuminaNativeHooks;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import it.unimi.dsi.fastutil.ints.IntIntPair;
import org.lwjgl.vulkan.VKCapabilitiesDevice;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;

/**
 * Holds references to the active RenderPearl Vulkan backend objects and verifies
 * that hardware ray tracing extensions and function pointers are enabled.
 */
public final class LuminaVkContext {
	private static volatile VulkanDevice vulkanDevice;
	private static volatile VkInstance vkInstance;
	private static volatile VkPhysicalDevice vkPhysicalDevice;
	private static volatile VkDevice vkDevice;
	private static volatile long vmaAllocator;
	private static volatile int graphicsQueueFamilyIndex = -1;
	private static volatile int graphicsQueueIndex = -1;
	private static volatile boolean rayTracingEnabled;

	private LuminaVkContext() {
	}

	public static void onDeviceCreated(VulkanDevice device, IntIntPair graphicsQueueFamilyAndIndex) {
		vulkanDevice = device;
		vkInstance = device.instance().vkInstance();
		vkDevice = device.vkDevice();
		vkPhysicalDevice = vkDevice.getPhysicalDevice();
		vmaAllocator = device.vma();
		graphicsQueueFamilyIndex = graphicsQueueFamilyAndIndex.firstInt();
		graphicsQueueIndex = graphicsQueueFamilyAndIndex.secondInt();

		VKCapabilitiesDevice caps = vkDevice.getCapabilities();
		boolean extAS = caps.VK_KHR_acceleration_structure;
		boolean extRQ = caps.VK_KHR_ray_query;
		boolean extDeferred = caps.VK_KHR_deferred_host_operations;
		boolean extBDA = caps.VK_KHR_buffer_device_address;
		boolean extSpirv14 = caps.VK_KHR_spirv_1_4;
		boolean extFloatCtrl = caps.VK_KHR_shader_float_controls;

		boolean fnCreateAS = caps.vkCreateAccelerationStructureKHR != 0L;
		boolean fnBuildSizes = caps.vkGetAccelerationStructureBuildSizesKHR != 0L;
		boolean fnCmdBuildAS = caps.vkCmdBuildAccelerationStructuresKHR != 0L;
		boolean fnGetBDA = caps.vkGetBufferDeviceAddressKHR != 0L || caps.vkGetBufferDeviceAddress != 0L;

		rayTracingEnabled = extAS && extRQ && extDeferred && extBDA && extSpirv14 && extFloatCtrl
			&& fnCreateAS && fnBuildSizes && fnCmdBuildAS && fnGetBDA;

		LuminaVkClient.LOGGER.info(
			"[LuminaVK] VulkanDevice captured (vma=0x{}, graphicsQueue={}:{})",
			Long.toHexString(vmaAllocator),
			graphicsQueueFamilyIndex,
			graphicsQueueIndex
		);
		LuminaVkClient.LOGGER.info(
			"[LuminaVK] RT extensions: AS={}, RayQuery={}, DeferredHostOps={}, BDA={}, SPIRV_1_4={}, FloatControls={}",
			extAS,
			extRQ,
			extDeferred,
			extBDA,
			extSpirv14,
			extFloatCtrl
		);
		LuminaVkClient.LOGGER.info(
			"[LuminaVK] RT function pointers: createAS={}, getBuildSizes={}, cmdBuildAS={}, getBDA={}",
			fnCreateAS,
			fnBuildSizes,
			fnCmdBuildAS,
			fnGetBDA
		);
		if (rayTracingEnabled) {
			LuminaVkClient.LOGGER.info("[LuminaVK] Ray Tracing READY (all 6 RT extensions and KHR entrypoints enabled)");
		} else {
			LuminaVkClient.LOGGER.warn("[LuminaVK] Ray Tracing NOT fully enabled on current Vulkan device");
		}

		LuminaNativeHooks.onVulkanDeviceCreated(
			vkInstance,
			vkPhysicalDevice,
			vkDevice,
			graphicsQueueFamilyIndex,
			graphicsQueueIndex
		);
	}

	public static void onDeviceClosed() {
		com.luminavk.pipeline.LuminaPostPipeline.destroy();
		LuminaNativeHooks.onShutdown();
		rayTracingEnabled = false;
		vmaAllocator = 0L;
		graphicsQueueFamilyIndex = -1;
		graphicsQueueIndex = -1;
		vkDevice = null;
		vkPhysicalDevice = null;
		vkInstance = null;
		vulkanDevice = null;
	}

	public static VulkanDevice getVulkanDevice() {
		return vulkanDevice;
	}

	public static VkInstance getVkInstance() {
		return vkInstance;
	}

	public static VkPhysicalDevice getVkPhysicalDevice() {
		return vkPhysicalDevice;
	}

	public static VkDevice getVkDevice() {
		return vkDevice;
	}

	public static long getVmaAllocator() {
		return vmaAllocator;
	}

	public static int getGraphicsQueueFamilyIndex() {
		return graphicsQueueFamilyIndex;
	}

	public static int getGraphicsQueueIndex() {
		return graphicsQueueIndex;
	}

	public static boolean isRayTracingEnabled() {
		return rayTracingEnabled;
	}
}
