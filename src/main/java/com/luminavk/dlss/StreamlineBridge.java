package com.luminavk.dlss;

import com.luminavk.LuminaVkClient;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Java 25 FFM ({@code java.lang.foreign}) bridge to {@code luminavk_streamline.dll}.
 *
 * <p>Matches {@code native/luminavk_streamline/include/luminavk_streamline.h} byte-for-byte
 * ({@code sizeof(SlEvalParams) == 272}).
 */
public final class StreamlineBridge {
	public static final int SL_STATUS_OK = 0;
	public static final int SL_STATUS_FALLBACK = 1;
	public static final int SL_STATUS_ERROR = -1;

	private static final String NATIVE_RESOURCE = "/natives/windows/x64/luminavk_streamline.dll";
	private static final int EVAL_PARAMS_SIZE = 272;

	private static Arena libraryArena;
	private static boolean loaded;
	private static boolean loadAttempted;
	private static boolean dlssHardwareActive;

	private static MethodHandle fnInit;
	private static MethodHandle fnGetRequiredExts;
	private static MethodHandle fnSetVulkanDevice;
	private static MethodHandle fnGetOptimalRenderSize;
	private static MethodHandle fnEvaluateDlss;
	private static MethodHandle fnIsDlssAvailable;
	private static MethodHandle fnGetBackendInfo;
	private static MethodHandle fnShutdown;

	private static MemorySegment reusableEvalParams;

	private StreamlineBridge() {
	}

