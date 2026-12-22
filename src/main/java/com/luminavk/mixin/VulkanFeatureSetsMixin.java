package com.luminavk.mixin;

import com.luminavk.vulkan.LuminaVkFeatures;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

@Mixin(value = VulkanFeatureSets.class, remap = false)
public abstract class VulkanFeatureSetsMixin {
	@Inject(method = "optionalFeatureSets", at = @At("RETURN"), cancellable = true)
	private static void luminavk$appendRayTracingFeatureSets(CallbackInfoReturnable<Set<FeatureSet>> cir) {
		Set<FeatureSet> merged = new LinkedHashSet<>(cir.getReturnValue());
		merged.add(LuminaVkFeatures.LUMINA_RT_FEATURESET);
		merged.addAll(LuminaVkFeatures.optionalNativeHookFeatureSets());
		cir.setReturnValue(Collections.unmodifiableSet(merged));
	}
}
