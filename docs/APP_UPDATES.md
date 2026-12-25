# 应用更新与首发迁移

## 在手机上使用

打开 **工具中心 → 应用更新**。顶栏能显示版本号时也可直接点版本号。默认检查安装包所属渠道，手动选择会保存到本机。使用测试版的用户希望转入正式版时，选择 **正式版**。每次只读取所选渠道的一份公开清单。

- 自动检查默认开启。主页在前台停留约 12 秒后，空闲时检查。每个渠道每 24 小时最多自动尝试一次。发现可更新版本时，首页版本号旁显示圆点，工具中心入口显示“有更新”。不会弹窗、下载或自行安装。
- 手动点 **检查更新** 可立即复查，也能找回忽略的版本。忽略记录绑定渠道、发布序列、版本代码和安装包摘要。切换渠道会取消当前任务并清掉旧渠道待安装的文件。
- 新版本提供了说明时，**更新内容** 会出现在下载按钮上方。超过三行时点 **展开全文**。没有待下载的更新时，点当前版本旁的 **本版更新** 可离线查看已安装版本的说明。
- 看到目标版本和大小后点 **确认下载**。下载时可以取消。离开前台、关掉更新抽屉或开始观测会中止正在进行的检查、下载或复核。导星、丢星回捕、校准、导星助手测量、暗场、远程循环采集、单反拍摄及星图转动期间，请等任务结束再更新。
- 校验通过后，Android 8 及以上若需要授权，点 **去授权**，允许本应用作为安装来源。返回后需再点 **安装更新**，应用重新核验文件，然后由系统安装器询问。可以取消。请在安装前结束观测、保存数据并断开设备。

### 填写本版更新内容

在打标签或手动构建前，用本次变化替换 [release-notes.txt](../app/src/main/assets/release-notes.txt)。使用 UTF-8 纯文本，每行一条，优先写最影响观测的变化，无需添加标题或项目符号。文件上限为 4096 字节。说明将公开发布，勿写入私人信息或内部链接。

构建时把说明打进 APK。[发布脚本](../tools/cnb/notes.py) 从本次 APK 读取说明，生成 GitHub 和 CNB 发布页的“更新内容”，并随 CNB 的 `schema=1` 清单发送可选字符串 `releaseNotes`。补发直接读取原 APK，避免把新说明带入旧版本。清单没有说明时沿用原下载界面，旧客户端忽略这个字段。已安装的 `1.5.40-beta.2` 在首次升级前看不到新提示，升级后可查看本版更新。

### 旧测试包如何处理

| 本机和目标包的情况 | 处理方式 |
| --- | --- |
| 同包名、同正式签名，目标 `versionCode` 更高 | 正常更新。例子为 `1.5.40 / 162` → `1.0.0 / 163`。Android 比较内部代码，顶栏显示名称可以调低。 |
| 目标代码相同且名称和发布序列相同 | 已是当前版本。 |
| 目标代码低于本机，或相同代码对应不同版本 | 拒绝覆盖。常见于测试版领先正式版，可以留在原安装上等下一次更新。 |
| 旧 Debug 签名、签名缺失或不匹配 | 拒绝覆盖。先备份，需要更换签名时只能由用户自行迁移。 |
| 渠道尚未发布，`available=false` 且 `versionCode=0` | 正常无更新，包括旧调试包。 |
| 下载异常、校验失败、清单早于本机发布序列 | 安全停止。不要关闭签名验证或强制降级。 |

**备份先于卸载。** 尚未包含更新模块的旧包看不到应用内提示，需要在发布说明或测试群提前告知。将照片、日志和需要保留的导出文件复制到电脑或应用目录以外，确认备份可打开。Android 10 及以上的单反照片通常在 `Download/OnStepGuider`，旧系统还要检查应用专属 DCIM 目录。截图保存设备档案、焦距、像元、站点、校准和导星参数。应用内部偏好、暗场库、校准、离线星库等可能随卸载丢失，目前没有整套配置的一键恢复功能。重装后应核对设备，按需重拍暗场、校准并重新下载星库。

