package com.luminavk.rt;

import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import org.joml.Vector3fc;

import java.util.Arrays;

/**
 * Thread-local chunk geometry collector invoked from {@code SectionCompiler.compile} and
 * {@code SectionBufferBuilder.addQuad/addFluidQuad}.
 *
 * <p>Produces immutable section-local triangle meshes (float3 positions + uint32 indices)
 * plus a parallel 48-byte-per-quad attribute array ({@code uv01}, {@code uv23}, {@code normal+meta})
 * accessed inside {@code ray_query.comp} via Buffer Device Address.
 */
public final class ChunkGeometryCollector {
	private static final int MAX_QUADS_PER_SECTION = 16384;
	/** 3 vec4 = 12 floats = 48 bytes per quad. */
	public static final int FLOATS_PER_QUAD_ATTR = 12;

	public static final int MAT_SOLID = 0;
	public static final int MAT_CUTOUT = 1;
	public static final int MAT_TRANSLUCENT = 2;

	private static final ThreadLocal<SectionBuilder> CURRENT = new ThreadLocal<>();

	public record ChunkMeshSnapshot(
		long sectionPosLong,
		int minBlockX,
		int minBlockY,
		int minBlockZ,
		float[] vertices,
		int[] indices,
		float[] quadAttrs,
		int triangleCount
	) {
		public boolean isEmpty() {
			return triangleCount <= 0;
		}
	}

	private static final class SectionBuilder {
		final long sectionPosLong;
		final int minBlockX;
		final int minBlockY;
		final int minBlockZ;
		float[] vertices = new float[1024 * 12];
		int[] indices = new int[1024 * 6];
		float[] quadAttrs = new float[1024 * FLOATS_PER_QUAD_ATTR];
		int vertexCount;
		int indexCount;
		int quadCount;

		SectionBuilder(SectionPos pos) {
			this.sectionPosLong = pos.asLong();
			this.minBlockX = pos.minBlockX();
			this.minBlockY = pos.minBlockY();
			this.minBlockZ = pos.minBlockZ();
		}

		void addQuad(float ox, float oy, float oz, BakedQuad quad, boolean isFluid, int tintRgb) {
			if (quadCount >= MAX_QUADS_PER_SECTION) {
				return;
			}
			ensureCapacity(vertexCount + 4, indexCount + 6, quadCount + 1);
			int baseVertex = vertexCount;
			int vf = baseVertex * 3;
			for (int i = 0; i < 4; i++) {
				Vector3fc p = quad.position(i);
				vertices[vf++] = ox + p.x();
				vertices[vf++] = oy + p.y();
				vertices[vf++] = oz + p.z();
			}
			vertexCount += 4;

			int ii = indexCount;
			indices[ii++] = baseVertex;
			indices[ii++] = baseVertex + 1;
			indices[ii++] = baseVertex + 2;
			indices[ii++] = baseVertex;
			indices[ii++] = baseVertex + 2;
			indices[ii++] = baseVertex + 3;
			indexCount = ii;

			// Pack per-quad attributes: uv01, uv23, normal + packedMeta.
			int qa = quadCount * FLOATS_PER_QUAD_ATTR;
			long uv0 = quad.packedUV(0);
			long uv1 = quad.packedUV(1);
			long uv2 = quad.packedUV(2);
			long uv3 = quad.packedUV(3);
			quadAttrs[qa++] = UVPair.unpackU(uv0);
			quadAttrs[qa++] = UVPair.unpackV(uv0);
			quadAttrs[qa++] = UVPair.unpackU(uv1);
			quadAttrs[qa++] = UVPair.unpackV(uv1);
			quadAttrs[qa++] = UVPair.unpackU(uv2);
			quadAttrs[qa++] = UVPair.unpackV(uv2);
			quadAttrs[qa++] = UVPair.unpackU(uv3);
			quadAttrs[qa++] = UVPair.unpackV(uv3);

			Direction dir = quad.direction();
			quadAttrs[qa++] = dir != null ? (float) dir.getStepX() : 0.0f;
			quadAttrs[qa++] = dir != null ? (float) dir.getStepY() : 1.0f;
			quadAttrs[qa++] = dir != null ? (float) dir.getStepZ() : 0.0f;

			int matType = MAT_SOLID;
			int emission = 0;
			var info = quad.materialInfo();
			if (info != null) {
				emission = info.lightEmission() & 0xF;
				ChunkSectionLayer layer = info.layer();
				if (isFluid || layer == ChunkSectionLayer.TRANSLUCENT) {
					matType = MAT_TRANSLUCENT;
				} else if (layer == ChunkSectionLayer.CUTOUT) {
					matType = MAT_CUTOUT;
				}
			} else if (isFluid) {
				matType = MAT_TRANSLUCENT;
			}

			int rgb = tintRgb & 0x00FFFFFF;
			if (rgb == 0) {
				rgb = 0x00FFFFFF;
			}
			// Bits: [7:0] R, [15:8] G, [23:16] B, [27:24] emission, [30:28] matType
			int packedMeta = rgb | (emission << 24) | ((matType & 0x7) << 28);
			quadAttrs[qa] = Float.intBitsToFloat(packedMeta);

			quadCount++;
		}

		private void ensureCapacity(int needVerts, int needIndices, int needQuads) {
			int needFloats = needVerts * 3;
			if (needFloats > vertices.length) {
				vertices = Arrays.copyOf(vertices, Math.max(vertices.length * 2, needFloats));
			}
			if (needIndices > indices.length) {
				indices = Arrays.copyOf(indices, Math.max(indices.length * 2, needIndices));
			}
			int needAttrFloats = needQuads * FLOATS_PER_QUAD_ATTR;
			if (needAttrFloats > quadAttrs.length) {
				quadAttrs = Arrays.copyOf(quadAttrs, Math.max(quadAttrs.length * 2, needAttrFloats));
			}
		}

		ChunkMeshSnapshot buildSnapshot() {
			int triCount = indexCount / 3;
			if (triCount <= 0) {
				return new ChunkMeshSnapshot(sectionPosLong, minBlockX, minBlockY, minBlockZ, null, null, null, 0);
			}
			return new ChunkMeshSnapshot(
				sectionPosLong,
				minBlockX,
				minBlockY,
				minBlockZ,
				Arrays.copyOf(vertices, vertexCount * 3),
				Arrays.copyOf(indices, indexCount),
				Arrays.copyOf(quadAttrs, quadCount * FLOATS_PER_QUAD_ATTR),
				triCount
			);
		}
	}

	private ChunkGeometryCollector() {
	}

	public static void beginSection(SectionPos sectionPos) {
		CURRENT.set(new SectionBuilder(sectionPos));
	}

	public static boolean isCollecting() {
		return CURRENT.get() != null;
	}

	public static void addQuad(float x, float y, float z, BakedQuad quad, boolean isFluid, int tintRgb) {
		SectionBuilder builder = CURRENT.get();
		if (builder == null || quad == null) {
			return;
		}
		builder.addQuad(x, y, z, quad, isFluid, tintRgb);
	}

	public static void endSection() {
		SectionBuilder builder = CURRENT.get();
		if (builder == null) {
			return;
		}
		CURRENT.remove();
		BlasManager.enqueueSectionUpdate(builder.buildSnapshot());
	}
}
