# 轻语 LightChat

轻量、本地优先的 Android AI 聊天客户端，面向 Android 8.0（API 26）及以上设备。项目以 Kotlin 与原生 Android View 构建，开源在 [GitHub](https://github.com/FoolishWiser/LightChat) 与 [Gitee](https://gitee.com/FoolishWiser/LightChat)。

## 下载安装

当前公开版本为 **1.4.1**（versionCode 7），采用独立的公开发布签名。

| 下载方式 | 地址 |
| --- | --- |
| Gitee（国内推荐） | [qingyu-1.4.1-release.apk](https://gitee.com/FoolishWiser/LightChat/raw/updates/qingyu-1.4.1-release.apk) |
| GitHub Releases | [v1.4.1](https://github.com/FoolishWiser/LightChat/releases/tag/v1.4.1) |
| GitHub 更新镜像 | [qingyu-1.4.1-release.apk](https://raw.githubusercontent.com/FoolishWiser/LightChat/updates/qingyu-1.4.1-release.apk) |
| 更新清单（Gitee 主源） | [update.json](https://gitee.com/FoolishWiser/LightChat/raw/updates/update.json) |

校验值见更新清单中的 `size` 与 `sha256`。下载后可在 Linux、macOS 或 PowerShell 中核对：`sha256sum qingyu-1.4.1-release.apk`（PowerShell 使用 `Get-FileHash -Algorithm SHA256`）。

> **从旧个人版升级**：仓库没有公开旧历史；1.4.0 是首个公开版本，使用全新生成并保存在仓库外的发布密钥签名。旧个人版 1.3.1 使用不同证书，**不能直接覆盖安装**，需要先卸载旧版再安装当前公开版本。卸载会清除应用私有目录中的会话、图片与设置；当前不提供跨签名自动迁移。安装后请重新配置 API Key。
>
> **从 1.4.0 升级**：1.4.1 与此前公开版本使用同一发布签名，可直接覆盖安装，或等待应用内更新提示；无需卸载，也不会清除本机会话与设置。
>
> **仅使用你自己的凭据**：公开版本已移除内置共享 API Key，不包含任何维护者个人凭据或旧发布证书。首次使用前请打开“设置 → API Key”填写自己的 API Key。

## 功能

- **流式对话**：默认指向 OpenCode Go；OpenCode 主机使用 OpenAI Responses HTTP API（`/openai/v1/responses`，无状态请求），自定义 Base URL 使用 Chat Completions。支持正文与推理过程流式显示、折叠思考内容、停止、重试与重新生成。
- **多模型与图片**：OpenCode 模型目录按需拉取并本地缓存，会话可独立选择模型。支持拍照与相册选图、发送前预览与移除；仅视觉模型会上传图片。
- **思考中联网**：模型可在回答过程中调用 `web_search(query)` 与 `web_fetch(url)`，按需多轮搜索和读取网页；搜索在多个公共引擎间回退、清洗并去重结果，回答附带可展开的参考来源卡片。
- **Go 额度**：设置页可查询并展示 OpenCode Go 的用量窗口与重置时间；自定义服务未实现对应端点时会显示查询不可用。
- **本地历史**：SQLite 保存会话与消息，图片保存在应用私有目录；支持置顶、按时间分组、分页加载、重命名、删除、清空、保留数量上限及自动清理。
- **阅读体验**：浅色与深色主题、横竖屏适配、Markdown 常用语法与 LaTeX 公式渲染。
- **软件更新**：设置页“软件更新”检查 manifest、下载 APK、支持进度显示与取消、校验文件大小和 SHA-256，并由系统安装器确认包名、版本号与签名连续性。支持断点续传与失败重试。

## 首次使用

1. 安装 release APK，并确认系统允许安装来自该来源的应用。
2. 在“设置 → API Key”填入你自己的凭据并保存，可用“测试连接”检查配置。默认服务地址为 `https://opencode.ai/inference/go`，可改用其他兼容的 HTTPS 服务。
3. 返回聊天页发送消息；需要实时网页信息时开启输入栏的“联网”开关。
4. 已有新版本时可在设置页手动检查更新。

## 隐私与数据

- 对话内容、历史记录、图片和设置保存在设备本机。只有发起模型请求时，必要的对话内容、图片和参数才会发送到你配置的 API 服务。
- 自定义 API Key 仅保存在本机；优先由 Android Keystore 加密。系统加密存储不可用时应用会降级并在设置页明确提示。使用 OpenCode 主机时可能发送用于路由与提示缓存的会话标识。
- 开启联网搜索后，查询词及待读取的 URL 会发送到第三方搜索引擎或网站，对方可能记录请求信息与设备 IP；应用不会把 API Key 交给搜索或网页读取服务。公共搜索服务可能限流、改变页面结构或不可用。
- 应用不收集使用统计或崩溃信息，不要求账号登录，不提供云同步。网络安全配置禁止明文流量；系统备份与设备间迁移已关闭。
- 清空应用数据或卸载应用会删除本机会话、图片与设置，无法由应用恢复。

## 从源码构建

环境要求：

- JDK 17
- Android SDK：Platform 35、Build Tools 36.0.0（`compileSdk 35`、`targetSdk 34`、`minSdk 26`）
- 仓库自带 Gradle Wrapper 8.13；Android Gradle Plugin 8.7.3、Kotlin 2.0.21
- 如 SDK 不在默认位置，请设置 `ANDROID_SDK_ROOT`（或 `ANDROID_HOME`），也可创建不入库的 `local.properties`

```bash
# 在 Git Bash、Linux 或 macOS 上
./gradlew testDebugUnitTest lintDebug assembleDebug
# 调试包输出：app/build/outputs/apk/debug/app-debug.apk
```

Windows 命令提示符或 PowerShell 可使用 `gradlew.bat`。依赖仓库同时配置了国内镜像与官方源，构建时请保持网络可用。Robolectric 会单独下载测试用 Android 运行时，默认使用 Maven Central；首次测试网络较慢时可通过 `ROBOLECTRIC_DEPENDENCY_REPO_URL=https://maven.aliyun.com/repository/public`（或 `-Plightchat.robolectricRepoUrl=...`）切换到 HTTPS 镜像。

### 构建并签名发布包

发布包需要自行提供签名材料，密钥绝不入库。设置以下环境变量后运行构建脚本：

```bash
export LIGHTCHAT_RELEASE_STORE_FILE=/secure/path/lightchat-release.p12
export LIGHTCHAT_RELEASE_STORE_PASSWORD='…'
export LIGHTCHAT_RELEASE_KEY_ALIAS=lightchat-release
export LIGHTCHAT_RELEASE_KEY_PASSWORD='…'
bash scripts/build-release.sh
bash scripts/verify-apk.sh
```

发布包输出到 `dist/qingyu-<version>-release.apk`。也可以直接用 Gradle 属性 `lightchat.release.storeFile`、`lightchat.release.storePassword`、`lightchat.release.keyAlias`、`lightchat.release.keyPassword` 提供相同配置，详见 [发布维护说明](docs/RELEASING.md)。不配置签名时只应构建 debug 包。请妥善离线备份签名密钥与口令；丢失后无法继续为已安装用户提供覆盖升级。

## 双源更新

公开版本默认使用以下更新通道，均指向对应仓库的独立 `updates` 分发分支：

| 优先级 | 来源 | 清单地址 |
| --- | --- | --- |
| 主源 | Gitee | `https://gitee.com/FoolishWiser/LightChat/raw/updates/update.json` |
| 镜像回退 | GitHub | `https://raw.githubusercontent.com/FoolishWiser/LightChat/updates/update.json` |

选择 Gitee 为主源，是因为主要用户位于中国大陆；GitHub 作为不可用或滞后时的镜像回退。检查更新时先请求 Gitee：如果它已经返回比当前已安装版本更新的清单，就立即使用它，避免两个源短暂不同步时发生版本回退；若 Gitee 请求失败、清单无效或仍不高于当前版本，再尝试 GitHub，并取可达源中的最高版本。所有源都失败时才报告错误。

更新清单使用 `schema: 1`，包含 `versionCode`、`versionName`、`apk`、`sha256`、`size`、`minSdk` 与 `notes`。APK 必须与清单位于同一目录。下载过程校验长度与 SHA-256，安装前再由 Android 校验包名、版本号及签名证书与已安装应用一致。更新源可随构建覆盖（仅允许 HTTPS）：

```bash
./gradlew assembleDebug \
  -Plightchat.updateManifestUrl=https://updates.example.com/update.json \
  -Plightchat.updateMirrorManifestUrl=https://mirror.example.com/update.json
```

发布新版本时运行 `bash scripts/publish-update.sh "更新说明"` 会在 `build/update-site/` 生成待分发的 APK 与 `update.json`；同步到两个仓库的 `updates` 分支并做匿名下载验证的完整流程见 [发布维护说明](docs/RELEASING.md)。

## 项目结构

| 路径 | 内容 |
| --- | --- |
| `app/src/main/java/com/qingyu/aichat/core/` | 会话协调、流式快照、工具循环与端点策略 |
| `app/src/main/java/com/qingyu/aichat/net/` | OpenCode/Chat Completions/Responses、SSE、模型目录与搜索客户端 |
| `app/src/main/java/com/qingyu/aichat/data/` | SQLite、仓库、上下文装配、历史保留与图片存储 |
| `app/src/main/java/com/qingyu/aichat/tools/` | 联网工具、网页正文提取与公网地址校验 |
| `app/src/main/java/com/qingyu/aichat/settings/` | 设置、密钥存储与额度格式化 |
| `app/src/main/java/com/qingyu/aichat/ui/` | Activity、适配器、Markdown 与 LaTeX 渲染 |
| `app/src/main/java/com/qingyu/aichat/update/` | 清单解析、多源检查、断点续传、摘要校验与 APK 验证 |
| `app/src/test/` | JVM 单元测试（包括本机回环 HTTP 与 Robolectric） |
| `scripts/` | 发布构建、单测/Lint 脚本、APK 静态校验与清单生成 |
| `.github/workflows/ci.yml` | GitHub Actions：单元测试、Lint、构建调试包 |

## 测试与已知限制

`./gradlew testDebugUnitTest` 会运行 26 个测试类，覆盖流解析、请求构造、搜索清洗、工具预算、历史保留、Markdown/LaTeX、消息区过程与回答顺序的布局回归、设置页冒烟测试以及多源更新回退、清单校验、下载断点续传和摘要校验。`./gradlew lintDebug` 执行 Android Lint。测试使用本机回环服务或模拟数据，不依赖真实 API Key。

- 应用是本地优先的单机侧载客户端，不提供云同步或多端历史同步。
- 模型回答质量、可用模型与额度取决于你选择的服务；公共搜索页结构变化可能影响某个引擎，客户端会回退到其他引擎。
- `web_fetch` 不执行 JavaScript、不读取需要登录的页面或二进制/PDF，且受到正文大小、工具轮次与来源数量预算限制；禁止访问内网地址。
- 应用内更新依赖同一发布签名，且需要用户授予系统安装权限；只支持完整 APK，不支持增量补丁。
- 发布前的自动化测试不能替代真机验证；相机、相册、系统安装器与网络连通性应在目标设备上检查。

## 贡献与安全

欢迎提交 Issue 与 Pull Request，请先阅读 [贡献指南](CONTRIBUTING.md)。不要在 Issue、日志、测试夹具或提交中放入真实 API Key、Keystore、口令或带凭据的 URL。安全问题请按 [安全策略](SECURITY.md) 私下报告。

## 许可

本项目基于 [MIT License](LICENSE) 开源。第三方依赖遵循各自许可；Android、Gradle、Kotlin 及相关商标归其各自权利人所有。
