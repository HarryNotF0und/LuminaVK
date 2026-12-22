#include "luminavk_streamline.h"

#include <windows.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <string>
#include <unordered_set>
#include <vector>

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
  #include <vulkan/vulkan.h>
  #include <sl.h>
  #include <sl_consts.h>
  #include <sl_core_api.h>
  #include <sl_dlss.h>
  #include <sl_helpers_vk.h>
#endif

namespace {

bool g_initialized = false;
bool g_deviceBound = false;
bool g_streamlineActive = false;

uint64_t g_vkInstance = 0;
uint64_t g_vkPhysicalDevice = 0;
uint64_t g_vkDevice = 0;
uint32_t g_graphicsQueueFamily = 0;
uint32_t g_graphicsQueueIndex = 0;

std::string g_backendInfo = "LuminaVK Streamline Bridge (uninitialized)";
std::string g_instanceExtsCsv;
std::string g_deviceExtsCsv;

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
HMODULE g_slModule = nullptr;
PFun_slInit* g_slInit = nullptr;
PFun_slShutdown* g_slShutdown = nullptr;
PFun_slGetFeatureRequirements* g_slGetFeatureRequirements = nullptr;
PFun_slSetVulkanInfo* g_slSetVulkanInfo = nullptr;
PFun_slGetFeatureFunction* g_slGetFeatureFunction = nullptr;
PFun_slGetNewFrameToken* g_slGetNewFrameToken = nullptr;
PFun_slSetConstants* g_slSetConstants = nullptr;
PFun_slSetTagForFrame* g_slSetTagForFrame = nullptr;
PFun_slEvaluateFeature* g_slEvaluateFeature = nullptr;
PFun_slDLSSGetOptimalSettings* g_slDLSSGetOptimalSettings = nullptr;
PFun_slDLSSSetOptions* g_slDLSSSetOptions = nullptr;

std::wstring g_pluginDirW;

void slLogCallback(sl::LogType type, const char* msg) {
    const char* tag = (type == sl::LogType::eError) ? "ERROR"
                    : (type == sl::LogType::eWarn)  ? "WARN"
                                                    : "INFO";
    std::fprintf(stdout, "[Streamline/%s] %s\n", tag, msg ? msg : "");
    std::fflush(stdout);
}

std::wstring utf8ToWide(const char* s) {
    if (!s || !*s) return L"";
    int n = MultiByteToWideChar(CP_UTF8, 0, s, -1, nullptr, 0);
    if (n <= 1) return L"";
    std::wstring out(static_cast<size_t>(n - 1), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s, -1, out.data(), n);
    return out;
}

bool fileExistsW(const std::wstring& path) {
    DWORD attr = GetFileAttributesW(path.c_str());
    return attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

bool tryLoadInterposer(const char* sdkDirUtf8) {
    std::vector<std::wstring> candidates;
    if (sdkDirUtf8 && *sdkDirUtf8) {
        std::wstring d = utf8ToWide(sdkDirUtf8);
        if (!d.empty()) {
            candidates.push_back(d);
            candidates.push_back(d + L"\\bin\\x64");
        }
    }
    wchar_t cwd[MAX_PATH] = {};
    if (GetCurrentDirectoryW(MAX_PATH, cwd) > 0) {
        std::wstring cw(cwd);
        candidates.push_back(cw + L"\\streamline");
        candidates.push_back(cw);
        candidates.push_back(cw + L"\\..\\native\\third_party\\streamline\\bin\\x64");
    }

    for (const auto& dir : candidates) {
        std::wstring dll = dir + L"\\sl.interposer.dll";
        if (!fileExistsW(dll)) {
            continue;
        }
        SetDllDirectoryW(dir.c_str());
        HMODULE mod = LoadLibraryW(dll.c_str());
        SetDllDirectoryW(nullptr);
        if (!mod) {
            std::fprintf(stdout, "[Streamline/WARN] Found %ls but LoadLibraryW failed (err=%lu)\n", dll.c_str(), GetLastError());
            std::fflush(stdout);
            continue;
        }

        g_slModule = mod;
        g_pluginDirW = dir;
        g_slInit = reinterpret_cast<PFun_slInit*>(GetProcAddress(mod, "slInit"));
        g_slShutdown = reinterpret_cast<PFun_slShutdown*>(GetProcAddress(mod, "slShutdown"));
        g_slGetFeatureRequirements = reinterpret_cast<PFun_slGetFeatureRequirements*>(GetProcAddress(mod, "slGetFeatureRequirements"));
        g_slSetVulkanInfo = reinterpret_cast<PFun_slSetVulkanInfo*>(GetProcAddress(mod, "slSetVulkanInfo"));
        g_slGetFeatureFunction = reinterpret_cast<PFun_slGetFeatureFunction*>(GetProcAddress(mod, "slGetFeatureFunction"));
        g_slGetNewFrameToken = reinterpret_cast<PFun_slGetNewFrameToken*>(GetProcAddress(mod, "slGetNewFrameToken"));
        g_slSetConstants = reinterpret_cast<PFun_slSetConstants*>(GetProcAddress(mod, "slSetConstants"));
        g_slSetTagForFrame = reinterpret_cast<PFun_slSetTagForFrame*>(GetProcAddress(mod, "slSetTagForFrame"));
        g_slEvaluateFeature = reinterpret_cast<PFun_slEvaluateFeature*>(GetProcAddress(mod, "slEvaluateFeature"));

        bool ok = g_slInit && g_slShutdown && g_slGetFeatureRequirements && g_slSetVulkanInfo
               && g_slGetFeatureFunction && g_slGetNewFrameToken && g_slSetConstants
               && g_slSetTagForFrame && g_slEvaluateFeature;
        if (!ok) {
            FreeLibrary(mod);
            g_slModule = nullptr;
            continue;
        }
        std::fprintf(stdout, "[Streamline/INFO] Loaded sl.interposer.dll from %ls\n", dir.c_str());
        std::fflush(stdout);
        return true;
    }
    return false;
}

sl::DLSSMode toSlDlssMode(int32_t mode) {
    switch (mode) {
        case DLSS_MODE_DLAA:              return sl::DLSSMode::eDLAA;
        case DLSS_MODE_QUALITY:           return sl::DLSSMode::eMaxQuality;
        case DLSS_MODE_BALANCED:          return sl::DLSSMode::eBalanced;
        case DLSS_MODE_PERFORMANCE:       return sl::DLSSMode::eMaxPerformance;
        case DLSS_MODE_ULTRA_PERFORMANCE: return sl::DLSSMode::eUltraPerformance;
        default:                          return sl::DLSSMode::eOff;
    }
}

void setIdentityMatrix(sl::float4x4& m) {
    for (int r = 0; r < 4; ++r) {
        m.row[r] = sl::float4(r == 0 ? 1.f : 0.f, r == 1 ? 1.f : 0.f, r == 2 ? 1.f : 0.f, r == 3 ? 1.f : 0.f);
    }
}
#endif

void copyCsv(const std::string& src, char* dst, int32_t dstSize) {
    if (!dst || dstSize <= 0) {
        return;
    }
    const size_t n = std::min(src.size(), static_cast<size_t>(dstSize - 1));
    if (n > 0) {
        std::memcpy(dst, src.data(), n);
    }
    dst[n] = '\0';
}

float scaleFactorForMode(int32_t mode) {
    switch (mode) {
        case DLSS_MODE_OFF:
        case DLSS_MODE_DLAA:
            return 1.0f;
        case DLSS_MODE_QUALITY:
            return 0.6666667f;
        case DLSS_MODE_BALANCED:
            return 0.58f;
        case DLSS_MODE_PERFORMANCE:
            return 0.50f;
        case DLSS_MODE_ULTRA_PERFORMANCE:
            return 0.3333333f;
        default:
            return 1.0f;
    }
}

int32_t alignEven(int32_t v) {
    if (v <= 2) {
        return 2;
    }
    return (v + 1) & ~1;
}

} // namespace

LVK_SL_API int32_t sl_init(const char* appName, uint32_t appVersion, const char* sdkDirUtf8) {
    (void)appName;
    (void)appVersion;

    g_initialized = true;
    g_instanceExtsCsv.clear();
    g_deviceExtsCsv.clear();

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
    if (!tryLoadInterposer(sdkDirUtf8)) {
        g_streamlineActive = false;
        g_backendInfo = "sl.interposer.dll not found -> Vulkan Linear Upscale fallback";
        return SL_STATUS_FALLBACK;
    }

    const wchar_t* pluginPaths[] = { g_pluginDirW.c_str() };
    static const sl::Feature kFeatures[] = {
        sl::kFeatureDLSS
    };

    sl::Preferences pref{};
    pref.showConsole = false;
    pref.logLevel = sl::LogLevel::eDefault;
    pref.pathsToPlugins = pluginPaths;
    pref.numPathsToPlugins = 1;
    pref.pathToLogsAndData = nullptr;
    pref.logMessageCallback = slLogCallback;
    pref.flags = sl::PreferenceFlags::eDisableCLStateTracking
               | sl::PreferenceFlags::eUseManualHooking
               | sl::PreferenceFlags::eUseFrameBasedResourceTagging
               | sl::PreferenceFlags::eDisableDebugText;
    pref.featuresToLoad = kFeatures;
    pref.numFeaturesToLoad = 1;
    pref.applicationId = 231313132; // Official Streamline dev/sample application ID
    pref.renderAPI = sl::RenderAPI::eVulkan;

    const sl::Result res = g_slInit(pref, sl::kSDKVersion);
    if (res == sl::Result::eOk) {
        g_streamlineActive = true;
        g_backendInfo = "NVIDIA Streamline SDK v2.14.16 (Vulkan DLSS SR active)";

        sl::FeatureRequirements req{};
        if (g_slGetFeatureRequirements(sl::kFeatureDLSS, req) == sl::Result::eOk) {
            std::unordered_set<std::string> seenInst;
            for (uint32_t i = 0; i < req.vkNumInstanceExtensions; ++i) {
                std::string ext = req.vkInstanceExtensions[i];
                if (seenInst.insert(ext).second) {
                    if (!g_instanceExtsCsv.empty()) g_instanceExtsCsv.push_back(',');
                    g_instanceExtsCsv += ext;
                }
            }
            std::unordered_set<std::string> seenDev;
            for (uint32_t i = 0; i < req.vkNumDeviceExtensions; ++i) {
                std::string ext = req.vkDeviceExtensions[i];
                if (seenDev.insert(ext).second) {
                    if (!g_deviceExtsCsv.empty()) g_deviceExtsCsv.push_back(',');
                    g_deviceExtsCsv += ext;
                }
            }
        }
        return SL_STATUS_OK;
    }

    std::fprintf(stdout, "[Streamline/ERROR] slInit failed with Result=%u\n", static_cast<unsigned>(res));
    std::fflush(stdout);
    g_streamlineActive = false;
    g_backendInfo = "slInit failed -> Vulkan Linear Upscale fallback";
    return SL_STATUS_FALLBACK;
#else
    (void)sdkDirUtf8;
    g_streamlineActive = false;
    g_backendInfo = "Streamline SDK not bundled -> Vulkan Linear Upscale fallback";
    return SL_STATUS_FALLBACK;
#endif
}

LVK_SL_API int32_t sl_get_required_vulkan_extensions(
    char* outInstanceExtsCsv,
    int32_t instanceBufSize,
    char* outDeviceExtsCsv,
    int32_t deviceBufSize
) {
    copyCsv(g_instanceExtsCsv, outInstanceExtsCsv, instanceBufSize);
    copyCsv(g_deviceExtsCsv, outDeviceExtsCsv, deviceBufSize);
    return g_streamlineActive ? SL_STATUS_OK : SL_STATUS_FALLBACK;
}

LVK_SL_API int32_t sl_set_vulkan_device(
    uint64_t vkInstance,
    uint64_t vkPhysicalDevice,
    uint64_t vkDevice,
    uint32_t graphicsQueueFamily,
    uint32_t graphicsQueueIndex
) {
    g_vkInstance = vkInstance;
    g_vkPhysicalDevice = vkPhysicalDevice;
    g_vkDevice = vkDevice;
    g_graphicsQueueFamily = graphicsQueueFamily;
    g_graphicsQueueIndex = graphicsQueueIndex;
    g_deviceBound = (vkInstance != 0 && vkPhysicalDevice != 0 && vkDevice != 0);

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
    if (g_streamlineActive && g_deviceBound) {
        sl::VulkanInfo vkInfo{};
        vkInfo.instance = reinterpret_cast<VkInstance>(vkInstance);
        vkInfo.physicalDevice = reinterpret_cast<VkPhysicalDevice>(vkPhysicalDevice);
        vkInfo.device = reinterpret_cast<VkDevice>(vkDevice);
        vkInfo.graphicsQueueFamily = graphicsQueueFamily;
        vkInfo.graphicsQueueIndex = graphicsQueueIndex;
        vkInfo.computeQueueFamily = graphicsQueueFamily;
        vkInfo.computeQueueIndex = graphicsQueueIndex;

        const sl::Result res = g_slSetVulkanInfo(vkInfo);
        if (res != sl::Result::eOk) {
            std::fprintf(stdout, "[Streamline/ERROR] slSetVulkanInfo failed with Result=%u\n", static_cast<unsigned>(res));
            std::fflush(stdout);
            g_streamlineActive = false;
            g_backendInfo = "slSetVulkanInfo failed -> Vulkan Linear Upscale fallback";
            return SL_STATUS_FALLBACK;
        }

        void* fnOpt = nullptr;
        void* fnSet = nullptr;
        g_slGetFeatureFunction(sl::kFeatureDLSS, "slDLSSGetOptimalSettings", fnOpt);
        g_slGetFeatureFunction(sl::kFeatureDLSS, "slDLSSSetOptions", fnSet);
        g_slDLSSGetOptimalSettings = reinterpret_cast<PFun_slDLSSGetOptimalSettings*>(fnOpt);
        g_slDLSSSetOptions = reinterpret_cast<PFun_slDLSSSetOptions*>(fnSet);

        std::fprintf(
            stdout,
            "[Streamline/INFO] slSetVulkanInfo OK (getOpt=%d, setOpt=%d)\n",
            g_slDLSSGetOptimalSettings != nullptr ? 1 : 0,
            g_slDLSSSetOptions != nullptr ? 1 : 0
        );
        std::fflush(stdout);
        return SL_STATUS_OK;
    }
#endif
    return g_deviceBound ? SL_STATUS_FALLBACK : SL_STATUS_ERROR;
}

LVK_SL_API int32_t sl_get_optimal_render_size(
    int32_t mode,
    int32_t displayWidth,
    int32_t displayHeight,
    int32_t* outRenderWidth,
    int32_t* outRenderHeight
) {
    if (!outRenderWidth || !outRenderHeight || displayWidth <= 0 || displayHeight <= 0) {
        return SL_STATUS_ERROR;
    }

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
    if (g_streamlineActive && g_deviceBound && g_slDLSSGetOptimalSettings && mode != DLSS_MODE_OFF) {
        sl::DLSSOptions opts{};
        opts.mode = toSlDlssMode(mode);
        opts.outputWidth = static_cast<uint32_t>(displayWidth);
        opts.outputHeight = static_cast<uint32_t>(displayHeight);
        opts.colorBuffersHDR = sl::Boolean::eFalse;
        sl::DLSSOptimalSettings settings{};
        if (g_slDLSSGetOptimalSettings(opts, settings) == sl::Result::eOk
            && settings.optimalRenderWidth > 0 && settings.optimalRenderHeight > 0) {
            *outRenderWidth = static_cast<int32_t>(settings.optimalRenderWidth);
            *outRenderHeight = static_cast<int32_t>(settings.optimalRenderHeight);
            return SL_STATUS_OK;
        }
    }
#endif

    const float scale = scaleFactorForMode(mode);
    if (scale >= 0.999f) {
        *outRenderWidth = displayWidth;
        *outRenderHeight = displayHeight;
        return g_streamlineActive ? SL_STATUS_OK : SL_STATUS_FALLBACK;
    }

    *outRenderWidth = std::clamp(alignEven(static_cast<int32_t>(std::lround(displayWidth * scale))), 16, displayWidth);
    *outRenderHeight = std::clamp(alignEven(static_cast<int32_t>(std::lround(displayHeight * scale))), 16, displayHeight);
    return g_streamlineActive ? SL_STATUS_OK : SL_STATUS_FALLBACK;
}

LVK_SL_API int32_t sl_evaluate_dlss(const SlEvalParams* params) {
    if (!params || params->vkCommandBuffer == 0 || params->displayWidth <= 0 || params->displayHeight <= 0) {
        return SL_STATUS_ERROR;
    }
    if (params->dlssMode == DLSS_MODE_OFF) {
        return SL_STATUS_FALLBACK;
    }

#ifdef LUMINAVK_HAS_STREAMLINE_SDK
    if (g_streamlineActive && g_deviceBound && g_slDLSSSetOptions) {
        sl::FrameToken* frame = nullptr;
        uint32_t fi = params->frameIndex;
        if (g_slGetNewFrameToken(frame, &fi) != sl::Result::eOk || !frame) {
            return SL_STATUS_FALLBACK;
        }

        const sl::ViewportHandle vp(0u);
        sl::DLSSOptions opts{};
        opts.mode = toSlDlssMode(params->dlssMode);
        opts.outputWidth = static_cast<uint32_t>(params->displayWidth);
        opts.outputHeight = static_cast<uint32_t>(params->displayHeight);
        opts.colorBuffersHDR = sl::Boolean::eFalse;
        opts.useAutoExposure = sl::Boolean::eFalse;
        opts.alphaUpscalingEnabled = sl::Boolean::eFalse;
        if (g_slDLSSSetOptions(vp, opts) != sl::Result::eOk) {
            return SL_STATUS_FALLBACK;
        }

        sl::Constants consts{};
        setIdentityMatrix(consts.cameraViewToClip);
        setIdentityMatrix(consts.clipToCameraView);
        setIdentityMatrix(consts.clipToPrevClip);
        setIdentityMatrix(consts.prevClipToClip);
        consts.cameraPos = sl::float3(0.f, 0.f, 0.f);
        consts.cameraUp = sl::float3(0.f, 1.f, 0.f);
        consts.cameraRight = sl::float3(1.f, 0.f, 0.f);
        consts.cameraFwd = sl::float3(0.f, 0.f, -1.f);
        consts.jitterOffset = sl::float2(params->jitterX, params->jitterY);
        consts.mvecScale = sl::float2(params->mvScaleX, params->mvScaleY);
        consts.cameraPinholeOffset = sl::float2(0.f, 0.f);
        consts.cameraNear = params->cameraNear;
        consts.cameraFar = params->cameraFar;
        consts.cameraFOV = params->cameraFovY;
        consts.cameraAspectRatio = params->aspectRatio;
        consts.depthInverted = sl::Boolean::eTrue; // MC 26.4.1 RenderPearl uses Reversed-Z [0, 1]
        consts.cameraMotionIncluded = sl::Boolean::eTrue;
        consts.motionVectors3D = sl::Boolean::eFalse;
        consts.motionVectorsJittered = sl::Boolean::eFalse;
        consts.reset = params->resetHistory ? sl::Boolean::eTrue : sl::Boolean::eFalse;
        g_slSetConstants(consts, *frame, vp);

        constexpr uint32_t kUsage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                                  | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

        sl::Resource colorRes(
            sl::ResourceType::eTex2d,
            reinterpret_cast<void*>(params->colorImage),
            nullptr,
            reinterpret_cast<void*>(params->colorView),
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        colorRes.width = static_cast<uint32_t>(params->renderWidth);
        colorRes.height = static_cast<uint32_t>(params->renderHeight);
        colorRes.nativeFormat = VK_FORMAT_R8G8B8A8_UNORM;
        colorRes.mipLevels = 1;
        colorRes.arrayLayers = 1;
        colorRes.usage = kUsage;

        sl::Resource depthRes(
            sl::ResourceType::eTex2d,
            reinterpret_cast<void*>(params->depthImage),
            nullptr,
            reinterpret_cast<void*>(params->depthView),
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        depthRes.width = static_cast<uint32_t>(params->displayWidth);
        depthRes.height = static_cast<uint32_t>(params->displayHeight);
        depthRes.nativeFormat = VK_FORMAT_D32_SFLOAT;
        depthRes.mipLevels = 1;
        depthRes.arrayLayers = 1;
        depthRes.usage = VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

        sl::Resource mvecRes(
            sl::ResourceType::eTex2d,
            reinterpret_cast<void*>(params->motionVectorsImage),
            nullptr,
            reinterpret_cast<void*>(params->motionVectorsView),
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        mvecRes.width = static_cast<uint32_t>(params->renderWidth);
        mvecRes.height = static_cast<uint32_t>(params->renderHeight);
        mvecRes.nativeFormat = VK_FORMAT_R16G16_SFLOAT;
        mvecRes.mipLevels = 1;
        mvecRes.arrayLayers = 1;
        mvecRes.usage = kUsage;

        sl::Resource outRes(
            sl::ResourceType::eTex2d,
            reinterpret_cast<void*>(params->outputImage),
            nullptr,
            reinterpret_cast<void*>(params->outputView),
            VK_IMAGE_LAYOUT_GENERAL
        );
        outRes.width = static_cast<uint32_t>(params->displayWidth);
        outRes.height = static_cast<uint32_t>(params->displayHeight);
        outRes.nativeFormat = VK_FORMAT_R8G8B8A8_UNORM;
        outRes.mipLevels = 1;
        outRes.arrayLayers = 1;
        outRes.usage = kUsage;

        sl::Extent renderExt{ 0, 0, static_cast<uint32_t>(params->renderWidth), static_cast<uint32_t>(params->renderHeight) };
        sl::Extent displayExt{ 0, 0, static_cast<uint32_t>(params->displayWidth), static_cast<uint32_t>(params->displayHeight) };

        sl::ResourceTag tags[] = {
            sl::ResourceTag{ &colorRes, sl::kBufferTypeScalingInputColor, sl::ResourceLifecycle::eValidUntilEvaluate, &renderExt },
            sl::ResourceTag{ &depthRes, sl::kBufferTypeDepth, sl::ResourceLifecycle::eValidUntilEvaluate, &displayExt },
            sl::ResourceTag{ &mvecRes, sl::kBufferTypeMotionVectors, sl::ResourceLifecycle::eValidUntilEvaluate, &renderExt },
            sl::ResourceTag{ &outRes, sl::kBufferTypeScalingOutputColor, sl::ResourceLifecycle::eValidUntilEvaluate, &displayExt }
        };

        auto* cmdBuf = reinterpret_cast<sl::CommandBuffer*>(params->vkCommandBuffer);
        if (g_slSetTagForFrame(*frame, vp, tags, static_cast<uint32_t>(sizeof(tags) / sizeof(tags[0])), cmdBuf) != sl::Result::eOk) {
            return SL_STATUS_FALLBACK;
        }

        const sl::BaseStructure* inputs[] = { &vp };
        const sl::Result evalRes = g_slEvaluateFeature(sl::kFeatureDLSS, *frame, inputs, 1, cmdBuf);
        if (evalRes == sl::Result::eOk) {
            return SL_STATUS_OK;
        }

        static uint32_t s_evalErrCount = 0;
        if (s_evalErrCount < 5) {
            s_evalErrCount++;
            std::fprintf(stdout, "[Streamline/ERROR] slEvaluateFeature(DLSS) failed with Result=%u\n", static_cast<unsigned>(evalRes));
            std::fflush(stdout);
        }
    }
#endif
    return SL_STATUS_FALLBACK;
}

LVK_SL_API int32_t sl_is_dlss_available(void) {
    return g_streamlineActive ? 1 : 0;
}

LVK_SL_API const char* sl_get_backend_info(void) {
    return g_backendInfo.c_str();
}

LVK_SL_API void sl_shutdown(void) {
#ifdef LUMINAVK_HAS_STREAMLINE_SDK
    if (g_streamlineActive && g_slShutdown) {
        g_slShutdown();
    }
    if (g_slModule) {
        FreeLibrary(g_slModule);
        g_slModule = nullptr;
    }
    g_slInit = nullptr;
    g_slShutdown = nullptr;
    g_slGetFeatureRequirements = nullptr;
    g_slSetVulkanInfo = nullptr;
    g_slGetFeatureFunction = nullptr;
    g_slGetNewFrameToken = nullptr;
    g_slSetConstants = nullptr;
    g_slSetTagForFrame = nullptr;
    g_slEvaluateFeature = nullptr;
    g_slDLSSGetOptimalSettings = nullptr;
    g_slDLSSSetOptions = nullptr;
#endif
    g_streamlineActive = false;
    g_deviceBound = false;
    g_initialized = false;
    g_vkInstance = 0;
    g_vkPhysicalDevice = 0;
    g_vkDevice = 0;
}
