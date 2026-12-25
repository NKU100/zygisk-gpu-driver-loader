# Zygisk GPU Driver Loader 使用指南

本模块为指定应用的 Vulkan 请求加载自定义 Adreno 驱动。模块支持从 GitHub Release 下载驱动 ZIP 或导入本地 ZIP，不附带驱动。

## 环境与兼容性

- Android 9 或更新版本，Qualcomm Adreno GPU，目标应用为 64 位 ARM 进程。
- 使用 Magisk 或 KernelSU，并启用可用的 Zygisk 实现。KernelSU 本身不提供 Zygisk。
- 目标应用通过系统 Vulkan loader 加载驱动。自行加载私有 Vulkan 实现的应用不保证可拦截。
- OpenGL ES、32 位应用、x86、RISC-V 和非 Adreno GPU 不支持自定义驱动加载。模块包含这些 ABI 的基础库，不代表它们支持换驱动。
- 驱动需要匹配 GPU 型号及 Android 版本。导入器校验格式和完整性，不判断驱动的全部硬件兼容性。

已有验证覆盖 Redmi 23117RK66C、Android API 36、Adreno 750、KernelSU / Zygisk Next 上的 Unity Vulkan 场景和独立 Vulkan 探针。探针完成了设备创建、队列提交及缓冲区回读，Unity 场景使用了私有 Turnip 驱动并显示画面。

一加 13（PJZ110、Android 17 `CP2A.260605.016`、Adreno 830、KernelSU / Zygisk Next）已验证 891.14 驱动包：CapsViewer 4.13 显示 Adreno 830、驱动版本 512.891.14，DevCheck 可正常打开，多次冷启动均加载选中的驱动。这项验证覆盖启动和能力查询，不代表全部 Vulkan 渲染场景兼容。

对于启动前已预加载系统 Vulkan 驱动的进程，模块使用框架驱动命名空间触发重新加载。该路径将目标进程的 Android HWUI 后端设为 GLES，并让 EGL 保持系统驱动；应用自身的 Vulkan 请求仍使用选中的驱动。处理仅作用于目标进程，不修改系统全局属性或 vendor 文件。

系统默认使用 Vulkan 渲染界面，或在开发者选项中将界面渲染切换为 Vulkan 时，目标进程的界面渲染线程会先请求 Vulkan 驱动。部分系统会在应用进程中映射两份 `libbase.so`，只拦截 `libbase.so` 的属性读取不一定能覆盖 HWUI，因此模块同时拦截 `libhwui.so` 自身对 `debug.hwui.renderer` 的读取。若 HWUI 仍使用 Vulkan，该线程会保持系统驱动，日志显示 `status=SystemFallback`，应用随后复用该驱动。

Redmi 23117RK66C 上还验证了从 Meta Ray-Ban Display 提取的 Qualcomm v863.1 驱动包：CapsViewer 4.13 显示 Adreno 750、驱动版本 512.863.1，DevCheck 可正常打开。这两项只覆盖启动和能力查询。

2026-12-24 在 Redmi 23117RK66C（Android 17、API 37、Adreno 750）和 OnePlus 13（PJZ110、Android 17、Adreno 830）上使用 DevCheck 6.77 和 Vulkan CapsViewer 4.13 验证了 28 组设备/驱动组合。正常加载和系统回退时，两个应用报告的 `driverVersion` 与 Vulkan API 版本一致。

Redmi 23117RK66C 的系统基线为驱动 `512.762.49`、Vulkan API `1.3.128`、137 个设备扩展。以下驱动包可成功创建 Vulkan 实例：

| 驱动包 | driverVersion | Vulkan API | 设备扩展数 |
|---|---|---|---|
| `886.6` | `512.886.6` | `1.3.295` | 168 |
| `v863.1` | `512.863.1` | `1.3.295` | 166 |
| `Qualcomm Adreno 837.6` | `512.837.6` | `1.3.295` | 163 |
| `Qualcomm Adreno 840` | `512.840.0` | `1.3.295` | 163 |
| `Qualcomm Adreno 819.2` | `512.819.2` | `1.3.295` | 162 |
| `Mesa Turnip v27.0.0-20261223-r4-710-720-Test` | `26.99.99` | `1.4.370` | 187 |
| `Mesa Turnip driver v26.0.0 - R8` | `25.99.99` | `1.4.335` | 167 |

`v891.7`、`891.11`、`891.14`、`891.17`、`Qualcomm Adreno 849`、`Qualcomm Adreno 842.6` 依赖 Redmi 系统中不存在的 `libmapperutils.so`，加载时自动回退系统驱动。

