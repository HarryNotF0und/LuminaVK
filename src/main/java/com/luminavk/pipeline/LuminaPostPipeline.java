package com.luminavk.pipeline;

import com.luminavk.LuminaVkClient;
import com.luminavk.dlss.DlssMode;
import com.luminavk.dlss.StreamlineBridge;
import com.luminavk.mixin.VulkanCommandEncoderAccessor;
import com.luminavk.rt.BlasManager;
import com.luminavk.rt.RtAllocator;
import com.luminavk.rt.TlasManager;
import com.luminavk.vulkan.LuminaVkContext;
import com.luminavk.vulkan.shader.SpirvCompiler;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.util.vma.VmaAllocationInfo;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.KHRAccelerationStructure;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

/**
 * Custom Vulkan compute post-processing + hardware ray-query pipeline executing right before UI rendering.
 *
 * <p>Passes:
 * <ol>
 *   <li>{@code BlasManager.processPendingBuilds} + {@code TlasManager.buildForFrame}</li>
 *   <li>{@code motion_vectors.comp} -> {@code RG16F} full-resolution motion vectors (Stage 4 DLSS & Nsight)</li>
 *   <li>{@code ray_query.comp}      -> {@code RGBA16F} RT shadows + single-bounce GI + reflection (ping-pong denoised)</li>
 *   <li>{@code bloom_extract.comp}  -> {@code RGBA16F} half-resolution bright pass</li>
 *   <li>{@code bloom_blur.comp}     -> separable 9-tap Gaussian blur (H then V)</li>
 *   <li>{@code post_final.comp}     -> RT lighting fusion, aerial perspective, bloom, Lumina Lottes tonemapping</li>
 *   <li>{@code vkCmdBlitImage}      -> copies {@code postOutputImage} back into vanilla {@code mainRenderTarget}</li>
 * </ol>
 */
public final class LuminaPostPipeline {
	private static final int FRAMES_IN_FLIGHT = 3;
	private static final int WORKGROUP_SIZE = 8;

	private static volatile boolean enabled = true;
	private static volatile boolean rayTracingPassEnabled = true;
	private static boolean initialized;
	private static volatile boolean failedPermanently;

	private static VkDevice device;
	private static long vma;

	private static long linearSampler;
	private static long nearestSampler;

	private static long mvSetLayout;
	private static long mvPipelineLayout;
	private static long mvPipeline;

	private static long rtSetLayout;
	private static long rtPipelineLayout;
	private static long rtPipeline;

	private static long extractSetLayout;
	private static long extractPipelineLayout;
	private static long extractPipeline;

	private static long blurSetLayout;
	private static long blurPipelineLayout;
	private static long blurPipeline;

	private static long finalSetLayout;
	private static long finalPipelineLayout;
	private static long finalPipeline;

	private static long descriptorPool;

	private static final long[] uboBuffers = new long[FRAMES_IN_FLIGHT];
	private static final long[] uboAllocations = new long[FRAMES_IN_FLIGHT];
	private static final long[] uboMappedPtrs = new long[FRAMES_IN_FLIGHT];

	private static final long[] mvSets = new long[FRAMES_IN_FLIGHT];
	private static final long[] rtSets = new long[FRAMES_IN_FLIGHT];
	private static final long[] extractSets = new long[FRAMES_IN_FLIGHT];
	private static final long[] blurHSets = new long[FRAMES_IN_FLIGHT];
	private static final long[] blurVSets = new long[FRAMES_IN_FLIGHT];
	private static final long[] finalSets = new long[FRAMES_IN_FLIGHT];

	private static int displayWidth;
	private static int displayHeight;
	private static int targetWidth;
	private static int targetHeight;
	private static int bloomWidth;
	private static int bloomHeight;
	private static DlssMode activeDlssMode = DlssMode.OFF;
	private static int lastDlssStatus = StreamlineBridge.SL_STATUS_FALLBACK;
	private static boolean needsLayoutInit;
	private static long renderedFrameCount;

	private static ManagedImage motionVectorsImage;
	private static ManagedImage skyLut;
	private static final ManagedImage[] rtLightImages = new ManagedImage[2];
	private static ManagedImage bloomBrightImage;
	private static ManagedImage bloomTempImage;
	private static ManagedImage bloomFinalImage;
	private static ManagedImage postOutputImage;
	private static ManagedImage dlssOutputImage;

	private static final class ManagedImage {
		long image;
		long allocation;
		long view;
		int format;
		int width;
		int height;
	}

	private LuminaPostPipeline() {
	}

	public static boolean isEnabled() {
		return enabled && !failedPermanently;
	}

	public static boolean collectGeometry() {
		return enabled && rayTracingPassEnabled && !failedPermanently && LuminaVkContext.isRayTracingEnabled();
	}

	public static boolean isRayTracingPassEnabled() {
		return rayTracingPassEnabled;
	}

	public static void configure(boolean post, boolean rt) {
		boolean wasCollecting = collectGeometry();
		enabled = post;
		rayTracingPassEnabled = rt;
		if (wasCollecting == collectGeometry()) return;
		FrameMotionState.resetHistory();
		if (wasCollecting) {
			BlasManager.clearAll();
			BlasManager.flushRetired();
		} else {
			var mc = net.minecraft.client.Minecraft.getInstance();
			if (mc != null && mc.level != null) mc.levelExtractor.allChanged();
		}
	}

	public static long getMotionVectorsImage() {
		return motionVectorsImage != null ? motionVectorsImage.image : VK10.VK_NULL_HANDLE;
	}

