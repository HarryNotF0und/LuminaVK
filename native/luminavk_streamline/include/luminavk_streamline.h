#pragma once

#include <stdint.h>

#ifdef _WIN32
  #ifdef LUMINAVK_STREAMLINE_EXPORTS
    #define LVK_SL_API extern "C" __declspec(dllexport)
  #else
    #define LVK_SL_API extern "C" __declspec(dllimport)
  #endif
#else
  #define LVK_SL_API extern "C" __attribute__((visibility("default")))
#endif

enum SlStatus : int32_t {
    SL_STATUS_OK = 0,
    SL_STATUS_FALLBACK = 1,
    SL_STATUS_ERROR = -1
};

enum SlDlssMode : int32_t {
    DLSS_MODE_OFF = 0,
    DLSS_MODE_DLAA = 1,
    DLSS_MODE_QUALITY = 2,
    DLSS_MODE_BALANCED = 3,
    DLSS_MODE_PERFORMANCE = 4,
    DLSS_MODE_ULTRA_PERFORMANCE = 5
};

#pragma pack(push, 8)
struct SlEvalParams {
    uint64_t vkCommandBuffer;     // 0
    uint64_t colorImage;          // 8
    uint64_t colorView;           // 16
    uint64_t depthImage;          // 24
    uint64_t depthView;           // 32
    uint64_t motionVectorsImage;  // 40
    uint64_t motionVectorsView;   // 48
    uint64_t outputImage;         // 56
    uint64_t outputView;          // 64

    int32_t renderWidth;          // 72
    int32_t renderHeight;         // 76
    int32_t displayWidth;         // 80
    int32_t displayHeight;        // 84
    int32_t dlssMode;             // 88
    int32_t enableRR;             // 92
    int32_t enableFG;             // 96
    int32_t resetHistory;         // 100
    uint32_t frameIndex;          // 104

    float jitterX;                // 108 (in internal render pixels, [-0.5, +0.5])
    float jitterY;                // 112 (in internal render pixels, [-0.5, +0.5])
    float mvScaleX;               // 116
    float mvScaleY;               // 120
    float cameraNear;             // 124
    float cameraFar;              // 128
    float cameraFovY;             // 132 (radians)
    float aspectRatio;            // 136

    float invViewProj[16];        // 140
    float prevViewProj[16];       // 204
    uint32_t reservedPadding;     // 268 -> total 272 bytes (8-byte aligned)
};
#pragma pack(pop)

static_assert(sizeof(SlEvalParams) == 272, "SlEvalParams ABI layout must be 272 bytes");

LVK_SL_API int32_t sl_init(const char* appName, uint32_t appVersion, const char* sdkDirUtf8);
LVK_SL_API int32_t sl_get_required_vulkan_extensions(
    char* outInstanceExtsCsv,
    int32_t instanceBufSize,
    char* outDeviceExtsCsv,
    int32_t deviceBufSize
);
LVK_SL_API int32_t sl_set_vulkan_device(
    uint64_t vkInstance,
    uint64_t vkPhysicalDevice,
    uint64_t vkDevice,
    uint32_t graphicsQueueFamily,
    uint32_t graphicsQueueIndex
);
LVK_SL_API int32_t sl_get_optimal_render_size(
    int32_t mode,
    int32_t displayWidth,
    int32_t displayHeight,
    int32_t* outRenderWidth,
    int32_t* outRenderHeight
);
LVK_SL_API int32_t sl_evaluate_dlss(const SlEvalParams* params);
LVK_SL_API int32_t sl_is_dlss_available(void);
LVK_SL_API const char* sl_get_backend_info(void);
LVK_SL_API void sl_shutdown(void);
