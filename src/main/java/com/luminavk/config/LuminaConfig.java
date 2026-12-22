package com.luminavk.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.luminavk.LuminaVkClient;
import com.luminavk.dlss.DlssMode;
import com.luminavk.pipeline.CameraJitter;
import com.luminavk.pipeline.LuminaPostPipeline;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Persistent JSON configuration for LuminaVK stored at {@code config/luminavk.json}.
 */
public final class LuminaConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final String FILE_NAME = "luminavk.json";

	private static LuminaConfig instance = new LuminaConfig();

	public String dlssMode = "QUALITY";
	public boolean postProcessingEnabled = true;
	public boolean rayTracingEnabled = true;
	public boolean cameraJitterEnabled = true;
	public boolean rayReconstructionEnabled = true;
	public boolean frameGenerationEnabled = false;
	public float mvScaleX = 1.0f;
	public float mvScaleY = 1.0f;
	public float jitterSignX = 1.0f;
	public float jitterSignY = 1.0f;

	public static Path getConfigPath() {
		return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
	}

	public static LuminaConfig get() {
		return instance;
	}

	public static LuminaConfig loadAndApply() {
		load();
		instance.applyToRuntime(false);
		return instance;
	}

	public static synchronized void load() {
		Path path = getConfigPath();
		if (!Files.exists(path)) {
			instance = new LuminaConfig();
			instance.save();
			return;
		}
		try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
			LuminaConfig loaded = GSON.fromJson(reader, LuminaConfig.class);
			if (loaded != null) {
				loaded.sanitize();
				instance = loaded;
			} else {
				instance = new LuminaConfig();
			}
		} catch (Exception e) {
			LuminaVkClient.LOGGER.warn("[LuminaVK] Failed to load config from {}, using defaults", path, e);
			instance = new LuminaConfig();
		}
	}

	public synchronized void save() {
		sanitize();
		Path path = getConfigPath();
		try {
			Files.createDirectories(path.getParent());
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(this, writer);
			}
		} catch (IOException e) {
			LuminaVkClient.LOGGER.error("[LuminaVK] Failed to save config to {}", path, e);
		}
	}

	public synchronized void resetDefaults() {
		this.dlssMode = "QUALITY";
		this.postProcessingEnabled = true;
		this.rayTracingEnabled = true;
		this.cameraJitterEnabled = true;
		this.rayReconstructionEnabled = true;
		this.frameGenerationEnabled = false;
		this.mvScaleX = 1.0f;
		this.mvScaleY = 1.0f;
		this.jitterSignX = 1.0f;
		this.jitterSignY = 1.0f;
	}

	public DlssMode getDlssModeEnum() {
		return parseDlssMode(this.dlssMode);
	}

	public void setDlssModeEnum(DlssMode mode) {
		this.dlssMode = (mode != null ? mode : DlssMode.OFF).name();
	}

	public void applyToRuntime() {
		applyToRuntime(true);
	}

	public void applyToRuntime(boolean ignoreJvmOverride) {
		sanitize();
		String jvmDlss = System.getProperty("luminavk.dlss");
		boolean hasJvmOverride = jvmDlss != null && !jvmDlss.isBlank();
		if (ignoreJvmOverride || !hasJvmOverride) {
			DlssMode.setActiveMode(parseDlssMode(this.dlssMode));
		}
		LuminaPostPipeline.setEnabled(this.postProcessingEnabled);
		LuminaPostPipeline.setRayTracingPassEnabled(this.rayTracingEnabled);
		CameraJitter.setEnabled(this.cameraJitterEnabled);
		DlssMode.setRayReconstructionEnabled(this.rayReconstructionEnabled);
		DlssMode.setFrameGenerationEnabled(this.frameGenerationEnabled);
		DlssMode.setCalibration(this.mvScaleX, this.mvScaleY, this.jitterSignX, this.jitterSignY);
	}

	private void sanitize() {
		this.dlssMode = parseDlssMode(this.dlssMode).name();
		if (!Float.isFinite(this.mvScaleX) || this.mvScaleX == 0.0f) {
			this.mvScaleX = 1.0f;
		}
		if (!Float.isFinite(this.mvScaleY) || this.mvScaleY == 0.0f) {
			this.mvScaleY = 1.0f;
		}
		if (!Float.isFinite(this.jitterSignX) || this.jitterSignX == 0.0f) {
			this.jitterSignX = 1.0f;
		}
		if (!Float.isFinite(this.jitterSignY) || this.jitterSignY == 0.0f) {
			this.jitterSignY = 1.0f;
		}
	}

	private static DlssMode parseDlssMode(String raw) {
		if (raw == null || raw.isBlank()) {
			return DlssMode.QUALITY;
		}
		try {
			return DlssMode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return DlssMode.QUALITY;
		}
	}
}
