# DKU Lost & Found

CS 201 期末项目。这个 Java Swing 桌面应用以昆山杜克大学校园地图为入口，帮助拾到物品的人发布招领记录，也让寻找失物的人按地点、类型和日期查阅记录。

## 功能

- **地图找物**。地图有 24 个可点击区域。点击编号或区域内的任意位置，就能查看该区域的记录。地图支持滚轮缩放、拖动和 `Fit map`。
- **组合筛选**。悬浮搜索栏支持物品类型、校园区域和起止日期，两个日期边界都包含在结果中。可以只填部分筛选条件。点 `Clear` 会清空条件和地图选区，并收起结果或详情。
- **发布招领**。点左下角 `+` 填写物品名称、类型、拾获时间、位置、联系方式和照片。描述可选。可以从下拉列表选地点，也可以点击地图。
- **查看详情与大图**。点搜索结果可查看拾获地点、时间、描述和联系方式，点 `View photo` 可放大、缩小、查看保存尺寸或适应窗口。

## 在 Windows 上运行

需要 **JDK 17 或更高版本**。当前版本用 Windows 上的 JDK 25 编译和验证，无需 Maven、Gradle 或第三方库。

### PowerShell

从 GitHub 克隆仓库后，在仓库根目录运行以下命令。

```powershell
$sources = Get-ChildItem -LiteralPath '.\src' -Filter '*.java' | Select-Object -ExpandProperty FullName
New-Item -ItemType Directory -Path '.\out\classes' -Force | Out-Null
javac --release 17 -encoding UTF-8 -d '.\out\classes' $sources
if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
Copy-Item -LiteralPath '.\src\campus-map.jpg' -Destination '.\out\classes\campus-map.jpg' -Force
java -cp '.\out\classes' Main
```

`campus-map.jpg` 必须在运行时类路径的根目录。上面的复制命令会将它放在 `Main.class` 所在的输出目录。

### IntelliJ IDEA

1. 使用 **File → New → Project from Existing Sources**，选择仓库根目录，并按现有源码创建 Java 项目。
2. 在 **File → Project Structure** 设置 Project SDK。若 `src` 未自动识别为源码目录，右键 `src`，选 **Mark Directory as → Sources Root**。
3. 打开 [Main.java](src/Main.java)，点击 `main` 方法左侧的绿色三角。若 IDEA 找不到地图资源，可用上面的 PowerShell 命令核对编译输出和资源位置。

## 录入、照片与数据

- 拾获时间按北京时间填写，格式为 `YYYY-MM-DD HH:MM`。筛选日期使用 `YYYY-MM-DD`。
- 手机和邮箱至少填一项。如果填写了邮箱，保存前会在本地核查格式。校验不发送邮件，也不验证地址是否能收件。
- 建议选择 JPEG 或 PNG 图片，源文件大小上限为 30 MiB。导入时将长边超过 1400 像素的图片等比缩小，随后以 JPEG 编码写入记录。原文件仍保存在原处。大图窗口的 `100%` 对应已保存的图片尺寸。
- 这是单机应用，默认数据目录是 `%USERPROFILE%\DKU Lost and Found`。每条报告有一个 `<UUID>.report` 文件，内含版本标识、记录字段和图片。重启后会读回记录，详情照片在打开相应条目后读取。
- 可以在关闭软件后复制数据目录来备份。请把真实联系方式和照片留在本机。若要单独演示，先按前述命令编译，再运行 `java '-Ddku.data.dir=.\out\demo-data' -cp '.\out\classes' Main`。

## 源码与设计

| 文件 | 负责内容 |
| --- | --- |
| [Main.java](src/Main.java)、[LostAndFoundWindow.java](src/LostAndFoundWindow.java) | 启动应用并连接地图、搜索、详情和录入流程 |
| [CampusArea.java](src/CampusArea.java)、[CampusMap.java](src/CampusMap.java)、[Areas.md](src/Areas.md) | 区号、地图坐标、缩放、拖动与点击判定 |
| [FoundItem.java](src/FoundItem.java)、[ItemType.java](src/ItemType.java)、[ReportForm.java](src/ReportForm.java) | 报告模型、物品分类、表单与输入校验 |
| [SearchBar.java](src/SearchBar.java)、[ReportIndex.java](src/ReportIndex.java) | 搜索条件、索引和结果排序 |
| [ReportStore.java](src/ReportStore.java) | 报告文件格式、保存和恢复 |
| [PhotoFiles.java](src/PhotoFiles.java)、[PhotoViewer.java](src/PhotoViewer.java) | 照片导入、缩略图和大图 |
| [Ui.java](src/Ui.java) | DKU 蓝绿配色、通用 Swing 控件与弹窗设置 |

### 数据结构与交互

- `List<CampusArea>` 保存 24 个固定区域，区域边界使用 `Polygon`。绘制与点击检测使用同一份几何数据。点击位置先从界面坐标转换回原始地图坐标，再判断属于哪个区域。修改分区时保留已有编号，因为已保存报告用编号关联地点。
- `EnumMap<ItemType, List<FoundItem>>` 按类型索引，`HashMap<Integer, List<FoundItem>>` 按区域编号索引，`TreeMap<LocalDate, List<FoundItem>>` 按校园日期索引。索引桶共享不可变的报告对象。
- 组合查询从适用的索引中选择较小的候选集合，再核对全部条件。日期查询通过 `TreeMap` 的范围视图略过无关日期。结果按拾获时间从新到旧排序，相同时按报告 ID 排序。
- 保存时先在同一目录写临时文件，写完后再原子移动到最终文件名。保存成功后才将记录加入搜索索引。表单导入图片、保存报告和详情读图由 `SwingWorker` 执行，以降低阻塞界面的可能。
- 下拉菜单与提示由独立 Swing 弹窗承载。录入表单滚动时关闭菜单，避免它留在原位置遮挡字段。

## 验证流程

| 场景 | 预期结果 |
| --- | --- |
| 点击 6 区，追加日期和类型条件，再点 `Clear` | 结果符合全部筛选条件，清除后回到地图 |
| 录入时点击地图，再填写格式错误的邮箱并提交 | 地点同步到表单，错误邮箱出现提示，记录不会写入 |
| 提交一条带照片的报告，再关闭并重启 | 搜索能够找到该记录，详情能打开大图 |
| 打开录入的下拉菜单并移动表单滚动位置 | 菜单收起，表单字段仍清晰可见 |
| 调整窗口宽度或 Windows 显示缩放 | 搜索栏按空间排成一行或两行，长选项文字完整 |

## 团队协作与资料来源

从最新的 `main` 拉出任务分支，验证后通过 PR 提交。详见 [GitHub Issues](https://github.com/yiheb626-dev/CS201-FinalProject/issues)、[团队协作流程](CONTRIBUTING.md) 和 [Codex 仓库指引](AGENTS.md)。

校园底图来自昆山杜克大学公布的 [2023 校园地图](https://gsi-static.dukekunshan.edu.cn/wp-content/uploads/2025/01/21144607/DKU-Campus-Map-2023.pdf)。仓库内的 `campus-map.jpg` 是程序所用的裁剪版本，点击分区与编号为本项目所设。

项目开发使用 ChatGPT/Codex 辅助编写和调试部分代码、验证交互，并补充注释与说明。课程报告和展示中的 AI 使用说明应包含具体用途和有代表性的交互记录。
