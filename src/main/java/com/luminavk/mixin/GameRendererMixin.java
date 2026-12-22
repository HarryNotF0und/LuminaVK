package com.luminavk.mixin;

import com.luminavk.pipeline.FrameMotionState;
import com.luminavk.pipeline.LuminaPostPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GameRenderer.class, remap = false)
public abstract class GameRendererMixin {
	@Shadow
	@Final
	private RenderTarget mainRenderTarget;

	@Shadow
	@Final
	private GameRenderState gameRenderState;

	@ModifyArg(
		method = "renderLevel",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
		),
		index = 0
	)
	private Matrix4f luminavk$applyCameraJitter(Matrix4f projectionMatrix) {
		if (!LuminaPostPipeline.isEnabled()) return projectionMatrix;
		CameraRenderState camState = (this.gameRenderState != null && this.gameRenderState.levelRenderState != null)
			? this.gameRenderState.levelRenderState.cameraRenderState
			: null;
		int displayW = this.mainRenderTarget != null ? this.mainRenderTarget.width : 1;
		int displayH = this.mainRenderTarget != null ? this.mainRenderTarget.height : 1;
		int[] renderSize = com.luminavk.dlss.StreamlineBridge.getOptimalRenderSize(
			com.luminavk.dlss.DlssMode.getActiveMode(),
			displayW,
			displayH
		);
		return FrameMotionState.recordAndJitterProjection(projectionMatrix, camState, renderSize[0], renderSize[1]);
	}

	// render3dHud clears the main depth attachment before drawing the hand.
	@Inject(method = "render3dHud", at = @At("HEAD"))
	private void luminavk$runWorldLighting(CallbackInfo ci) {
		LuminaPostPipeline.execute(this.mainRenderTarget, this.gameRenderState.levelRenderState);
	}

	@Inject(method = "resetData", at = @At("HEAD"))
	private void luminavk$onResetData(CallbackInfo ci) {
		com.luminavk.rt.BlasManager.clearAll();
		FrameMotionState.resetHistory();
	}

	@Inject(method = "close", at = @At("HEAD"))
	private void luminavk$destroyPostPipeline(CallbackInfo ci) {
		LuminaPostPipeline.destroy();
	}
}
