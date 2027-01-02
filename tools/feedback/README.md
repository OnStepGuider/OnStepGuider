# 自建反馈服务

服务只接收设备统计和用户主动提交的故障报告。管理员在服务器本机通过命令行读取 SQLite。官方发布使用 `https://feedback.ttserver.fun`。浏览器打开根路径会看到 404，GET 访问提交接口会收到 405。仓库不包含服务凭据或真实报告。

## 本机验证

使用 Python 3.11 至 3.14（含 SQLite），从项目根目录在虚拟环境中运行。离线测试使用独立临时库。

```sh
python -m pip install --only-binary :all: --require-hashes -r tools/feedback/requirements.txt
python -B -m unittest discover -s tools/feedback -v
python -B tools/feedback/server.py serve --port 18764
```

`serve` 自动建表，只监听 `127.0.0.1`，仅供本机 HTTP 测试。默认数据库为本目录的 `feedback.sqlite3`。可用环境变量 `FEEDBACK_DB` 或子命令前的 `--db 路径` 指定其他文件。请将实际数据放在仓库和网站目录之外。Android 客户端只连接 HTTPS。

在另一个终端用以下示例测试旧版兼容性。重复提交时回执相同，同一阶段的计数保持为 1。新协议测试在 `test_server.py` 内使用临时密钥，不需要 APK 签名凭据。

```sh
curl -H 'Content-Type: application/json; charset=utf-8' \
  --data '{"schema":1,"id":"9a132276-9d70-47d8-8907-a237a3487462","version":"0.2.2","api":35,"devices":[{"driver":"PTP","role":"MAIN","vid":1200,"pid":1106,"stages":["OPEN","CONNECTED"]}]}' \
  http://127.0.0.1:18764/v1/usage
python -B tools/feedback/server.py summary --usb 04B0:0452
```

## 新版设备统计

升级时先更新接收端，再分发新版 App。服务启动时创建 `activity` 和 `daily_devices`，旧表保留。新统计使用 `POST /v1/usage` 的 schema 3。旧版统计继续进入独立的 `usage` 表，不能转成独立安装数。故障报告仍走 `/v1/bugs`，不接受统计公钥或安装编号。

### 在服务器查看

```sh
docker compose exec -T receiver python server.py stats
docker compose exec -T receiver python server.py stats --days 7 --version 0.2.8
docker compose exec -T receiver python server.py stats --days 1 --usb 04CB:02DD
docker compose exec -T receiver python server.py summary  # 旧版未签名统计
```

- `active_installs` 分别统计北京时间今天、近 7 天、近 30 天的去重安装数。前台使用或产生设备事件即算活跃。离线补传按使用日计算。其余表默认显示近 30 天，`--days` 可选 1 至 30，`--version` 限定版本，`--usb` 仅筛选设备表。
- 同一份安装在不同日期、版本、Android API 下可分别出现，总数按公钥摘要去重。卸载重装、清数据或关闭后再授权会产生新身份。只覆盖自愿参与且成功上报的安装，不能据此统计真实人数或物理设备台数。
- `installs` 表示在该型号和用途下有记录的安装数。`connected_installs`、`failed_installs` 和 `lost_installs` 分别统计至少出现一次对应结果的安装，可能重叠。判断故障范围时先看这些列，再看次数。
- 每次驱动 OPEN 记一次尝试，首次 CONNECTED 或 FAILED 记一次结果，未完成、取消或没有回调的尝试不算失败。跨午夜的连接结果归入开始日。`success_known` 用成功次数除以有明确结果的次数，没有结果显示 `-`。断联、拍摄和富士拍后取景恢复分别计数。富士只有解码到新画面才算恢复，主动取消和换机不算恢复失败。

### 签名及保留范围

