package com.luminavk.pipeline;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;

/**
 * Tracks per-frame unjittered matrices, double-precision camera displacement, and sky parameters
 * for motion vector reprojection and Vulkan post-processing.
 */
public final class FrameMotionState {
	/** Size in bytes of GLSL std140 {@code FrameUBO}. */
	public static final int UBO_SIZE_BYTES = 240;
	private static volatile boolean hasLocalRain = false;
	private static volatile boolean hasLocalSnow = false;
	private static float phase = -1f;

	public static void setLocalWeather(boolean rain, boolean snow) {
		hasLocalRain = rain;
		hasLocalSnow = snow;
	}
	private static final Vector3f moonDirection = new Vector3f();
	private static HandLight heldLight = HandLight.OFF;

	private static final Matrix4f currProj = new Matrix4f();
	private static final Matrix4f currViewRot = new Matrix4f();
	private static final Matrix4f currViewProj = new Matrix4f();
	private static final Matrix4f invCurrViewProj = new Matrix4f();
	private static final Matrix4f prevViewProj = new Matrix4f();

	private static final Vector3f cameraDelta = new Vector3f();
	private static final Vector3f sunDirection = new Vector3f(0.0f, 1.0f, 0.2f).normalize();

	private static double prevCamX;
	private static double prevCamY;
	private static double prevCamZ;
	private static boolean hasPrevFrame;
	private static boolean resetThisFrame = true;
	private static boolean loggedProjOnce;

	private static int viewportWidth;
	private static int viewportHeight;
	private static float depthFar = 256.0f;
	private static float rainStrength;
	private static float timeSeconds;
	private static long frameIndex;

	private static final long START_NANOS = System.nanoTime();

	private FrameMotionState() {
	}

	/**
	 * Records the current frame's unjittered projection matrix and camera transforms,
	 * then returns the jittered projection matrix to upload to the GPU.
	 */
	public static Matrix4f recordAndJitterProjection(
		Matrix4f unjitteredProj,
		CameraRenderState cameraState,
		int width,
		int height
	) {
		currProj.set(unjitteredProj);
		if (!Float.isFinite(currProj.m00()) || !Float.isFinite(currProj.m11())) {
			// Very first frame before camera FOV initializes can carry Infinity; skip jitter/reprojection update.
			return unjitteredProj;
		}
		if (!loggedProjOnce) {
			loggedProjOnce = true;
			com.luminavk.LuminaVkClient.LOGGER.info(
				"[LuminaVK] Projection diag: m00={}, m11={}, m22={}, m32={}, m23={}, depthFar={}",
				currProj.m00(), currProj.m11(), currProj.m22(), currProj.m32(), currProj.m23(),
				cameraState != null ? cameraState.depthFar : -1.0f
			);
		}
		if (cameraState != null && cameraState.viewRotationMatrix != null) {
			currViewRot.set(cameraState.viewRotationMatrix);
		} else {
			currViewRot.identity();
		}

		// Camera-relative ViewProjection: translation is stored separately in double precision.
		currProj.mul(currViewRot, currViewProj);
		invCurrViewProj.set(currViewProj).invert();

		Vec3 camPos = (cameraState != null && cameraState.pos != null) ? cameraState.pos : Vec3.ZERO;
		boolean resized = (width != viewportWidth || height != viewportHeight);
		resetThisFrame = (!hasPrevFrame || resized);
		if (!hasPrevFrame || resized) {
			prevViewProj.set(currViewProj);
			cameraDelta.set(0.0f, 0.0f, 0.0f);
			hasPrevFrame = true;
		} else {
			cameraDelta.set(
				(float) (camPos.x - prevCamX),
				(float) (camPos.y - prevCamY),
				(float) (camPos.z - prevCamZ)
			);
			// Guard against teleport / dimension switch spikes.
			if (cameraDelta.lengthSquared() > 256.0f * 256.0f) {
				prevViewProj.set(currViewProj);
				cameraDelta.set(0.0f, 0.0f, 0.0f);
				resetThisFrame = true;
			}
		}

		prevCamX = camPos.x;
		prevCamY = camPos.y;
		prevCamZ = camPos.z;
		viewportWidth = width;
		viewportHeight = height;
		if (cameraState != null && cameraState.depthFar > 0.0f) {
			depthFar = cameraState.depthFar;
		}
		timeSeconds = (float) ((System.nanoTime() - START_NANOS) * 1.0e-9);

		return CameraJitter.applyToProjection(currProj, width, height);
	}

