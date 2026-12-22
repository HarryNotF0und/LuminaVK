package com.luminavk.debug;

import com.luminavk.LuminaVkClient;
import com.luminavk.pipeline.LuminaPostPipeline;
import com.luminavk.rt.BlasManager;
import com.luminavk.rt.TlasManager;
import com.luminavk.vulkan.LuminaVkContext;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.WorldOpenFlows;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Automated in-game verification harness enabled only via {@code -Dluminavk.autotest=true}.
 *
 * <p>Opens or creates {@code LuminaTestWorld}, waits until frames + BLAS/TLAS are actively rendered,
 * captures {@code run/screenshots/luminavk_autotest.png}, logs diagnostics, and exits cleanly.
 */
public final class LuminaAutoTest {
	private static final String WORLD_NAME = "LuminaTestWorld";
	private static final int MIN_RENDERED_FRAMES = 180;
	private static final int MIN_ACTIVE_BLAS = 32;
	private static final int MIN_WARMUP_TICKS = 140; // ~7s so chunks stream in
	private static final int MAX_WAIT_TICKS = 900; // ~45s
	private static final int POST_SCREENSHOT_TICKS = 40;

	private enum State {
		WAITING_FOR_TITLE,
		LOADING_WORLD,
		IN_WORLD_WARMUP,
		WAITING_SCREENSHOT_FLUSH,
		DONE
	}

	private static State state = State.WAITING_FOR_TITLE;
	private static int stateTicks;
	private static int postShotTicks;
	private static long startFrames;

	private LuminaAutoTest() {
	}

	public static void registerIfEnabled() {
		if (!Boolean.getBoolean("luminavk.autotest")) {
			return;
		}
		LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Enabled (-Dluminavk.autotest=true)");
		ClientTickEvents.END_CLIENT_TICK.register(LuminaAutoTest::onTick);
	}

