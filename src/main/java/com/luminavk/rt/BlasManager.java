package com.luminavk.rt;

import com.luminavk.LuminaVkClient;
import com.luminavk.rt.ChunkGeometryCollector.ChunkMeshSnapshot;
import com.luminavk.vulkan.LuminaVkContext;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.core.SectionPos;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryTrianglesDataKHR;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages per-section Bottom-Level Acceleration Structures (BLAS) with VMA + BDA buffers,
 * throttled per-frame builds, and deferred destruction to avoid destroying in-flight GPU resources.
 */
public final class BlasManager {
	private static final int MAX_BUILDS_PER_FRAME = 24;

	private static final int INPUT_BUFFER_USAGE =
		VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
			| KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

	private static final int AS_STORAGE_USAGE =
		KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private static final int SCRATCH_USAGE =
		VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private static final ConcurrentHashMap<Long, ChunkMeshSnapshot> pendingUpdates = new ConcurrentHashMap<>();
	private static final Map<Long, SectionBlas> activeBlases = new HashMap<>();
	private static final ConcurrentLinkedQueue<Long> unloaded = new ConcurrentLinkedQueue<>();
	private static final Deque<Runnable> retired = new ArrayDeque<>();
	private static final Deque<Deque<Runnable>> inFlight = new ArrayDeque<>();

	private static RtAllocator.GpuBuffer scratchBuffer;
	private static int totalTriangles;
	private static long revision;

	static long revision() {
		return revision;
	}

	public static final class SectionBlas {
		public final long sectionPosLong;
		public final int minBlockX;
		public final int minBlockY;
		public final int minBlockZ;
		public final int triangleCount;
		public final long blasHandle;
		public final long deviceAddress;
		final RtAllocator.GpuBuffer blasBuffer;
		final ChunkGeometryCollector.Lamp[] lamps;
		final RtAllocator.GpuBuffer quadAttrBuffer;

		SectionBlas(
			ChunkMeshSnapshot snapshot,
			long blasHandle,
			long deviceAddress,
			RtAllocator.GpuBuffer blasBuffer,
			RtAllocator.GpuBuffer quadAttrBuffer
		) {
			this.lamps = snapshot.lamps();
			this.sectionPosLong = snapshot.sectionPosLong();
			this.minBlockX = snapshot.minBlockX();
			this.minBlockY = snapshot.minBlockY();
			this.minBlockZ = snapshot.minBlockZ();
			this.triangleCount = snapshot.triangleCount();
			this.blasHandle = blasHandle;
			this.deviceAddress = deviceAddress;
			this.blasBuffer = blasBuffer;
			this.quadAttrBuffer = quadAttrBuffer;
		}
	}

	static void unload(int x, int z, int minY, int maxY) {
		for (int y = minY; y <= maxY; y++) {
			long key = SectionPos.asLong(x, y, z);
			pendingUpdates.remove(key);
			unloaded.add(key);
		}
	}

	private static void retireSection(long key) {
		SectionBlas old = activeBlases.remove(key);
		if (old != null) {
			totalTriangles -= old.triangleCount;
			revision++;
			retired.add(() -> destroySectionBlas(RtAllocator.getDevice(), old));
		}
	}

	// Batch releases behind the encoder fence, including builds recorded but not yet submitted.
	public static void flushRetired() {
		if (retired.isEmpty()) return;
		Deque<Runnable> batch = new ArrayDeque<>(retired);
		retired.clear();
		inFlight.add(batch);
		RenderSystem.queueFencedTask(() -> {
			if (inFlight.remove(batch)) batch.forEach(Runnable::run);
		});
	}

	private BlasManager() {
	}

	public static void enqueueSectionUpdate(ChunkMeshSnapshot snapshot) {
		if (snapshot == null) {
			return;
		}
		pendingUpdates.put(snapshot.sectionPosLong(), snapshot);
	}