OnePlus 13 的系统基线为驱动 `512.800.80`、Vulkan API `1.3.284`、171 个设备扩展。以下驱动包可成功创建 Vulkan 实例：

| 驱动包 | driverVersion | Vulkan API | 设备扩展数 |
|---|---|---|---|
| `Qualcomm Adreno 849` | `512.849.0` | `1.4.295` | 185 |
| `v891.7` | `512.891.7` | `1.4.351` | 205 |
| `891.11` | `512.891.11` | `1.4.351` | 205 |
| `891.14` | `512.891.14` | `1.4.351` | 205 |
| `891.17` | `512.891.17` | `1.4.351` | 205 |
| `Qualcomm Adreno 842.6` | `512.842.6` | `1.4.295` | 182 |
| `Turnip Gen8 V41` | `26.99.99` | `1.4.370` | 188 |
| `Mesa Turnip v27.0.0-20261223-r4-A8xx` | `26.99.99` | `1.4.370` | 189 |
| `Turnip A8XX Draft` | `25.99.99` | `1.4.335` | 154 |

`886.6`、`v863.1`、`Qualcomm Adreno 837.6`、`Qualcomm Adreno 840`、`Qualcomm Adreno 819.2` 在 OnePlus 13 上加载成功，但创建 Vulkan 实例返回 `ERROR_OUT_OF_HOST_MEMORY`。K11 `Mesa Turnip driver v26.0.0 - R8` 通用包在 Adreno 830 上加载成功但枚举不到设备，A8xx 专用 Turnip 包正常。

以上结果只覆盖驱动加载、Vulkan 实例创建、设备枚举以及能力与扩展读取，不代表所有渲染、游戏或性能场景；`Loaded` 只表示驱动库加载成功，不代表 Vulkan 初始化或渲染成功。缺少设备侧依赖库或驱动自身返回初始化错误的包需要更换与设备匹配的驱动包，加载器会保持系统驱动或按驱动返回值结束初始化。

这些结果不能推广到全部设备、应用和驱动。Unity 验证中仍观察到扩展启用依赖错误，因此不宣称完整 VRS 功能通过。Magisk 模拟器验证过模块安装、配置界面和不适用设备的安全退出，未验证 Adreno 驱动运行。

## 驱动包格式

使用 AdrenoTools 风格的原始 ZIP，无需为本模块重新打包。ZIP 根目录应包含：

```text
meta.json
vulkan.adreno.so
dependency.so        # 可选，文件名由驱动包决定
```

元数据中的 `libraryName` 必须指向根目录中的主库，例如：

```json
{"name":"自定义驱动","libraryName":"vulkan.adreno.so"}
```

`abi` 字段可以省略。导入器实际检查主库和每个依赖库的 ELF 头，要求 ARM64、小端、64 位共享库。主库与依赖库必须位于 ZIP 根目录；符号链接、路径穿越、重名库和嵌套库会被拒绝。

驱动库最多 128 个；ZIP 和发布文件总量各不超过 512 MiB，元数据不超过 64 KiB。导入后保留元数据和驱动库的原始字节，不修改 SONAME。

同一个 ZIP 重复导入会复用原记录，并核对元数据、主库及全部依赖库的哈希。已存文件缺失或内容不符时会报错，不会静默覆盖旧记录。导入失败保留已有驱动和应用绑定。

## 安装与配置

1. 在 KernelSU 或 Magisk 管理器安装模块 ZIP，然后重启设备。覆盖安装也需要重启，才能切换已注入的原生代码。
2. KernelSU 用户从模块页面打开 WebUI，需要 KernelSU v3.3.2 或更高版本及其 `ksu.pm()` v1、`ksu.io()` v1 接口。Magisk 用户使用自行构建的配置 APK `io.github.nku100.gpudriver`，并给配置应用授予 root 权限。
3. 打开“设置 → GPU 驱动 → 导入驱动 ZIP”。APK 和 WebUI 使用同一个本地文件浏览器；进入文件所在目录，选中 ZIP 并确认导入。当前不提供系统文件选择器或云盘来源。
4. 在“应用”页面打开目标应用，启用该应用的模块作用开关，在驱动选择中选中导入的驱动，并确保模块总开关开启。
5. 重启目标应用。选择变化不会替换已运行进程中的驱动；选择也适用于同包其他进程，例如 `:remote`。
6. 检查模块日志及实际渲染结果。列表中显示驱动名称只代表配置选择。

驱动存储在 root 管理的模块数据目录；应用启动时校验并暂存到自己的私有目录。模块不从下载目录直接执行库，不修改系统或 vendor 的驱动文件。

## 在线仓库与下载

