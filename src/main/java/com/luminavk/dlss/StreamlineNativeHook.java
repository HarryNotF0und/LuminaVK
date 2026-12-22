package com.luminavk.dlss;

import com.luminavk.LuminaVkClient;
import com.luminavk.nativehook.NativeVulkanHook;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;

/**
 * {@link NativeVulkanHook} implementation backed by {@link StreamlineBridge} (Java 25 FFM).
 */
public final class StreamlineNativeHook implements NativeVulkanHook {
	private StreamlineBridge.RequiredExtensions requiredExts =
		new StreamlineBridge.RequiredExtensions(Set.of(), Set.of());

	@Override
	public void onPreCreateInstance(String appName, int appVersion) {
		String sdkDir = System.getenv("STREAMLINE_SDK");
		if (sdkDir == null || sdkDir.isBlank()) {
			Path gameStreamlineDir = FabricLoader.getInstance().getGameDir().resolve("streamline");
			if (Files.isDirectory(gameStreamlineDir)) {
				sdkDir = gameStreamlineDir.toString();
			} else {
				Path localDir = Paths.get("streamline").toAbsolutePath();
				if (Files.isDirectory(localDir)) {
					sdkDir = localDir.toString();
				}
			}
		}
		StreamlineBridge.init(appName, appVersion, sdkDir);
		requiredExts = StreamlineBridge.getRequiredVulkanExtensions();
		if (!requiredExts.instanceExtensions().isEmpty() || !requiredExts.deviceExtensions().isEmpty()) {
			LuminaVkClient.LOGGER.info(
				"[LuminaVK][DLSS] Streamline requested extensions: instance={}, device={}",
				requiredExts.instanceExtensions(),
				requiredExts.deviceExtensions()
			);
		}
	}

	@Override
	public Set<String> getRequiredInstanceExtensions() {
		return requiredExts.instanceExtensions();
	}

	@Override
	public Set<String> getRequiredDeviceExtensions() {
		return requiredExts.deviceExtensions();
	}

	@Override
	public void onPostCreateInstance(VkInstance instance, Set<String> enabledExtensions) {
		LuminaVkClient.LOGGER.info(
			"[LuminaVK][DLSS] Instance ready (handle=0x{}, exts={})",
			Long.toHexString(instance.address()),
			enabledExtensions.size()
		);
	}

	@Override
	public void onVulkanDeviceCreated(
		VkInstance instance,
		VkPhysicalDevice physicalDevice,
		VkDevice device,
		int graphicsQueueFamilyIndex,
		int graphicsQueueIndex
	) {
		StreamlineBridge.setVulkanDevice(
			instance.address(),
			physicalDevice.address(),
			device.address(),
			graphicsQueueFamilyIndex,
			graphicsQueueIndex
		);
	}

	@Override
	public void onShutdown() {
		StreamlineBridge.shutdown();
	}
}