	public static void updateLevelState(LevelRenderState levelState) {
		var client = net.minecraft.client.Minecraft.getInstance();
		var player = client.player;
		heldLight = HandLight.OFF;
		if (player != null && client.options.getCameraType().isFirstPerson()) {
			var main = HandLight.of(player.getMainHandItem());
			var off = HandLight.of(player.getOffhandItem());
			heldLight = main.power() >= off.power() ? main : off;
		}
		moonDirection.zero();
		phase = -1f;
		if (levelState == null || levelState.skyRenderState == null) {
			return;
		}
		SkyRenderState sky = levelState.skyRenderState;
		if (sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.END) phase = -3f;
		if (sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.NONE) phase = -4f;
		float angle = sky.sunAngle;
		sunDirection.set((float) -Math.sin(angle), (float) Math.cos(angle), 0f);
		if (sky.skybox == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD) {
			moonDirection.set((float) -Math.sin(sky.moonAngle), (float) Math.cos(sky.moonAngle), 0f);
			if (levelState.cameraRenderState != null && levelState.cameraRenderState.fogType == net.minecraft.world.level.material.FogType.NONE) {
				phase = sky.moonPhase == null ? 0f : sky.moonPhase.index();
			} else if (levelState.cameraRenderState != null && levelState.cameraRenderState.fogType == net.minecraft.world.level.material.FogType.WATER) {
				phase = -2f;
			}
		}
		// Clamp safely in case sky state resets to 0.
		rainStrength = Math.max(0.0f, Math.min(1.0f, 1.0f - sky.rainBrightness));
	}

	/**
	 * Writes the current frame's std140 {@code FrameUBO} payload into {@code buffer} at offset 0.
	 */
	public static void writeUniformBuffer(ByteBuffer buffer) {
		// mat4 invCurrViewProj (0..63)
		invCurrViewProj.get(0, buffer);
		// mat4 prevViewProj (64..127)
		prevViewProj.get(64, buffer);

		// vec4 cameraDeltaAndTime (128..143)
		buffer.putFloat(128, cameraDelta.x);
		buffer.putFloat(132, cameraDelta.y);
		buffer.putFloat(136, cameraDelta.z);
		buffer.putFloat(140, timeSeconds);

		// vec4 jitterData (144..159)
		buffer.putFloat(144, CameraJitter.getCurrJitterNdcX());
		buffer.putFloat(148, CameraJitter.getCurrJitterNdcY());
		buffer.putFloat(152, CameraJitter.getPrevJitterNdcX());
		buffer.putFloat(156, CameraJitter.getPrevJitterNdcY());

		// vec4 viewportAndFar (160..175)
		buffer.putFloat(160, (float) Math.max(1, viewportWidth));
		buffer.putFloat(164, (float) Math.max(1, viewportHeight));
		buffer.putFloat(168, depthFar);
		buffer.putFloat(172, resetThisFrame ? 0.0f : (float) (frameIndex & 0xFFFF));

		// vec4 sunDirAndRain (176..191)
		buffer.putFloat(176, sunDirection.x);
		buffer.putFloat(180, sunDirection.y);
		buffer.putFloat(184, sunDirection.z);
		// Encoding: 0 = clear, (0, 1] = local liquid rain, [-1, 0) = dry overcast, < -1 = local snow (-(1 + strength)).
		float encodedWeather;
		if (rainStrength <= 0.0f) {
			encodedWeather = 0.0f;
		} else if (hasLocalRain) {
			encodedWeather = rainStrength;
		} else if (hasLocalSnow) {
			encodedWeather = -(1.0f + rainStrength);
		} else {
			encodedWeather = -rainStrength;
		}
		buffer.putFloat(188, encodedWeather);
		buffer.putFloat(192, moonDirection.x);
		buffer.putFloat(196, moonDirection.y);
		buffer.putFloat(200, moonDirection.z);
		buffer.putFloat(204, heldLight.power() / 6f);
		buffer.putFloat(208, (float) prevCamX);
		buffer.putFloat(212, (float) prevCamY);
		buffer.putFloat(216, (float) prevCamZ);
		buffer.putFloat(220, phase);
		buffer.putFloat(224, heldLight.red());
		buffer.putFloat(228, heldLight.green());
		buffer.putFloat(232, heldLight.blue());
		buffer.putFloat(236, heldLight.radius());
	}

	/**
	 * Commits the current frame's ViewProjection as the next frame's previous ViewProjection.
	 */
	public static void endFrame() {
		prevViewProj.set(currViewProj);
		frameIndex++;
	}

	public static void resetHistory() {
		hasPrevFrame = false;
		cameraDelta.set(0.0f, 0.0f, 0.0f);
	}

	public static long getFrameIndex() {
		return frameIndex;
	}

	public static Vec3 getCurrCamPos() {
		return new Vec3(prevCamX, prevCamY, prevCamZ);
	}

	public static Vector3f getSunDirection() {
		return new Vector3f(sunDirection);
	}

	public static float getRainStrength() {
		return rainStrength;
	}

	public static float getDepthFar() {
		return depthFar;
	}

	public static boolean isResetThisFrame() {
		return resetThisFrame;
	}

	public static float[] getInvCurrViewProjArray() {
		float[] out = new float[16];
		invCurrViewProj.get(out);
		return out;
	}

	public static float[] getPrevViewProjArray() {
		float[] out = new float[16];
		prevViewProj.get(out);
		return out;
	}

	public static float getFovYRadians() {
		float m11 = Math.abs(currProj.m11());
		if (!Float.isFinite(m11) || m11 < 1e-4f) {
			return (float) Math.toRadians(70.0);
		}
		return (float) (2.0 * Math.atan(1.0 / m11));
	}
}
