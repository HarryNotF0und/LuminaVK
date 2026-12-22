package com.luminavk.mixin;

import com.luminavk.rt.ChunkGeometryCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fluid quads have no MaterialInfo. Preserve their identity before the atlas lookup. */
@Mixin(value = FluidRenderer.class, remap = false)
public abstract class FluidRendererMixin {
	@Inject(method = "tesselate", at = @At("HEAD"))
	private void luminavk$fluid(BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output,
			BlockState block, FluidState fluid, CallbackInfo ci) {
		ChunkGeometryCollector.beginFluid(fluid.is(FluidTags.WATER) ? 10 : fluid.is(FluidTags.LAVA) ? 106 : 0);
	}

	@Inject(method = "tesselate", at = @At("RETURN"))
	private void luminavk$endFluid(CallbackInfo ci) {
		ChunkGeometryCollector.beginFluid(0);
	}
}
