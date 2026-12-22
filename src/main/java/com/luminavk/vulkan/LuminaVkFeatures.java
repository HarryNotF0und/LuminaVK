package com.luminavk.vulkan;

import com.luminavk.nativehook.LuminaNativeHooks;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.KHRBufferDeviceAddress;
import org.lwjgl.vulkan.KHRDeferredHostOperations;
import org.lwjgl.vulkan.KHRRayQuery;
import org.lwjgl.vulkan.KHRShaderFloatControls;
import org.lwjgl.vulkan.KHRSpirv14;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;

import java.util.Optional;
import java.util.Set;

/**
 * Declares LuminaVK's optional hardware ray-query {@link FeatureSet} for RenderPearl's Vulkan backend.
 *
 * <p>Note on Vulkan 1.2 {@code pNext} rules ({@code VUID-VkDeviceCreateInfo-pNext-02830}):
 * RenderPearl's {@code REQUIRED_FEATURESET} already chains {@code VkPhysicalDeviceVulkan12Features}
 * ({@link VulkanFeatureSets#VK12_FEATURES_STRUCT}). Therefore {@code bufferDeviceAddress} MUST be
 * enabled via {@code VK12_FEATURES_STRUCT} instead of chaining a separate
 * {@code VkPhysicalDeviceBufferDeviceAddressFeatures} struct.
 */
public final class LuminaVkFeatures {
	public static final VulkanPNextStruct ACCEL_STRUCT_FEATURES_STRUCT =
		new VulkanPNextStruct(VkPhysicalDeviceAccelerationStructureFeaturesKHR.class);

	public static final VulkanPNextStruct RAY_QUERY_FEATURES_STRUCT =
		new VulkanPNextStruct(VkPhysicalDeviceRayQueryFeaturesKHR.class);

	public static final Set<String> RT_EXTENSIONS = Set.of(
		KHRAccelerationStructure.VK_KHR_ACCELERATION_STRUCTURE_EXTENSION_NAME,
		KHRRayQuery.VK_KHR_RAY_QUERY_EXTENSION_NAME,
		KHRDeferredHostOperations.VK_KHR_DEFERRED_HOST_OPERATIONS_EXTENSION_NAME,
		KHRBufferDeviceAddress.VK_KHR_BUFFER_DEVICE_ADDRESS_EXTENSION_NAME,
		KHRSpirv14.VK_KHR_SPIRV_1_4_EXTENSION_NAME,
		KHRShaderFloatControls.VK_KHR_SHADER_FLOAT_CONTROLS_EXTENSION_NAME
	);

	public static final FeatureSet LUMINA_RT_FEATURESET = new FeatureSet(
		"LuminaVK Ray Query",
		RT_EXTENSIONS,
		Set.of(
			new VulkanFeature(ACCEL_STRUCT_FEATURES_STRUCT, "accelerationStructure"),
			new VulkanFeature(RAY_QUERY_FEATURES_STRUCT, "rayQuery"),
			new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "bufferDeviceAddress"),
			new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderInt64")
		)
	);

	private LuminaVkFeatures() {
	}

	public static final Set<String> DLSS_OPTIONAL_EXTENSIONS = Set.of(
		"VK_KHR_push_descriptor",
		"VK_NVX_binary_import",
		"VK_NVX_image_view_handle"
	);

	public static java.util.List<FeatureSet> optionalNativeHookFeatureSets() {
		java.util.List<FeatureSet> sets = new java.util.ArrayList<>();
		sets.add(new FeatureSet("LuminaVK DLSS storage writes", Set.of(), Set.of(
			new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageWriteWithoutFormat")
		)));
		java.util.Set<String> seen = new java.util.LinkedHashSet<>();

		// RenderPearl calls optionalFeatureSets() BEFORE VulkanInstance.<init> triggers sl_init,
		// so pre-register DLSS's known optional Vulkan device extensions directly.
		for (String ext : DLSS_OPTIONAL_EXTENSIONS) {
			if (seen.add(ext)) {
				sets.add(new FeatureSet("LuminaVK DLSS [" + ext + "]", Set.of(ext), Set.of()));
			}
		}

		Set<String> required = LuminaNativeHooks.getRequiredDeviceExtensions();
		if (required != null) {
			for (String ext : required) {
				if (RT_EXTENSIONS.contains(ext) || "VK_EXT_buffer_device_address".equals(ext) || !seen.add(ext)) {
					continue;
				}
				sets.add(new FeatureSet("LuminaVK DLSS [" + ext + "]", Set.of(ext), Set.of()));
			}
		}
		return sets;
	}
}