确认备份后，确实需要重装的用户自行卸载旧包，再从 [CNB 正式版](https://cnb.cool/OnStepGuider/releases/-/releases) 或 [CNB 测试版](https://cnb.cool/OnStepGuider/beta/-/releases) 获取官方 APK。应用不会卸载旧版本或清数据。相关系统要求见 Android 的[版本管理](https://developer.android.com/studio/publish/versioning)、[应用签名](https://developer.android.com/studio/publish/app-signing)和[安装来源授权](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls())。

## 正式首发建议保留内部版本代码

1. 在 GitHub 主仓库准备好正式发布的代码和展示名称，例如 `1.0.0`。保持包名 `com.beichen.guider`、原正式签名以及 Gradle 中的 `update_generation` 不变。核对之前直接发给测试者或只在 GitHub 发布的 APK，将 Gradle 本地 `versionCode` 基准设到至少这些安装包的最大代码。CNB 无法得知未同步的包。
2. 在 **Build & Release APK** 手动输入新标签，例如 `v1.0.0`，先不勾选两个发布开关。核对构建产物、版本代码、签名和实机覆盖安装。推送标签会直接发布，不适合演练。新标签不要复用已上传过的附件名。
3. 正式确认后，手动选择同一提交和目标标签，勾选 `publish_release` 和 `publish_cnb`。也可按默认规则推送新标签。每次完成后再开始下一次发布。以该次构建实际输出的版本代码为准。
4. 核对 GitHub Release、CNB 附件、清单和一台同签名测试设备。切换到正式版检查、下载和安装，验证设备档案及参数仍可读。测试渠道单独保留，后续测试版也要高于最新正式版代码。
5. 发布后发现功能问题时，在 GitHub 回退有问题的功能，使用新标签、更高的代码和相同签名重新构建。不要把清单改回旧 APK。

### 渠道和编号规则

| 输入 | 分发仓库 | 包内默认渠道 |
| --- | --- | --- |
| `v1.0.0` 等通常标签 | `OnStepGuider/releases` | 正式版 |
| `v0.*` 或任何含连字符的版本，如 `v1.0.0-rc.1` | `OnStepGuider/beta` | 测试版 |
| 手动构建不带连字符的 `v0.x`，明确勾选 `stable_zero` | `OnStepGuider/releases` | 正式版 |

`stable_zero` 只改变这一次的分发渠道。后续 `v0.x` 正式版也需手动选择，带连字符的标签会被该开关拒绝。不要再单独推送同一个标签。这个开关不重置版本代码。

[发布工作流](../.github/workflows/release.yml)按同一个并发组串行构建。[编号脚本](../tools/cnb/versioning.py)匿名读取 CNB `api/main` 的同一份 Git 快照。原发布序列取 `max(Gradle 基准 + 1, 94 + GITHUB_RUN_NUMBER, 两个渠道最大代码 + 1)`。如果清单无法读取或发布序列不一致，停止构建。构建前的读操作不会修改清单。签名构建会核对正式证书指纹。

[分发脚本](../tools/cnb/publish.py)在上传前重新读取两个渠道，拒绝过期版本。完全相同的清单允许重试验证。若另一发布抢先占用了版本代码，停止并按新版本重新构建。已经创建的 GitHub Release 或 CNB 附件可能仍然可见，应先核查。上传后匿名回读 APK 及校验文件，核对通过才快进更新目标清单。单独发布 GitHub Release 不更新 CNB 计数，后续需核对这类包的最高代码。

如果 GitHub 已发布而 CNB 中断，请在 GitHub Actions 里选择 [Retry CNB distribution](../.github/workflows/cnb-retry.yml)，在 master 上填写已发布的标签。它从 GitHub 取回原 APK 和校验文件，核验附件摘要、正式签名、包名、版本、渠道和发布序列后再补发。此流程不会重新构建、占用新版本代码或覆盖已有附件。若已出现更新版本或附件校验失败，请先核实两边的文件和清单。

## 仅在决定放弃覆盖安装时将代码重置到 1

这是预留的人工切换流程。当前发布序列为 `0`，未设置清单字段时也按 `0` 处理。正常首发不执行以下操作。重置不能让高代码旧包直接降级，也不能解决签名不同的问题。

1. 暂停发布并等所有在途任务结束，保存旧 Git 提交、两份清单、签名指纹和旧包摘要。提前发出备份说明。若旧包不支持发布序列，必须另行通知用户。
2. 通过独立评审在 GitHub 修改 Gradle 中的 `update_generation` 为下一个整数，例如 `1`，并把本地 `versionCode` 调为 `1`。和过去任一序列都不要复用同一个编号。保持签名和包名。此时新旧配置不配对，发布流程会拒绝继续。
3. 在受控维护窗口内，将 CNB `api/main` 中 `app/stable.json` 和 `app/beta.json` **一次提交同时**切换为同一新序列的空清单。两份文件分别如下。`sync.py initialize` 只初始化空仓库，不能重置已有仓库。常规发布脚本没有强制回退开关。

```json
{"schema":1,"channel":"stable","generation":1,"available":false,"versionCode":0}
```

```json
{"schema":1,"channel":"beta","generation":1,"available":false,"versionCode":0}
```

4. 匿名核对两份清单。手动演练正式标签，确认新序列取 `max(Gradle 基准, 两个渠道最大代码 + 1)`，不再叠加原 Actions 序号。首次两份为空时是 `1`。按上节正式步骤只发布新正式版，测试版保持空白直至准备好代码大于 `1` 的新测试包。
5. 旧测试用户按迁移提示备份并自行重装，或等待新序列的代码超过本机。新包会拒绝旧发布序列清单，即使旧包数字更高。手动检查会绕过旧的忽略记录和检查时间。首次已有新安装后，不要将两个渠道切回旧序列。

## GitHub Actions 签名与 CNB 镜像配置

### 发布触发与签名密钥

仅允许 `tifisht`（账号 ID `134150901`）在原仓库（GitHub 仓库 ID `1494665246`）发起和重跑签名、CNB 同步、初始化及补发。转移仓库后沿用原 ID，API 请求使用当前仓库路径。Fork 和在旧地址重建的仓库不能通过此检查。

`tifisht` 创建新的 `v*` 标签会触发[发布工作流](../.github/workflows/release.yml)，手动运行只允许选择 `master` 和未使用的标签。签名前会核对当前 `master`、标签指向、同提交的完整 Android CI 和该提交关联的已合并外部 PR 审批。失败、取消或无法确认时停止。标签误发后请先核对 GitHub Release 和两份 CNB 清单，避免移动或复用旧标签。

构建任务没有正式签名凭据，先上传仅保留一天的未签名包。独立签名任务只接收本次构建的指定产物，签名前后核对包名、版本、发布序列与渠道，签名后校验正式证书。下面四项只供签名步骤使用，缺失会停止发布。配置入口位于 **Settings → Secrets and variables → Actions**。
- `RELEASE_KEYSTORE_BASE64`
- `RELEASE_KEYSTORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

**权限限制**　独立签名任务只能减少可信工作流的凭据暴露范围。当前仓库仍使用仓库级 Secrets，修改工作流的写权限等同于可使用这些凭据。普通贡献者仅授予 `Read`，并确认没有通过团队继承更高权限。只读成员可以下载未过期的签名演练产物。当前 GitHub Free 组织私有仓库不支持分支与标签规则集、环境密钥隔离或强制审批。CODEOWNERS、审核检查和签名条件均无法阻止直接推送或改写工作流。开放写权限前，先解决[凭据隔离](https://docs.github.com/en/actions/reference/security/secure-use)并复核发布人限制。外部 Actions 必须固定到完整提交 SHA。

### CNB 仓库与令牌权限

| 仓库 | 用途 | GitHub Actions 密钥 | 所需权限 |
| --- | --- | --- | --- |
| [app](https://cnb.cool/OnStepGuider/app) | 私有源码，单向同步 GitHub 的 `master` | `CNB_APP_TOKEN` | 代码读写 + 基础信息只读 |
| [releases](https://cnb.cool/OnStepGuider/releases/-/releases) | 公开正式版 APK 与 SHA-256 | `CNB_RELEASES_TOKEN` | 代码读写 + 版本发布读写 |
| [beta](https://cnb.cool/OnStepGuider/beta/-/releases) | 公开测试版 APK 与 SHA-256 | `CNB_BETA_TOKEN` | 代码读写 + 版本发布读写 |
| [api](https://cnb.cool/OnStepGuider/api) | [正式版清单](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/stable.json) 与 [测试版清单](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/beta.json) | `CNB_API_TOKEN` | 代码读写 |

- [CNB sync](../.github/workflows/cnb.yml) 在推送到 GitHub `master` 时检查目标仓库的路径和私有状态，仅快进推送该分支。请在 GitHub 开发，避免直接修改 CNB 镜像。需要重试时可在 Actions 手动运行；仅首次建库时勾选 `initialize`（在独立目录中初始化空的公开仓库并跳过已有内容）。
- 四个 CNB 令牌分别限定到表中对应的单一仓库。轮换时先更新对应的 Actions Secret，验证成功后再撤销旧令牌。

## 客户端校验与测试

[正式清单](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/stable.json)和[测试清单](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/beta.json)使用 `schema=1`，必须与所选渠道一致。客户端限定清单不超过 64 KiB，安装包不超过 512 MiB。APK URL 必须完全符合对应仓库、标签和 `OnStepGuider-v<版本名>.apk`，仅允许一次指向 `https://asset.cnb.cool` 的附件跳转。客户端不携带发布凭据。

下载时逐块校验字节数和 SHA-256。系统读取包名、版本名称、版本代码及当前签名。安装包和已安装应用都必须只含同一正式签名，证书 SHA-256 为 `EC517C13D21DE15ECB60F8C13D5BDB788A66DB189B7AB95AC77326898A4B36DE`。校验通过的文件只通过私有缓存的 FileProvider 提供临时只读授权。授权返回后再校验，最终由系统执行安装。

```powershell
python -B -m unittest discover -s tools/cnb -v
.\gradlew.bat :app:testDebugUnitTest --tests "com.beichen.guider.update.*"
.\verify.ps1 full --serial emulator-5580
```

将模拟器序列号换成专用 AVD 的实际编号。发布测试只操作临时本地仓库。设备测试读取真实调试 APK 和文件授权，GUI 的 `shortcuts` 与 `guide` 检查入口、开关和导星中的保护。完整的正式签名覆盖安装需要两份同签名正式构建，不能用调试包代替。详见[本地测试说明](CI.md)。
