# Yeluzi

> 路子就野，不改了。

一个**离线优先**的安卓导航 App：导入 KML/KMZ 点位与路线，配上离线 MBTiles 底图，在没网的山野里也能定位、指路、记录轨迹。原生 Kotlin + osmdroid，不依赖 Google 服务，安装包约 5.5 MB。

![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white) ![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white) ![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)

## 写在前面

本应用由WorkBuddy（Deepseek-V4.1-Flash-1214模型）辅助（AI）制作，仅测试，注意甄别，户外实战请用大厂出品

## 功能特性

- **离线底图**：导入 MBTiles 离线包；应用内也可按地名或经纬度范围下载 2D 底图（OSM / HOT / Esri 卫星·街道·地形）与 3D 地形高程（Terrarium DEM），全部走标准 MBTiles，随时切换、删除。
- **KML / KMZ**：点、线、面与命名样式，KMZ 内嵌图标离线显示、网络图片后台缓存；导入即存为独立图层，可切换、删除。
- **定位与罗盘**：北斗/GPS（GNSS）卫星定位 + 网络粗定位兜底，状态栏显示参与定位的卫星构成；我的位置带朝向箭头，周围方位罗盘圈随地图旋转；侧边小指南针按钮开关罗盘圈。
- **导航**：选目标后显示距离/方位/到达提示与语音播报；到目标的虚线连接带方向箭头；`居中锁定`、`向上锁定`（航向朝上、地图随行进方向旋转）独立开关，拖动地图即解除跟随；双指旋转、长按恢复正北。
- **3D**：主界面 2D 底图透视倾斜视角；独立「3D 地形浏览」页用 DEM 高程做分层设色 + 晕渲的高度场，支持手势旋转/俯仰/缩放与起伏夸张。
- **轨迹**：录制（计时/路程/速度/高程/累计爬升，可暂停，长按结束）、列表管理、多倍速回放（2D/3D 跟随）、导出 720×1280 H.264 轨迹视频（含高程剖面与封面）。
- **黑夜 / 白天**：一键切换，界面与地图瓦片同步（浅色底图夜间反相压暗为深灰蓝；卫星影像只压暗降饱和），罗盘圈与指南针按底色自动切亮/深墨水。
- **开屏海报**：三张海报随机不重复 + 水波纹涟漪 + 初始化进度条 + 跳过；用 KML 打开应用时直达主界面。
- **小窗**：画中画 PiP，导航中回桌面自动进入小窗。

## 下载

| 文件 | 说明 |
|---|---|
| `Yeluzi-v0.9.2-debug.apk` | 调试签名安装包（约 5.5 MB），可直接安装或覆盖旧版；包名 `com.ychen.offlinenav` |
| `samples/示例台站-带图标.kmz` | 带图片标注的 KMZ 示例（点/线/面 + StyleMap） |
| `samples/示例台站.kml` | 纯 KML 示例（3 个点位 + 1 条巡检路线） |

> 离线底图体积较大（南京全市 z9–z17 约 68 MB），不随仓库提交；可用 `scripts/make_mbtiles.py` 自行生成，或在应用内「地图 → ②」下载。

## 快速上手

1. 安装 APK，首次打开允许定位（建议同时允许通知与后台运行，否则息屏后定位会被系统限制；vivo/OriginOS 还需：设置 → 电池 → 后台高耗电 → 允许「Yeluzi」；i管家 → 权限管理 → 自启动 → 允许）。
2. `地图` → 顶部「从文件导入 .mbtiles」选离线底图，或 ② 搜地名下载（南京有预设）；回到地图即用。
3. `导入KML` 选 KMZ/KML（KML 里的图片标注会离线显示）。
4. `我的位置` 定位一次（只跳一次，不锁定）；需要持续跟随时再开 `居中锁定` / `向上锁定`。
5. `开始导航（测试）`：蓝点带朝向、目标虚线 + 方向箭头、已走轨迹红线带箭头、语音播报；`3D` 切换倾斜视角（长按 `3D` 进 DEM 3D 地形浏览）。
6. `● 开始录制（测试）` → 暂停/继续 → 长按 `长按结束` 保存 → 播放（多倍速、2D/3D）→ 导出视频（自动存到相册 `Movies/Yeluzi`）。
7. `图层`、`轨迹` 管理已导入的图层与录制的轨迹；`夜间/白天` 一键切换主题与地图配色。

### 界面按钮速查

| 位置 | 按钮 | 作用 |
|---|---|---|
| 顶栏 1 | 导入KML / 地图 / 图层 / 轨迹 / 夜间·白天 | 导入、底图与下载、图层、轨迹、主题 |
| 顶栏 2 | 我的位置 / 居中锁定 / 向上锁定 / 3D / 小窗 | 单次定位、平移跟随、航向朝上跟随、视角、PiP |
| 右侧 | 小指南针 | 开关「我的位置」周围的东南西北罗盘圈 |
| 底栏 | 开始录制 / 暂停 / 长按结束；◀ 上一个 / 开始导航 / 下一个 ▶ | 轨迹录制、目标切换与导航 |

