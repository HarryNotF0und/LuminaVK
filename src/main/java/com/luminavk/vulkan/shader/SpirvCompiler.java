package com.luminavk.vulkan.shader;

import com.luminavk.LuminaVkClient;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Runtime Vulkan GLSL 460 -> SPIR-V 1.4 compiler backed by LWJGL's bundled {@code lwjgl-shaderc}.
 */
public final class SpirvCompiler {
	public static final List<String> STAGE2_COMPUTE_SHADERS = List.of(
		"/assets/luminavk/shaders/motion_vectors.comp",
		"/assets/luminavk/shaders/bloom_extract.comp",
		"/assets/luminavk/shaders/bloom_blur.comp",
		"/assets/luminavk/shaders/post_final.comp",
		"/assets/luminavk/shaders/ray_query.comp"
	);

	private SpirvCompiler() {
	}

	/**
	 * Compiles a GLSL shader resource to SPIR-V bytes. The returned {@link ByteBuffer} is copied
	 * onto the Java heap (direct buffer allocated by {@link ByteBuffer#allocateDirect(int)}) so it
	 * remains valid after shaderc resources are released.
	 */
	public static ByteBuffer compileResource(String resourcePath, int shaderKind) {
		String source = readResource(resourcePath);
		for (String name : new String[]{"skymodel", "sky", "water", "dimensions"}) {
			String directive = "#include \"" + name + ".glsl\"";
			if (source.contains(directive)) source = source.replace(directive,
				readResource("/assets/luminavk/shaders/" + name + ".glsl"));
		}
		return compileSource(source, resourcePath, shaderKind);
	}

	public static ByteBuffer compileSource(String source, String sourceName, int shaderKind) {
		long compiler = Shaderc.shaderc_compiler_initialize();
		if (compiler == 0L) {
			throw new IllegalStateException("shaderc_compiler_initialize() returned NULL");
		}
		long options = 0L;
		long result = 0L;
		try {
			options = Shaderc.shaderc_compile_options_initialize();
			Shaderc.shaderc_compile_options_set_target_env(
				options,
				Shaderc.shaderc_target_env_vulkan,
				Shaderc.shaderc_env_version_vulkan_1_2
			);
			Shaderc.shaderc_compile_options_set_target_spirv(
				options,
				Shaderc.shaderc_spirv_version_1_4
			);
			Shaderc.shaderc_compile_options_set_optimization_level(
				options,
				Shaderc.shaderc_optimization_level_performance
			);
			Shaderc.shaderc_compile_options_set_source_language(
				options,
				Shaderc.shaderc_source_language_glsl
			);

			result = Shaderc.shaderc_compile_into_spv(compiler, source, shaderKind, sourceName, "main", options);
			int status = Shaderc.shaderc_result_get_compilation_status(result);
			if (status != Shaderc.shaderc_compilation_status_success) {
				String errorMsg = Shaderc.shaderc_result_get_error_message(result);
				LuminaVkClient.LOGGER.error("[LuminaVK] Failed to compile shader {} (status={}):\n{}", sourceName, status, errorMsg);
				throw new IllegalStateException("Shader compilation failed for " + sourceName + ": " + errorMsg);
			}

			long numWarnings = Shaderc.shaderc_result_get_num_warnings(result);
			if (numWarnings > 0) {
				String warnMsg = Shaderc.shaderc_result_get_error_message(result);
				LuminaVkClient.LOGGER.warn("[LuminaVK] Shader {} compiled with {} warning(s):\n{}", sourceName, numWarnings, warnMsg);
			}

			ByteBuffer spvView = Shaderc.shaderc_result_get_bytes(result);
			if (spvView == null || spvView.remaining() == 0) {
				throw new IllegalStateException("Shader compilation produced empty SPIR-V for " + sourceName);
			}

			ByteBuffer copy = ByteBuffer.allocateDirect(spvView.remaining());
			copy.put(spvView);
			copy.flip();
			return copy;
		} finally {
			if (result != 0L) {
				Shaderc.shaderc_result_release(result);
			}
			if (options != 0L) {
				Shaderc.shaderc_compile_options_release(options);
			}
			Shaderc.shaderc_compiler_release(compiler);
		}
	}

	public static long compileComputeShaderModule(VkDevice device, String resourcePath) {
		ByteBuffer spirv = compileResource(resourcePath, Shaderc.shaderc_compute_shader);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkShaderModuleCreateInfo createInfo = VkShaderModuleCreateInfo.calloc(stack)
				.sType$Default()
				.pCode(spirv);
			LongBuffer pModule = stack.mallocLong(1);
			int err = VK12.vkCreateShaderModule(device, createInfo, null, pModule);
			if (err != VK10.VK_SUCCESS) {
				throw new IllegalStateException("vkCreateShaderModule failed for " + resourcePath + " (err=" + err + ")");
			}
			long handle = pModule.get(0);
			LuminaVkClient.LOGGER.info(
				"[LuminaVK] Compiled compute shader {} ({} bytes SPIR-V, module=0x{})",
				resourcePath,
				spirv.remaining(),
				Long.toHexString(handle)
			);
			return handle;
		}
	}

	public static boolean selfTestStage2Shaders() {
		boolean allOk = true;
		for (String path : STAGE2_COMPUTE_SHADERS) {
			try {
				ByteBuffer spv = compileResource(path, Shaderc.shaderc_compute_shader);
				LuminaVkClient.LOGGER.info("[LuminaVK] Shader self-test OK: {} -> {} bytes SPIR-V", path, spv.remaining());
			} catch (Throwable t) {
				allOk = false;
				LuminaVkClient.LOGGER.error("[LuminaVK] Shader self-test FAILED: {}", path, t);
			}
		}
		return allOk;
	}

	private static String readResource(String resourcePath) {
		try (InputStream in = SpirvCompiler.class.getResourceAsStream(resourcePath)) {
			if (in == null) {
				throw new IllegalStateException("Shader resource not found on classpath: " + resourcePath);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException("Failed to read shader resource: " + resourcePath, e);
		}
	}
}
