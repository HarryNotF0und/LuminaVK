package com.luminavk.mixin;

import com.luminavk.pipeline.LuminaPostPipeline;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses vanilla's blocky blue rain splash droplets while LuminaVK renders
 * animated puddle ripples and glistening splash rings in the RT shader.
 */
@Mixin(value = ParticleEngine.class, remap = false)
public abstract class ParticleEngineMixin {
	@Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
	private void luminavk$suppressVanillaRainSplash(
		ParticleOptions options,
		double x,
		double y,
		double z,
		double xd,
		double yd,
		double zd,
		CallbackInfoReturnable<Particle> cir
	) {
		if (LuminaPostPipeline.isEnabled() && options != null && options.getType() == ParticleTypes.RAIN) {
			cir.setReturnValue(null);
		}
	}
}