	/**
	 * Processes up to {@link #MAX_BUILDS_PER_FRAME} dirty section BLAS builds on the active command buffer.
	 *
	 * @return number of BLAS builds recorded in this frame
	 */
	public static int processPendingBuilds(VkCommandBuffer cmd, MemoryStack stack) {
		for (Long key; (key = unloaded.poll()) != null;) retireSection(key);

		if (pendingUpdates.isEmpty() || !LuminaVkContext.isRayTracingEnabled() || !RtAllocator.ensureInitialized()) {
			return 0;
		}

		VkDevice device = RtAllocator.getDevice();
		int builtCount = 0;

		var iterator = pendingUpdates.entrySet().iterator();
		while (iterator.hasNext() && builtCount < MAX_BUILDS_PER_FRAME) {
			Map.Entry<Long, ChunkMeshSnapshot> entry = iterator.next();
			long key = entry.getKey();
			ChunkMeshSnapshot snapshot = pendingUpdates.remove(key);
			if (snapshot == null) {
				continue;
			}

			retireSection(key);

			if (snapshot.isEmpty()) {
				continue;
			}

			SectionBlas created = buildSectionBlas(device, cmd, stack, snapshot);
			if (created != null) {
				activeBlases.put(key, created);
				revision++;
				totalTriangles += created.triangleCount;
				builtCount++;
				// Barrier between consecutive builds reusing the shared scratch buffer.
				org.lwjgl.vulkan.VkMemoryBarrier.Buffer memBarrier =
					org.lwjgl.vulkan.VkMemoryBarrier.calloc(1, stack)
						.sType$Default()
						.srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(
							KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR
								| KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR
						);
				VK12.vkCmdPipelineBarrier(
					cmd,
					KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
					KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
					0,
					memBarrier, null, null
				);
			}
		}

		return builtCount;
	}

	private static SectionBlas buildSectionBlas(
		VkDevice device,
		VkCommandBuffer cmd,
		MemoryStack stack,
		ChunkMeshSnapshot snapshot
	) {
		int vertexCount = snapshot.vertices().length / 3;
		int triCount = snapshot.triangleCount();
		if (vertexCount <= 0 || triCount <= 0) {
			return null;
		}

		RtAllocator.GpuBuffer vtxBuf = null;
		RtAllocator.GpuBuffer idxBuf = null;
		RtAllocator.GpuBuffer attrBuf = null;
		RtAllocator.GpuBuffer asBuf = null;
		long blasHandle = VK10.VK_NULL_HANDLE;

		try {
			long vtxBytes = (long) snapshot.vertices().length * Float.BYTES;
			long idxBytes = (long) snapshot.indices().length * Integer.BYTES;
			long attrBytes = (long) snapshot.quadAttrs().length * Float.BYTES;

			vtxBuf = RtAllocator.createBuffer(vtxBytes, INPUT_BUFFER_USAGE, Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, true, null);
			RtAllocator.writeFloats(vtxBuf, snapshot.vertices());

			idxBuf = RtAllocator.createBuffer(idxBytes, INPUT_BUFFER_USAGE, Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, true, null);
			RtAllocator.writeInts(idxBuf, snapshot.indices());

			attrBuf = RtAllocator.createBuffer(attrBytes, INPUT_BUFFER_USAGE, Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, true, null);
			RtAllocator.writeFloats(attrBuf, snapshot.quadAttrs());

			VkAccelerationStructureGeometryTrianglesDataKHR triangles =
				VkAccelerationStructureGeometryTrianglesDataKHR.calloc(stack)
					.sType$Default()
					.vertexFormat(VK10.VK_FORMAT_R32G32B32_SFLOAT)
					.vertexStride(12L)
					.maxVertex(vertexCount - 1)
					.indexType(VK10.VK_INDEX_TYPE_UINT32);
			triangles.vertexData().deviceAddress(vtxBuf.deviceAddress);
			triangles.indexData().deviceAddress(idxBuf.deviceAddress);

			// flags=0 (non-opaque) enables candidate intersection alpha-testing for cutout leaves & translucent fluids.
			VkAccelerationStructureGeometryKHR.Buffer geometry =
				VkAccelerationStructureGeometryKHR.calloc(1, stack)
					.sType$Default()
					.geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR)
					.flags(0);
			geometry.geometry().triangles(triangles);

			VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo =
				VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack)
					.sType$Default()
					.type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
					.flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
					.mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
					.geometryCount(1)
					.pGeometries(geometry);

			VkAccelerationStructureBuildSizesInfoKHR sizeInfo =
				VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(
				device,
				KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
				buildInfo.get(0),
				stack.ints(triCount),
				sizeInfo
			);

			long asSize = sizeInfo.accelerationStructureSize();
			long scratchSize = RtAllocator.alignUp(sizeInfo.buildScratchSize(), RtAllocator.getMinScratchOffsetAlignment());
			ensureScratchBuffer(scratchSize);

			asBuf = RtAllocator.createBuffer(asSize, AS_STORAGE_USAGE, Vma.VMA_MEMORY_USAGE_GPU_ONLY, false, null);

