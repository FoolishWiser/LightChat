# 发布维护说明

本文面向维护者，描述如何构建签名 APK、验证产物以及更新 Gitee 与 GitHub 的公开分发通道。不要把真实口令、私钥或带凭据的远程 URL 写入仓库、命令输出或发布说明。

## 1. 版本与签名

版本号定义在 [`app/build.gradle.kts`](../app/build.gradle.kts)：`versionCode` 必须单调递增，`versionName` 使用 `[0-9A-Za-z][0-9A-Za-z._-]{0,31}`。`minSdk` 为 26。修改版本时同步更新 [`CHANGELOG.md`](../CHANGELOG.md) 与 README 下载信息。

发布签名通过环境变量提供：

| 环境变量 | 含义 |
| --- | --- |
| `LIGHTCHAT_RELEASE_STORE_FILE` | PKCS12/JKS 密钥库文件路径（位于仓库外） |
| `LIGHTCHAT_RELEASE_STORE_PASSWORD` | 密钥库口令 |
| `LIGHTCHAT_RELEASE_KEY_ALIAS` | 私钥别名 |
| `LIGHTCHAT_RELEASE_KEY_PASSWORD` | 私钥口令 |

也可以使用对应的 Gradle 属性 `lightchat.release.storeFile`、`lightchat.release.storePassword`、`lightchat.release.keyAlias`、`lightchat.release.keyPassword`。只有四项齐全才会启用 release 签名；部分配置或指定文件不存在时 release 任务会失败。没有配置时不要分发 `assembleRelease` 的未签名产物。

首个公开版本 1.4.0 的密钥库由维护者离线保管。公开仓库、CI 和 APK 均不包含私钥或口令。密钥与口令应有受控的离线备份；丢失后无法为现网用户签发可覆盖安装的新包，只能以新证书重新开始。

## 2. 构建与验证

安装 JDK 17 与 Android SDK Platform 35、Build Tools 36.0.0，确认签名变量只在受控的本地环境中设置，然后在项目根目录运行：

```bash
bash scripts/build-release.sh
bash scripts/verify-apk.sh
```

构建脚本依次执行 JVM 单测、`lintDebug`、`assembleRelease`，将已签名 APK 复制为 `dist/qingyu-<versionName>-release.apk`，并调用静态校验。校验脚本优先使用 `app/build.gradle.kts` 指定的 Build Tools 版本，未安装时回退到 SDK 中最新的版本，检查包信息、权限、签名方案、证书摘要和 zipalign；可用 `BUILD_TOOLS_DIR` 固定工具目录，或把待检查的 APK 路径作为参数传入。个别预览版 apksigner 不打印证书指纹，脚本会提示；正式核验建议固定使用项目指定的 36.0.0。

发布前还应确认真机或模拟器上至少完成安装启动、密钥保存、一次对话、更新检查等冒烟验证；自动化测试不能代替真实设备。首次建立新发布证书后，用同一密钥再签一个 `versionCode` 更高的测试包，在测试设备上验证应用内下载、摘要校验、签名连续性和系统安装授权。

## 3. 生成更新清单

`updates` 分支只包含当前最新的 `update.json` 与同目录 APK，属于独立的发布制品分发分支，不从 `main` 直接合并。应用不会从此分支运行源码。

```bash
bash scripts/publish-update.sh "修复问题并改进更新检查。"
# 输出至 build/update-site/：
#   update.json
#   qingyu-<versionName>-release.apk
```

脚本从 `app/build.gradle.kts` 读取版本，从 `dist/` 读取发布包，由 [`scripts/generate_update_manifest.py`](../scripts/generate_update_manifest.py) 计算 SHA-256 和字节数并生成 UTF-8 JSON。需要 Python 3.8+（命令为 `python3` 或 `python`，也可用 `PYTHON_BIN` 指定）。`update.json` 字段如下：

```json
{
  "schema": 1,
  "versionCode": 6,
  "versionName": "1.4.0",
  "apk": "qingyu-1.4.0-release.apk",
  "sha256": "<apk 的 64 位小写十六进制 SHA-256>",
  "size": 12345678,
  "minSdk": 26,
  "notes": "更新说明"
}
```

生成器会检查文件名、版本、字节大小上限（100 MiB）和说明长度（最多 2000 字符）。APK 必须与清单处于同一发布目录；客户端解析时会强制这一约束。发布说明会展示在应用设置页，应只包含面向用户的变更，不放个人路径或凭据。

## 4. 同步到两个仓库

推荐把 GitHub 配为 `origin`、Gitee 配为 `gitee`（使用你的认证方式，不要把令牌写进 remote URL）：

```bash
git remote add origin https://github.com/FoolishWiser/LightChat.git
git remote add gitee https://gitee.com/FoolishWiser/LightChat.git
git push origin main
git push gitee main
```

### 首次创建 `updates` 分支

在一个独立临时目录工作，避免误删主工作树：

```bash
ROOT="$(pwd)"
WORK="$(mktemp -d)"
git worktree add --detach "$WORK" main
cd "$WORK"
git rm -rf .
cp "$ROOT/build/update-site/update.json" .
cp "$ROOT/build/update-site/"qingyu-*-release.apk .
git add update.json qingyu-*-release.apk
git commit -m "release: publish update artifacts"
git push origin HEAD:refs/heads/updates
git push gitee HEAD:refs/heads/updates
```

后续更新时，fetch 两个远端并在基于远端 `updates` 的临时 worktree 中替换为**仅两个文件**的新制品；不要在上一个制品上叠加旧 APK 或旧清单：

```bash
git fetch origin updates
WORK="$(mktemp -d)"
git worktree add --detach "$WORK" origin/updates
# 在 $WORK 中删除旧 update.json 与旧 APK，复制并强制 add 新制品（*.apk 默认被忽略）
# 提交后先推送 Gitee，再推送 GitHub：
git push gitee HEAD:refs/heads/updates
git push origin HEAD:refs/heads/updates
```

先发布主源 Gitee，再发布 GitHub 镜像。两个位置应使用同一份清单和 APK；若短时间不同步，客户端优先取 Gitee 的较新清单，Gitee 不可用或没有较新版本时再查询 GitHub。

GitHub Releases 可作为额外的人工下载入口，但应用内更新只依赖 `updates` 分支的 raw 清单，不依赖 Releases API：

```bash
gh release create v<versionName> dist/qingyu-<versionName>-release.apk \
  --title "LightChat v<versionName>" --notes-file CHANGELOG.md --latest
```

Gitee 的发行版附件可用其网页或 API 发布；不要将访问令牌写入脚本或文件。无论是否创建 Release，都必须确认 `updates` 分支的 raw 文件可匿名取得。

## 5. 发布后检查

1. 未登录的浏览器或全新 curl 会话访问 Gitee 主清单与 GitHub 镜像清单，确认都是最新版本、APK 文件名一致，且 `sha256`、`size` 与本地及另外一源一致。
2. 匿名下载两个源与 Release 附件，校验 SHA-256 和 APK 签名证书指纹一致；对旧公开版本确认指纹连续。
3. 核对 GitHub/Gitee 的 `main` 与 `updates` 提交、许可证、README 与仓库可见性；CI 应通过单测、Lint 和 debug 构建。
4. 检查公开代码树与历史不含密钥、Keystore、个人部署地址或内部会话材料。仅需公开的分支应推到远端，旧个人历史不得推送。
5. 在测试设备验证更新流程与签名一致性。不要为了测试而把生产密钥交给不受信任的环境。
