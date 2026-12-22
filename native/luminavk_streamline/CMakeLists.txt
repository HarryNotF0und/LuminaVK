cmake_minimum_required(VERSION 3.20)
project(luminavk_streamline LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(STREAMLINE_SDK_DIR "" CACHE PATH "Path to NVIDIA Streamline SDK root (containing include/sl.h)")
if(NOT STREAMLINE_SDK_DIR AND DEFINED ENV{STREAMLINE_SDK})
    set(STREAMLINE_SDK_DIR "$ENV{STREAMLINE_SDK}")
endif()
if(NOT STREAMLINE_SDK_DIR AND EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/../third_party/streamline/include/sl.h")
    set(STREAMLINE_SDK_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../third_party/streamline")
endif()

set(VULKAN_SDK_DIR "$ENV{VULKAN_SDK}")
if(NOT VULKAN_SDK_DIR AND EXISTS "C:/VulkanSDK/1.4.370.0/Include/vulkan/vulkan.h")
    set(VULKAN_SDK_DIR "C:/VulkanSDK/1.4.370.0")
endif()

add_library(luminavk_streamline SHARED
    src/luminavk_streamline.cpp
)

target_include_directories(luminavk_streamline PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
)

target_compile_definitions(luminavk_streamline PRIVATE
    LUMINAVK_STREAMLINE_EXPORTS
    NOMINMAX
    WIN32_LEAN_AND_MEAN
)

if(STREAMLINE_SDK_DIR AND EXISTS "${STREAMLINE_SDK_DIR}/include/sl.h" AND VULKAN_SDK_DIR AND EXISTS "${VULKAN_SDK_DIR}/Include/vulkan/vulkan.h")
    message(STATUS "LuminaVK Streamline: Building with REAL NVIDIA Streamline SDK at ${STREAMLINE_SDK_DIR}")
    message(STATUS "LuminaVK Streamline: Using Vulkan SDK headers at ${VULKAN_SDK_DIR}/Include")
    target_compile_definitions(luminavk_streamline PRIVATE
        LUMINAVK_HAS_STREAMLINE_SDK
        VK_USE_PLATFORM_WIN32_KHR
    )
    target_include_directories(luminavk_streamline PRIVATE
        "${STREAMLINE_SDK_DIR}/include"
        "${VULKAN_SDK_DIR}/Include"
    )
else()
    message(STATUS "LuminaVK Streamline: SDK/Vulkan headers not found, building zero-dependency fallback bridge DLL")
endif()

if(MSVC)
    target_compile_options(luminavk_streamline PRIVATE /W3 /O2 /utf-8)
endif()