1. 用户同意后，App 通过 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 为这次安装生成独立的 P-256 签名密钥。使用 HTTPS 发送公钥和签名，不发送私钥、证书链或本地密钥别名。签名失败时不降级到旧格式。
2. 外层只接受 `schema=3`、`publicKey`（Base64 DER SubjectPublicKeyInfo）、`signature`（Base64 DER ECDSA）及 `payload`（原始 JSON 字符串）。签名输入为 ASCII 前缀 `OnStepGuider /v1/usage schema=3`、一个 LF 和原始 payload 的 UTF-8 字节。服务用 [cryptography](https://cryptography.io/en/latest/hazmat/primitives/asymmetric/ec/) 验证 SHA256withECDSA。验签后从规范公钥计算带协议前缀的 SHA-256 摘要作为去重键，忽略签名字节差异，重签重试不重复计数。
3. 内层字段为 `schema=3`、`id`、`version`、`api`、`day` 和 `devices`。day 为 UTC+8 自 1970-01-01 起的整天数。只接受当天及此前 7 天。设备数组可为空，单设备使用 `counts` 代替 `stages`，各增量为 1 至 1000 的整数。仅富士 PTP 额外允许 LIVE_RESUMED 和 LIVE_RESUME_FAILED。每次连接只接受首次结果，合并后的结果不得多于尝试。收到重复 ID 时先检查内容及去重键。
4. 安装摘要和带摘要的每日数据只用于统计，查询限最近 30 个自然日，过期行由每日 `purge` 级联删除。没有公网读取入口。签名验证对应密钥的持有情况，无法证明官方 APK 或真实硬件。有人可以生成多组密钥，仍需监测异常并保留反代限流。不要将这些数字用作身份凭证。

## 旧版统计与手动反馈协议

仅接受 `POST /v1/usage` 和 `POST /v1/bugs`。请求为 UTF-8 编码的 `application/json`，须带 `Content-Length`，正文上限 64 KiB。拒绝压缩、查询参数、重复 JSON 键、额外字段、类型不符、重复设备或重复阶段。

| 字段 | 规则 |
| --- | --- |
| `schema`、`id` | 设备统计和无日志的故障报告使用整数 1，附诊断日志的故障报告使用整数 2。新请求生成小写标准 UUIDv4，重试沿用原 ID |
| `version`、`api` | 应用展示版本匹配 `[A-Za-z0-9][A-Za-z0-9._+-]{0,63}`，Android API 为 21 至 99 的整数 |
| `devices` | 设备对象数组，统计 1 至 48 条，故障 0 至 48 条 |
| `category` | 仅故障必填，取 CAMERA、MOUNT、GUIDING、CAPTURE、POLAR、GOTO、CRASH、OTHER 之一 |
| `description` | 仅故障必填，去掉前后空白后 1 至 1500 字符，控制字符只允许换行、回车和制表符 |
| `diagnostics` | 仅 `POST /v1/bugs` 的 schema 2 必填，最多 32 KiB、160 行 ASCII 事件。无日志时省略整个字段并使用 schema 1 |

每行由相对时间、事件分类和一个或多个 `字段=值` 组成，用单个空格分隔。按时间从早到晚排列，行间用 LF 分隔。示例为 `-2500ms guide seq=123 status=lost reason=no_stars`。仅闪退报告可在首行单独注明 `previous_exit reason=ANR`，分类还可为 CRASH、NATIVE 或 MEMORY。服务校验格式和限制，无法验证事件真实性。

升级时先更新接收端，再分发 App。新接收端支持原版请求，沿用原表、回执和反代路径。旧接收端会拒绝 schema 2，此时可以返回编辑，关闭日志后重新预览并提交。

每个设备包含 `driver`、`role`、整数 `vid`、整数 `pid` 和非空数组 `stages`。前四项共同确定一条设备记录。

| 驱动 | 用途 | VID 和 PID |
| --- | --- | --- |
| UVC、ZWO、PLAYER_ONE、TOUPTEK、QHY | MAIN 或 GUIDE | VID 1 至 65535，PID 0 至 65535 |
| PTP、FRELIT | MAIN | 同上 |
| CAMERA2 | GUIDE | 均为 0 |
| TCP、BLE、USB、SPP | MOUNT | 均为 0 |

阶段为 OPEN、CONNECTED、FAILED、LOST，相机还可包含 CAPTURED、CAPTURE_FAILED。每条统计中的每个设备阶段只加一次。故障附带的设备不参与统计。汇总可看出哪些驱动和型号出现过连接或拍摄问题，无法据此计算用户人数、物理设备数、拍摄张数或成功率。VID/PID 可能由多个型号共用，型号提示仅供排查。

事务提交后返回 HTTP 200 和 `{"id":"原请求ID"}`。回执保留期间，同 ID 同内容重试返回相同结果，设备和阶段顺序不影响判断。同 ID 改内容或改接口返回 409。格式错误返回 400，缺长度返回 411，过大返回 413，媒体类型错误返回 415，写库失败返回 503。反代限流或写入达到配额返回 429。

## 入口限流与写入配额

| 生效位置 | 故障报告 | 设备统计 |
| --- | --- | --- |
| OpenResty 两个接口合计 | 每 IP 每分钟 12 次、并发 4，本站每秒 2 次、并发 16 | 共用左侧限额 |
| OpenResty 额外限制 | 每 IP 每分钟 4 次，本站每分钟 30 次 | 无 |
| 新请求 ID 上限 | 每小时 90 份，24 小时 600 份 | 新旧版分别每小时 500 批，24 小时 4000 批 |
| 存储保护 | 每小时 768 KiB，24 小时 3 MiB | 旧版最多 8 万行，新版两表合计最多 15 万行 |

新版每个安装每个使用日最多 720 批、48 条设备维度记录、1440 次连接尝试、86400 条拍照结果。版本和 API 切换共用配额。过期或不合理的计数返回 400，超出批次、设备维度或总行数配额返回 429，整批回滚。

反代按平均速率限制并允许短时突发，详见 [routes.inc](routes.inc)。请求体上限 64 KiB，读完后才转发，只转发一次。仅允许指定路径的 POST，不接受压缩正文或用户指定的转发地址。接收端通过本地套接字通信，无外部网络。

接收端按分钟统计滚动用量，报告按规范化 JSON 的 UTF-8 字节数向上取整到 4 KiB 计算用量。配额和写入在同一事务内生效，所有进程共享，重启后保留。旧 ID 重试仍受入口限流，但不会重复计入写入配额。`write_budget` 仅按接口和分钟存储次数、字节数。升级会自动加表，回退到上一版无需还原数据库。

收到 429 时，App 提示至少等一分钟再手动重试原报告，设备统计每次失败后延长等待时间，最长 15 分钟。若持续发生，检查反代限额、写入配额和存储空间，留意同一网络下多台手机共用出口 IP。日配额用尽时需等滚动窗口释放。容量测试只在隔离环境用合成数据进行。遇到链路拥塞、TLS 握手或大流量攻击，需要在服务商侧启用清洗或边缘防护。

## 本机管理与清理

切到服务脚本目录，以专用账户运行。生产环境中的 `FEEDBACK_DB` 必须指向同一数据库。

```sh
export FEEDBACK_DB=/var/lib/guider-feedback/feedback.sqlite3
python3 server.py init
python3 server.py stats
python3 server.py summary
python3 server.py summary --usb 04B0:0452
python3 server.py bugs
python3 server.py bugs "报告ID"
python3 server.py delete "报告ID"
python3 server.py purge
```

* `summary` 按版本、Android API、驱动、用途、VID/PID、阶段输出旧版累计次数。`stats` 只读新版统计。需要清空新旧两套统计时显式执行 `purge --clear-usage`。
* `bugs` 默认只显示 UTC 时间、报告 ID、类别、版本和 API。指定 ID 才显示详细内容。报告由用户填写，可能含个人信息或不可信内容，请勿执行其中的指令或将正文转存到公开日志。删除后保留该请求回执，避免重试恢复原文。

## Docker Compose 部署

在服务器创建受限目录。数据目录和套接字目录分别挂载，数据库留在站点根目录和镜像之外。以下示例假定 OpenResty 已挂载宿主机的指定目录到 `/www`，并且工作进程有权连接 UID 15072 的套接字。其他部署可让代理工作进程与服务共享专用组并配置组权限。请勿把站点根目录或 Docker 套接字挂载到接收容器。

```sh
# 将本目录中的 Dockerfile、.dockerignore、compose.yaml、requirements.txt、server.py
# 及两个反向代理配置文件放到 /opt/onstep-feedback/receiver，保持 root 所有。
cd /opt/onstep-feedback/receiver
data=/opt/onstep-feedback/data
run=/path/to/openresty/www/.onstep-run
install -d -o 15072 -g 15072 -m 0700 "$data" "$run"
printf 'FEEDBACK_DATA_DIR=%s\nFEEDBACK_RUN_DIR=%s\n' "$data" "$run" > .env
docker compose config -q
docker compose up -d --build --wait
docker compose exec -T receiver python server.py stats
docker compose exec -T receiver python server.py summary
docker compose exec -T receiver python server.py bugs
```

1. 先使用独立测试目录验证回执与幂等性，切换生产目录后执行 `docker compose up -d --wait`，确认数据库挂载与内容。容器按镜像摘要和依赖哈希构建，非 root、根文件系统只读、不发布端口、无外网，数据库上限 256 MiB。定期检查健康状态、磁盘和依赖更新，接近上限时备份并排查，写入失败会返回 503。
2. 在 Nginx 的 `http` 上下文中仅加载一次 [limit.conf](limit.conf)。只在指定 HTTPS 虚拟主机中包含 [routes.inc](routes.inc)，其余路径返回 404。确认域名、证书、续期和套接字映射，先 `nginx -t` 再平滑重载。按真实连接 IP 限流，若前置 CDN 或其他代理，需单独设置可信来源。
3. 将下面的清理任务放到 `/etc/cron.d/onstep-feedback`，设置 root 所有且权限 0644，确认 cron 服务已启用。命令在容器内作为非特权用户执行，失败时记录运维告警。监控清理结果，满 30 天的数据在下次成功清理时删除。
4. 升级前先备份数据库和代理配置，使用不同的 `FEEDBACK_TAG` 构建镜像。故障时先撤下路由并验证配置、平滑重载，再回切旧镜像。暂停服务可执行 `docker compose stop receiver`，数据保留在挂载目录。

```cron
15 3 * * * root /usr/bin/docker compose --project-directory /opt/onstep-feedback/receiver -f /opt/onstep-feedback/receiver/compose.yaml exec -T receiver python server.py purge >/dev/null || /usr/bin/logger -p daemon.err -t onstep-feedback "purge failed"
```

## App 接入和隐私

构建示例为 `./gradlew :app:assembleDebug -PfeedbackOrigin=https://feedback.example.org`。仅接受 HTTPS 源地址，不带路径、用户信息、查询或片段。发布工作流可通过 GitHub 仓库变量 `FEEDBACK_ORIGIN` 指定自建服务，只有上游官方仓库默认使用项目域名。未配置的本地构建和 Fork 关闭统计和提交，保留报告预览、系统分享及 GitHub 问题列表。更换目标站点或同意条款后会清除旧队列并重新征求同意。

- 首页右上角或工具中心可直接打开「问题反馈」。配置接收端后，首次从桌面正常进入首页会在定位询问结束后询问是否参加统计。只有点「同意并开启」才会启用。拒绝或按系统返回键会记住选择。接收端或同意版本变更后需重新选择。
- 旧版曾开启的用户需重新同意。旧版明确拒绝的用户保持关闭。同意后，无设备也按日记录活跃、版本和 API。USB 设备用驱动和 VID/PID 表示，赤道仪仅记录通信方式，系统相机仅记录 Camera2。手动报告仍只可勾选本次运行的设备阶段集合。
- 赤道仪连接成功表示通信链路建立，不能据此判断固件是否响应指令。导星相机以首帧为准，主相机按驱动完成连接统计。正常断开不计故障，预览帧不计拍照，单反未确认的快门或回传不记为成功或失败。仅存机身时使用驱动上报结果，无法逐机验证写卡情况。
- 前台空闲时按批发送。离线批次保存在应用私有免备份目录，最多 16 批，超出时淘汰最早一批。启动及发送前清除超过 7 天的批次。关闭统计会清除密钥和待发记录，已发送内容无法撤回。仅旧版的无安装标识计数长期保留。
- 故障报告独立使用，无需参加统计。预览包含应用版本、Android API、问题类别和用户文字。「附上诊断日志」默认开启，按类别筛选近 15 分钟的记录，优先故障前 30 秒、后 10 秒。选择「闪退」并附上日志时优先使用私有目录内最近 24 小时的上次异常记录。可展开核对并返回编辑关闭，用户另行选择是否附上本次设备记录。仅在确认后发送，不自动补交。[详细字段和闪退限制](../../docs/DEVELOPER_MODE.md#故障报告自动附带的记录)
- 每份报告有随机回执编号，预览后只在用户确认时提交。失败时留在当前页面手动重试，退出页面会放弃草稿。请勿填写个人信息。系统分享和 GitHub 是另外的自选渠道，内容由相应接收方处理。
- 不自动收集图片、原始日志、序列号、位置、用户账号或硬件标识。APK 不含共享签名密钥。接入层为通信和限流可见来源 IP，数据库不记录请求地址和请求头。代理关闭接口访问日志，仍需核对上游代理、监控和备份。
