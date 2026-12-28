# 驱动 Helper 下载与命名统一设计

本设计替换旧 ZIP 导入设计中 root DEX helper 的命名、产物和调用入口，并把在线驱动 ZIP 的网络下载从 shell `curl`/`wget` 迁入 helper。Release 元数据继续由 WebUI 平台桥接获取。

> 改用系统文件选择器后，已移除目录浏览和 `list` 命令。当前 DEX 只保留 `stage` 和 `download`，下文关于 `list` 的内容记录当时的方案和性能对比。

## 目标

- 将驱动导入和下载共用的 DEX helper 统一为一个包、一个顶层类和一个 DEX 文件。
- 在 DEX 中使用 Java HTTPS 流式下载驱动 ZIP，移除 `curl`/`wget` 依赖。
- 将本地 ZIP 和已下载 ZIP 的校验暂存合并为单一 `stage` 子命令。
- 保持驱动发布、索引、配置和应用绑定逻辑在共享 Kotlin 层，维持现有并发锁和原子更新行为。

## 范围

本次包含 helper 命名调整、DEX 下载、`stage` 入口合并、相关构建和安装脚本调整、WebUI 调用和测试更新。

以下内容保持不变：

- Release 元数据请求继续使用 `PlatformBridge.fetchReleaseMetadata`。KernelSU WebView 使用 WebView `fetch`，独立 APK 使用 `HttpURLConnection`。
- `publishStaged` 继续留在 `commonMain` Kotlin 中，使用 `RepositoryMutationGuard` 串行化驱动仓库变更。
- 驱动 ZIP 格式、元数据约束、大小和条目限制、驱动 ID、目录布局、索引格式、配置格式和应用绑定格式。
- 文件选择器的浏览根目录 `/storage/emulated/0` 和现有 UI 交互。

不在本次范围内：

- 将 Release 元数据请求迁入 DEX。
- 将 `publish` 迁入 DEX。
- 保留 `curl`/`wget` 回退路径。
- 引入通用文件管理能力或系统 Storage Access Framework 文件选择流程。

## 命名与产物

| 项目 | 名称 |
|---|---|
| 包名 | `io.github.nku100.gpudriver` |
| 顶层类 | `DriverHelper` |
| 完整类名 | `io.github.nku100.gpudriver.DriverHelper` |
| 源码 | `module/src/main/java/io/github/nku100/gpudriver/DriverHelper.java` |
| 测试 | `module/src/test/java/io/github/nku100/gpudriver/DriverHelperTest.java` |
| DEX 产物 | `driver-helper.dex` |
| Gradle 任务 | `buildDriverHelperDex<Variant>` |
| 协议名 | `DRIVER_IMPORT_V1` 保持不变 |
| 暂存结果类型 | Java `StagedImport`，Kotlin `DriverStagedImport` |
| 发布方法 | `publishStaged` |

`BuildDriverHelperDex` 从当前构建变体的项目类中选出 `DriverHelper.class` 及其内部类，使用 Android SDK Build Tools 的 D8 单独生成 `driver-helper.dex`。安装脚本提取并校验该文件。`list` 和 `stage` 优先通过 `dalvikvm64` 启动模块目录下的 `driver-helper.dex`，找不到时回退到 `/system/bin/app_process`。`download` 固定通过 `/system/bin/app_process` 启动。

旧的 `DriverPathHelper`、`driver-importer.dex`、`prepare` 和 `prepare-download` 全部移除。WebUI 与 DEX 随同一个模块 ZIP 更新，不提供旧名称兼容层。

## Helper 子命令

`DriverHelper` 提供三个子命令，分别负责目录浏览、网络下载和校验暂存。

### `list <path>`

保持现有行为。只允许浏览 `/storage/emulated/0` 下的目录和 `.zip` 文件，返回目录优先的稳定顺序。路径必须通过规范化和真实路径检查，越界符号链接、非普通文件和无法安全表示的控制字符不会返回。该命令不写入文件。

### `download <url> <driversRoot> <nonce> <expectedSize>`

下载 GitHub Release 驱动资产，并输出到模块私有目录。

输入约束：

- `nonce` 必须匹配 `[0-9a-f]{1,64}`。
- `driversRoot` 必须是真实目录，不能是符号链接。
- `expectedSize` 必须在 `1..536870912` 范围内。
- 初始 URL 必须是以 `https://github.com/<owner>/<repo>/releases/download/` 开头的 HTTPS 地址，不能包含查询参数、片段、反斜杠或 NUL。

