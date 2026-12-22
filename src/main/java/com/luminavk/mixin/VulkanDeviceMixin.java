package com.luminavk.mixin;

import com.luminavk.vulkan.LuminaVkContext;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = VulkanDevice.class, remap = false)
public abstract class VulkanDeviceMixin {
	@Inject(method = "<init>", at = @At("TAIL"))
	private void luminavk$onDeviceCreated(
		VulkanInstance instance,
		VulkanPhysicalDevice physicalDevice,
		FeatureSet enabledFeatures,
		VkDevice vkDevice,
		long vma,
		CheckpointExtension checkpointExtension,
		CallbackInfo ci
	) {
		LuminaVkContext.onDeviceCreated((VulkanDevice) (Object) this, physicalDevice.graphicsQueueFamilyAndIndex());
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void luminavk$onDeviceClosed(CallbackInfo ci) {
		LuminaVkContext.onDeviceClosed();
	}
}
