package com.luminavk.rt;

import com.luminavk.LuminaVkClient;
import com.luminavk.vulkan.LuminaVkContext;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.KHRBufferDeviceAddress;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import java.nio.LongBuffer;

/**
 * Dedicated VMA allocator with {@code VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT} enabled.
 *
 * <p>RenderPearl's default VMA allocator does not request buffer device addresses, which are
 * mandatory for {@code VK_KHR_acceleration_structure} vertex/index/instance/scratch buffers.
 */
public final class RtAllocator {
	private static boolean initialized;
	private static VkDevice device;
	private static long vmaAllocator;
	private static long minScratchOffsetAlignment = 256L;

	public static final class GpuBuffer {
		public final long buffer;
		public final long allocation;
		public final long deviceAddress;
		public final long mappedPtr;
		public final long size;

		GpuBuffer(long buffer, long allocation, long deviceAddress, long mappedPtr, long size) {
			this.buffer = buffer;
			this.allocation = allocation;
			this.deviceAddress = deviceAddress;
			this.mappedPtr = mappedPtr;
			this.size = size;
		}
	}

	private RtAllocator() {
	}

	public static boolean ensureInitialized() {
		if (initialized) {
			return vmaAllocator != 0L;
		}
		if (!LuminaVkContext.isRayTracingEnabled()) {
			return false;
		}
		VkDevice dev = LuminaVkContext.getVkDevice();
		VkPhysicalDevice phys = LuminaVkContext.getVkPhysicalDevice();
		VkInstance inst = LuminaVkContext.getVkInstance();
		if (dev == null || phys == null || inst == null) {
			return false;
		}

		device = dev;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			// Query acceleration structure alignment properties.
			VkPhysicalDeviceAccelerationStructurePropertiesKHR asProps =
				VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
			VkPhysicalDeviceProperties2 props2 = VkPhysicalDeviceProperties2.calloc(stack)
				.sType$Default()
				.pNext(asProps.address());
			VK11.vkGetPhysicalDeviceProperties2(phys, props2);
			long reportedAlign = asProps.minAccelerationStructureScratchOffsetAlignment();
			minScratchOffsetAlignment = Math.max(256L, reportedAlign);

			VmaVulkanFunctions funcs = VmaVulkanFunctions.calloc(stack).set(inst, dev);
			VmaAllocatorCreateInfo createInfo = VmaAllocatorCreateInfo.calloc(stack)
				.instance(inst)
				.physicalDevice(phys)
				.device(dev)
				.vulkanApiVersion(VK12.VK_API_VERSION_1_2)
				.flags(Vma.VMA_ALLOCATOR_CREATE_BUFFER_DEVICE_ADDRESS_BIT)
				.pVulkanFunctions(funcs);

			PointerBuffer pAlloc = stack.mallocPointer(1);
			int err = Vma.vmaCreateAllocator(createInfo, pAlloc);
			if (err != VK10.VK_SUCCESS) {
				LuminaVkClient.LOGGER.error("[LuminaVK][RT] vmaCreateAllocator(BDA) failed: {}", err);
				return false;
			}
			vmaAllocator = pAlloc.get(0);
			initialized = true;
			LuminaVkClient.LOGGER.info(
				"[LuminaVK][RT] RtAllocator initialized (vma=0x{}, minScratchAlign={})",
				Long.toHexString(vmaAllocator),
				minScratchOffsetAlignment
			);
			return true;
		}
	}

	public static GpuBuffer createBuffer(long size, int usage, int vmaUsage, boolean mapped, String debugName) {
		if (!ensureInitialized()) {
			throw new IllegalStateException("RtAllocator not initialized");
		}
		long allocSize = Math.max(16L, size);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkBufferCreateInfo bufInfo = VkBufferCreateInfo.calloc(stack)
				.sType$Default()
				.size(allocSize)
				.usage(usage)
				.sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);

			VmaAllocationCreateInfo allocCreate = VmaAllocationCreateInfo.calloc(stack)
				.usage(vmaUsage);
			if (mapped) {
				allocCreate.flags(Vma.VMA_ALLOCATION_CREATE_MAPPED_BIT);
			}

			LongBuffer pBuf = stack.mallocLong(1);
			PointerBuffer pAlloc = stack.mallocPointer(1);
			VmaAllocationInfo allocInfo = VmaAllocationInfo.calloc(stack);
			int err = Vma.vmaCreateBuffer(vmaAllocator, bufInfo, allocCreate, pBuf, pAlloc, allocInfo);
			if (err != VK10.VK_SUCCESS) {
				throw new IllegalStateException("vmaCreateBuffer(" + debugName + ", size=" + allocSize + ") failed: " + err);
			}

			long buffer = pBuf.get(0);
			long allocation = pAlloc.get(0);
			long mappedPtr = mapped ? allocInfo.pMappedData() : 0L;
			long bda = 0L;
			if ((usage & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0) {
				VkBufferDeviceAddressInfo bdaInfo = VkBufferDeviceAddressInfo.calloc(stack)
					.sType$Default()
					.buffer(buffer);
				if (device.getCapabilities().vkGetBufferDeviceAddress != 0L) {
					bda = VK12.vkGetBufferDeviceAddress(device, bdaInfo);
				} else {
					bda = KHRBufferDeviceAddress.vkGetBufferDeviceAddressKHR(device, bdaInfo);
				}
			}

			if (debugName != null && !debugName.isEmpty()) {
				setDebugObjectName(buffer, VK10.VK_OBJECT_TYPE_BUFFER, debugName, stack);
			}
			return new GpuBuffer(buffer, allocation, bda, mappedPtr, allocSize);
		}
	}

	public static GpuBuffer createMappedUploadBuffer(byte[] unused, long size, int usage, String debugName) {
		return createBuffer(size, usage, Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, true, debugName);
	}

	public static void flush(GpuBuffer buf, long offset, long size) {
		if (buf != null && vmaAllocator != 0L && size > 0L) {
			Vma.vmaFlushAllocation(vmaAllocator, buf.allocation, offset, size);
		}
	}

	public static void destroyBuffer(GpuBuffer buf) {
		if (buf != null && buf.buffer != 0L && vmaAllocator != 0L) {
			Vma.vmaDestroyBuffer(vmaAllocator, buf.buffer, buf.allocation);
		}
	}

	public static long alignUp(long value, long alignment) {
		long mask = alignment - 1L;
		return (value + mask) & ~mask;
	}

	public static long getMinScratchOffsetAlignment() {
		return minScratchOffsetAlignment;
	}

	public static VkDevice getDevice() {
		return device;
	}

	public static void setDebugObjectName(long handle, int objectType, String name, MemoryStack stack) {
		if (device == null || !device.getPhysicalDevice().getInstance().getCapabilities().VK_EXT_debug_utils) {
			return;
		}
		VkDebugUtilsObjectNameInfoEXT nameInfo = VkDebugUtilsObjectNameInfoEXT.calloc(stack)
			.sType$Default()
			.objectType(objectType)
			.objectHandle(handle)
			.pObjectName(stack.UTF8(name));
		EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device, nameInfo);
	}

	public static void writeFloats(GpuBuffer buf, float[] data) {
		MemoryUtil.memFloatBuffer(buf.mappedPtr, data.length).put(data);
		flush(buf, 0L, (long) data.length * Float.BYTES);
	}

	public static void writeInts(GpuBuffer buf, int[] data) {
		MemoryUtil.memIntBuffer(buf.mappedPtr, data.length).put(data);
		flush(buf, 0L, (long) data.length * Integer.BYTES);
	}

	public static void destroy() {
		if (!initialized) {
			return;
		}
		if (vmaAllocator != 0L) {
			Vma.vmaDestroyAllocator(vmaAllocator);
			vmaAllocator = 0L;
		}
		device = null;
		initialized = false;
		LuminaVkClient.LOGGER.info("[LuminaVK][RT] RtAllocator destroyed");
	}
}
