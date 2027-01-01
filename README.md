# Zygisk GPU Driver Loader

为指定应用加载自定义 Adreno Vulkan 驱动的 Zygisk 模块。支持导入原始 AdrenoTools 驱动 ZIP、按应用选择驱动，以及删除驱动时将相关应用恢复为系统驱动。

模块支持从 GitHub Release 下载驱动 ZIP 或导入本地 ZIP，不附带 GPU 驱动，也不修改系统或 vendor 驱动文件。

## 使用条件

- 模块 ZIP 和配置 APK 均要求 Android 12（API 31）或更高版本。
- 自定义驱动需要 Qualcomm Adreno GPU 和 64 位 ARM 目标应用。
- 使用 Magisk、KernelSU 或 APatch，并启用可用的 Zygisk 实现。KernelSU 和 APatch 需要另行安装 Zygisk 实现。
- 内嵌 WebUI 需要 KernelSU v3.3.2 或更高版本，或提供 `ksu.pm()` v1 和 `ksu.io()` v1 的 APatch。
- APatch 11307 的键盘可能遮挡输入弹窗。可先收起键盘再保存，或使用包含 [APatch #1726](https://github.com/bmax121/APatch/pull/1726) 修复的版本。
- 内嵌 WebUI 还需要系统 WebView 支持 [WasmGC 和 WebAssembly 异常处理](https://kotlinlang.org/docs/wasm-faq.html#which-browsers-support-kotlin-wasm)。导入 Deflate 压缩的 ZIP 还需要 WebView 支持原始 Deflate 解压。请保持 Android System WebView 为最新版本。
- 目标应用通过系统 Vulkan loader 加载驱动。OpenGL ES、32 位应用和非 Adreno GPU 不在自定义驱动加载范围内。
- 选择与设备 GPU 和 Android 版本匹配的 AdrenoTools 驱动 ZIP。

能导入或加载驱动不代表应用一定能正常渲染。部分应用可能闪退、黑屏或出现图形错误，遇到问题请切回系统驱动并重启应用。

## 安装与使用

**升级顺序**　使用独立配置 APK 时，请先更新 APK，再升级模块。旧版 APK 依赖模块提供的下载或暂存命令，升级模块后可能无法下载或导入驱动。内嵌 WebUI 随模块更新。

1. 从 [Releases](https://github.com/NKU100/zygisk-gpu-driver-loader/releases) 获取模块 ZIP，在 root 管理器中安装并重启设备。标记为 Pre-release 的版本属于测试构建。
2. KernelSU 和 APatch 用户从模块页面打开 WebUI。Magisk 用户使用[自行构建的配置 APK](docs/development.md) `io.github.nku100.gpudriver`，并为配置应用授予 root 权限。
3. 打开底部“驱动”页，点击顶栏的驱动仓库入口下载并导入驱动，或点击加号导入本地驱动 ZIP。
4. 在驱动卡片上点“选择应用”，勾选一个或多个应用后点右下角的保存按钮。也可以在“应用”页单独启用目标应用并选择驱动。两种方式都需要打开模块总开关。
5. 重启目标应用，结合模块日志与实际渲染结果确认效果。

发生异常时，选择“系统驱动”并重启目标应用。若配置界面无法打开，在 root 管理器中禁用模块并重启设备。

首页显示设备的 GPU 型号、系统 Vulkan 驱动版本和 Vulkan API 版本。单个应用实际加载的驱动以模块日志和应用内查询结果为准。点击首页的「使用指南」可离线阅读[驱动导入、配置与兼容性说明](docs/gpu-driver-guide.md)。

## 开发与来源

- [构建与测试](docs/development.md)
- [模板同步说明](docs/template-sync.md)

项目基于 [Zygisk Module WebUI Template](https://github.com/NKU100/zygisk-module-webui-template)，使用基于 [AdrenoTools](https://github.com/bylaws/libadrenotools) 的 [NKU100/libadrenotools](https://github.com/NKU100/libadrenotools) 加载自定义驱动。导入的驱动由用户自行获取，其授权和兼容性由相应驱动项目决定。

## License

本仓库包含多个许可范围。请查看 [LICENSE](LICENSE) 和[第三方声明](THIRD_PARTY_NOTICES.md)，其中也说明了尚待确认许可的继承文件。
