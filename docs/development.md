# 构建与测试

## 构建

克隆时初始化固定版本的子模块：

```sh
git clone --recursive https://github.com/NKU100/zygisk-gpu-driver-loader.git
cd zygisk-gpu-driver-loader
```

使用 JDK 21，配置 Android SDK（`ANDROID_HOME` 或本地 `local.properties`）。SDK、NDK 和构建工具版本以项目构建配置为准。

```sh
# 原生模块、系统下载脚本和生产 WebUI
./gradlew :module:zipRelease

# 独立配置 APK，用于开发和本地安装
./gradlew :webui-app:assembleDebug

# 仅构建生产 WebUI
./gradlew :webui:buildWebUI
```

模块 ZIP 输出到 `module/release/`；调试 APK 输出到 `webui-app/build/outputs/apk/debug/`。调试 APK 使用开发签名，不应将其描述为已配置正式发布签名的 APK。

ARM64 原生构建直接使用固定在 `NKU100/libadrenotools` 的修改版子模块，不再在配置阶段对上游源码打补丁。驱动 namespace、VNDK mapper 链接与包内依赖预加载逻辑位于该 fork，更新子模块后需重新运行原生测试并核对设备加载结果。

当前发布工作流上传模块 ZIP、更新元数据和更新日志，不包含独立配置 APK。模块不打包第三方 GPU 驱动。发布说明需提醒使用旧版独立配置 APK 的用户先更新 APK，再升级模块。

模块身份定义在 `module.gradle.kts`。版本号取自 Git 标签，版本代码为提交计数。推送 `v*` 标签会触发正式发布。仓库将 `RELEASE_AUTO_CHANGELOG` 设为 `false`，发布时请用附注标签写明更新内容，缺少说明时工作流会在构建前停止。

推送到 `master` 后，工作流自动生成更新日志并发布 `ci-<versionCode>` 测试版。测试版通过 [GitHub Pages](https://nku100.github.io/zygisk-gpu-driver-loader/ci.json) 检查更新。旧的 `ci` 预发布仅供已安装旧测试版的用户迁移，请保留其标签和附件。

## 自动测试

```sh
sh scripts/test-native.sh
./gradlew :webui:testAndroidHostTest
```

浏览器预览和浏览器 UI 测试已移除。WebUI 交互请在真机 KernelSU WebView 和 AVD APK 上验证，相关步骤见“设备验收”。

模块 ZIP 的安装脚本可在主机验证：

```sh
bash scripts/test-module-description.sh /absolute/module.zip
sh scripts/test-module-install.sh /absolute/module.zip arm64 false
sh scripts/test-module-install.sh /absolute/module.zip arm64 true
sh scripts/test-module-install.sh /absolute/module.zip arm true
sh scripts/test-module-install.sh /absolute/module.zip x86 true
sh scripts/test-module-install.sh /absolute/module.zip x64 true
sh scripts/test-module-install.sh /absolute/module.zip riscv64 false
```

最后一个参数表示系统是否支持 32 位应用。这些检查覆盖包内安装与校验脚本。`arm64 false` 还会用模拟下载服务检查打包后的下载脚本，覆盖取消、拒绝大小不符的 ZIP 和失败后重新清理。实际下载、ABI 运行情况和 GPU 兼容性需要在设备上验证。

原始驱动 ZIP 集成测试需要显式提供本地文件：

```sh
GPU_DRIVER_TEST_ZIPS=/absolute/driver-one.zip:/absolute/driver-two.zip \
  ./gradlew :webui:testAndroidHostTest --rerun-tasks
```

未提供输入时，该集成测试会跳过。测试将原始 ZIP 交给生产代码暂存和发布，并用 JDK 的 `ZipFile` 独立核对导出文件。测试不会加载 GPU 驱动。

本地和在线导入共用 `DriverStager`。共享代码检查 ZIP 目录、条目边界、CRC、ELF 与摘要。Android 在私有缓存中使用 `Inflater(true)` 解压，校验通过后一次复制到 root 暂存目录。WebUI 通过 KernelSU 的 `ksu.io()` 分块读写，使用 WebView 的 `DecompressionStream("deflate-raw")` 解压。发布前，`DriverRepository` 独立核对落盘内容，再更新索引。

仓库元数据通过 WebUI 的 `fetch` 或 APK 的 `HttpURLConnection` 直接读取。两个客户端共用 `ReleaseCatalog` 的调度规则，每次请求 50 条原始发布记录，响应上限 16 MiB，超时 45 秒。WebUI 由 `release-worker.js` 解析 GitHub 响应并提取元数据。续页使用响应头中的下一页页码，刷新时按原始 Release ID 衔接历史，不能从筛选后的卡片数推算页码。

`ReleaseCache` 在 `/data/adb/zygisk_gpu_driver_loader/cache/repositories/` 中按仓库保存不可变的版本分页文件。APK 和 WebUI 通过同一把文件锁检查索引修订号，再原子替换索引。版本分页有效期为 1 小时。仓库简介与 Star 取自同一次请求，共用 `stars` 缓存文件，有效期为 24 小时。移除仓库只清理对应的元数据缓存。

在线 ZIP 使用 Android 系统下载服务。APK 通过 `DownloadManager` 提交请求，收到完成广播后按任务 ID 核对结果。WebUI 用 `ksu.spawn` 启动 `download-driver.sh`，以 shell 用户身份访问 `DownloadProvider`，按唯一任务名检查状态。系统确认完成后才复制到私有目录并核对大小。首个请求限定为对应 GitHub 仓库的 Release 地址，重定向和下载期间的缓存写入由系统负责。导入上限为 512 MiB。

取消后界面可以立即重试。APK 删除任务 ID 和对应缓存。WebUI 删除任务的 `live` 标记，由脚本清理下载记录、ZIP 和断点文件。清理中断后，在下次启动时重新检查本模块的遗留任务。

## 设备验收

安装最终构建的模块并重启，在目标宿主中验证 APK 或 KernelSU WebUI。至少核对以下行为：

- 旧配置的驱动绑定、应用开关和界面偏好保留。旧版应用备注作为未知字段保留，单独存在时不显示“已配置”，也不影响排序或系统应用筛选。
- 在 APK 和 KernelSU WebUI 中分别通过系统选择器取消、重选及导入 ZIP。核对原文件名和哈希，确认重复导入不会新增记录，异常 ZIP 不改变已有数据，各次操作结束后均无临时 ZIP 残留。
- 先在一端加载仓库和历史版本，再用另一端断网打开。检查缓存命中、长文件名换行、更新说明与返回位置。下拉刷新失败时应保留原列表。核对更新说明中的表格和折叠区块，确认不会加载远程图片。
- 在下载刚开始和正在写入时取消，立即重试同一个 ZIP。确认取消的任务不会发布驱动或关闭新弹窗，完成后下载记录、临时 ZIP 和隐藏的断点文件均已清理。中断进程后重开，确认只回收遗留任务。
- 目标应用加载所选驱动，结合库映射、Vulkan 查询及实际渲染判断结果。
- 切换系统驱动并重启应用后恢复系统库；未选中的应用不受影响。
- 删除有绑定的驱动会重置所有相关绑定；失败时保留并报告实际完成的步骤。
- 日志页面能显示当前进程的加载结果，应用设置不再出现未实现的日志控件。

驱动代码属于应用进程的一部分。主机测试、模拟器、成功构建和非空加载句柄均不能替代真实 Adreno 设备的运行验证。已验证范围及限制见[使用指南](gpu-driver-guide.md)。
