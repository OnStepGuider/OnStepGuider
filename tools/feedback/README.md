# 自建反馈服务

服务只接收设备统计和用户主动提交的故障报告。管理员在服务器本机通过命令行读取 SQLite。官方发布使用 `https://feedback.ttserver.fun`。浏览器打开根路径会看到 404，GET 访问提交接口会收到 405。仓库不包含服务凭据或真实报告。

## 本机验证

使用 Python 3.11+（含 SQLite），从项目根目录运行。离线测试使用独立临时库。

```sh
python -B -m unittest discover -s tools/feedback -v
python -B tools/feedback/server.py serve --port 18764
```

`serve` 自动建表，只监听 `127.0.0.1`，仅供本机 HTTP 测试。默认数据库为本目录的 `feedback.sqlite3`。可用环境变量 `FEEDBACK_DB` 或子命令前的 `--db 路径` 指定其他文件。请将实际数据放在仓库和网站目录之外。Android 客户端只连接 HTTPS。

在另一个终端用以下示例测试。重复提交时回执相同，同一阶段的计数保持为 1。

```sh
curl -H 'Content-Type: application/json; charset=utf-8' \
  --data '{"schema":1,"id":"9a132276-9d70-47d8-8907-a237a3487462","version":"0.2.2","api":35,"devices":[{"driver":"PTP","role":"MAIN","vid":1200,"pid":1106,"stages":["OPEN","CONNECTED"]}]}' \
  http://127.0.0.1:18764/v1/usage
python -B tools/feedback/server.py summary --usb 04B0:0452
```

## 接口与统计口径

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
| 新请求 ID 上限 | 每小时 90 份，24 小时 600 份 | 每小时 500 批，24 小时 4000 批 |
| 存储保护 | 每小时 768 KiB，24 小时 3 MiB | 汇总表最多 8 万行 |

反代按平均速率限制并允许短时突发，详见 [routes.inc](routes.inc)。请求体上限 64 KiB，读完后才转发，只转发一次。仅允许指定路径的 POST，不接受压缩正文或用户指定的转发地址。接收端通过本地套接字通信，无外部网络。

接收端按分钟统计滚动用量，报告按规范化 JSON 的 UTF-8 字节数向上取整到 4 KiB 计算用量。配额和写入在同一事务内生效，所有进程共享，重启后保留。旧 ID 重试仍受入口限流，但不会重复计入写入配额。`write_budget` 仅按接口和分钟存储次数、字节数。升级会自动加表，回退到上一版无需还原数据库。

收到 429 时，App 提示至少等一分钟再手动重试原报告，设备统计每次失败后延长等待时间，最长 15 分钟。若持续发生，检查反代限额、写入配额和存储空间，留意同一网络下多台手机共用出口 IP。日配额用尽时需等滚动窗口释放。容量测试只在隔离环境用合成数据进行。遇到链路拥塞、TLS 握手或大流量攻击，需要在服务商侧启用清洗或边缘防护。

## 本机管理与清理

切到服务脚本目录，以专用账户运行。生产环境中的 `FEEDBACK_DB` 必须指向同一数据库。

```sh
export FEEDBACK_DB=/var/lib/guider-feedback/feedback.sqlite3
python3 server.py init
python3 server.py summary
python3 server.py summary --usb 04B0:0452
python3 server.py bugs
python3 server.py bugs "报告ID"
python3 server.py delete "报告ID"
python3 server.py purge
```

* `summary` 按版本、Android API、驱动、用途、VID/PID、阶段输出累计次数。统计仅保存计数器，不保留逐次设备清单。需要清空全部统计时显式执行 `purge --clear-usage`。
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
- 开启后只记录实际接入的型号级事件。同一进程内，每种型号、用途、阶段只统计一次，连接失败和成功可以同时出现。USB 设备用驱动和 VID/PID 表示，赤道仪仅记录通信方式，系统相机仅记录 Camera2。设备未进入连接流程时没有记录。
- 赤道仪连接成功表示通信链路建立，不能据此判断固件是否响应指令。导星相机以首帧为准，主相机按驱动完成连接统计。正常断开不计故障，预览帧不计拍照，单反未确认的快门或回传不记为成功或失败。仅存机身时使用驱动上报结果，无法逐机验证写卡情况。
- 前台空闲时按批发送。离线批次保存在应用私有免备份目录，最多 16 批，超出时淘汰最早一批。启动及发送前清除超过 7 天的批次。关闭统计会清除待发记录，已发送内容无法撤回。已汇总计数长期保留。
- 故障报告独立使用，无需参加统计。预览包含应用版本、Android API、问题类别和用户文字。「附上诊断日志」默认开启，按类别筛选近 15 分钟的记录，优先故障前 30 秒、后 10 秒。选择「闪退」并附上日志时优先使用私有目录内最近 24 小时的上次异常记录。可展开核对并返回编辑关闭，用户另行选择是否附上本次设备记录。仅在确认后发送，不自动补交。[详细字段和闪退限制](../../docs/DEVELOPER_MODE.md#故障报告自动附带的记录)
- 每份报告有随机回执编号，预览后只在用户确认时提交。失败时留在当前页面手动重试，退出页面会放弃草稿。请勿填写个人信息。系统分享和 GitHub 是另外的自选渠道，内容由相应接收方处理。
- 不自动收集图片、原始日志、序列号、精确位置、用户账号或安装标识。接口无公网读取功能，无 APK 内置密钥。接入层为通信和限流可见来源 IP，数据库不记录请求地址和请求头。代理关闭接口访问日志，仍需核对上游代理、监控和备份。公开写入接口无法保证报告来自真实用户，异常时应暂停写入或进一步限流。
