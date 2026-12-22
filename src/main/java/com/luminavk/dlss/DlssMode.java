package com.luminavk.dlss;

import java.util.Locale;

/**
 * DLSS quality presets and motion-vector / jitter calibration settings.
 *
 * <p>Can be overridden at launch with {@code -Dluminavk.dlss=OFF|DLAA|QUALITY|BALANCED|PERFORMANCE|ULTRA_PERFORMANCE}.
 */
public enum DlssMode {
	OFF(0, 1.0f),
	DLAA(1, 1.0f),
	QUALITY(2, 0.6666667f),
	BALANCED(3, 0.58f),
	PERFORMANCE(4, 0.50f),
	ULTRA_PERFORMANCE(5, 0.3333333f);

	private final int nativeCode;
	private final float fallbackScale;

	private static volatile DlssMode activeMode = parseInitialMode();
	private static volatile boolean rayReconstructionEnabled = true;
	private static volatile boolean frameGenerationEnabled = false;

	// Calibration signs aligned with Streamline (motion vectors = prevUv - currUv, jitter in internal pixels).
	private static volatile float mvScaleX = 1.0f;
	private static volatile float mvScaleY = 1.0f;
	private static volatile float jitterSignX = 1.0f;
	private static volatile float jitterSignY = 1.0f;

	DlssMode(int nativeCode, float fallbackScale) {
		this.nativeCode = nativeCode;
		this.fallbackScale = fallbackScale;
	}

	public int nativeCode() {
		return nativeCode;
	}

	public float fallbackScale() {
		return fallbackScale;
	}

	private static DlssMode parseInitialMode() {
		String prop = System.getProperty("luminavk.dlss");
		if (prop == null || prop.isBlank()) {
			return QUALITY;
		}
		try {
			return DlssMode.valueOf(prop.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ignored) {
			return QUALITY;
		}
	}

	public static DlssMode getActiveMode() {
		return activeMode;
	}

	public static void setActiveMode(DlssMode mode) {
		activeMode = mode != null ? mode : OFF;
	}

	public static boolean isRayReconstructionEnabled() {
		return rayReconstructionEnabled;
	}

	public static void setRayReconstructionEnabled(boolean enabled) {
		rayReconstructionEnabled = enabled;
	}

	public static boolean isFrameGenerationEnabled() {
		return frameGenerationEnabled;
	}

	public static void setFrameGenerationEnabled(boolean enabled) {
		frameGenerationEnabled = enabled;
	}

	public static float getMvScaleX() {
		return mvScaleX;
	}

	public static float getMvScaleY() {
		return mvScaleY;
	}

	public static float getJitterSignX() {
		return jitterSignX;
	}

	public static float getJitterSignY() {
		return jitterSignY;
	}

	public static void setCalibration(float mvX, float mvY, float jitX, float jitY) {
		mvScaleX = mvX;
		mvScaleY = mvY;
		jitterSignX = jitX;
		jitterSignY = jitY;
	}
}
