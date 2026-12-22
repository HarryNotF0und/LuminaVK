package com.luminavk.config;

import com.luminavk.dlss.DlssMode;
import com.luminavk.dlss.StreamlineBridge;
import com.luminavk.pipeline.LuminaPostPipeline;
import com.luminavk.vulkan.LuminaVkContext;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * In-game configuration screen for LuminaVK exposed via Mod Menu.
 */
public final class LuminaConfigScreen extends Screen {
	private static final int BUTTON_WIDTH = 220;
	private static final int BUTTON_HEIGHT = 20;
	private static final int ROW_SPACING = 24;

	private final Screen parent;

	public LuminaConfigScreen(Screen parent) {
		super(Component.literal("LuminaVK Settings"));
		this.parent = parent;
	}

	@Override
	protected void init() {
		LuminaConfig config = LuminaConfig.get();
		int centerX = this.width / 2;
		int leftX = centerX - BUTTON_WIDTH / 2;
		int startY = 74;

		this.addRenderableWidget(
			CycleButton.<DlssMode>builder(mode -> Component.literal(formatDlssMode(mode)), config.getDlssModeEnum())
				.withValues(DlssMode.values())
				.create(
					leftX,
					startY,
					BUTTON_WIDTH,
					BUTTON_HEIGHT,
					Component.literal("DLSS Mode"),
					(button, value) -> {
						config.setDlssModeEnum(value);
						config.applyToRuntime(true);
					}
				)
		);

		this.addRenderableWidget(
			CycleButton.onOffBuilder(config.rayTracingEnabled)
				.create(
					leftX,
					startY + ROW_SPACING,
					BUTTON_WIDTH,
					BUTTON_HEIGHT,
					Component.literal("Hardware Ray Tracing"),
					(button, value) -> {
						config.rayTracingEnabled = value;
						config.applyToRuntime(true);
					}
				)
		);

		this.addRenderableWidget(
			CycleButton.onOffBuilder(config.postProcessingEnabled)
				.create(
					leftX,
					startY + ROW_SPACING * 2,
					BUTTON_WIDTH,
					BUTTON_HEIGHT,
					Component.literal("Post-Processing"),
					(button, value) -> {
						config.postProcessingEnabled = value;
						config.applyToRuntime(true);
					}
				)
		);

		this.addRenderableWidget(
			CycleButton.onOffBuilder(config.cameraJitterEnabled)
				.create(
					leftX,
					startY + ROW_SPACING * 3,
					BUTTON_WIDTH,
					BUTTON_HEIGHT,
					Component.literal("Camera Jitter (Halton)"),
					(button, value) -> {
						config.cameraJitterEnabled = value;
						config.applyToRuntime(true);
					}
				)
		);

		this.addRenderableWidget(
			CycleButton.onOffBuilder(config.rayReconstructionEnabled)
				.create(
					leftX,
					startY + ROW_SPACING * 4,
					BUTTON_WIDTH,
					BUTTON_HEIGHT,
					Component.literal("DLSS Ray Reconstruction"),
					(button, value) -> {
						config.rayReconstructionEnabled = value;
						config.applyToRuntime(true);
					}
				)
		);

		int halfWidth = (BUTTON_WIDTH - 8) / 2;
		int footerY = Math.min(this.height - 32, startY + ROW_SPACING * 5 + 12);

		this.addRenderableWidget(
			Button.builder(Component.literal("Reset Defaults"), button -> {
				config.resetDefaults();
				config.applyToRuntime(true);
				this.rebuildWidgets();
			}).bounds(leftX, footerY, halfWidth, BUTTON_HEIGHT).build()
		);

		this.addRenderableWidget(
			Button.builder(Component.literal("Done"), button -> this.onClose())
				.bounds(leftX + halfWidth + 8, footerY, halfWidth, BUTTON_HEIGHT)
				.build()
		);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics) {
		super.extractRenderState(graphics);

		int centerX = this.width / 2;
		graphics.centeredText(this.font, this.title, centerX, 18, 0xFFFFFFFF);

		String rtStatus = LuminaVkContext.isRayTracingEnabled() ? "Ready" : "Unavailable";
		String dlssStatus = StreamlineBridge.isHardwareDlssActive() ? "Hardware" : "Fallback";
		graphics.centeredText(
			this.font,
			Component.literal("Vulkan RT: " + rtStatus + "  |  DLSS: " + dlssStatus),
			centerX,
			38,
			0xFFB8E6C1
		);

		int displayW = LuminaPostPipeline.getDisplayWidth();
		int displayH = LuminaPostPipeline.getDisplayHeight();
		String resLine;
		if (displayW > 0 && displayH > 0) {
			resLine = "Resolution: "
				+ LuminaPostPipeline.getTargetWidth() + "x" + LuminaPostPipeline.getTargetHeight()
				+ " -> " + displayW + "x" + displayH;
		} else {
			resLine = "Resolution: Pending world render";
		}
		graphics.centeredText(this.font, Component.literal(resLine), centerX, 52, 0xFFAAAAAA);
	}

	@Override
	public void onClose() {
		LuminaConfig.get().save();
		if (this.minecraft != null && this.minecraft.gui != null) {
			this.minecraft.gui.setScreen(this.parent);
		}
	}

	private static String formatDlssMode(DlssMode mode) {
		return switch (mode) {
			case OFF -> "OFF";
			case DLAA -> "DLAA";
			case QUALITY -> "Quality";
			case BALANCED -> "Balanced";
			case PERFORMANCE -> "Performance";
			case ULTRA_PERFORMANCE -> "Ultra Performance";
		};
	}
}
