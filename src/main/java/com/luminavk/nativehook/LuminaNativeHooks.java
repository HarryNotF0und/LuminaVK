package com.luminavk.nativehook;

import com.luminavk.LuminaVkClient;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;

import java.util.Objects;
import java.util.Set;

/**
 * Global dispatcher for {@link NativeVulkanHook}.
 *
 * <p>Skips RenderPearl's temporary capability probe instance ({@code appName="RenderPearl", appVersion=0})
 * so native SDKs like Streamline are only initialized once for the real game instance.
 */
public final class LuminaNativeHooks {
	private static volatile NativeVulkanHook hook = new NoopNativeVulkanHook();

	private LuminaNativeHooks() {
	}

	public static void register(NativeVulkanHook customHook) {
		hook = Objects.requireNonNull(customHook, "customHook");
		LuminaVkClient.LOGGER.info("[LuminaVK] Registered NativeVulkanHook: {}", customHook.getClass().getName());
	}

	public static NativeVulkanHook active() {
		return hook;
	}

	public static boolean isProbeInstance(String appName, int appVersion) {
		return "RenderPearl".equals(appName) && appVersion == 0;
	}

	public static void onPreCreateInstance(String appName, int appVersion) {
		if (isProbeInstance(appName, appVersion)) {
			LuminaVkClient.LOGGER.debug("[LuminaVK] Skipping native hook for probe VulkanInstance ({})", appName);
			return;
		}
		hook.onPreCreateInstance(appName, appVersion);
	}

	public static Set<String> getRequiredInstanceExtensions(String appName, int appVersion) {
		if (isProbeInstance(appName, appVersion)) {
			return Set.of();
		}
		return hook.getRequiredInstanceExtensions();
	}

	public static Set<String> getRequiredDeviceExtensions() {
		return hook.getRequiredDeviceExtensions();
	}

	public static void onPostCreateInstance(String appName, int appVersion, VkInstance instance, Set<String> enabledExtensions) {
		if (isProbeInstance(appName, appVersion)) {
			return;
		}
		hook.onPostCreateInstance(instance, enabledExtensions);
	}

	public static void onVulkanDeviceCreated(
		VkInstance instance,
		VkPhysicalDevice physicalDevice,
		VkDevice device,
		int graphicsQueueFamilyIndex,
		int graphicsQueueIndex
	) {
		hook.onVulkanDeviceCreated(instance, physicalDevice, device, graphicsQueueFamilyIndex, graphicsQueueIndex);
	}

	public static void onShutdown() {
		hook.onShutdown();
	}

	private static final class NoopNativeVulkanHook implements NativeVulkanHook {
		@Override
		public void onPreCreateInstance(String appName, int appVersion) {
			LuminaVkClient.LOGGER.info(
				"[LuminaVK] NativeHook.onPreCreateInstance(app={}, version={}) [stub - reserved for Streamline sl_init]",
				appName,
				appVersion
			);
		}

		@Override
		public void onPostCreateInstance(VkInstance instance, Set<String> enabledExtensions) {
			LuminaVkClient.LOGGER.info(
				"[LuminaVK] NativeHook.onPostCreateInstance(handle=0x{}, enabledInstanceExtensions={})",
				Long.toHexString(instance.address()),
				enabledExtensions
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
			LuminaVkClient.LOGGER.info(
				"[LuminaVK] NativeHook.onVulkanDeviceCreated(device=0x{}, graphicsQueue={}:{}) [stub - reserved for Streamline sl_set_vulkan_device]",
				Long.toHexString(device.address()),
				graphicsQueueFamilyIndex,
				graphicsQueueIndex
			);
		}

		@Override
		public void onShutdown() {
			LuminaVkClient.LOGGER.info("[LuminaVK] NativeHook.onShutdown() [stub]");
		}
	}
}