	private static void onTick(Minecraft mc) {
		stateTicks++;
		switch (state) {
			case WAITING_FOR_TITLE -> {
				var screen = mc.gui.screen();
				var overlay = mc.gui.overlay();
				if (stateTicks % 40 == 1) {
					LuminaVkClient.LOGGER.info(
						"[LuminaVK][AutoTest] Waiting for TitleScreen (tick={}, screen={}, overlay={})",
						stateTicks,
						screen != null ? screen.getClass().getSimpleName() : "null",
						overlay != null ? overlay.getClass().getSimpleName() : "null"
					);
				}
				if (screen != null && overlay == null) {
					String screenName = screen.getClass().getSimpleName();
					if (screen instanceof TitleScreen || screenName.contains("Onboarding")) {
						state = State.LOADING_WORLD;
						stateTicks = 0;
						launchTestWorld(mc);
					}
				} else if (stateTicks > 1800) {
					LuminaVkClient.LOGGER.error("[LuminaVK][AutoTest] Timed out waiting for TitleScreen");
					state = State.DONE;
					mc.stop();
				}
			}
			case LOADING_WORLD -> {
				if (mc.level != null && mc.player != null) {
					state = State.IN_WORLD_WARMUP;
					stateTicks = 0;
					startFrames = LuminaPostPipeline.getRenderedFrameCount();
					LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Entered world '{}', waiting for frames + BLAS/TLAS...", WORLD_NAME);
				} else if (stateTicks > MAX_WAIT_TICKS) {
					LuminaVkClient.LOGGER.error("[LuminaVK][AutoTest] Timed out loading world '{}'", WORLD_NAME);
					state = State.DONE;
					mc.stop();
				}
			}
			case IN_WORLD_WARMUP -> {
				long frames = LuminaPostPipeline.getRenderedFrameCount() - startFrames;
				int blas = BlasManager.getActiveBlasCount();
				int tris = BlasManager.getTotalTriangleCount();
				int tlas = TlasManager.getLastInstanceCount();

				if (stateTicks % 40 == 0) {
					LuminaVkClient.LOGGER.info(
						"[LuminaVK][AutoTest] Warmup tick={}, frames={}, activeBLAS={}, tris={}, tlas={}, pending={}",
						stateTicks, frames, blas, tris, tlas, BlasManager.getPendingBuildCount()
					);
				}

				if (frames >= MIN_RENDERED_FRAMES && stateTicks >= MIN_WARMUP_TICKS && blas >= MIN_ACTIVE_BLAS && tlas > 0) {
					LuminaVkClient.LOGGER.info(
						"[LuminaVK][AutoTest] IN-GAME PASS: frames={}, render={}x{}, display={}x{}, dlssMode={}, dlssStatus={}, activeBLAS={}, totalTriangles={}, tlasInstances={}, pendingBLAS={}, rtReady={}, mvView=0x{}",
						frames,
						LuminaPostPipeline.getTargetWidth(),
						LuminaPostPipeline.getTargetHeight(),
						LuminaPostPipeline.getDisplayWidth(),
						LuminaPostPipeline.getDisplayHeight(),
						com.luminavk.dlss.DlssMode.getActiveMode(),
						LuminaPostPipeline.getLastDlssStatus(),
						blas,
						tris,
						tlas,
						BlasManager.getPendingBuildCount(),
						LuminaVkContext.isRayTracingEnabled(),
						Long.toHexString(LuminaPostPipeline.getMotionVectorsImageView())
					);
					Screenshot.grab(
						mc.gameDirectory,
						"luminavk_autotest.png",
						mc.gameRenderer.mainRenderTarget(),
						1,
						msg -> LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Screenshot callback: {}", msg.getString())
					);
					state = State.WAITING_SCREENSHOT_FLUSH;
					postShotTicks = 0;
				} else if (stateTicks > MAX_WAIT_TICKS) {
					LuminaVkClient.LOGGER.warn(
						"[LuminaVK][AutoTest] Timeout during warmup: frames={}, activeBLAS={}, totalTriangles={}, tlasInstances={}, pendingBLAS={}, rtReady={}",
						frames,
						blas,
						tris,
						tlas,
						BlasManager.getPendingBuildCount(),
						LuminaVkContext.isRayTracingEnabled()
					);
					Screenshot.grab(
						mc.gameDirectory,
						"luminavk_autotest.png",
						mc.gameRenderer.mainRenderTarget(),
						1,
						msg -> LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Screenshot callback: {}", msg.getString())
					);
					state = State.WAITING_SCREENSHOT_FLUSH;
					postShotTicks = 0;
				}
			}
			case WAITING_SCREENSHOT_FLUSH -> {
				postShotTicks++;
				if (postShotTicks >= POST_SCREENSHOT_TICKS) {
					state = State.DONE;
					LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Stopping client cleanly");
					mc.stop();
				}
			}
			case DONE -> {
			}
		}
	}

	private static void launchTestWorld(Minecraft mc) {
		try {
			WorldOpenFlows flows = mc.createWorldOpenFlows();
			Path worldDir = mc.gameDirectory.toPath().resolve("saves").resolve(WORLD_NAME);
			if (Files.isDirectory(worldDir)) {
				LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Opening existing world '{}'", WORLD_NAME);
				flows.openWorld(WORLD_NAME, () -> LuminaVkClient.LOGGER.warn("[LuminaVK][AutoTest] openWorld cancelled"));
			} else {
				LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] Creating fresh creative world '{}'", WORLD_NAME);
				LevelSettings settings = new LevelSettings(
					WORLD_NAME,
					GameType.CREATIVE,
					LevelSettings.DifficultySettings.DEFAULT,
					true,
					WorldDataConfiguration.DEFAULT
				);
				WorldOptions options = new WorldOptions(12345L, true, false);
				flows.createFreshLevel(
					WORLD_NAME,
					settings,
					options,
					WorldPresets::createNormalWorldDimensions,
					mc.gui.screen()
				);
			}
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][AutoTest] Failed to launch test world", t);
			state = State.DONE;
			mc.stop();
		}
	}
}
