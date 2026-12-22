package com.luminavk.mixin;

import com.luminavk.pipeline.FrameMotionState;
import com.luminavk.pipeline.LuminaPostPipeline;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks local rain vs snow precipitation and suppresses vanilla's depthless rain/snow
 * curtains so LuminaVK can render crisp RT-occluded rain streaks and sprint-friendly
 * 3D snowflakes without temporal ghosting. Weather audio is left untouched.
 */
@Mixin(value = WeatherEffectRenderer.class, remap = false)
public abstract class WeatherEffectRendererMixin {
	@Inject(method = "extractRenderState", at = @At("RETURN"))
	private void luminavk$replaceVanillaWeather(
		ClientLevel level,
		float partialTicks,
		Vec3 cameraPos,
		WeatherRenderState weatherRenderState,
		CallbackInfo ci
	) {
		boolean localRain = weatherRenderState != null && !weatherRenderState.rainColumns.isEmpty();
		boolean localSnow = weatherRenderState != null && !weatherRenderState.snowColumns.isEmpty();
		FrameMotionState.setLocalWeather(localRain, localSnow);
		if (LuminaPostPipeline.isEnabled() && weatherRenderState != null) {
			if (localRain) {
				weatherRenderState.rainColumns.clear();
			}
			if (localSnow) {
				weatherRenderState.snowColumns.clear();
			}
		}
	}
}
