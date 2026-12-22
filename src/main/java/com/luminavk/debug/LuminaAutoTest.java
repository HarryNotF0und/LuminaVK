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
	private static final boolean LIGHTING = Boolean.getBoolean("luminavk.lightingTest");
	private static final String WORLD_NAME = LIGHTING ? "LuminaLighting-" + System.currentTimeMillis() : "LuminaTestWorld";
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
		if (LIGHTING) mc.options.pauseOnLostFocus = false;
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
				if (LIGHTING && stateTicks == 5) testCommands(mc, "tp @a 0 290 0 0 15");
				if (LIGHTING && stateTicks == 50) {
					testCommands(mc, "fill -15 209 -4 15 209 24 smooth_stone", "tp @a 0 210 0 0 15",
						"fill 2 210 6 3 213 7 bricks", "fill -4 210 9 -3 215 10 oak_planks",
						"fill -9 209 12 9 209 19 grass_block", "fill -5 208 2 5 208 5 sand",
						"fill -5 209 2 5 209 5 water", "fill -2 210 8 -1 212 8 glass", "fill 0 210 8 1 212 8 light_blue_stained_glass",
						"fill -6 210 6 -5 212 6 gold_block", "fill 4 210 6 5 212 6 iron_block",
						"fill -2 210 11 1 212 11 bricks", "fill -8 210 14 8 211 17 grass_block",
						"fill 2 210 4 2 211 4 ice", "setblock -2 210 6 diamond_ore", "time set 2400");
				}
				if (LIGHTING && stateTicks == 78) capture(mc, "day_on");
				if (LIGHTING && stateTicks == 80) testCommands(mc,
					"fill -12 206 29 12 210 56 sandstone", "fill -11 207 30 11 210 55 water",
					"fill -11 207 30 11 209 34 sand", "fill -10 207 35 10 208 38 gravel",
					"fill -8 211 56 -6 215 56 bricks", "fill 3 211 56 5 213 56 oak_planks",
					"tp @a 0 210 31 0 17", "time set 11000");
				if (LIGHTING && stateTicks == 100) capture(mc, "water_low");
				if (LIGHTING && stateTicks == 101) testCommands(mc, "tp @a 48 112 0 90 -29", "time set 2400");
				if (LIGHTING && stateTicks == 118) capture(mc, "sky_day");
				if (LIGHTING && stateTicks == 119) testCommands(mc, "tp @a 0 210 0 90 -14", "time set 11950");
				if (LIGHTING && stateTicks == 131) capture(mc, "sunset");
				if (LIGHTING && stateTicks == 133) testCommands(mc, "tp @a 0.5 210 0.5 0 22", "time set 14500", "fill -5 209 2 5 209 5 smooth_stone");
				if (LIGHTING && stateTicks == 155) capture(mc, "night_on");
				if (LIGHTING && stateTicks == 170) testCommands(mc, "give @a torch");
				if (LIGHTING && stateTicks == 200) capture(mc, "torch_on");
				if (LIGHTING && stateTicks == 205) testCommands(mc, "clear @a torch", "setblock 0 210 0 torch");
				if (LIGHTING && stateTicks == 240) capture(mc, "torch_placed");
				if (LIGHTING && stateTicks == 245) testCommands(mc, "time set 2400", "tp @a -1 212 11 -36 18");
				if (LIGHTING && stateTicks == 275) capture(mc, "grass");
				if (LIGHTING && stateTicks == 280) testCommands(mc, "execute in minecraft:the_end run tp @a 0 140 0 41 -17");
				if (LIGHTING && stateTicks == 345) capture(mc, "end_sky");
				if (LIGHTING && stateTicks == 350) testCommands(mc, "execute in minecraft:the_nether run tp @a 0 140 0 0 12");
				if (LIGHTING && stateTicks == 387) testCommands(mc,
					"execute in minecraft:the_nether run fill -4 119 -4 4 124 35 nether_bricks",
					"execute in minecraft:the_nether run fill -3 120 -3 3 123 34 air",
					"execute in minecraft:the_nether run setblock 2 120 8 soul_lantern",
					"execute in minecraft:the_nether run setblock -2 120 17 shroomlight",
					"execute in minecraft:the_nether run tp @a 0 120 0 0 4");
				if (LIGHTING && stateTicks == 425) capture(mc, "nether");
				if (LIGHTING && stateTicks == 430) testCommands(mc, "execute in minecraft:overworld run tp @a 0 210 0 0 15");
				if (LIGHTING && stateTicks == 485) testCommands(mc, "tp @a 1 210 3 -50 6", "setblock 2 210 4 air", "setblock 2 211 4 air", "fill -5 210 1 -4 213 2 red_concrete", "fill 4 210 1 5 213 2 emerald_block");
				if (LIGHTING && stateTicks == 520) capture(mc, "metal");
				if (LIGHTING && stateTicks == 525) testCommands(mc, "tp @a 1.85 210 5 38 5");
				if (LIGHTING && stateTicks == 555) capture(mc, "glass_angle");
				int toggle = LIGHTING ? 565 : 40;
				if (stateTicks == toggle) LuminaPostPipeline.configure(true, false);
				if (stateTicks == toggle + 8) {
					Screenshot.grab(mc.gameDirectory, "luminavk_rt_off.png", mc.gameRenderer.mainRenderTarget(), 1,
						msg -> LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] RT off: {}", msg.getString()));
				}
				if (stateTicks == toggle + 10) {
					if (BlasManager.getActiveBlasCount() != 0 || BlasManager.getPendingBuildCount() != 0) {
						throw new IllegalStateException("RT disabled with active or pending geometry");
					}
					LuminaPostPipeline.configure(true, true);
				}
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

				if (frames >= MIN_RENDERED_FRAMES && stateTicks >= toggle + MIN_WARMUP_TICKS - 40 && blas >= MIN_ACTIVE_BLAS && tlas > 0) {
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

	private static void capture(Minecraft mc, String name) {
		Screenshot.grab(mc.gameDirectory, name + ".png", mc.gameRenderer.mainRenderTarget(), 1,
			msg -> LuminaVkClient.LOGGER.info("[LuminaVK][AutoTest] {}", msg.getString()));
	}

	private static void testCommands(Minecraft mc, String... commands) {
		var server = mc.getSingleplayerServer();
		if (!LIGHTING || server == null || !WORLD_NAME.equals(server.getWorldData().getLevelName())) return;
		server.execute(() -> {
			var source = server.createCommandSourceStack().withSuppressedOutput();
			for (String command : commands) server.getCommands().performPrefixedCommand(source, command);
		});
	}

	private static void launchTestWorld(Minecraft mc) {
		try {
			WorldOpenFlows flows = mc.createWorldOpenFlows();
			Path worldDir = mc.gameDirectory.toPath().resolve("saves").resolve(WORLD_NAME);
			if (Files.isDirectory(worldDir)) {
				if (LIGHTING) throw new IllegalStateException("Lighting test requires a fresh world");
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
