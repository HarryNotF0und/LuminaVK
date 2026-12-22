# LuminaVK

**Minecraft 26.4.1 (Fabric)** 原生 Vulkan 硬件光追（`GL_EXT_ray_query`）与 NVIDIA Streamline DLSS 渲染模组。  
Native Vulkan hardware ray tracing (`GL_EXT_ray_query`) and NVIDIA Streamline DLSS mod for Minecraft 26.4.1 (Fabric).

---

## 核心特性 / Features

- **原生 Vulkan 光追扩展注入（RenderPearl）**
  - 通过 Mixin 在设备初始化阶段注入：`VK_KHR_acceleration_structure`、`VK_KHR_ray_query`、`VK_KHR_deferred_host_operations`、`VK_KHR_buffer_device_address`、`VK_KHR_spirv_1_4`、`VK_KHR_shader_float_controls`。
  - 预注册可选 DLSS 扩展：`VK_KHR_push_descriptor`、`VK_NVX_binary_import`、`VK_NVX_image_view_handle`。
- **硬件光追管线（Ray Query + BDA 纹理采样）**
  - 截获区块网格编译与上传，使用 VMA（开启 `BUFFER_DEVICE_ADDRESS`）管理每区块 **BLAS** 与每帧 **TLAS**。
  - 在 `ray_query.comp` 中通过 `GL_EXT_ray_query` + `GL_EXT_buffer_reference` 实现：
    - 带 Alpha 测试的树叶/镂空方块光追阴影
    - 单次弹射彩色间接光照（GI）与自发光反弹
    - 彩色反射与基础时空累积降噪
- **Compute 后处理与 DLSS 前置数据**
  - 运行时通过 `lwjgl-shaderc` 将 GLSL 460 编译为 SPIR-V 1.4。
  - 16 相位 Halton(2, 3) 亚像素相机抖动（`CameraJitter`），适配 Minecraft 26.4.1 的 **Reversed-Z `[0, 1]`** 深度。
  - 包含 `motion_vectors.comp`（输出 `RG16F` 运动矢量）、`bloom_extract.comp`、`bloom_blur.comp` 与 `post_final.comp`。
- **NVIDIA Streamline / DLSS 桥接（Java 25 FFM）**
  - 通过 C++ 动态库 `luminavk_streamline.dll` + Java 25 `java.lang.foreign` 调用 NVIDIA Streamline SDK。
  - 支持 `OFF` / `DLAA` / `QUALITY` / `BALANCED` / `PERFORMANCE` / `ULTRA_PERFORMANCE` 档位与 Ray Reconstruction 开关；缺少 Streamline 运行库时自动平滑回退。
- **Mod Menu 配置界面与持久化**
  - 兼容 Mod Menu（可选依赖，无强绑定），游戏内实时切换 DLSS 档位、硬件光追、后处理、相机抖动与 Ray Reconstruction，并查看当前 Vulkan RT / DLSS 状态与分辨率缩放。
  - 配置保存于 `config/luminavk.json`。

---

## 环境要求 / Requirements

- **Minecraft**: `26.4.1`
- **Mod Loader**: Fabric Loader `>= 0.20.1` + Fabric API
- **Java**: `>= 25`
- **GPU**: 支持 Vulkan 1.2+ 与硬件 Ray Query 的显卡（使用硬件 DLSS 需 NVIDIA RTX 显卡及 Streamline 运行库）
- **可选模组**: Mod Menu（用于在游戏内打开设置界面）

---

## 安装与运行 / Installation

1. 将构建产物 `luminavk-0.1.0.jar` 放入游戏实例的 `<minecraft>/mods/` 目录。
2. （可选，启用硬件 DLSS）将 NVIDIA Streamline 运行时 DLL（`sl.interposer.dll`、`sl.common.dll`、`sl.dlss.dll`、`nvngx_dlss.dll` 等）放入以下任一位置：
   - `<minecraft>/streamline/`（推荐，启动器无关）
   - 环境变量 `STREAMLINE_SDK` 指向的目录
   - 当前工作目录下的 `streamline/`
3. 若安装了 Mod Menu，进入 **Mods → LuminaVK → 配置** 即可实时调整参数。

---

## 从源码构建 / Building from Source