下载规则：

- 使用 `HttpsURLConnection` 和系统证书校验，不覆盖默认主机名校验，不信任自定义证书。
- 最多跟随 5 次重定向。每次重定向目标和初始地址都必须是 HTTPS，且主机属于 `github.com` 或 `*.githubusercontent.com`。
- 使用 `User-Agent: GPU-Driver-Loader` 和 `Accept: application/octet-stream`，不发送 Cookie 或认证信息。
- 连接超时 20 秒，读取超时 60 秒；WebUI 侧继续通过 300 秒轮询上限控制整体下载时间。
- 响应存在 `Content-Length` 时，其值必须等于 `expectedSize`。
- 流式写入 `<driversRoot>/.download-<nonce>.zip.part`，同时统计实际字节数。超过 `expectedSize` 或 512 MiB 上限时立即中止。
- 下载完成时实际字节数必须精确等于 `expectedSize`，随后以原子改名生成 `<driversRoot>/.download-<nonce>.zip`。
- 失败、超时或取消时删除 `.part` 和未完成的 `.zip`，不修改现有驱动和索引。

下载命令只负责把字节写入模块私有目录，不解析或解压 ZIP。WebUI 沿用后台 shell runner 记录进程和状态文件，轮询 `.part` 大小显示进度，取消时终止下载进程并清理临时文件。DEX 进程退出码为 0 表示下载完成，非 0 表示失败。

`download` 必须通过 `app_process` 启动。裸 `dalvikvm64` 没有加载 Android Runtime 的 JNI，Conscrypt 在 HTTPS 握手初始化时会访问 `SystemProperties` 和 `NetworkSecurityPolicy` 并在 JNI 调用处失败；`app_process` 在 KernelSU root 上下文下可完成 DNS 解析、系统 CA 校验、HTTPS 请求和 GitHub 跨主机重定向。

### `stage <zipPath> <driversRoot> <nonce>`

校验一个 ZIP 并解压到模块私有暂存目录，供 WebUI 后续发布。

`stage` 不区分本地文件和下载文件，也不接收来源模式参数。路径浏览范围由 `list` 负责，下载目标由 `download` 自行生成。`stage` 只检查输入文件和归档内容：

- `nonce` 必须匹配 `[0-9a-f]{1,64}`。
- `driversRoot` 必须是真实目录，不能是符号链接。
- `zipPath` 必须是绝对路径规范化后的普通文件，不能是符号链接，大小必须大于 0 且不超过 512 MiB。
- `.snapshot-<nonce>.zip` 和 `.stage-<nonce>` 不得预先存在。
- 将输入复制到 `.snapshot-<nonce>.zip` 时使用 `CREATE_NEW` 和 `NOFOLLOW_LINKS`，并在复制过程中再次执行大小限制。

归档检查沿用现有安全和完整性约束：

- 校验 EOCD、中央目录、本地文件头、数据描述符和 CRC。
- 拒绝 ZIP64、加密、符号链接、重复路径、绝对路径、反向斜杠、`.`、`..`、控制字符和不支持的压缩方式。
- 保持现有压缩包大小、中央目录大小、条目数、元数据大小、驱动库数量和解压总大小限制。
- 计算压缩包和每个已提取文件的 SHA-256。
- 要求每个 `.so` 文件为 ARM64、小端、64 位、`ET_DYN` 共享库。
- 只将 `meta.json` 和 ZIP 根目录的 `.so` 文件解压到 `.stage-<nonce>`。

成功时输出 `DRIVER_IMPORT_V1\tOK\tSTAGE`，并继续返回 `ARCHIVE`、`META`、`ENTRY`、`FILE` 和 `STAGE` 字段。失败时输出 `DRIVER_IMPORT_V1\tERROR\t<code>` 并以非 0 退出。

无论成功或失败，`.snapshot-<nonce>.zip` 都会删除。失败时删除 `.stage-<nonce>`，成功时保留暂存目录交给 WebUI 发布。

## 启动方式与取舍

`list` 和 `stage` 只使用 `java.nio`、`java.util.zip`、`MessageDigest` 等纯 Java API，可以由 `dalvikvm64` 启动。WebUI 按以下顺序探测可执行文件，选择首个存在且可执行的候选，并通过 `exec ... -cp driver-helper.dex ...` 启动：