## 构建

环境：JDK 17、Android SDK（platform 34、build-tools 34）、Gradle Wrapper（仓库自带 8.9）。

```bash
# 1) 指向本机 Android SDK（这个文件不要提交）
echo "sdk.dir=$ANDROID_HOME" > OfflineNav/local.properties

# 2) 构建 debug 包
cd OfflineNav
./gradlew assembleDebug          # Windows: gradlew.bat assembleDebug

# 产物：app/build/outputs/apk/debug/app-debug.apk
```

- `minSdk 26`（Android 8.0）、`targetSdk 33`、`compileSdk 34`；Kotlin 2.0.20、AGP 8.5.2。
- 依赖只有三个：`androidx.core:core-ktx`、`androidx.appcompat`、`org.osmdroid:osmdroid-android`（视频导出直接用系统 `MediaCodec/MediaMuxer`，无三方库）。
- 正式发布请自备 keystore 签名（`app/build.gradle.kts` 目前只有 debug 配置）；**keystore 与 `local.properties` 已在 `.gitignore` 中**。
- `settings.gradle.kts` 先走阿里云镜像再走官方源；海外网络环境可把 `google()` / `mavenCentral()` 调前。

## 项目结构

```
OfflineNav/                        # Android 工程（Kotlin，单模块）
  app/src/main/java/com/ychen/offlinenav/
    MainActivity.kt                # 主界面：地图、图层渲染、导航、录制面板、3D 倾斜、画中画
    MapsActivity.kt                # 地图与缓存：底图包列表/切换/导入、2D 与 3D 在线下载
    LayersActivity.kt              # 图层缓存列表/切换/导入/删除
    Terrain3DActivity.kt           # 3D 地形浏览页
    Terrain3DView.kt               # DEM 高度场软件渲染（投影、排序、晕渲、手势）
    DemSampler.kt                  # Terrarium MBTiles 解码与双线性采样
    TerrainStore.kt                # 3D 地形包存储
    MapStore.kt                    # 底图包存储 + MapView 瓦片源应用
    MapDownloader.kt               # 2D 底图下载（多瓦片源）→ MBTiles
    PlaceSearch.kt                 # 地名搜索（Photon / Nominatim）+ 坐标/范围解析
    TerrainDownloader.kt           # DEM 高程瓦片下载 → MBTiles
    LayerStore.kt / FeatureStore.kt# KML 图层存储 / 要素 JSON 序列化
    Track.kt / TrackRecorder.kt    # 轨迹模型与存储 / 录制状态机
    TrackVideoExporter.kt          # 轨迹视频渲染 + MediaCodec 编码 + 封面
    TileReader.kt                  # 视频导出用瓦片读取（MBTiles + 在线兜底）
    TracksActivity.kt / PlaybackActivity.kt  # 轨迹列表 / 回放页
    KmlParser.kt                   # KML / KMZ 解析
    Overlays.kt                    # 覆盖物与手势（罗盘圈、指南针按钮、方向箭头、图钉）
    NavService.kt                  # 前台定位服务与 NavState（GPS+网络、搜星状态、速度航向补算）
    AppTheme.kt                    # 黑夜/白天调色板与地图瓦片滤镜
    SplashActivity.kt              # 开屏海报 + 进度条 + 跳过
  app/src/main/res/                # 图标、开屏图、主题、字符串
scripts/
  make_mbtiles.py                  # 桌面端抓瓦片生成 MBTiles（支持多区域多级别）
  make_sample_kmz.py               # 生成带图标的示例 KMZ
samples/                           # 示例 KML / KMZ
README.md / CHANGELOG.md / LICENSE / NOTICE / .gitignore
```

## 数据存储

| 路径（应用私有目录 `files/` 下） | 内容 |
|---|---|
| `layers/<id>.json` | KML 图层（要素、图标路径、名称、导入时间） |
| `maps/<id>.mbtiles` | 2D 底图包（导入或应用内下载） |
| `terrain/<id>.mbtiles` | 3D 地形高程包（Terrarium 编码） |
| `tracks/<id>.json` | 录制的轨迹 |
| `icons/` | KMZ 解出的图标、缓存网络图标 |
| SharedPreferences `offline_nav` | `active_map_id` / `active_layer_id` / `active_terrain_id` / `night_mode` |

所有数据保存在手机本地；应用不联网也能完成定位、显示、导航与录制。只有「在线底图、在线下载、地名搜索、网络图标」会访问下列第三方服务，应用本身不收集、不上传任何用户数据。

