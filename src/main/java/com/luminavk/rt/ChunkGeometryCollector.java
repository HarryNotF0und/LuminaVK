package com.luminavk.rt;

import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import org.joml.Vector3fc;

import java.util.Arrays;
import java.util.HashMap;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.world.level.ChunkPos;
import com.luminavk.pipeline.LuminaPostPipeline;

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
	public static final int MAT_FLUID = 3;

	// An unload invalidates any compile job still running for the previous chunk.
	private static final HashMap<Long, Object> loaded = new HashMap<>();
	private static final ThreadLocal<SectionBuilder> CURRENT = new ThreadLocal<>();

	record Lamp(int x, int y, int z, com.luminavk.pipeline.HandLight light) {}

	public static void beginFluid(int id) {
		SectionBuilder b = CURRENT.get();
		if (b != null) {
			b.fluidId = id;
			b.blockFaceCount = 0;
		}
	}

	public static void beginBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
		SectionBuilder b = CURRENT.get();
		if (b == null) return;
		b.material = BlockMaterial.of(state);
		b.blockFaceCount = 0;
		if (b.material.light() != null) b.lamps.add(new Lamp(pos.getX(), pos.getY(), pos.getZ(), b.material.light()));
	}

	public record ChunkMeshSnapshot(
		Lamp[] lamps,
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
		final Object generation;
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
		BlockMaterial material = BlockMaterial.EMPTY;
		int fluidId;
		final byte[] blockFaceDirs = new byte[64];
		final float[] blockFacePlanes = new float[64];
		int blockFaceCount;
		final java.util.ArrayList<Lamp> lamps = new java.util.ArrayList<>();

		SectionBuilder(SectionPos pos, Object generation) {
			this.generation = generation;
			this.sectionPosLong = pos.asLong();
			this.minBlockX = pos.minBlockX();
			this.minBlockY = pos.minBlockY();
			this.minBlockZ = pos.minBlockZ();
		}

		void addQuad(float ox, float oy, float oz, BakedQuad quad, QuadView view, boolean isFluid, int tintRgb, int skyLight) {
			if (quadCount >= MAX_QUADS_PER_SECTION) {
				return;
			}
			ensureCapacity(vertexCount + 4, indexCount + 6, quadCount + 1);
			int baseVertex = vertexCount;
			int vf = baseVertex * 3;
			int qa = quadCount * FLOATS_PER_QUAD_ATTR;
			for (int i = 0; i < 4; i++) {
				if (view != null) {
					vertices[vf++] = ox + view.x(i);
					vertices[vf++] = oy + view.y(i);
					vertices[vf++] = oz + view.z(i);
					quadAttrs[qa++] = view.u(i);
					quadAttrs[qa++] = view.v(i);
					continue;
				}
				Vector3fc p = quad.position(i);
				quadAttrs[qa++] = UVPair.unpackU(quad.packedUV(i));
				quadAttrs[qa++] = UVPair.unpackV(quad.packedUV(i));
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

			Direction dir = view != null ? view.lightFace() : quad.direction();
			quadAttrs[qa++] = dir != null ? dir.getStepX() : 0;
			quadAttrs[qa++] = dir != null ? dir.getStepY() : 1;
			quadAttrs[qa++] = dir != null ? dir.getStepZ() : 0;

			var info = quad == null ? null : quad.materialInfo();
			ChunkSectionLayer layer = view != null ? view.chunkLayer() : info == null ? null : info.layer();
			int emission = view != null ? (view.emissive() ? 15 : 0) : info == null ? 0 : info.lightEmission() & 15;
			int matType = isFluid ? MAT_FLUID : layer == ChunkSectionLayer.TRANSLUCENT ? MAT_TRANSLUCENT
				: layer == ChunkSectionLayer.CUTOUT ? MAT_CUTOUT : MAT_SOLID;

			if (isFluid) {
				quadAttrs[qa - 2] += 4 * fluidId;
				if (fluidId == 106) emission = 15;
			} else if (view != null) {
				int skySum = 0;
				for (int i = 0; i < 4; i++) {
					skySum += (view.lightmap(i) >>> 16) & 0xFF;
				}
				skyLight = view.emissive() ? 0 : Math.min(15, (skySum + 32) >>> 6);
				// Axis components are integers in [-1,1]. Keep the 48-byte stride.
				quadAttrs[qa - 3] += 4 * (dir == Direction.UP ? material.top() : material.tile());
				quadAttrs[qa - 2] += 4 * material.id();
				emission = Math.max(emission, material.emission());
				if (material.id() >= 50 && material.id() <= 52) matType = MAT_TRANSLUCENT;
			}
			// Pack per-quad skylight (0..15) into normal.z using the same *4 integer encoding.
			quadAttrs[qa - 1] += 4 * (Math.max(0, Math.min(15, skyLight)));
			// Offset coplanar cutout overlays (e.g. grass_block_side_overlay) slightly outward along face normal
			// so Vulkan Ray Query hits the biome-tinted overlay before the base face.
			if (!isFluid && dir != null) {
				int axis = dir.getAxis().ordinal();
				int v0 = baseVertex * 3;
				float plane = vertices[v0 + axis];
				boolean planar = Math.abs(vertices[v0 + 3 + axis] - plane) < 1e-4f
					&& Math.abs(vertices[v0 + 6 + axis] - plane) < 1e-4f
					&& Math.abs(vertices[v0 + 9 + axis] - plane) < 1e-4f;
				if (planar) {
					byte dirOrd = (byte) dir.ordinal();
					int overlapCount = 0;
					for (int k = 0; k < blockFaceCount; k++) {
						if (blockFaceDirs[k] == dirOrd && Math.abs(blockFacePlanes[k] - plane) < 1e-4f) {
							overlapCount++;
						}
					}
					if (matType == MAT_CUTOUT && overlapCount > 0) {
						float nudge = 0.0005f * overlapCount;
						float nx = dir.getStepX() * nudge;
						float ny = dir.getStepY() * nudge;
						float nz = dir.getStepZ() * nudge;
						for (int i = 0; i < 4; i++) {
							int idx = v0 + i * 3;
							vertices[idx] += nx;
							vertices[idx + 1] += ny;
							vertices[idx + 2] += nz;
						}
					}
					if (blockFaceCount < blockFaceDirs.length) {
						blockFaceDirs[blockFaceCount] = dirOrd;
						blockFacePlanes[blockFaceCount] = plane;
						blockFaceCount++;
					}
				}
			}
			if (view != null) {
				int qColor = view.color(0);
				if (qColor != -1) {
					tintRgb = mulRgb(tintRgb, qColor);
				}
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

		private static int mulRgb(int a, int b) {
			int r = (((a >> 16) & 0xFF) * ((b >> 16) & 0xFF) + 127) / 255;
			int g = (((a >> 8) & 0xFF) * ((b >> 8) & 0xFF) + 127) / 255;
			int bl = ((a & 0xFF) * (b & 0xFF) + 127) / 255;
			return (r << 16) | (g << 8) | bl;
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
				return new ChunkMeshSnapshot(new Lamp[0], sectionPosLong, minBlockX, minBlockY, minBlockZ, null, null, null, 0);
			}
			return new ChunkMeshSnapshot(
				lamps.toArray(Lamp[]::new),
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

	public static void register() {
		ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
			synchronized (loaded) {
				loaded.computeIfAbsent(chunk.getPos().pack(), k -> new Object());
			}
		});
		ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
			ChunkPos pos = chunk.getPos();
			synchronized (loaded) {
				loaded.remove(pos.pack());
				if (LuminaPostPipeline.collectGeometry()) {
					BlasManager.unload(pos.x(), pos.z(), level.getMinSectionY(), level.getMaxSectionY());
				}
			}
		});
	}

	public static void beginSection(SectionPos sectionPos) {
		CURRENT.remove();
		if (!LuminaPostPipeline.collectGeometry()) return;
		Object generation;
		synchronized (loaded) {
			generation = loaded.get(ChunkPos.pack(sectionPos.x(), sectionPos.z()));
		}
		if (generation != null) CURRENT.set(new SectionBuilder(sectionPos, generation));
	}

	public static boolean isCollecting() {
		return CURRENT.get() != null;
	}

	public static void addQuad(float x, float y, float z, BakedQuad quad, boolean isFluid, int tintRgb, int skyLight) {
		SectionBuilder builder = CURRENT.get();
		if (builder == null || quad == null) {
			return;
		}
		builder.addQuad(x, y, z, quad, null, isFluid, tintRgb, skyLight);
	}

	public static void addIndigoQuad(float x, float y, float z, QuadView quad, int tintRgb) {
		SectionBuilder builder = CURRENT.get();
		if (builder != null) builder.addQuad(x, y, z, null, quad, false, tintRgb, 15);
	}

	public static void endSection() {
		SectionBuilder builder = CURRENT.get();
		if (builder == null) {
			return;
		}
		CURRENT.remove();
		ChunkMeshSnapshot snapshot = builder.buildSnapshot();
		synchronized (loaded) {
			if (LuminaPostPipeline.collectGeometry()
				&& loaded.get(ChunkPos.fromSectionNode(builder.sectionPosLong)) == builder.generation) {
				BlasManager.enqueueSectionUpdate(snapshot);
			}
		}
	}
}
