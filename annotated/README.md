# 中文教学批注版源码

本目录是 `src/` 的**教学批注副本**：15 个 Java 文件的代码逻辑与原 `src/` **逐字符一致**，只在原代码基础上新增了中文注释。原 `src/` 未作任何修改。

## 用途

- 课堂展示：解释每个文件、类和方法在做什么、为什么这么写。
- 小组三人各自读懂代码：每个方法都配有展示话术和可能被问到的问题。

## 注释标签

- 【作用】：这个方法/类做什么。
- 【为什么】：为什么这样设计，而不是另一种写法。
- 【展示讲法】：台上可以怎样用一句话解释它。
- 【可能提问】：老师/同学可能问什么，怎么答。
- 【术语】：首次出现的专有名词的通俗解释。
- 【数据结构】：涉及的数据结构及其选型理由。

每个文件顶部还有一段总览：一句话职责、对应的 PPT 页码、核心概念列表。

## 文件清单

 CampusArea.java       24 个校园区域的多边形数据与点命中判断
 CampusMap.java        地图绘制、缩放、拖动、点击选区
 CampusWindowRoot.java 自绘缓冲，修复 Windows 中文输入法残影
 FoundItem.java        不可变记录类，字段与校验
 ItemType.java         物品类型枚举
 JpegOrientation.java  EXIF 方向标签的读取与回写
 LostAndFoundWindow.java 主窗口，串起地图、搜索、侧栏、上报
 Main.java             程序入口与示例数据种子
 PhotoFiles.java       照片导入：格式嗅探、方向纠正、缩放
 PhotoViewer.java      可缩放的照片查看窗口
 ReportForm.java       上报表单、校验与文件选择
 ReportIndex.java      三套索引与最小候选集搜索
 ReportStore.java      .report 文件的读写与原子保存
 SearchBar.java        搜索条件控件与过滤条件构造
 Ui.java               配色、字体、圆角控件

## 验证

已用脚本剥离所有注释并忽略空白后逐字符比对：15 个批注文件与 `src/` 中对应文件的代码完全相同。
