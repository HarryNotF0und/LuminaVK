package com.luminavk.mixin;

import com.luminavk.rt.ChunkGeometryCollector;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = SectionBufferBuilder.class, remap = false)
public abstract class SectionBufferBuilderMixin {
	@Inject(
		method = "addQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V",
		at = @At("HEAD")
	)
	private void luminavk$captureBlockQuad(
		float x,
		float y,
		float z,
		BakedQuad quad,
		QuadInstance instance,
		CallbackInfo ci
	) {
		if (ChunkGeometryCollector.isCollecting()) {
			int tint = instance != null ? instance.getColor() : 0xFFFFFFFF;
			int skyLight = 15;
			if (instance != null) {
				int skySum = 0;
				for (int i = 0; i < 4; i++) {
					skySum += (instance.getLightCoords(i) >>> 16) & 0xFF;
				}
				skyLight = Math.min(15, (skySum + 32) >>> 6);
			}
			ChunkGeometryCollector.addQuad(x, y, z, quad, false, tint, skyLight);
		}
	}

	@Inject(
		method = "addFluidQuad(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;III)V",
		at = @At("HEAD")
	)
	private void luminavk$captureFluidQuad(
		float x,
		float y,
		float z,
		BakedQuad quad,
		int c0,
		int c1,
		int c2,
		CallbackInfo ci
	) {
		if (ChunkGeometryCollector.isCollecting()) {
			// FluidRenderer passes packed block/sky light in c2 (sky nibble at bits 20..23).
			int skyLight = (c2 >>> 20) & 0xF;
			ChunkGeometryCollector.addQuad(x, y, z, quad, true, c0 != 0 ? c0 : 0xFFE4763F, skyLight);
		}
	}
}