	public static synchronized boolean ensureLoaded() {
		if (loadAttempted) {
			return loaded;
		}
		loadAttempted = true;
		try {
			Path dllPath = extractBundledDll();
			if (dllPath == null) {
				LuminaVkClient.LOGGER.warn("[LuminaVK][DLSS] Bundled DLL not found: {}", NATIVE_RESOURCE);
				return false;
			}
			libraryArena = Arena.ofShared();
			SymbolLookup lookup = SymbolLookup.libraryLookup(dllPath, libraryArena);
			Linker linker = Linker.nativeLinker();

			fnInit = linker.downcallHandle(
				lookup.findOrThrow("sl_init"),
				FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
			);
			fnGetRequiredExts = linker.downcallHandle(
				lookup.findOrThrow("sl_get_required_vulkan_extensions"),
				FunctionDescriptor.of(
					ValueLayout.JAVA_INT,
					ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
					ValueLayout.ADDRESS, ValueLayout.JAVA_INT
				)
			);
			fnSetVulkanDevice = linker.downcallHandle(
				lookup.findOrThrow("sl_set_vulkan_device"),
				FunctionDescriptor.of(
					ValueLayout.JAVA_INT,
					ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG, ValueLayout.JAVA_LONG,
					ValueLayout.JAVA_INT, ValueLayout.JAVA_INT
				)
			);
			fnGetOptimalRenderSize = linker.downcallHandle(
				lookup.findOrThrow("sl_get_optimal_render_size"),
				FunctionDescriptor.of(
					ValueLayout.JAVA_INT,
					ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
					ValueLayout.ADDRESS, ValueLayout.ADDRESS
				)
			);
			fnEvaluateDlss = linker.downcallHandle(
				lookup.findOrThrow("sl_evaluate_dlss"),
				FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
			);
			fnIsDlssAvailable = linker.downcallHandle(
				lookup.findOrThrow("sl_is_dlss_available"),
				FunctionDescriptor.of(ValueLayout.JAVA_INT)
			);
			fnGetBackendInfo = linker.downcallHandle(
				lookup.findOrThrow("sl_get_backend_info"),
				FunctionDescriptor.of(ValueLayout.ADDRESS)
			);
			fnShutdown = linker.downcallHandle(
				lookup.findOrThrow("sl_shutdown"),
				FunctionDescriptor.ofVoid()
			);

			reusableEvalParams = libraryArena.allocate(EVAL_PARAMS_SIZE, 8L);
			loaded = true;
			LuminaVkClient.LOGGER.info("[LuminaVK][DLSS] FFM bridge loaded {} successfully", dllPath.getFileName());
			return true;
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] Failed to load Streamline FFM bridge", t);
			return false;
		}
	}

	private static Path extractBundledDll() throws IOException {
		try (InputStream in = StreamlineBridge.class.getResourceAsStream(NATIVE_RESOURCE)) {
			if (in == null) {
				return null;
			}
			Path tempDir = Files.createTempDirectory("luminavk_native_");
			Path target = tempDir.resolve("luminavk_streamline.dll");
			Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
			target.toFile().deleteOnExit();
			tempDir.toFile().deleteOnExit();
			return target;
		}
	}

	public static int init(String appName, int appVersion, String sdkDir) {
		if (!ensureLoaded()) {
			return SL_STATUS_FALLBACK;
		}
		try (Arena callArena = Arena.ofConfined()) {
			MemorySegment nameSeg = callArena.allocateFrom(appName != null ? appName : "Minecraft");
			MemorySegment dirSeg = (sdkDir != null && !sdkDir.isEmpty())
				? callArena.allocateFrom(sdkDir)
				: MemorySegment.NULL;
			int status = (int) fnInit.invokeExact(nameSeg, appVersion, dirSeg);
			dlssHardwareActive = ((int) fnIsDlssAvailable.invokeExact()) != 0;
			LuminaVkClient.LOGGER.info(
				"[LuminaVK][DLSS] sl_init status={}, hardwareDLSS={}, backend=\"{}\"",
				status,
				dlssHardwareActive,
				getBackendInfo()
			);
			return status;
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_init failed", t);
			return SL_STATUS_ERROR;
		}
	}

	public static RequiredExtensions getRequiredVulkanExtensions() {
		if (!ensureLoaded()) {
			return new RequiredExtensions(Set.of(), Set.of());
		}
		try (Arena callArena = Arena.ofConfined()) {
			final int bufLen = 4096;
			MemorySegment instBuf = callArena.allocate(bufLen);
			MemorySegment devBuf = callArena.allocate(bufLen);
			int status = (int) fnGetRequiredExts.invokeExact(instBuf, bufLen, devBuf, bufLen);
			if (status < 0) {
				LuminaVkClient.LOGGER.warn("[LuminaVK][DLSS] sl_get_required_vulkan_extensions returned {}", status);
			}
			return new RequiredExtensions(
				parseCsv(instBuf.getString(0L)),
				parseCsv(devBuf.getString(0L))
			);
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_get_required_vulkan_extensions failed", t);
			return new RequiredExtensions(Set.of(), Set.of());
		}
	}

	public static int setVulkanDevice(
		long vkInstance,
		long vkPhysicalDevice,
		long vkDevice,
		int graphicsQueueFamily,
		int graphicsQueueIndex
	) {
		if (!ensureLoaded()) {
			return SL_STATUS_FALLBACK;
		}
		try {
			int status = (int) fnSetVulkanDevice.invokeExact(
				vkInstance, vkPhysicalDevice, vkDevice, graphicsQueueFamily, graphicsQueueIndex
			);
			dlssHardwareActive = ((int) fnIsDlssAvailable.invokeExact()) != 0;
			LuminaVkClient.LOGGER.info(
				"[LuminaVK][DLSS] sl_set_vulkan_device(device=0x{}, queue={}:{}) -> status={}, hardwareDLSS={}",
				Long.toHexString(vkDevice),
				graphicsQueueFamily,
				graphicsQueueIndex,
				status,
				dlssHardwareActive
			);
			return status;
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_set_vulkan_device failed", t);
			return SL_STATUS_ERROR;
		}
	}

	public static int[] getOptimalRenderSize(DlssMode mode, int displayWidth, int displayHeight) {
		if (mode == DlssMode.OFF || mode == DlssMode.DLAA || !ensureLoaded()) {
			return new int[]{displayWidth, displayHeight};
		}
		try (Arena callArena = Arena.ofConfined()) {
			MemorySegment outW = callArena.allocate(ValueLayout.JAVA_INT);
			MemorySegment outH = callArena.allocate(ValueLayout.JAVA_INT);
			int status = (int) fnGetOptimalRenderSize.invokeExact(
				mode.nativeCode(), displayWidth, displayHeight, outW, outH
			);
			if (status >= 0) {
				int rw = outW.get(ValueLayout.JAVA_INT, 0L);
				int rh = outH.get(ValueLayout.JAVA_INT, 0L);
				if (rw > 0 && rh > 0) {
					return new int[]{rw, rh};
				}
			}
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_get_optimal_render_size failed", t);
		}
		return new int[]{displayWidth, displayHeight};
	}

	public static int evaluateDlss(
		long vkCommandBuffer,
		long colorImage,
		long colorView,
		long depthImage,
		long depthView,
		long mvImage,
		long mvView,
		long outputImage,
		long outputView,
		int renderWidth,
		int renderHeight,
		int displayWidth,
		int displayHeight,
		DlssMode mode,
		boolean resetHistory,
		int frameIndex,
		float jitterPxX,
		float jitterPxY,
		float cameraNear,
		float cameraFar,
		float cameraFovY,
		float[] invViewProj,
		float[] prevViewProj
	) {
		if (!loaded || reusableEvalParams == null) {
			return SL_STATUS_FALLBACK;
		}
		try {
			MemorySegment s = reusableEvalParams;
			s.set(ValueLayout.JAVA_LONG, 0L, vkCommandBuffer);
			s.set(ValueLayout.JAVA_LONG, 8L, colorImage);
			s.set(ValueLayout.JAVA_LONG, 16L, colorView);
			s.set(ValueLayout.JAVA_LONG, 24L, depthImage);
			s.set(ValueLayout.JAVA_LONG, 32L, depthView);
			s.set(ValueLayout.JAVA_LONG, 40L, mvImage);
			s.set(ValueLayout.JAVA_LONG, 48L, mvView);
			s.set(ValueLayout.JAVA_LONG, 56L, outputImage);
			s.set(ValueLayout.JAVA_LONG, 64L, outputView);

			s.set(ValueLayout.JAVA_INT, 72L, renderWidth);
			s.set(ValueLayout.JAVA_INT, 76L, renderHeight);
			s.set(ValueLayout.JAVA_INT, 80L, displayWidth);
			s.set(ValueLayout.JAVA_INT, 84L, displayHeight);
			s.set(ValueLayout.JAVA_INT, 88L, mode.nativeCode());
			s.set(ValueLayout.JAVA_INT, 92L, DlssMode.isRayReconstructionEnabled() ? 1 : 0);
			s.set(ValueLayout.JAVA_INT, 96L, DlssMode.isFrameGenerationEnabled() ? 1 : 0);
			s.set(ValueLayout.JAVA_INT, 100L, resetHistory ? 1 : 0);
			s.set(ValueLayout.JAVA_INT, 104L, frameIndex);

			s.set(ValueLayout.JAVA_FLOAT, 108L, jitterPxX * DlssMode.getJitterSignX());
			s.set(ValueLayout.JAVA_FLOAT, 112L, jitterPxY * DlssMode.getJitterSignY());
			s.set(ValueLayout.JAVA_FLOAT, 116L, DlssMode.getMvScaleX());
			s.set(ValueLayout.JAVA_FLOAT, 120L, DlssMode.getMvScaleY());
			s.set(ValueLayout.JAVA_FLOAT, 124L, cameraNear);
			s.set(ValueLayout.JAVA_FLOAT, 128L, cameraFar);
			s.set(ValueLayout.JAVA_FLOAT, 132L, cameraFovY);
			s.set(ValueLayout.JAVA_FLOAT, 136L, displayHeight > 0 ? ((float) displayWidth / (float) displayHeight) : 1.0f);

			if (invViewProj != null && invViewProj.length == 16) {
				MemorySegment.copy(invViewProj, 0, s, ValueLayout.JAVA_FLOAT, 140L, 16);
			}
			if (prevViewProj != null && prevViewProj.length == 16) {
				MemorySegment.copy(prevViewProj, 0, s, ValueLayout.JAVA_FLOAT, 204L, 16);
			}
			s.set(ValueLayout.JAVA_INT, 268L, 0);

			return (int) fnEvaluateDlss.invokeExact(s);
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_evaluate_dlss failed", t);
			return SL_STATUS_ERROR;
		}
	}

	public static boolean isHardwareDlssActive() {
		return dlssHardwareActive;
	}

	public static String getBackendInfo() {
		if (!loaded || fnGetBackendInfo == null) {
			return "FFM bridge not loaded";
		}
		try {
			MemorySegment ptr = (MemorySegment) fnGetBackendInfo.invokeExact();
			if (ptr == null || ptr.address() == 0L) {
				return "unknown";
			}
			return ptr.reinterpret(512L).getString(0L);
		} catch (Throwable t) {
			return "error: " + t.getMessage();
		}
	}

	public static void shutdown() {
		if (!loaded || fnShutdown == null) {
			return;
		}
		try {
			fnShutdown.invokeExact();
			LuminaVkClient.LOGGER.info("[LuminaVK][DLSS] sl_shutdown() complete");
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][DLSS] sl_shutdown failed", t);
		} finally {
			dlssHardwareActive = false;
		}
	}

	public record RequiredExtensions(Set<String> instanceExtensions, Set<String> deviceExtensions) {
	}

	private static Set<String> parseCsv(String csv) {
		if (csv == null || csv.isBlank()) {
			return Set.of();
		}
		Set<String> result = new LinkedHashSet<>();
		for (String part : csv.split(",")) {
			String trimmed = part.trim();
			if (!trimmed.isEmpty()) {
				result.add(trimmed);
			}
		}
		return result;
	}
}
