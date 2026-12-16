# 中文星名数据

本目录的 `index.json` 保留西方 88 星座的边界和连线，恒星标签按 HIP 编号与中国传统星名对应。名称数据包含以下来源和改动。

- [Stellarium 中国星空文化](https://github.com/Stellarium/stellarium/tree/master/skycultures/chinese) 的中文恒星名由 Karrie Berglund、Sun Shuwei等贡献，主要依据 Yi Shitong 的 *Chinese and Western Contrast Star Chart and Catalogue 1950.0*。作者与参考文献见[来源说明](https://github.com/Stellarium/stellarium/blob/master/skycultures/chinese/description.md)。中文星名改编数据沿用 [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) 许可。
- 按本项目离线星表的 HIP 编号选取中文名，保留北极星、织女星、牛郎星等常用名，并将勾陈一、织女一、河鼓二等列作可搜索别名。无传统名称的有编号恒星采用星座名加星号。重名时附加 HIP 编号。
- 深空天体按本地星表的首个标识匹配。部分中文标签为英文俗名的意译或类型描述，供显示和检索使用，非正式命名。

引擎读取 `common_names` 中的 `native` 和 `english`。两项均填入中文以兼容引擎的语言选择。应用同时读取扩展字段 `aliases` 和 `icrf`。前者保留星表别名，后者来自随包星表，依次为赤经和赤纬，单位是弧度。引擎对象可用时优先采用引擎计算的位置。
