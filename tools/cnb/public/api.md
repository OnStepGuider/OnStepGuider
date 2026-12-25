# 地平线上 · Android 更新清单

| 渠道 | JSON | 下载页 |
| --- | --- | --- |
| 正式版 | [stable.json](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/stable.json) | [releases](https://cnb.cool/OnStepGuider/releases/-/releases) |
| 测试版 | [beta.json](https://cnb.cool/OnStepGuider/api/-/git/raw/main/app/beta.json) | [beta](https://cnb.cool/OnStepGuider/beta/-/releases) |

使用 HTTPS GET 获取所选渠道的 JSON。只处理 `schema = 1` 且 `channel` 匹配的清单。

- `available = false` 表示尚无安装包，此时不提供下载链接。
- 当 `available = true` 且 `versionCode` 大于本机版本时，可提示升级到 `versionName`。
- 从 `url` 下载 APK，核对字节数 `size` 和十六进制摘要 `sha256` 后再安装。校验失败时请停止安装。