	public static long getMotionVectorsImageView() {
		return motionVectorsImage != null ? motionVectorsImage.view : VK10.VK_NULL_HANDLE;
	}

	public static long getRenderedFrameCount() {
		return renderedFrameCount;
	}

	public static int getTargetWidth() {
		return targetWidth;
	}

	public static int getTargetHeight() {
		return targetHeight;
	}

	public static int getDisplayWidth() {
		return displayWidth;
	}

	public static int getDisplayHeight() {
		return displayHeight;
	}

	public static int getLastDlssStatus() {
		return lastDlssStatus;
	}

	public static void execute(RenderTarget mainTarget, LevelRenderState levelState) {
		if (!enabled || failedPermanently || mainTarget == null) {
			return;
		}
		VulkanDevice vkDev = LuminaVkContext.getVulkanDevice();
		if (vkDev == null) {
			return;
		}
		if (!(mainTarget.getColorTexture() instanceof VulkanGpuTexture colorTex)
			|| !(mainTarget.getDepthTexture() instanceof VulkanGpuTexture depthTex)
			|| !(mainTarget.getColorTextureView() instanceof VulkanGpuTextureView colorView)
			|| !(mainTarget.getDepthTextureView() instanceof VulkanGpuTextureView depthView)) {
			return;
		}

		int dispW = mainTarget.width;
		int dispH = mainTarget.height;
		if (dispW <= 0 || dispH <= 0) {
			return;
		}
		DlssMode dlssMode = DlssMode.getActiveMode();
		int[] renderSize = StreamlineBridge.getOptimalRenderSize(dlssMode, dispW, dispH);
		int width = renderSize[0];
		int height = renderSize[1];

		try {
			if (!initialized) {
				initialize(vkDev);
			}
			if (dispW != displayWidth || dispH != displayHeight
				|| width != targetWidth || height != targetHeight
				|| dlssMode != activeDlssMode) {
				recreateImages(vkDev, dispW, dispH, width, height, dlssMode);
			}

			FrameMotionState.updateLevelState(levelState);

			if (!(RenderSystem.getDevice().createCommandEncoder() instanceof FrontendCommandEncoder frontendEncoder)
				|| !(frontendEncoder.backend() instanceof VulkanCommandEncoder vkEncoder)) {
				return;
			}
			VkCommandBuffer cmd = ((VulkanCommandEncoderAccessor) vkEncoder).luminavk$commandBuffer();
			int slot = (int) (FrameMotionState.getFrameIndex() % FRAMES_IN_FLIGHT);
			int rtCurr = (int) (renderedFrameCount & 1L);
			int rtPrev = rtCurr ^ 1;

			// Update std140 FrameUBO for this in-flight slot.
			ByteBuffer uboBuf = MemoryUtil.memByteBuffer(uboMappedPtrs[slot], FrameMotionState.UBO_SIZE_BYTES);
			FrameMotionState.writeUniformBuffer(uboBuf);
			Vma.vmaFlushAllocation(vma, uboAllocations[slot], 0L, FrameMotionState.UBO_SIZE_BYTES);

			try (MemoryStack stack = MemoryStack.stackPush()) {
				// First frame after init/resize: transition newly created VMA images UNDEFINED -> GENERAL.
				if (needsLayoutInit) {
					transitionToGeneral(cmd, stack, motionVectorsImage);
					transitionToGeneral(cmd, stack, skyLut);
					clearNeutral(cmd, stack, skyLut);
					transitionToGeneral(cmd, stack, rtLightImages[0]);
					transitionToGeneral(cmd, stack, rtLightImages[1]);
					transitionToGeneral(cmd, stack, bloomBrightImage);
					transitionToGeneral(cmd, stack, bloomTempImage);
					transitionToGeneral(cmd, stack, bloomFinalImage);
					transitionToGeneral(cmd, stack, postOutputImage);
					transitionToGeneral(cmd, stack, dlssOutputImage);
					clearNeutral(cmd, stack, rtLightImages[0]);
					clearNeutral(cmd, stack, rtLightImages[1]);
					needsLayoutInit = false;
				}

				// Ensure vanilla LevelRenderer writes are visible.
				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 0. Build pending chunk section BLASes and rebuild frame TLAS.
				long tlasHandle = VK10.VK_NULL_HANDLE;
				if (rayTracingPassEnabled && rtPipeline != VK10.VK_NULL_HANDLE && LuminaVkContext.isRayTracingEnabled()) {
					int built = BlasManager.processPendingBuilds(cmd, stack);
					if (built > 0) {
						asBuildBarrier(cmd, stack);
					}
					tlasHandle = TlasManager.buildForFrame(cmd, stack, slot, FrameMotionState.getCurrCamPos());
					if (tlasHandle != VK10.VK_NULL_HANDLE) {
						asBuildToShaderBarrier(cmd, stack);
					}
				}

				// Update descriptor sets for the current mainRenderTarget views & ping-pong RT targets.
				updateDescriptorSets(slot, rtCurr, rtPrev, colorView.vkImageView(), depthView.vkImageView(), tlasHandle, stack);

				// Motion vectors and the 128 x 65 active texels of the sky LUT.
				VK12.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, mvPipeline);
				VK12.vkCmdBindDescriptorSets(
					cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, mvPipelineLayout, 0,
					stack.longs(mvSets[slot]), null
				);
				VK12.vkCmdDispatch(cmd, divUp(Math.max(128, width), WORKGROUP_SIZE), divUp(Math.max(65, height), WORKGROUP_SIZE), 1);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 2. Hardware Ray Query lighting pass (or clear to neutral white when TLAS is empty).
				if (tlasHandle != VK10.VK_NULL_HANDLE && rtPipeline != VK10.VK_NULL_HANDLE) {
					VK12.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, rtPipeline);
					VK12.vkCmdBindDescriptorSets(
						cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, rtPipelineLayout, 0,
						stack.longs(rtSets[slot]), null
					);
					VK12.vkCmdDispatch(cmd, divUp(width, WORKGROUP_SIZE), divUp(height, WORKGROUP_SIZE), 1);
				} else {
					clearNeutral(cmd, stack, rtLightImages[rtCurr]);
				}

				VulkanCommandEncoder.memoryBarrier(cmd, stack);
				// 3. Bloom extract (half res, RGBA16F)
				VK12.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, extractPipeline);
				VK12.vkCmdBindDescriptorSets(
					cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, extractPipelineLayout, 0,
					stack.longs(extractSets[slot]), null
				);
				VK12.vkCmdDispatch(cmd, divUp(bloomWidth, WORKGROUP_SIZE), divUp(bloomHeight, WORKGROUP_SIZE), 1);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 4a. Bloom blur horizontal
				ByteBuffer pushBuf = stack.malloc(16);
				pushBuf.putFloat(0, 1.0f);
				pushBuf.putFloat(4, 0.0f);
				pushBuf.putFloat(8, 1.0f / bloomWidth);
				pushBuf.putFloat(12, 1.0f / bloomHeight);

