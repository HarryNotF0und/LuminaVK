package com.luminavk.mixin;

import com.luminavk.rt.ChunkGeometryCollector;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Indigo emits QuadView directly, bypassing the vanilla BakedQuad overload. */
@Pseudo
@Mixin(targets = "net.fabricmc.fabric.impl.client.indigo.renderer.render.TerrainAltModelBlockRendererImpl$1", remap = false)
public abstract class IndigoTerrainMixin {
	@ModifyArg(method = "emitDirectly", index = 3, at = @At(value = "INVOKE",
		target = "Lnet/fabricmc/fabric/impl/client/indigo/renderer/render/SectionBufferBuilderExtension;addQuad(FFFLnet/fabricmc/fabric/api/client/renderer/v1/mesh/QuadView;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
	private QuadView luminavk$capture(float x, float y, float z, QuadView quad, QuadInstance instance) {
		ChunkGeometryCollector.addIndigoQuad(x, y, z, quad, instance.getColor());
		return quad;
	}
}