			VkAccelerationStructureCreateInfoKHR createInfo =
				VkAccelerationStructureCreateInfoKHR.calloc(stack)
					.sType$Default()
					.buffer(asBuf.buffer)
					.offset(0L)
					.size(asSize)
					.type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);

			LongBuffer pHandle = stack.mallocLong(1);
			int err = KHRAccelerationStructure.vkCreateAccelerationStructureKHR(device, createInfo, null, pHandle);
			if (err != VK10.VK_SUCCESS) {
				throw new IllegalStateException("vkCreateAccelerationStructureKHR(BLAS) failed: " + err);
			}
			blasHandle = pHandle.get(0);

			buildInfo.get(0).dstAccelerationStructure(blasHandle);
			buildInfo.get(0).scratchData().deviceAddress(scratchBuffer.deviceAddress);

			VkAccelerationStructureBuildRangeInfoKHR.Buffer rangeInfo =
				VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack)
					.primitiveCount(triCount)
					.primitiveOffset(0)
					.firstVertex(0)
					.transformOffset(0);

			var pRangeInfos = stack.pointers(rangeInfo.address());
			KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cmd, buildInfo, pRangeInfos);

			VkAccelerationStructureDeviceAddressInfoKHR addrInfo =
				VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack)
					.sType$Default()
					.accelerationStructure(blasHandle);
			long blasAddr = KHRAccelerationStructure.vkGetAccelerationStructureDeviceAddressKHR(device, addrInfo);

			retireBuffer(vtxBuf);
			retireBuffer(idxBuf);
			return new SectionBlas(snapshot, blasHandle, blasAddr, asBuf, attrBuf);
		} catch (Throwable t) {
			LuminaVkClient.LOGGER.error("[LuminaVK][RT] Failed to build BLAS for section {}", snapshot.sectionPosLong(), t);
			if (blasHandle != VK10.VK_NULL_HANDLE) {
				KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device, blasHandle, null);
			}
			RtAllocator.destroyBuffer(asBuf);
			RtAllocator.destroyBuffer(vtxBuf);
			RtAllocator.destroyBuffer(idxBuf);
			RtAllocator.destroyBuffer(attrBuf);
			return null;
		}
	}

	private static void ensureScratchBuffer(long requiredSize) {
		if (scratchBuffer != null && scratchBuffer.size >= requiredSize) {
			return;
		}
		long newSize = Math.max(4L * 1024L * 1024L, requiredSize * 2L);
		var next = RtAllocator.createBuffer(newSize, SCRATCH_USAGE, Vma.VMA_MEMORY_USAGE_GPU_ONLY, false, "LuminaVK BLAS Scratch");
		if (scratchBuffer != null) retireBuffer(scratchBuffer);
		scratchBuffer = next;
	}

	private static void retireBuffer(RtAllocator.GpuBuffer buffer) {
		retired.add(() -> RtAllocator.destroyBuffer(buffer));
	}

	private static void destroySectionBlas(VkDevice device, SectionBlas blas) {
		if (blas.blasHandle != VK10.VK_NULL_HANDLE) {
			KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device, blas.blasHandle, null);
		}
		RtAllocator.destroyBuffer(blas.blasBuffer);
		RtAllocator.destroyBuffer(blas.quadAttrBuffer);
	}

	public static Collection<SectionBlas> getActiveBlases() {
		return activeBlases.values();
	}

	public static int getActiveBlasCount() {
		return activeBlases.size();
	}

	public static int getTotalTriangleCount() {
		return totalTriangles;
	}

	public static int getPendingBuildCount() {
		return pendingUpdates.size();
	}

	public static void clearAll() {
		revision++;
		pendingUpdates.clear();
		unloaded.clear();
		for (SectionBlas blas : activeBlases.values()) {
			retired.add(() -> destroySectionBlas(RtAllocator.getDevice(), blas));
		}
		activeBlases.clear();
		totalTriangles = 0;
	}

	public static void destroy() {
		pendingUpdates.clear();
		unloaded.clear();
		VkDevice device = RtAllocator.getDevice();
		if (device != null) {
			VK12.vkDeviceWaitIdle(device);
			for (SectionBlas blas : activeBlases.values()) {
				destroySectionBlas(device, blas);
			}
			retired.forEach(Runnable::run);
			retired.clear();
			for (var batch : inFlight) batch.forEach(Runnable::run);
			inFlight.clear();
		}
		activeBlases.clear();
		totalTriangles = 0;
		if (scratchBuffer != null) {
			RtAllocator.destroyBuffer(scratchBuffer);
			scratchBuffer = null;
		}
	}
}