- `/apex/com.android.art/bin/dalvikvm64`：Android 11 及更高版本将 ART 放入 `com.android.art` APEX。
- `/apex/com.android.runtime/bin/dalvikvm64`：Android 10 将 ART 放入 `com.android.runtime` APEX。
- `/system/bin/dalvikvm64`：Android 5–9 的 ART 二进制位置，Android 10 同时保留兼容符号链接。

所有候选都不存在时回退到 `/system/bin/app_process`。`download` 继续固定使用 `app_process`。在 Android 17 arm64 设备上，`dalvikvm64` 启动 `list` 约 0.22–0.26 秒，`app_process` 约 1.1 秒；两者对同一驱动 ZIP 的 `stage` 输出和暂存文件一致。

调研过但当前未采用的方案：

- 系统 `ls`：经 `sh -c`/`su -c` 约 0.03–0.05 秒，但输出为按行文本。Android 8–13 与 Android 14/15 的 toybox 参数和转义行为不同，特殊文件名无法稳定解析，也不能检查符号链接真实路径是否越界。
- toybox/BusyBox：toybox 没有 `unzip`，其 `wget` 未接入 Android 系统 CA 和主机名校验。BusyBox 的 `unzip`/`wget` 可裁剪，但无法直接满足严格 ZIP 校验和系统 CA HTTPS，还会引入 GPL 与 TLS 库维护成本。
- 自建 C++ `list`：实测含 `su` 约 35 ms，但需要为 5 个 ABI 额外打包和执行原生程序。当前先复用现有 DEX，暂不增加原生程序维护。

## WebUI 编排与发布

`DriverRepository` 根据操作类型调用 helper：

- 本地 ZIP：`list` 浏览目录，用户确认后调用 `stage`，解析暂存结果并调用 `publishStaged`。
- 在线 ZIP：调用 `download`，等待完整下载并生成 `.download-<nonce>.zip`，再调用 `stage`。如果 Release 资产提供 `sha256`，在进入 `publishStaged` 前核对 `ARCHIVE` 哈希。
- `publishStaged` 负责最终策略检查、暂存文件哈希和 ELF 复核、重复驱动检查、在 `RepositoryMutationGuard` 保护下移动目录、原子替换 `index.json` 以及失败回滚。

任何下载、校验、哈希核对或发布失败都不得改变当前已安装驱动、驱动索引和应用绑定。成功后继续刷新驱动列表并展示现有导入结果。

## 错误与清理

保留并使用以下错误码：

- `INVALID_ARGUMENT`
- `INVALID_PATH`
- `ACCESS_DENIED`
- `STORAGE_ERROR`
- `INVALID_ARCHIVE`
- `UNSUPPORTED_ARCHIVE`
- `LIMIT_EXCEEDED`
- `INVALID_DRIVER_LIBRARY`
- `INVALID_ARCHIVE_HASH`
- `TRANSFER_FAILED`

下载失败映射为 `TRANSFER_FAILED`。导入失败或取消时，清理本次生成的 `.part`、`.download`、`.snapshot` 和 `.stage` 文件。重复导入同一驱动时保持当前行为，核对已安装文件哈希后返回已有驱动记录。

## 验证

- `DriverHelperTest` 覆盖 `list`、`stage` 路径检查、快照、ZIP 安全校验、下载 URL 和大小检查、失败清理。
- `DriverRepositoryTest` 和导入集成测试覆盖 `OK STAGE` 协议、下载启动、取消清理、预期 SHA-256 比对、重复导入和发布失败回滚。
- `DriverRepositoryTest` 和 `DriverHelperLaunchTest` 覆盖 `list`/`stage` 优先使用 `dalvikvm64`、回退 `app_process`，以及 `download` 继续固定使用 `app_process`。
- `DriverDownloadShellTest` 覆盖后台下载 runner、进度轮询、取消和状态文件，不再测试 `curl`/`wget` 命令生成。
- 运行 `./gradlew :webui:testAndroidHostTest :webui-app:assembleDebug :module:zipRelease`，确认模块 ZIP 包含 `driver-helper.dex` 且不包含 `driver-importer.dex`。
- 在 Redmi K70 Pro 的 KernelSU WebUI 验证多个仓库元数据加载、在线下载、进度显示、取消、导入、重复导入、损坏或超限文件和失败清理。
- 在 AVD 独立 APK 验证在线下载、本地 ZIP 导入和取消清理，确认元数据请求和驱动下载都不依赖 `curl`/`wget`。
