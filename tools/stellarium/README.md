# 星图标签排版

应用使用 [Stellarium Web Engine](https://github.com/Stellarium/stellarium-web-engine/tree/1fa2d3bbb19f66ebb0de6deed3090391497c8047) 的 AGPL-3.0 版本。常规 Android 构建直接打包已生成的 JS 和 WASM。修改原生排版时，在仓库根目录使用 Linux、Emscripten 3.1.5、SCons 4 和 GNU patch 重新生成两份文件。

```sh
set -eu
repo="$PWD"
rev=1fa2d3bbb19f66ebb0de6deed3090391497c8047
work=$(mktemp -d)
cd "$work"
curl -fL "https://codeload.github.com/Stellarium/stellarium-web-engine/tar.gz/$rev" -o source.tar.gz
echo 'c7724d7bf1b56c60d317d5c83a12311555c72484515a6f5573f144ff6a3ca2f8  source.tar.gz' | sha256sum -c -
tar xf source.tar.gz --strip-components=1
patch -p1 < "$repo/tools/stellarium/labels.patch"
emscons scons -j2 mode=release werror=no
cp build/stellarium-web-engine.js build/stellarium-web-engine.wasm "$repo/app/src/main/assets/stellarium/"
```

引擎逐帧按优先级排版，已选目标优先，其他名称与已有文字相交时暂时隐藏。点击命中只考虑当前实际绘制的名称。Android 界面通过 `BeichenSky.reserveLabelArea` 传递归一化矩形，原点在左上角。0 至 7 对应状态栏、工具栏、夜视、设置、目标卡、搜索、停止按钮和提示。8 和 9 由网页的罗盘及望远镜名称占用。矩形宽高为零时释放占位。

## 回归检查

1. 在应用内搜索 M31，视场保持 45°，检查目标名称与仙女座名称。缩放至 12°，两者分离时应能同时显示。
2. 在猎户座大星云附近检查 90°、25°、5° 和 1° 视场，尤其注意选中标签与亮星、相邻标签和罗盘的位置。检查 3° 视场的昴星团。
3. 横屏分别测试 800×480（240 dpi，字体 160%）、1280×720（360 dpi，字体 130%）、2400×1080（420 dpi）和 1920×1200（240 dpi）。打开并关闭搜索、图层与目标卡，检查预留区域随控件变化而释放。
