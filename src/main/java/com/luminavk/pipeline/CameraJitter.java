package com.luminavk.pipeline;

import org.joml.Matrix4f;

/**
 * Generates a 16-phase Halton(2, 3) sub-pixel camera jitter sequence for TAA / DLSS.
 */
public final class CameraJitter {
	public static final int PHASE_COUNT = 16;

	private static volatile boolean enabled = true;
	private static int phaseIndex = 0;

	private static float currJitterPxX;
	private static float currJitterPxY;
	private static float currJitterNdcX;
	private static float currJitterNdcY;

	private static float prevJitterPxX;
	private static float prevJitterPxY;
	private static float prevJitterNdcX;
	private static float prevJitterNdcY;

	private CameraJitter() {
	}

	public static boolean isEnabled() {
		return enabled;
	}

	public static void setEnabled(boolean value) {
		enabled = value;
		if (!value) {
			currJitterPxX = 0.0f;
			currJitterPxY = 0.0f;
			currJitterNdcX = 0.0f;
			currJitterNdcY = 0.0f;
		}
	}

	public static void advance(int width, int height) {
		prevJitterPxX = currJitterPxX;
		prevJitterPxY = currJitterPxY;
		prevJitterNdcX = currJitterNdcX;
		prevJitterNdcY = currJitterNdcY;

		if (!enabled || width <= 0 || height <= 0) {
			currJitterPxX = 0.0f;
			currJitterPxY = 0.0f;
			currJitterNdcX = 0.0f;
			currJitterNdcY = 0.0f;
			return;
		}

		// Halton indices start at 1 (0 produces 0.0, which biases the first phase).
		int haltonIndex = (phaseIndex % PHASE_COUNT) + 1;
		phaseIndex = (phaseIndex + 1) % PHASE_COUNT;

		currJitterPxX = halton(haltonIndex, 2) - 0.5f;
		currJitterPxY = halton(haltonIndex, 3) - 0.5f;
		currJitterNdcX = (currJitterPxX * 2.0f) / width;
		currJitterNdcY = (currJitterPxY * 2.0f) / height;
	}

	/**
	 * Applies the current frame's sub-pixel jitter to a copy of {@code unjitteredProj} and returns it.
	 */
	public static Matrix4f applyToProjection(Matrix4f unjitteredProj, int width, int height) {
		advance(width, height);
		Matrix4f jittered = new Matrix4f(unjitteredProj);
		if (enabled && width > 0 && height > 0) {
			// Right-handed perspective projection: x_clip / w_clip includes m20 when z_view = -w.
			jittered.m20(jittered.m20() - currJitterNdcX);
			jittered.m21(jittered.m21() - currJitterNdcY);
		}
		return jittered;
	}

	public static float halton(int index, int base) {
		float f = 1.0f;
		float result = 0.0f;
		int i = index;
		while (i > 0) {
			f /= (float) base;
			result += f * (float) (i % base);
			i /= base;
		}
		return result;
	}

	public static float getCurrJitterPxX() {
		return currJitterPxX;
	}

	public static float getCurrJitterPxY() {
		return currJitterPxY;
	}

	public static float getCurrJitterNdcX() {
		return currJitterNdcX;
	}

	public static float getCurrJitterNdcY() {
		return currJitterNdcY;
	}

	public static float getPrevJitterPxX() {
		return prevJitterPxX;
	}

	public static float getPrevJitterPxY() {
		return prevJitterPxY;
	}

	public static float getPrevJitterNdcX() {
		return prevJitterNdcX;
	}

	public static float getPrevJitterNdcY() {
		return prevJitterNdcY;
	}
}