打开“设置 → GPU 驱动”的在线仓库区域，点击仓库的展开按钮查看 Release 和 ZIP 文件。Release 说明默认显示两行；文本较长时可点击“展开”查看全文，ZIP 文件始终显示。点击文件右侧的下载按钮，界面会显示传输进度；可以取消下载。下载完成后会校验并导入，导入阶段不可取消，成功后出现在已安装驱动列表中。

内置仓库为 `StevenMXZ/Adreno-Tools-Drivers`、`The412Banner/Banners-Turnip`、`faux123/turnip-faux123-driver` 和 `K11MCH1/AdrenoToolsDrivers`。默认仓库和自定义仓库都可以删除；“一键添加默认仓库”会在确认后补齐默认仓库，并与已有仓库去重。删除仓库不会删除已经导入的驱动。

“添加仓库”接受 `所有者/仓库名`、GitHub 仓库链接或 Releases 页面链接。每个仓库显示最近 30 个 Release 中符合条件的 ZIP；不展示草稿以及文件名以 `-wayland.zip` 或 `-linux.zip` 结尾的包。下载由模块内置的 DEX helper 通过系统 HTTPS 完成，不依赖 shell 中的 `curl` 或 `wget`；仍需可访问 GitHub 的网络连接。

下载的 ZIP 会经过与本地导入相同的格式、ELF 和文件完整性检查；GitHub 提供 SHA-256 摘要时还会比对摘要。下载和导入成功不能证明驱动适用于当前硬件，仍需自行选择兼容版本。

## 删除驱动

在驱动详情中选择删除。若驱动有应用绑定，确认界面会列出受影响的应用；确认后先将全部相关绑定切换为系统驱动，再删除驱动文件。未启用模块的应用和已卸载应用留下的绑定也会处理。

保存配置失败时不会删除驱动。若绑定已重置但文件删除失败，界面会报告该结果，可以重试删除。应用作用开关和备注会保留。已经运行的应用仍需重启，才能使用系统驱动。

## 日志与排查

“日志”页面从应用页顶栏打开，读取按日期分页的模块持久日志，支持下拉刷新、切换日期、搜索、按级别筛选、清空最新页或删除较旧页。进入页面和下拉时刷新，不会自动轮询。页面筛选只改变显示内容，不控制 native 代码的输出级别。模块使用固定日志标签和级别，不提供按应用修改日志级别、标签或输出调用堆栈的选项。

- `INFO`：hook 安装、驱动请求的成功结果。
- `WARN`：准备或加载失败、系统驱动回退。
- `DEBUG`：运行日志通道等内部诊断；部分底层细节只输出到 logcat。

关键状态含义：

| 状态 | 含义 |
|---|---|
| `HookInstalled` | 已安装加载拦截，驱动可能尚未被请求 |
| `Loaded` | 返回入口来自已校验的私有驱动文件；不代表完整渲染成功 |
| `SystemFallback` | 本次请求使用系统驱动 |
| `InvalidDriver` | 驱动文件、ABI 或暂存校验失败 |
| `UnsupportedDevice` | 设备资格检查未通过，跳过自定义驱动 |

日志按日期写入 `/data/adb/zygisk_gpu_driver_loader/logs/YYYY-MM-DD.log`。当天单文件超过约 10 MiB 时会轮转为 `YYYY-MM-DD-N.log`，保留最近 3 天并自动清理更早的文件；旧版 `module.log` 不再读取。上游依赖也会直接向 logcat 输出日志，因此 logcat 与“日志”页面的内容不完全相同。

模块数据目录是 `/data/adb/zygisk_gpu_driver_loader/`，其中 `config.json` 保存设置，`drivers/index.json` 保存驱动索引，`logs/` 保存日志。日志可能包含应用包名和私有文件路径，分享前可先检查内容。

报告问题时请提供设备型号、Android 版本、GPU、root/Zygisk 版本、模块版本、驱动包版本、目标应用，以及对应启动时段的日志和实际症状。

## 回退与升级

选择“系统驱动”、关闭应用作用开关或关闭模块总开关后，都需要重启目标应用。配置界面不可用时，可以在 root 管理器禁用模块并重启设备；不要删除系统或 vendor 库。

自动回退处理的是驱动准备或加载失败。驱动已加载后发生的 GPU 崩溃、挂起或渲染错误，不保证能在同一进程里自动恢复。

升级会沿用已有配置和驱动目录。旧配置中的日志等级、标签和堆栈字段会被忽略，正常保存配置后会移除；驱动绑定、应用开关和备注继续保留。

源码构建及测试命令见[开发说明](development.md)。