需要 **JDK 25**（若默认 `JAVA_HOME` 不是 JDK 25，请先指定）：

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-25.0.5.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat build --console=plain
```

生成的 jar 位于 `build/libs/luminavk-0.1.0.jar`。

### 常用开发参数

- `-Pluminavk.validation=false`：关闭 Vulkan Validation Layer 启动（例如遇到外部叠加层 hook 冲突时）
- `-Dluminavk.dlss=OFF|DLAA|QUALITY|BALANCED|PERFORMANCE|ULTRA_PERFORMANCE`：启动时覆盖配置中的 DLSS 档位
- `-Pluminavk.autotest=true`：启用内置自动化测试入口 `LuminaAutoTest`

### LuminaRT 画面对照

主世界的天空和水面共享 128×128 的大气散射查找表。运动矢量计算阶段更新其中的 65 行，左下角预留一个像素存储曝光值。天空和水面使用 LuminaRT 的 `skymodel.glsl`、波浪梯度、雨滴涟漪与焦散公式。云层使用程序化噪声，水面倒影通过 Vulkan Ray Query 获取。主副手同时发光时取功率较高的光源。

在独立开发目录内运行下面的命令，每次会新建一个 `LuminaLighting-时间戳` 测试世界。测试在该世界建造水池和两根柱子，切换时间、手持火把和光追开关，将截图写入 `run/screenshots`。

```powershell
.\gradlew.bat runClient -Pluminavk.autotest=true -Pluminavk.lightingTest=true
```

以 IN-GAME PASS 和实际截图共同判断结果。day_on.png 展示柱子和水面，grass.png 用于检查斜视角条纹，torch_on.png 与 torch_placed.png 使用同一机位，metal.png 与 glass_angle.png 展示斜角反射与折射。其他截图覆盖日落、夜间、末地、下界及光追切换。

### 材质与照明

- materials.properties 对应 LuminaRT 的方块编号。Indigo 在区块编译时记录材质和发光状态。法线的 X 和 Y 分量分别加上四倍贴图编号、四倍方块编号，保持每个四边形占用 48 字节。
- tiles.bin 和 tiles.properties 来自相邻目录的 LuminaPBR 压缩包。安装 Pillow 后运行 python tools/pack_pbr.py 可重新生成。每组依次存放两张 64×64 RGBA8 贴图。仅提取首帧，按原版方块名称和顶面、侧面匹配，未覆盖所有旋转模型或自定义资源包。
- 透明方块使用平行平板的近似厚度计算折射。反射和折射射线只命中已进入加速结构的区块几何。水面另有波浪与吸收。主世界雾沿视线取四个分层样本，末地使用 LuminaRT 的行星和星云，下界使用程序化烟雾和余烬。
- 相机周围 64 格宽的立方体划分为 8×8×8 个光照单元，每个单元保留四个贡献较大的局部光源。手持光单独计算，和放置光源共用颜色、衰减与遮挡函数。密集光源和格子边界可能出现明暗变化。


### 重新编译 Native 桥接库（可选）

仓库已包含编译好的 `src/main/resources/natives/windows/x64/luminavk_streamline.dll`。如需自行重新编译，将 NVIDIA Streamline SDK 解压至 `native/third_party/streamline/` 并运行：

```powershell
.\native\build-native.ps1
```

需要 CMake 与 MSVC 工具链。

---

## 目录结构 / Project Structure

```text
├── native/
│   ├── luminavk_streamline/     # C++ Streamline SDK 桥接库源码与 CMakeLists.txt
│   └── build-native.ps1         # Windows MSVC 构建脚本
└── src/main/
    ├── java/com/luminavk/
    │   ├── config/              # JSON 配置、Mod Menu 入口与 MC 26.4.1 配置界面
    │   ├── dlss/                # DlssMode 与 Java 25 FFM Streamline 桥接
    │   ├── mixin/               # RenderPearl / GameRenderer / SectionCompiler Mixins
    │   ├── nativehook/          # Vulkan 实例/设备创建原生钩子
    │   ├── pipeline/            # 后处理管线、Halton 相机抖动、运动矢量状态
    │   ├── rt/                  # VMA RT 分配器、区块几何截获、BLAS/TLAS 管理
    │   └── vulkan/              # Vulkan RT 上下文、扩展特性与 Shaderc SPIR-V 编译器
    └── resources/
        ├── assets/luminavk/shaders/   # GLSL 460 Compute Shaders
        ├── natives/windows/x64/       # 预编译的 luminavk_streamline.dll
        ├── fabric.mod.json
        └── luminavk.mixins.json
```

---

## 许可证 / License

本项目基于 [MIT License](LICENSE) 开源。
