package com.luminavk.nativehook;

import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.util.Collections;
import java.util.Set;

/**
 * Lifecycle hook reserved for Stage 4 NVIDIA Streamline SDK (DLSS) integration.
 *
 * <p>Implementations will typically wrap a JNI or Java FFM bridge to a lightweight native DLL
 * exporting {@code sl_init}, {@code sl_get_required_vulkan_extensions}, {@code sl_set_vulkan_device},
 * and {@code sl_evaluate_dlss}.
 */
public interface NativeVulkanHook {
	/**
	 * Called immediately before {@code vkCreateInstance} for the main renderer instance.
	 * Maps to Streamline initialization ({@code sl_init}) before Vulkan instance creation.
	 */
	void onPreCreateInstance(String appName, int appVersion);

	/**
	 * Extra Vulkan instance extensions required by the native hook (e.g., from Streamline).
	 */
	default Set<String> getRequiredInstanceExtensions() {
		return Collections.emptySet();
	}

	/**
	 * Extra Vulkan device extensions required by the native hook (e.g., from Streamline).
	 */
	default Set<String> getRequiredDeviceExtensions() {
		return Collections.emptySet();
	}

	/**
	 * Called immediately after {@code vkCreateInstance} succeeds for the main renderer instance.
	 */
	void onPostCreateInstance(VkInstance instance, Set<String> enabledExtensions);

	/**
	 * Called after {@code vkCreateDevice} and {@code VulkanDevice} initialization complete.
	 * Maps to Streamline device binding ({@code sl_set_vulkan_device}).
	 */
	void onVulkanDeviceCreated(
		VkInstance instance,
		VkPhysicalDevice physicalDevice,
		VkDevice device,
		int graphicsQueueFamilyIndex,
		int graphicsQueueIndex
	);

	/**
	 * Called when {@code VulkanDevice} is closing.
	 */
	void onShutdown();
}
