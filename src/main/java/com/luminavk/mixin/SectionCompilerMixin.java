package com.luminavk.mixin;

import com.luminavk.rt.ChunkGeometryCollector;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = SectionCompiler.class, remap = false)
public abstract class SectionCompilerMixin {
	@Inject(method = "compile", at = @At("HEAD"))
	private void luminavk$beginSectionCollect(
		SectionPos sectionPos,
		RenderSectionRegion region,
		VertexSorting vertexSorting,
		SectionBufferBuilderPack bufferPack,
		CallbackInfoReturnable<SectionCompiler.Results> cir
	) {
		ChunkGeometryCollector.beginSection(sectionPos);
	}

	@Inject(method = "compile", at = @At("RETURN"))
	private void luminavk$endSectionCollect(
		SectionPos sectionPos,
		RenderSectionRegion region,
		VertexSorting vertexSorting,
		SectionBufferBuilderPack bufferPack,
		CallbackInfoReturnable<SectionCompiler.Results> cir
	) {
		ChunkGeometryCollector.endSection();
	}
}
