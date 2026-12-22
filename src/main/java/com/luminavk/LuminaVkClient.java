package com.luminavk;

import net.fabricmc.api.ClientModInitializer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkLayerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.IntBuffer;

public class LuminaVkClient implements ClientModInitializer {
	public static final String MOD_ID = "luminavk";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final String VALIDATION_LAYER_NAME = "VK_LAYER_KHRONOS_validation";

	@Override
	public void onInitializeClient() {
		LOGGER.info("[LuminaVK] Initializing Phase 0 for Minecraft 26.4.1");
		com.luminavk.config.LuminaConfig.loadAndApply();
		com.luminavk.rt.ChunkGeometryCollector.register();
		checkVulkan();
		checkShaderc();
		checkVma();
		com.luminavk.nativehook.LuminaNativeHooks.register(new com.luminavk.dlss.StreamlineNativeHook());
		com.luminavk.vulkan.shader.SpirvCompiler.selfTestStage2Shaders();
		com.luminavk.debug.LuminaAutoTest.registerIfEnabled();
	}

	private static void checkVulkan() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer apiVersionBuf = stack.mallocInt(1);
			int versionResult = VK11.vkEnumerateInstanceVersion(apiVersionBuf);
			if (versionResult == VK10.VK_SUCCESS) {
				int apiVersion = apiVersionBuf.get(0);
				LOGGER.info(
					"[LuminaVK] Vulkan instance API version: {}.{}.{}",
					VK10.VK_VERSION_MAJOR(apiVersion),
					VK10.VK_VERSION_MINOR(apiVersion),
					VK10.VK_VERSION_PATCH(apiVersion)
				);
			} else {
				LOGGER.warn("[LuminaVK] vkEnumerateInstanceVersion returned {}", versionResult);
			}

			IntBuffer layerCountBuf = stack.mallocInt(1);
			int countResult = VK10.vkEnumerateInstanceLayerProperties(layerCountBuf, null);
			if (countResult != VK10.VK_SUCCESS) {
				LOGGER.warn("[LuminaVK] vkEnumerateInstanceLayerProperties(count) returned {}", countResult);
				return;
			}

			int layerCount = layerCountBuf.get(0);
			VkLayerProperties.Buffer layers = VkLayerProperties.malloc(layerCount, stack);
			int enumResult = VK10.vkEnumerateInstanceLayerProperties(layerCountBuf, layers);
			if (enumResult != VK10.VK_SUCCESS) {
				LOGGER.warn("[LuminaVK] vkEnumerateInstanceLayerProperties(list) returned {}", enumResult);
				return;
			}

			boolean hasValidationLayer = false;
			for (int i = 0; i < layerCount; i++) {
				String name = layers.get(i).layerNameString();
				if (VALIDATION_LAYER_NAME.equals(name)) {
					hasValidationLayer = true;
				}
			}
			LOGGER.info(
				"[LuminaVK] Vulkan instance layers enumerated: {} (VK_LAYER_KHRONOS_validation present: {})",
				layerCount,
				hasValidationLayer
			);
			LOGGER.info(
				"[LuminaVK] Env VK_INSTANCE_LAYERS={}, VK_ADD_LAYER_PATH={}",
				System.getenv("VK_INSTANCE_LAYERS"),
				System.getenv("VK_ADD_LAYER_PATH")
			);
		} catch (Throwable t) {
			LOGGER.error("[LuminaVK] Vulkan self-check failed", t);
		}
	}

	private static void checkShaderc() {
		long compiler = 0L;
		try {
			compiler = Shaderc.shaderc_compiler_initialize();
			if (compiler == 0L) {
				LOGGER.error("[LuminaVK] shaderc_compiler_initialize() returned NULL");
			} else {
				LOGGER.info("[LuminaVK] Shaderc self-check OK (compiler handle=0x{})", Long.toHexString(compiler));
			}
		} catch (Throwable t) {
			LOGGER.error("[LuminaVK] Shaderc self-check failed", t);
		} finally {
			if (compiler != 0L) {
				Shaderc.shaderc_compiler_release(compiler);
			}
		}
	}

	private static void checkVma() {
		try {
			int size = VmaAllocatorCreateInfo.SIZEOF;
			LOGGER.info("[LuminaVK] VMA self-check OK (VmaAllocatorCreateInfo.SIZEOF={})", size);
		} catch (Throwable t) {
			LOGGER.error("[LuminaVK] VMA self-check failed", t);
		}
	}
}
