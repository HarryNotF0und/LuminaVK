package com.luminavk.rt;

import com.luminavk.LuminaVkClient;
import com.luminavk.vulkan.LuminaVkContext;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryInstancesDataKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Collection;

/**
 * Manages a 3-slot ring-buffered Top-Level Acceleration Structure (TLAS) rebuilt each frame
 * using camera-relative double-precision section transforms.
 */
public final class TlasManager {
	private static final int FRAMES_IN_FLIGHT = 3;
	static final int MAX_INSTANCES = 16384;
	private static final double MAX_DISTANCE_SQ = 256.0 * 256.0;

	private static final int INSTANCE_BUFFER_USAGE =
		VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT
			| KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;

	private static final int AS_STORAGE_USAGE =
		KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private static final int SCRATCH_USAGE =
		VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
			| VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private static final Slot[] slots = new Slot[FRAMES_IN_FLIGHT];
	private static boolean initialized;
	private static RtAllocator.GpuBuffer tiles;
	private static final LightGrid lights = new LightGrid();
	private static int lastInstanceCount;

	private static final class Slot {
		RtAllocator.GpuBuffer instanceBuffer;
		RtAllocator.GpuBuffer attrAddrBuffer;
		RtAllocator.GpuBuffer tlasBuffer;
		RtAllocator.GpuBuffer scratchBuffer;
		long tlasHandle;
		long revision;
		Vec3 camera;
		long lightTick = Long.MIN_VALUE;
		int instanceCount;
	}

	private TlasManager() {
	}

	private static boolean ensureInitialized(MemoryStack stack) {
		if (initialized) {
			return true;
		}
		if (!LuminaVkContext.isRayTracingEnabled() || !RtAllocator.ensureInitialized()) {
			return false;
		}

		VkDevice device = RtAllocator.getDevice();
		long instBytes = (long) MAX_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF;

		// Query worst-case TLAS size for MAX_INSTANCES.
		VkAccelerationStructureGeometryInstancesDataKHR instData =
			VkAccelerationStructureGeometryInstancesDataKHR.calloc(stack)
				.sType$Default()
				.arrayOfPointers(false);
		VkAccelerationStructureGeometryKHR.Buffer geom =
			VkAccelerationStructureGeometryKHR.calloc(1, stack)
				.sType$Default()
				.geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geom.geometry().instances(instData);

		VkAccelerationStructureBuildGeometryInfoKHR buildInfo =
			VkAccelerationStructureBuildGeometryInfoKHR.calloc(stack)
				.sType$Default()
				.type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
				.flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
				.mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.geometryCount(1)
				.pGeometries(geom);

		VkAccelerationStructureBuildSizesInfoKHR sizeInfo =
			VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
		KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR(
			device,
			KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
			buildInfo,
			stack.ints(MAX_INSTANCES),
			sizeInfo
		);

		long tlasBytes = sizeInfo.accelerationStructureSize();
		long scratchBytes = RtAllocator.alignUp(sizeInfo.buildScratchSize(), RtAllocator.getMinScratchOffsetAlignment());

		for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
			Slot s = new Slot();
			s.instanceBuffer = RtAllocator.createBuffer(
				instBytes, INSTANCE_BUFFER_USAGE, Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, true, "LuminaVK TLAS Instances " + i
			);
			s.attrAddrBuffer = RtAllocator.createBuffer(
				LightGrid.BYTES,
				VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
				Vma.VMA_MEMORY_USAGE_CPU_TO_GPU,
				true,
				"LuminaVK QuadAttrAddrTable " + i
			);
			s.tlasBuffer = RtAllocator.createBuffer(
				tlasBytes, AS_STORAGE_USAGE, Vma.VMA_MEMORY_USAGE_GPU_ONLY, false, "LuminaVK TLAS Buffer " + i
			);
			s.scratchBuffer = RtAllocator.createBuffer(
				scratchBytes, SCRATCH_USAGE, Vma.VMA_MEMORY_USAGE_GPU_ONLY, false, "LuminaVK TLAS Scratch " + i
			);

			VkAccelerationStructureCreateInfoKHR createInfo =
				VkAccelerationStructureCreateInfoKHR.calloc(stack)
					.sType$Default()
					.buffer(s.tlasBuffer.buffer)
					.offset(0L)
					.size(tlasBytes)
					.type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR);

