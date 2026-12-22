package com.luminavk.mixin;

import com.luminavk.pipeline.LuminaPostPipeline;
import com.luminavk.vulkan.LuminaVkContext;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LevelRenderer.class, remap = false)
public abstract class LevelRendererMixin {
	@Shadow private LevelRenderState levelRenderState;

	@Inject(method = "shouldRenderClouds", at = @At("HEAD"), cancellable = true)
	private void luminavk$replaceClouds(CallbackInfoReturnable<Boolean> cir) {
		if (LuminaPostPipeline.isEnabled() && LuminaVkContext.getVulkanDevice() != null
			&& levelRenderState != null && levelRenderState.skyRenderState != null
			&& levelRenderState.skyRenderState.skybox == DimensionType.Skybox.OVERWORLD
			&& levelRenderState.cameraRenderState.fogType == FogType.NONE) cir.setReturnValue(false);
	}
}