## 数据来源与声明

| 用途 | 来源 | 说明 |
|---|---|---|
| 2D 底图 | OpenStreetMap `tile.openstreetmap.de`（默认）、HOT `a.tile.openstreetmap.fr/hot` | © OpenStreetMap contributors，ODbL 许可 |
| 2D 底图 | Esri World Imagery / World Street Map / World Topo Map（`server.arcgisonline.com`） | 影像与地图版权归 Esri 及数据提供方；仅限小范围个人离线使用 |
| 地名搜索 | Photon（`photon.komoot.io`，主）、Nominatim（`nominatim.openstreetmap.org`，备） | 公共免费实例，有使用频率限制 |
| 3D 地形 | AWS Open Data「Terrain Tiles」（`elevation-tiles-prod`，Terrarium 编码） | Mapzen / AWS 开放数据：`registry.opendata.aws/terrain-tiles/` |
| 地图引擎 | osmdroid 6.1.20 | Apache-2.0 |

**使用边界**：以上都是免费公共服务，各自条款对批量下载 / 离线缓存有不同限制。本项目面向个人小范围、偶尔离线使用：**请勿大范围抓取、高频重复下载或商用分发**。需要大面积、商用或长期使用，请改用天地图 / MapTiler 等带 Key 的授权服务，或自建瓦片服务。公共服务可用性不受本项目控制（测试时 Nominatim 曾返回 502）；搜不到地名时可用「自定义范围」手动填 `西,南,东,北`。

## 已知限制

- 导航目前是点到点直线引导（距离 + 方位 + 到达判定），不是路网 turn-by-turn。
- 主界面 `3D` 是 2D 底图的透视倾斜视角；真 3D 地形在独立的「3D 地形浏览」页（DEM 高度场 Canvas 渲染），两者尚未叠加渲染（把 2D 贴图贴到 DEM 网格需要额外的 3D 渲染管线）。
- 3D 地形用 64×64 高度场均匀采样整个下载区域，区域越大细节越粗；未接入 3D 建筑 / 矢量瓦片；3D 地形浏览为深色画布，不随黑夜/白天切换。
- MBTiles 只支持栅格 PNG/JPG；单包瓦片数上限 20000；一次只跑一个下载任务，离开地图页会取消下载。
- 室内 / 高楼间 GNSS 漂移大，到达半径 25 米；卫星构成显示依赖机型上报（模拟器测试源不上报 `usedInFix`）。
- 高德 / 百度底图（GCJ-02 / BD-09 偏移约 500 m）与需要 Key 的服务未收录。
- 验证范围：Android 12 模拟器（320×640）上完成 v0.2.0~v0.9.2 的功能走查；真机 GPS 精度、语音播报、vivo 画中画 / 系统小窗实际观感、SAF 文件选择器导入仍待真机确认。

## 参与贡献

- 欢迎 Issue（请附机型、Android 版本、复现步骤、相关 logcat）与 PR。
- 提交前请确认：**不要提交** `local.properties`、keystore、`.mbtiles`、`.apk`、`android-sdk/`、`tools/`、`.workbuddy/`（已列入 `.gitignore`）；示例与截图请脱敏（不要带真实坐标轨迹、个人地图、真实地名点位）。
- 可参考的后续方向：2D 贴图与 DEM 网格融合的真 3D 渲染、路网路径规划、天地图等带 Key 源、轨迹 GPX 导入导出、英文界面。

## 开源协议

- 本项目源码采用 **Apache License 2.0**（见 [LICENSE](LICENSE) 与 [NOTICE](NOTICE)），Copyright 2026 Yeluzi。
- 可自由使用、修改、商用与再分发（包括闭源），需保留版权与许可声明、在修改过的文件中注明已修改、附上原始 `NOTICE`（如有）；贡献者授予明确的专利许可，同时不授予商标使用权。
- 第三方组件与数据遵循各自许可：osmdroid（Apache-2.0）、OpenStreetMap 数据（ODbL，需署名 © OpenStreetMap contributors）、Esri 影像 / 地图（Esri 及数据提供方）、Photon / Nominatim、AWS Terrain Tiles（Mapzen / AWS Open Data）。
- 使用本项目下载或分发的底图、地图数据时，请保留相应署名与许可要求，不要用于商业转售。

## 致谢

- [osmdroid](https://github.com/osmdroid/osmdroid)（Apache-2.0）
- OpenStreetMap 贡献者与 ODbL 数据
- Photon（komoot）与 Nominatim
- AWS Open Data / Mapzen Terrain Tiles
- Esri ArcGIS Online 公共瓦片服务

---

变更记录见 [CHANGELOG.md](CHANGELOG.md)（v0.1.0 → v0.9.2）。