			LongBuffer pHandle = stack.mallocLong(1);
			int err = KHRAccelerationStructure.vkCreateAccelerationStructureKHR(device, createInfo, null, pHandle);
			if (err != VK10.VK_SUCCESS) {
				throw new IllegalStateException("vkCreateAccelerationStructureKHR(TLAS) failed: " + err);
			}
			s.tlasHandle = pHandle.get(0);
			RtAllocator.setDebugObjectName(
				s.tlasHandle, KHRAccelerationStructure.VK_OBJECT_TYPE_ACCELERATION_STRUCTURE_KHR, "LuminaVK TLAS", stack
			);
			slots[i] = s;
		}

		tiles = BlockMaterial.upload(SCRATCH_USAGE);
		initialized = true;
		LuminaVkClient.LOGGER.info(
			"[LuminaVK][RT] TlasManager initialized (maxInstances={}, tlasSize={} KB, scratchSize={} KB)",
			MAX_INSTANCES,
			tlasBytes / 1024L,
			scratchBytes / 1024L
		);
		return true;
	}

	/**
	 * Rebuilds the TLAS for the given in-flight slot and returns its handle, or {@code VK_NULL_HANDLE}
	 * if no section BLAS instances are currently available.
	 */
	public static long buildForFrame(VkCommandBuffer cmd, MemoryStack stack, int slotIndex, Vec3 camPos) {
		Collection<BlasManager.SectionBlas> blases = BlasManager.getActiveBlases();
		if (blases.isEmpty() || !ensureInitialized(stack)) {
			lastInstanceCount = 0;
			return VK10.VK_NULL_HANDLE;
		}

		Slot slot = slots[Math.floorMod(slotIndex, FRAMES_IN_FLIGHT)];
		var level = net.minecraft.client.Minecraft.getInstance().level;
		long tick = level == null ? 0 : level.getGameTime();
		ByteBuffer attrAddrBytes = MemoryUtil.memByteBuffer(slot.attrAddrBuffer.mappedPtr, LightGrid.BYTES);
		// Instance transforms are camera-relative. Rotation alone does not invalidate them.
		if (slot.revision == BlasManager.revision() && camPos.equals(slot.camera)) {
			if (slot.lightTick != tick) {
				lights.begin();
				for (var blas : blases)
					for (var lamp : blas.lamps) lights.add(attrAddrBytes, camPos, lamp);
				lights.addEntities(attrAddrBytes, camPos);
				lights.finish(attrAddrBytes, tiles.deviceAddress);
				RtAllocator.flush(slot.attrAddrBuffer, LightGrid.OFFSET, LightGrid.BYTES - LightGrid.OFFSET);
				slot.lightTick = tick;
			}
			lastInstanceCount = slot.instanceCount;
			return slot.tlasHandle;
		}
		ByteBuffer instBytes = MemoryUtil.memByteBuffer(
			slot.instanceBuffer.mappedPtr,
			MAX_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF
		);


		lights.begin();
		int count = 0;
		// Disjoint distance tiers ensure nearby sections are always included before distant ones.
		double[] tierMinSq = { -1.0, 64.0 * 64.0, 128.0 * 128.0 };
		double[] tierMaxSq = { 64.0 * 64.0, 128.0 * 128.0, MAX_DISTANCE_SQ };
		for (int tier = 0; tier < tierMaxSq.length && count < MAX_INSTANCES; tier++) {
			double minSq = tierMinSq[tier];
			double maxSq = tierMaxSq[tier];
			for (BlasManager.SectionBlas blas : blases) {
				if (count >= MAX_INSTANCES) {
					break;
				}
				double dx = (blas.minBlockX + 8.0) - camPos.x;
				double dy = (blas.minBlockY + 8.0) - camPos.y;
				double dz = (blas.minBlockZ + 8.0) - camPos.z;
				double distSq = dx * dx + dy * dy + dz * dz;
				if (distSq <= minSq || distSq > maxSq) {
					continue;
				}

				int offset = count * VkAccelerationStructureInstanceKHR.SIZEOF;
				// VkTransformMatrixKHR (row-major 3x4 = 48 bytes)
				instBytes.putFloat(offset, 1.0f);
				instBytes.putFloat(offset + 4, 0.0f);
				instBytes.putFloat(offset + 8, 0.0f);
				instBytes.putFloat(offset + 12, (float) (blas.minBlockX - camPos.x));

				instBytes.putFloat(offset + 16, 0.0f);
				instBytes.putFloat(offset + 20, 1.0f);
				instBytes.putFloat(offset + 24, 0.0f);
				instBytes.putFloat(offset + 28, (float) (blas.minBlockY - camPos.y));

				instBytes.putFloat(offset + 32, 0.0f);
				instBytes.putFloat(offset + 36, 0.0f);
				instBytes.putFloat(offset + 40, 1.0f);
				instBytes.putFloat(offset + 44, (float) (blas.minBlockZ - camPos.z));

				// instanceCustomIndex (24 bits) | mask (8 bits)
				instBytes.putInt(offset + 48, (0xFF << 24) | (count & 0x00FFFFFF));
				// instanceShaderBindingTableRecordOffset (24 bits) | flags (8 bits)
				int flags = KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR;
				instBytes.putInt(offset + 52, (flags << 24));
				// accelerationStructureReference (uint64_t)
				instBytes.putLong(offset + 56, blas.deviceAddress);
				// Record matching BDA to per-section QuadAttr buffer indexed by instanceCustomIndex.
				if (distSq < 10000.0)
					for (var lamp : blas.lamps) lights.add(attrAddrBytes, camPos, lamp);
				attrAddrBytes.putLong(count * Long.BYTES, blas.quadAttrBuffer.deviceAddress);
				count++;
			}
		}

		lastInstanceCount = count;
		if (count == 0) {
			return VK10.VK_NULL_HANDLE;
		}

		RtAllocator.flush(slot.instanceBuffer, 0L, (long) count * VkAccelerationStructureInstanceKHR.SIZEOF);
		lights.addEntities(attrAddrBytes, camPos);
		slot.lightTick = tick;
		lights.finish(attrAddrBytes, tiles.deviceAddress);
		RtAllocator.flush(slot.attrAddrBuffer, 0L, LightGrid.BYTES);

		VkAccelerationStructureGeometryInstancesDataKHR instData =
			VkAccelerationStructureGeometryInstancesDataKHR.calloc(stack)
				.sType$Default()
				.arrayOfPointers(false);
		instData.data().deviceAddress(slot.instanceBuffer.deviceAddress);

		VkAccelerationStructureGeometryKHR.Buffer geom =
			VkAccelerationStructureGeometryKHR.calloc(1, stack)
				.sType$Default()
				.geometryType(KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geom.geometry().instances(instData);

		VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo =
			VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack)
				.sType$Default()
				.type(KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
				.flags(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
				.mode(KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.dstAccelerationStructure(slot.tlasHandle)
				.geometryCount(1)
				.pGeometries(geom);
		buildInfo.get(0).scratchData().deviceAddress(slot.scratchBuffer.deviceAddress);

		VkAccelerationStructureBuildRangeInfoKHR.Buffer rangeInfo =
			VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack)
				.primitiveCount(count)
				.primitiveOffset(0)
				.firstVertex(0)
				.transformOffset(0);

		KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR(cmd, buildInfo, stack.pointers(rangeInfo.address()));
		slot.revision = BlasManager.revision();
		slot.camera = camPos;
		slot.instanceCount = count;
		return slot.tlasHandle;
	}

	public static long getAttrAddrBuffer(int slotIndex) {
		Slot s = slots[Math.floorMod(slotIndex, FRAMES_IN_FLIGHT)];
		return s != null && s.attrAddrBuffer != null ? s.attrAddrBuffer.buffer : VK10.VK_NULL_HANDLE;
	}

	public static long getAttrAddrBufferSize() {
		return LightGrid.BYTES;
	}

	public static int getLastInstanceCount() {
		return lastInstanceCount;
	}

	public static void destroy() {
		if (!initialized) {
			return;
		}
		VkDevice device = RtAllocator.getDevice();
		if (device != null) {
			VK12.vkDeviceWaitIdle(device);
		}
		for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
			Slot s = slots[i];
			if (s == null) {
				continue;
			}
			if (s.tlasHandle != VK10.VK_NULL_HANDLE && device != null) {
				KHRAccelerationStructure.vkDestroyAccelerationStructureKHR(device, s.tlasHandle, null);
			}
			RtAllocator.destroyBuffer(s.instanceBuffer);
			RtAllocator.destroyBuffer(s.attrAddrBuffer);
			RtAllocator.destroyBuffer(s.tlasBuffer);
			RtAllocator.destroyBuffer(s.scratchBuffer);
			slots[i] = null;
		}
		lastInstanceCount = 0;
		RtAllocator.destroyBuffer(tiles);
		tiles = null;
		initialized = false;
		LuminaVkClient.LOGGER.info("[LuminaVK][RT] TlasManager destroyed");
	}
}