				VK12.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, blurPipeline);
				VK12.vkCmdBindDescriptorSets(
					cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, blurPipelineLayout, 0,
					stack.longs(blurHSets[slot]), null
				);
				VK12.vkCmdPushConstants(cmd, blurPipelineLayout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushBuf);
				VK12.vkCmdDispatch(cmd, divUp(bloomWidth, WORKGROUP_SIZE), divUp(bloomHeight, WORKGROUP_SIZE), 1);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 4b. Bloom blur vertical
				pushBuf.putFloat(0, 0.0f);
				pushBuf.putFloat(4, 1.0f);
				VK12.vkCmdBindDescriptorSets(
					cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, blurPipelineLayout, 0,
					stack.longs(blurVSets[slot]), null
				);
				VK12.vkCmdPushConstants(cmd, blurPipelineLayout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, pushBuf);
				VK12.vkCmdDispatch(cmd, divUp(bloomWidth, WORKGROUP_SIZE), divUp(bloomHeight, WORKGROUP_SIZE), 1);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 5. Final post-process (RT fusion + aerial perspective + bloom + Lumina tonemap)
				VK12.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, finalPipeline);
				VK12.vkCmdBindDescriptorSets(
					cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, finalPipelineLayout, 0,
					stack.longs(finalSets[slot]), null
				);
				VK12.vkCmdDispatch(cmd, divUp(width, WORKGROUP_SIZE), divUp(height, WORKGROUP_SIZE), 1);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);

				// 6. Optional Streamline DLSS evaluation (with Vulkan layout barriers) + Blit back to swapchain/mainTarget.
				boolean usedDlssOutput = false;
				if (dlssMode != DlssMode.OFF) {
					transitionImageLayout(
						cmd, stack,
						postOutputImage.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
						VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
						VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_SHADER_READ_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
					);
					transitionImageLayout(
						cmd, stack,
						depthTex.vkImage(), VK10.VK_IMAGE_ASPECT_DEPTH_BIT,
						VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
						VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT | VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_SHADER_READ_BIT,
						VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT | VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
					);
					transitionImageLayout(
						cmd, stack,
						motionVectorsImage.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
						VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
						VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_SHADER_READ_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
					);

					lastDlssStatus = StreamlineBridge.evaluateDlss(
						cmd.address(),
						postOutputImage.image, postOutputImage.view,
						depthTex.vkImage(), depthView.vkImageView(),
						motionVectorsImage.image, motionVectorsImage.view,
						dlssOutputImage.image, dlssOutputImage.view,
						width, height, dispW, dispH,
						dlssMode,
						FrameMotionState.isResetThisFrame(),
						(int) (FrameMotionState.getFrameIndex() & 0x7FFFFFFFL),
						CameraJitter.getCurrJitterPxX(),
						CameraJitter.getCurrJitterPxY(),
						0.05f,
						FrameMotionState.getDepthFar(),
						FrameMotionState.getFovYRadians(),
						FrameMotionState.getInvCurrViewProjArray(),
						FrameMotionState.getPrevViewProjArray()
					);
					usedDlssOutput = (lastDlssStatus == StreamlineBridge.SL_STATUS_OK);

					transitionImageLayout(
						cmd, stack,
						postOutputImage.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
						VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK10.VK_IMAGE_LAYOUT_GENERAL,
						VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_TRANSFER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
						VK10.VK_PIPELINE_STAGE_TRANSFER_BIT | VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
					);
					transitionImageLayout(
						cmd, stack,
						depthTex.vkImage(), VK10.VK_IMAGE_ASPECT_DEPTH_BIT,
						VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK10.VK_IMAGE_LAYOUT_GENERAL,
						VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
						VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
					);
					transitionImageLayout(
						cmd, stack,
						motionVectorsImage.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
						VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK10.VK_IMAGE_LAYOUT_GENERAL,
						VK10.VK_ACCESS_SHADER_READ_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
						VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
					);
				}

				long srcImage = usedDlssOutput ? dlssOutputImage.image : postOutputImage.image;
				int srcW = usedDlssOutput ? dispW : width;
				int srcH = usedDlssOutput ? dispH : height;
				int filter = (srcW == dispW && srcH == dispH) ? VK10.VK_FILTER_NEAREST : VK10.VK_FILTER_LINEAR;

				VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
				region.srcSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
				region.srcOffsets(0).set(0, 0, 0);
				region.srcOffsets(1).set(srcW, srcH, 1);
				region.dstSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
				region.dstOffsets(0).set(0, 0, 0);
				region.dstOffsets(1).set(dispW, dispH, 1);

				VK12.vkCmdBlitImage(
					cmd,
					srcImage, VK10.VK_IMAGE_LAYOUT_GENERAL,
					colorTex.vkImage(), VK10.VK_IMAGE_LAYOUT_GENERAL,
					region,
					filter
				);

				VulkanCommandEncoder.memoryBarrier(cmd, stack);
			}

			BlasManager.flushRetired();
			FrameMotionState.endFrame();
			renderedFrameCount++;
		} catch (Throwable t) {
			failedPermanently = true;
			BlasManager.clearAll();
			LuminaVkClient.LOGGER.error("[LuminaVK] Post-processing/RT pipeline failed and has been disabled", t);
		}
	}

	private static void initialize(VulkanDevice vkDev) {
		device = vkDev.vkDevice();
		vma = vkDev.vma();

		try (MemoryStack stack = MemoryStack.stackPush()) {
			linearSampler = createSampler(stack, VK10.VK_FILTER_LINEAR);
			nearestSampler = createSampler(stack, VK10.VK_FILTER_NEAREST);

			// Motion vectors: 0=depth, 1=FrameUBO, 2=outMV
			mvSetLayout = createDescriptorSetLayout(stack,
				new int[]{
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
					VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
					VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
					VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
				});
			mvPipelineLayout = createPipelineLayout(stack, mvSetLayout, 0);
			mvPipeline = createComputePipeline(stack, mvPipelineLayout, "/assets/luminavk/shaders/motion_vectors.comp");

			// Hardware ray query: 0=color, 1=depth, 2=mv, 3=historyRT, 4=FrameUBO, 5=TLAS, 6=outRT, 7=blockAtlas, 8=instanceAttrAddrs
			if (LuminaVkContext.isRayTracingEnabled()) {
				rtSetLayout = createDescriptorSetLayout(stack,
					new int[]{
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
						VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
						KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR,
						VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
						VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
						VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
					});
				rtPipelineLayout = createPipelineLayout(stack, rtSetLayout, 0);
				rtPipeline = createComputePipeline(stack, rtPipelineLayout, "/assets/luminavk/shaders/ray_query.comp");
			}

			// Bloom extract: 0=color, 1=outBloomBright
			extractSetLayout = createDescriptorSetLayout(stack,
				new int[]{VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER});
			extractPipelineLayout = createPipelineLayout(stack, extractSetLayout, 0);
			extractPipeline = createComputePipeline(stack, extractPipelineLayout, "/assets/luminavk/shaders/bloom_extract.comp");

			// Bloom blur: 0=src, 1=dst, push constants = 16 bytes
			blurSetLayout = createDescriptorSetLayout(stack,
				new int[]{VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE});
			blurPipelineLayout = createPipelineLayout(stack, blurSetLayout, 16);
			blurPipeline = createComputePipeline(stack, blurPipelineLayout, "/assets/luminavk/shaders/bloom_blur.comp");

			// Post final: 0=color, 1=depth, 2=bloom, 3=FrameUBO, 4=outFinal, 5=uRTLighting
			finalSetLayout = createDescriptorSetLayout(stack,
				new int[]{
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
					VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
					VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
					VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
				});
			finalPipelineLayout = createPipelineLayout(stack, finalSetLayout, 0);
			finalPipeline = createComputePipeline(stack, finalPipelineLayout, "/assets/luminavk/shaders/post_final.comp");

			VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(5, stack);
			poolSizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(FRAMES_IN_FLIGHT * 20);
			poolSizes.get(1).type(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(FRAMES_IN_FLIGHT * 4);
			poolSizes.get(2).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(FRAMES_IN_FLIGHT * 8);
			poolSizes.get(3).type(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(FRAMES_IN_FLIGHT * 2);
			poolSizes.get(4).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(FRAMES_IN_FLIGHT * 2);

			VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
				.sType$Default()
				.maxSets(FRAMES_IN_FLIGHT * 6)
				.pPoolSizes(poolSizes);
			LongBuffer pPool = stack.mallocLong(1);
			checkVk(VK12.vkCreateDescriptorPool(device, poolInfo, null, pPool), "vkCreateDescriptorPool");
			descriptorPool = pPool.get(0);

			for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
				createUboBuffer(i, stack);
				mvSets[i] = allocateDescriptorSet(mvSetLayout, stack);
				if (rtSetLayout != VK10.VK_NULL_HANDLE) {
					rtSets[i] = allocateDescriptorSet(rtSetLayout, stack);
				}
				extractSets[i] = allocateDescriptorSet(extractSetLayout, stack);
				blurHSets[i] = allocateDescriptorSet(blurSetLayout, stack);
				blurVSets[i] = allocateDescriptorSet(blurSetLayout, stack);
				finalSets[i] = allocateDescriptorSet(finalSetLayout, stack);
			}
		}

		initialized = true;
		LuminaVkClient.LOGGER.info(
			"[LuminaVK] Post-processing pipeline initialized (rayQueryPipeline={}, {} frames in flight)",
			rtPipeline != VK10.VK_NULL_HANDLE,
			FRAMES_IN_FLIGHT
		);
	}

	private static void recreateImages(VulkanDevice vkDev, int dispW, int dispH, int width, int height, DlssMode mode) {
		vkDev.graphicsQueue().waitIdle();
		destroyImages();

		displayWidth = dispW;
		displayHeight = dispH;
		targetWidth = width;
		targetHeight = height;
		activeDlssMode = mode;
		bloomWidth = Math.max(1, width / 2);
		bloomHeight = Math.max(1, height / 2);

		int usage = VK10.VK_IMAGE_USAGE_STORAGE_BIT
			| VK10.VK_IMAGE_USAGE_SAMPLED_BIT
			| VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT
			| VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;

		motionVectorsImage = createManagedImage(VK10.VK_FORMAT_R16G16_SFLOAT, width, height, usage, "LuminaVK MotionVectors RG16F");
		rtLightImages[0] = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, width, height, usage, "LuminaVK RTLighting 0");
		skyLut = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, 128, 128, usage, "LuminaVK Sky View");
		rtLightImages[1] = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, width, height, usage, "LuminaVK RTLighting 1");
		bloomBrightImage = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, bloomWidth, bloomHeight, usage, "LuminaVK BloomBright");
		bloomTempImage = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, bloomWidth, bloomHeight, usage, "LuminaVK BloomTemp");
		bloomFinalImage = createManagedImage(VK10.VK_FORMAT_R16G16B16A16_SFLOAT, bloomWidth, bloomHeight, usage, "LuminaVK BloomFinal");
		postOutputImage = createManagedImage(VK10.VK_FORMAT_R8G8B8A8_UNORM, width, height, usage, "LuminaVK PostOutput");
		dlssOutputImage = createManagedImage(VK10.VK_FORMAT_R8G8B8A8_UNORM, dispW, dispH, usage, "LuminaVK DLSS Output");
		needsLayoutInit = true;
		FrameMotionState.resetHistory();

		LuminaVkClient.LOGGER.info(
			"[LuminaVK] Recreated targets: render={}x{} -> display={}x{} (bloom={}x{}, dlssMode={}, hwDLSS={})",
			width,
			height,
			dispW,
			dispH,
			bloomWidth,
			bloomHeight,
			mode,
			StreamlineBridge.isHardwareDlssActive()
		);
	}

	private static ManagedImage createManagedImage(int format, int width, int height, int usage, String debugName) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageCreateInfo imgInfo = VkImageCreateInfo.calloc(stack)
				.sType$Default()
				.imageType(VK10.VK_IMAGE_TYPE_2D)
				.format(format)
				.mipLevels(1)
				.arrayLayers(1)
				.samples(VK10.VK_SAMPLE_COUNT_1_BIT)
				.tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
				.usage(usage)
				.sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
				.initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
			imgInfo.extent().set(width, height, 1);

			VmaAllocationCreateInfo allocInfo = VmaAllocationCreateInfo.calloc(stack)
				.usage(Vma.VMA_MEMORY_USAGE_GPU_ONLY);

			LongBuffer pImage = stack.mallocLong(1);
			PointerBuffer pAlloc = stack.mallocPointer(1);
			checkVk(Vma.vmaCreateImage(vma, imgInfo, allocInfo, pImage, pAlloc, null), "vmaCreateImage(" + debugName + ")");

			long image = pImage.get(0);
			long alloc = pAlloc.get(0);

			VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
				.sType$Default()
				.image(image)
				.viewType(VK10.VK_IMAGE_VIEW_TYPE_2D)
				.format(format);
			viewInfo.subresourceRange()
				.aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
				.baseMipLevel(0)
				.levelCount(1)
				.baseArrayLayer(0)
				.layerCount(1);

			LongBuffer pView = stack.mallocLong(1);
			checkVk(VK12.vkCreateImageView(device, viewInfo, null, pView), "vkCreateImageView(" + debugName + ")");

			setDebugObjectName(image, VK10.VK_OBJECT_TYPE_IMAGE, debugName, stack);

			ManagedImage managed = new ManagedImage();
			managed.image = image;
			managed.allocation = alloc;
			managed.view = pView.get(0);
			managed.format = format;
			managed.width = width;
			managed.height = height;
			return managed;
		}
	}

	private static void updateDescriptorSets(
		int slot,
		int rtCurr,
		int rtPrev,
		long colorView,
		long depthView,
		long tlasHandle,
		MemoryStack stack
	) {
		VkDescriptorImageInfo.Buffer colorInfo = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(colorView).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer depthInfo = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(nearestSampler).imageView(depthView).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer mvOutInfo = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(motionVectorsImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer mvSampleInfo = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(nearestSampler).imageView(motionVectorsImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer rtCurrOut = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(rtLightImages[rtCurr].view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer rtCurrSample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(nearestSampler).imageView(rtLightImages[rtCurr].view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer rtPrevSample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(rtLightImages[rtPrev].view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomBrightOut = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(bloomBrightImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomBrightSample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(bloomBrightImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomTempOut = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(bloomTempImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomTempSample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(bloomTempImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomFinalOut = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(bloomFinalImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer bloomFinalSample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(bloomFinalImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer postOutInfo = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(postOutputImage.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorBufferInfo.Buffer uboInfo = VkDescriptorBufferInfo.calloc(1, stack)
			.buffer(uboBuffers[slot]).offset(0L).range(FrameMotionState.UBO_SIZE_BYTES);

		long attrAddrBuf = TlasManager.getAttrAddrBuffer(slot);
		boolean writeRt = (tlasHandle != VK10.VK_NULL_HANDLE
			&& attrAddrBuf != VK10.VK_NULL_HANDLE
			&& rtSets[slot] != VK10.VK_NULL_HANDLE);
		VkDescriptorImageInfo.Buffer skyOut = VkDescriptorImageInfo.calloc(1, stack)
			.imageView(skyLut.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		VkDescriptorImageInfo.Buffer skySample = VkDescriptorImageInfo.calloc(1, stack)
			.sampler(linearSampler).imageView(skyLut.view).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
		int writeCount = writeRt ? 29 : 19;
		VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(writeCount, stack);
		int idx = 0;

		writeImg(writes.get(idx++), mvSets[slot], 3, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, skyOut);
		writeImg(writes.get(idx++), mvSets[slot], 4, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, colorInfo);
		writeImg(writes.get(idx++), finalSets[slot], 6, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, skySample);
		writeImg(writes.get(idx++), extractSets[slot], 2, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, rtCurrSample);
		writeImg(writes.get(idx++), mvSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, depthInfo);
		writeBuf(writes.get(idx++), mvSets[slot], 1, uboInfo);
		writeImg(writes.get(idx++), mvSets[slot], 2, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, mvOutInfo);
		// Bloom extract set (0,1)
		writeImg(writes.get(idx++), extractSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, colorInfo);
		writeImg(writes.get(idx++), extractSets[slot], 1, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, bloomBrightOut);
		// Bloom blur H set (0,1)
		writeImg(writes.get(idx++), blurHSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, bloomBrightSample);
		writeImg(writes.get(idx++), blurHSets[slot], 1, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, bloomTempOut);
		// Bloom blur V set (0,1)
		writeImg(writes.get(idx++), blurVSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, bloomTempSample);
		writeImg(writes.get(idx++), blurVSets[slot], 1, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, bloomFinalOut);
		// Final post set (0,1,2,3,4,5)
		writeImg(writes.get(idx++), finalSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, colorInfo);
		writeImg(writes.get(idx++), finalSets[slot], 1, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, depthInfo);
		writeImg(writes.get(idx++), finalSets[slot], 2, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, bloomFinalSample);
		writeBuf(writes.get(idx++), finalSets[slot], 3, uboInfo);
		writeImg(writes.get(idx++), finalSets[slot], 4, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, postOutInfo);
		writeImg(writes.get(idx++), finalSets[slot], 5, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, rtCurrSample);

		if (writeRt) {
			long atlasView = resolveBlockAtlasView(colorView);
			VkDescriptorImageInfo.Buffer atlasInfo = VkDescriptorImageInfo.calloc(1, stack)
				.sampler(nearestSampler).imageView(atlasView).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
			VkDescriptorBufferInfo.Buffer attrTableInfo = VkDescriptorBufferInfo.calloc(1, stack)
				.buffer(attrAddrBuf).offset(0L).range(TlasManager.getAttrAddrBufferSize());

			VkWriteDescriptorSetAccelerationStructureKHR asWrite =
				VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
					.sType$Default()
					.pAccelerationStructures(stack.longs(tlasHandle));

			writeImg(writes.get(idx++), rtSets[slot], 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, colorInfo);
			writeImg(writes.get(idx++), rtSets[slot], 1, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, depthInfo);
			writeImg(writes.get(idx++), rtSets[slot], 2, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, mvSampleInfo);
			writeImg(writes.get(idx++), rtSets[slot], 3, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, rtPrevSample);
			writeBuf(writes.get(idx++), rtSets[slot], 4, uboInfo);
			writes.get(idx++)
				.sType$Default()
				.pNext(asWrite.address())
				.dstSet(rtSets[slot])
				.dstBinding(5)
				.descriptorCount(1)
				.descriptorType(KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR);
			writeImg(writes.get(idx++), rtSets[slot], 6, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, rtCurrOut);
			writeImg(writes.get(idx++), rtSets[slot], 7, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, atlasInfo);
			writeImg(writes.get(idx++), rtSets[slot], 9, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, skySample);
			writes.get(idx++)
				.sType$Default()
				.dstSet(rtSets[slot])
				.dstBinding(8)
				.descriptorCount(1)
				.descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
				.pBufferInfo(attrTableInfo);
		}

		VK12.vkUpdateDescriptorSets(device, writes, null);
	}

	private static long resolveBlockAtlasView(long fallbackView) {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.getTextureManager() == null) {
				return fallbackView;
			}
			TextureHandle handle = mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
			if (handle != null && handle.textureView() instanceof VulkanGpuTextureView vkView && !vkView.isClosed()) {
				return vkView.vkImageView();
			}
		} catch (Throwable ignored) {
		}
		return fallbackView;
	}

	private static void writeImg(VkWriteDescriptorSet w, long set, int binding, int type, VkDescriptorImageInfo.Buffer info) {
		w.sType$Default()
			.dstSet(set)
			.dstBinding(binding)
			.descriptorCount(1)
			.descriptorType(type)
			.pImageInfo(info);
	}

	private static void writeBuf(VkWriteDescriptorSet w, long set, int binding, VkDescriptorBufferInfo.Buffer info) {
		w.sType$Default()
			.dstSet(set)
			.dstBinding(binding)
			.descriptorCount(1)
			.descriptorType(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
			.pBufferInfo(info);
	}

	private static void transitionImageLayout(
		VkCommandBuffer cmd,
		MemoryStack stack,
		long image,
		int aspectMask,
		int oldLayout,
		int newLayout,
		int srcAccess,
		int dstAccess,
		int srcStage,
		int dstStage
	) {
		VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.oldLayout(oldLayout)
			.newLayout(newLayout)
			.srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
			.dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
			.image(image)
			.srcAccessMask(srcAccess)
			.dstAccessMask(dstAccess);
		barrier.subresourceRange()
			.aspectMask(aspectMask)
			.baseMipLevel(0)
			.levelCount(1)
			.baseArrayLayer(0)
			.layerCount(1);
		VK12.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
	}

	private static void transitionToGeneral(VkCommandBuffer cmd, MemoryStack stack, ManagedImage img) {
		transitionImageLayout(
			cmd, stack, img.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
			VK10.VK_IMAGE_LAYOUT_UNDEFINED, VK10.VK_IMAGE_LAYOUT_GENERAL,
			0, VK10.VK_ACCESS_SHADER_WRITE_BIT | VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
			VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
			VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK10.VK_PIPELINE_STAGE_TRANSFER_BIT
		);
	}

	private static void clearNeutral(VkCommandBuffer cmd, MemoryStack stack, ManagedImage img) {
		VkClearColorValue clearVal = VkClearColorValue.calloc(stack);
		// Zero distance marks an invalid history sample and bypasses RT compositing.
		clearVal.float32(3, 0.0f);
		VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack)
			.aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
			.baseMipLevel(0)
			.levelCount(1)
			.baseArrayLayer(0)
			.layerCount(1);
		VK12.vkCmdClearColorImage(cmd, img.image, VK10.VK_IMAGE_LAYOUT_GENERAL, clearVal, range);
	}

	private static void asBuildBarrier(VkCommandBuffer cmd, MemoryStack stack) {
		VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
			.dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
		VK12.vkCmdPipelineBarrier(
			cmd,
			KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
			KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
			0,
			barrier, null, null
		);
	}

	private static void asBuildToShaderBarrier(VkCommandBuffer cmd, MemoryStack stack) {
		VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.srcAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
			.dstAccessMask(KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK10.VK_ACCESS_SHADER_READ_BIT);
		VK12.vkCmdPipelineBarrier(
			cmd,
			KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
			VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
			0,
			barrier, null, null
		);
	}

	private static long createSampler(MemoryStack stack, int filter) {
		VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
			.sType$Default()
			.magFilter(filter)
			.minFilter(filter)
			.mipmapMode(VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
			.addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
			.addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
			.addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
			.maxLod(0.0f);
		LongBuffer pSampler = stack.mallocLong(1);
		checkVk(VK12.vkCreateSampler(device, info, null, pSampler), "vkCreateSampler");
		return pSampler.get(0);
	}

	private static long createDescriptorSetLayout(MemoryStack stack, int[] descriptorTypes) {
		VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(descriptorTypes.length, stack);
		for (int i = 0; i < descriptorTypes.length; i++) {
			bindings.get(i)
				.binding(i)
				.descriptorType(descriptorTypes[i])
				.descriptorCount(1)
				.stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
		}
		VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
			.sType$Default()
			.pBindings(bindings);
		LongBuffer pLayout = stack.mallocLong(1);
		checkVk(VK12.vkCreateDescriptorSetLayout(device, info, null, pLayout), "vkCreateDescriptorSetLayout");
		return pLayout.get(0);
	}

	private static long createPipelineLayout(MemoryStack stack, long setLayout, int pushConstantSize) {
		VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
			.sType$Default()
			.pSetLayouts(stack.longs(setLayout));
		if (pushConstantSize > 0) {
			VkPushConstantRange.Buffer range = VkPushConstantRange.calloc(1, stack)
				.stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
				.offset(0)
				.size(pushConstantSize);
			info.pPushConstantRanges(range);
		}
		LongBuffer pLayout = stack.mallocLong(1);
		checkVk(VK12.vkCreatePipelineLayout(device, info, null, pLayout), "vkCreatePipelineLayout");
		return pLayout.get(0);
	}

	private static long createComputePipeline(MemoryStack stack, long pipelineLayout, String shaderPath) {
		long module = SpirvCompiler.compileComputeShaderModule(device, shaderPath);
		try {
			VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack)
				.sType$Default()
				.layout(pipelineLayout);
			info.stage()
				.sType$Default()
				.stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
				.module(module)
				.pName(stack.UTF8("main"));
			LongBuffer pPipeline = stack.mallocLong(1);
			checkVk(VK12.vkCreateComputePipelines(device, VK10.VK_NULL_HANDLE, info, null, pPipeline), "vkCreateComputePipelines(" + shaderPath + ")");
			return pPipeline.get(0);
		} finally {
			VK12.vkDestroyShaderModule(device, module, null);
		}
	}

	private static void createUboBuffer(int slot, MemoryStack stack) {
		VkBufferCreateInfo bufInfo = VkBufferCreateInfo.calloc(stack)
			.sType$Default()
			.size(FrameMotionState.UBO_SIZE_BYTES)
			.usage(VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT)
			.sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);

		VmaAllocationCreateInfo allocCreate = VmaAllocationCreateInfo.calloc(stack)
			.usage(Vma.VMA_MEMORY_USAGE_CPU_TO_GPU)
			.flags(Vma.VMA_ALLOCATION_CREATE_MAPPED_BIT);

		LongBuffer pBuf = stack.mallocLong(1);
		PointerBuffer pAlloc = stack.mallocPointer(1);
		VmaAllocationInfo allocInfo = VmaAllocationInfo.calloc(stack);
		checkVk(Vma.vmaCreateBuffer(vma, bufInfo, allocCreate, pBuf, pAlloc, allocInfo), "vmaCreateBuffer(FrameUBO)");

		uboBuffers[slot] = pBuf.get(0);
		uboAllocations[slot] = pAlloc.get(0);
		uboMappedPtrs[slot] = allocInfo.pMappedData();
	}

	private static long allocateDescriptorSet(long setLayout, MemoryStack stack) {
		VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
			.sType$Default()
			.descriptorPool(descriptorPool)
			.pSetLayouts(stack.longs(setLayout));
		LongBuffer pSet = stack.mallocLong(1);
		checkVk(VK12.vkAllocateDescriptorSets(device, info, pSet), "vkAllocateDescriptorSets");
		return pSet.get(0);
	}

	private static void setDebugObjectName(long handle, int objectType, String name, MemoryStack stack) {
		if (!device.getPhysicalDevice().getInstance().getCapabilities().VK_EXT_debug_utils) {
			return;
		}
		VkDebugUtilsObjectNameInfoEXT nameInfo = VkDebugUtilsObjectNameInfoEXT.calloc(stack)
			.sType$Default()
			.objectType(objectType)
			.objectHandle(handle)
			.pObjectName(stack.UTF8(name));
		EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device, nameInfo);
	}

	public static void destroy() {
		if (!initialized) {
			TlasManager.destroy();
			BlasManager.destroy();
			RtAllocator.destroy();
			return;
		}
		VulkanDevice vkDev = LuminaVkContext.getVulkanDevice();
		if (vkDev != null) {
			vkDev.graphicsQueue().waitIdle();
		} else if (device != null) {
			VK12.vkDeviceWaitIdle(device);
		}

		TlasManager.destroy();
		BlasManager.destroy();
		RtAllocator.destroy();

		destroyImages();

		if (device != null) {
			for (int i = 0; i < FRAMES_IN_FLIGHT; i++) {
				if (uboBuffers[i] != 0L && vma != 0L) {
					Vma.vmaDestroyBuffer(vma, uboBuffers[i], uboAllocations[i]);
				}
				uboBuffers[i] = 0L;
				uboAllocations[i] = 0L;
				uboMappedPtrs[i] = 0L;
				rtSets[i] = 0L;
			}
			destroyDescriptorPool();
			destroyPipeline(mvPipeline, mvPipelineLayout, mvSetLayout);
			destroyPipeline(rtPipeline, rtPipelineLayout, rtSetLayout);
			destroyPipeline(extractPipeline, extractPipelineLayout, extractSetLayout);
			destroyPipeline(blurPipeline, blurPipelineLayout, blurSetLayout);
			destroyPipeline(finalPipeline, finalPipelineLayout, finalSetLayout);
			mvPipeline = mvPipelineLayout = mvSetLayout = 0L;
			rtPipeline = rtPipelineLayout = rtSetLayout = 0L;
			extractPipeline = extractPipelineLayout = extractSetLayout = 0L;
			blurPipeline = blurPipelineLayout = blurSetLayout = 0L;
			finalPipeline = finalPipelineLayout = finalSetLayout = 0L;

			if (linearSampler != 0L) {
				VK12.vkDestroySampler(device, linearSampler, null);
				linearSampler = 0L;
			}
			if (nearestSampler != 0L) {
				VK12.vkDestroySampler(device, nearestSampler, null);
				nearestSampler = 0L;
			}
		}

		device = null;
		vma = 0L;
		displayWidth = 0;
		displayHeight = 0;
		targetWidth = 0;
		targetHeight = 0;
		bloomWidth = 0;
		bloomHeight = 0;
		initialized = false;
		LuminaVkClient.LOGGER.info("[LuminaVK] Post-processing & RT pipeline destroyed");
	}

	private static void destroyDescriptorPool() {
		if (descriptorPool != 0L) {
			VK12.vkDestroyDescriptorPool(device, descriptorPool, null);
			descriptorPool = 0L;
		}
	}

	private static void destroyPipeline(long pipeline, long pipelineLayout, long setLayout) {
		if (pipeline != 0L) {
			VK12.vkDestroyPipeline(device, pipeline, null);
		}
		if (pipelineLayout != 0L) {
			VK12.vkDestroyPipelineLayout(device, pipelineLayout, null);
		}
		if (setLayout != 0L) {
			VK12.vkDestroyDescriptorSetLayout(device, setLayout, null);
		}
	}

	private static void destroyImages() {
		motionVectorsImage = destroyImage(motionVectorsImage);
		skyLut = destroyImage(skyLut);
		rtLightImages[0] = destroyImage(rtLightImages[0]);
		rtLightImages[1] = destroyImage(rtLightImages[1]);
		bloomBrightImage = destroyImage(bloomBrightImage);
		bloomTempImage = destroyImage(bloomTempImage);
		bloomFinalImage = destroyImage(bloomFinalImage);
		postOutputImage = destroyImage(postOutputImage);
		dlssOutputImage = destroyImage(dlssOutputImage);
	}

	private static ManagedImage destroyImage(ManagedImage img) {
		if (img == null) {
			return null;
		}
		if (img.view != 0L && device != null) {
			VK12.vkDestroyImageView(device, img.view, null);
		}
		if (img.image != 0L && vma != 0L) {
			Vma.vmaDestroyImage(vma, img.image, img.allocation);
		}
		return null;
	}

	private static int divUp(int value, int divisor) {
		return (value + divisor - 1) / divisor;
	}

	private static void checkVk(int result, String op) {
		if (result != VK10.VK_SUCCESS) {
			throw new IllegalStateException(op + " failed with VkResult=" + result);
		}
	}
}
