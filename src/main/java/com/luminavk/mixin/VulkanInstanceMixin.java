package com.luminavk.mixin;

import com.luminavk.LuminaVkClient;
import com.luminavk.nativehook.LuminaNativeHooks;
import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.backend.vulkan.VulkanInstance;
import org.lwjgl.vulkan.VkInstance;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

@Mixin(value = VulkanInstance.class, remap = false)
public abstract class VulkanInstanceMixin {
	@Shadow
	@Final
	private Set<String> enabledExtensions;

	@Shadow
	@Final
	private VkInstance vkInstance;

	@Shadow
	private Set<String> getSupportedInstanceExtensions() throws BackendCreationException {
		throw new AssertionError();
	}

	@Inject(method = "<init>", at = @At("HEAD"))
	private static void luminavk$onPreCreateInstance(
		String appName,
		int appVersion,
		int debugLogLevel,
		boolean useValidationLayers,
		CallbackInfo ci
	) {
		LuminaNativeHooks.onPreCreateInstance(appName, appVersion);
	}

	@Inject(
		method = "<init>",
		at = @At(
			value = "INVOKE",
			target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanDebug;create(ILjava/util/Set;Ljava/util/Set;)Lcom/mojang/renderpearl/backend/vulkan/VulkanDebug;",
			shift = At.Shift.AFTER
		)
	)
	private void luminavk$injectInstanceExtensions(
		String appName,
		int appVersion,
		int debugLogLevel,
		boolean useValidationLayers,
		CallbackInfo ci
	) throws BackendCreationException {
		Set<String> required = LuminaNativeHooks.getRequiredInstanceExtensions(appName, appVersion);
		if (required == null || required.isEmpty()) {
			return;
		}
		Set<String> supported = this.getSupportedInstanceExtensions();
		for (String ext : required) {
			if (supported.contains(ext)) {
				this.enabledExtensions.add(ext);
				LuminaVkClient.LOGGER.info("[LuminaVK] Enabled native-hook instance extension: {}", ext);
			} else {
				LuminaVkClient.LOGGER.warn("[LuminaVK] Requested native-hook instance extension not supported: {}", ext);
			}
		}
	}

	@Inject(method = "<init>", at = @At("TAIL"))
	private void luminavk$onPostCreateInstance(
		String appName,
		int appVersion,
		int debugLogLevel,
		boolean useValidationLayers,
		CallbackInfo ci
	) {
		LuminaNativeHooks.onPostCreateInstance(appName, appVersion, this.vkInstance, this.enabledExtensions);
	}
}
