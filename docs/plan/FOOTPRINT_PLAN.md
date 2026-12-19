# 足迹模块迭代任务清单

> 状态：路线图（归档参考，非当前事实来源） | 最后验证：2026-12-03
>
> 基线核查：2026-11-30，基于 V37 迁移与当前代码事实；2026-12-03 随 PR #60 更新进度（批次一至四均已合入 main，PR #60 为上线前质量债收尾）。执行纪律以 `AGENTS.md` 为准；本文件是路线图，不是提交说明。
> 图例：**D**=决策项 · **E**=速赢（≤1 天）· **F**=前置改造 · **M**=中等（2-4 天）

## 进度（2026-12-03 14:40）

| 状态 | 任务 |
| --- | --- |
| ✅ 已完成并合入 main（PR #39） | E3 筛选参数、E5 GeoJSON、E6 九张上限、E7 压缩缩略图（提交 8f987c5 + 9111345）。落地细节：4 个命名查询收口为 Specification；第 10 张 400；EXIF 方向已处理、`variant=thumb` 懒生成（D2 已定）；GeoJSON 实际 582KB、35 要素（34 省级 + 九段线） |
| ✅ 已完成并合入 main（PR #39，批次二） | F1 V38（192da6e）、E4 种子（5279cc2）、E2 时间线（1191242）、E1 瀑布流（0b6808b）；36 文件 +3772/−82。偏离计划的 3 处决定均接受：记录页独立路由 `/footprint/records`、RecordsPage chunk 不进 precache、stayDays NULL 不按 1 天兜底 |
| ✅ 已合入 main（推送前补 3 件：c37c104 + dca3db5） | ① 时间线截断提示：**口径修正**——不用 `/years` 的 count（它只按用户聚合，带 keyword/province/city 筛选时会把「2 条命中」误判成「共 40 条」），改用列表分页 `total`（同一次请求、同一筛选口径），文案「该年共 N 条，仅显示最近 200 条」；② 停留天数缺失：`missingStayDaysCount` 与内联标注在 1191242 就已存在（「静默跳过」不成立），本轮只把呈现对齐花费——独立注记行「含 N 条未填停留天数」；③ 视觉基线 `12-footprint` / `13-records`：`test:visual` 11 张连续两次通过；地图画布是 WebGL + 飞入/环绕动画，逐像素不可复现，故 `12-footprint` 遮掉 `.fp-main` 只锁页头/统计条/行程侧栏 |
| ✅ CI 视觉门禁 | Linux CI 报 12/13 缺 `-chromium-linux.png`（此前只提交了 win32 基线）；从 CI actual 补交两张 Linux 基线（a205abf），与 win32 版视觉一致，仅字体抗锯齿差异 |
| ✅ 批次三 / 四主体已合入 main | 批次三：M1 标签（V39，916e5ab）、M2 心愿单（V40，1028f8f）、M6 头像（V41，f45507c）；批次四：M3 统计页（0e9a53a）、M4 省份地图（b63c706）、M5 导入导出（前端 9ed2aa4）。D1=并存、D3=EasyExcel 均已按计划落地；迁移号 V38–V41 未被追改。另：`mvn verify` 的 `SystemControllerStatusTest` 偶发失败（`isoAt` 整秒时省略秒）**已由独立修复处理，不是本分支修的** |
| ✅ 本分支 `feat/footprint-stats-complete`（PR #60，2026-12-03 收尾） | 承接 M3 统计页 / M4 省份地图：统计页省份缺口提示与地图空态/失败重试在本分支补齐；省份自动补全（城市白名单 + 启动幂等回填，1c9d58d）、记录墙编辑补录闭环（ce214b2）、文档同步（f831423）、Linux 视觉基线（3afcc32）。收尾批次：drive/walk 标签映射修正、E4 种子补 district、StatsPage/ProvinceMap 用例补齐、合并 `origin/main` 并同步文档漂移。**PWA 决策不变**：不移 echarts 出 precache——Trip 页抽屉（TripDrawers）静态依赖 BudgetChart→echarts，而 Trip 页正是 runtimeCaching 唯一保障的离线场景；新页面按 RecordsPage 同策略逐页 globIgnores |
| 📋 收尾（不属代码批次） | `e2e:isolated` 全链路（本轮已跑通 20 条）+ 真实 OSS 验原图/缩略图写读删，仍是上线前的人工验收项 |
| 📎 已入库 | 本文件随文档 PR 入库；`.codebuddy/`、`.workbuddy/` 已加进 `.gitignore` |

## 0. 对照原方案的 3 处修正

1. **迁移号顺延**：V37 已被 `legacy_operation_history_types` 占用，足迹字段扩展迁移用 **V38**。
2. **测试数据不走种子迁移**：Flyway 是 schema 唯一通道（R5），种子迁移会把假数据带进生产库。改为扩展 `config/DataInitializer` 的 demo 分支（`DEMO_ACCOUNT=true` 才跑，R7）。
3. **顺序调整**：年份/关键词筛选参数（E3）先行于瀑布流（E1）——URL 可分享筛选消费的是后端参数；年度小结卡的花费字段依赖字段扩展（F1），分两步落地避免返工。

## 1. 决策项（半天内，各影响一个下游任务）

- **D1 地图与现有 MapLibre 足迹地图的关系**【M4 前置】
  现状：`components/FootprintMap/`（index.tsx / basemap.ts / maplibreLoader.ts / footprintData.ts）是行程视角——城市连线与回放，数据源是行程 visited 点，不是 footprint 表。
  **已定（2026-11-30）：并存**。echarts 版 = 统计视角（省份分档热力，数据源是 footprint 表聚合），信息不同不构成替代。替换可省 basemap 的 GCJ-02 纠偏维护，但丢回放交互。
- **D2 缩略图存量补偿**【E7】
  **已定（2026-11-30）：懒生成**（读取 thumb 缺失时现场生成并回写）。一次性补偿脚本要扫全量存储，收益低。
- **D3 Excel 依赖**【M5】
  **已定（2026-11-30）：EasyExcel**（流式、API 简洁）；裸 POI 内存占用与样板代码都更高。接入后跑 `mvn dependency:tree` 核对 POI 系传递依赖体积（M5 顺手项）。

## 2. 速赢任务（每项 ≤1 天，可并行）

### E3 年份/关键词筛选参数（建议第一个做）
- **目标**：`GET /api/footprints` 支持 `year`、`keyword`。
- **改动面**：`FootprintController.list` 加 `@RequestParam`；`FootprintService.list` 传参；`FootprintRepository`——现有 4 个 `findBy…` 组合命名方法，再加 year×keyword 会组合爆炸，**收口为一个 `@Query`（`:param IS NULL OR …`）或 Specification（倾向 Specification，类型安全）**。
- **口径**：keyword 匹配 placeName / cityName / note，`LIKE %kw%`。
- **验收**：错误语义测试契约不变；tripId/city × year/keyword 组合回归。
- **门禁**：`mvn -Dtest=Footprint* test` + OpenApiSnapshotTest + `git diff --exit-code -- docs/api/openapi.json`；`npm run api:check`。

### E5 GeoJSON 素材入库
- **目标**：省级 GeoJSON 提交进仓，供 M4 注册。
- **改动面**：下载 `https://geo.datav.aliyun.com/areas_v3/bound/100000_full.json` → `travel-agent-web/public/geo/china-provinces.json`；web README 注明来源/版本/下载日期。
- **要点**：核对 34 省级要素齐全；~1MB 不进 bundle（public 静态资源运行时 fetch）；R6——测试不许网络拉取，一律本地 fixture。
- **验收**：JSON 可解析、省级 Feature 数正确；`build:check` 不受影响（不 import）。

### E6 足迹照片 9 张上限
- **改动面**：`FootprintService.uploadPhoto` 校验 `countByFootprintId >= 9` → BusinessException；前端表单 Upload `maxCount=9` + 超限文案。
- **验收**：第 10 张被拒，错误码与仓库错误语义惯例一致（400/409 择一并固化进测试）；前端超限不可再传。
- **门禁**：Footprint 测试子集 + 前端 typecheck/lint/test。

### E7 照片压缩 + 缩略图
- **改动面**：pom 加 `net.coobird:thumbnailator`；`FootprintService.uploadPhoto` 链路：原图长边 >2400px 重编码 JPEG q0.85；缩略图 480px q0.8 存 `thumb_` 前缀 key（**命名约定，不加列、不占迁移号**；或 original/ thumbnail/ 分目录，二选一）；raw 接口支持 `?variant=thumb`；`FootprintPhotoResponse` 加 thumbUrl（api:generate）；PhotoQuotaService 口径：**缩略图不计配额字节**。
- **EXIF 方向**：Thumbnailator 默认丢 EXIF——缩放前按 EXIF orientation 旋转再生成，否则手机竖拍会横躺。
- **删照片同步清理两份文件**：扩展现有 `PhotoFileDeletion.afterCommit` 删原图 + 缩略图两个 key。
- **现状核查**：类型/大小校验（PhotoUploadPolicy）与配额（PhotoQuotaService）已存在，落盘失败清理与 afterCommit 删除模式已就位——本任务只补压缩链路，9 张上限在 E6。
- **依赖**：D2（存量缩略图懒生成）。
- **验收**：上传大图后存储内两份对象；`?variant=thumb` 可读；存量旧照片懒生成回写。
- **门禁**：Footprint + PhotoStore 测试子集；verify。

## 3. 前置改造（F1，2-4 天，下游 6 项的根）

### F1 足迹字段扩展（迁移 V38）
新字段（均 nullable，兼容两条来源）：

| 字段 | 说明 |
| --- | --- |
| `province` | 省名；前端静态 34 省名单下拉（名单从 E5 的 GeoJSON 一次性提取成 ts 常量） |
| `district` | 区县，文本可选 |
| `stayDays` | 停留天数 ≥1；行程同步来源允许 NULL，前端按 1 天展示 |
| `companions` | 同行人数 INT ≥0，**不含本人**；花费合计 = perCapitaCost × (companions+1)，口径写进 capability-boundaries。**决策点**：若改 JSON/TEXT 存人名列表（展示更好），花费聚合口径失效、年度消费统计只能退化为按行程预算——二选一，本计划取 INT（要消费统计） |
| `transportMode` | 枚举字符串：flight/train/drive/bus/ship/walk/other |
| `perCapitaCost` | 人均花费 DECIMAL |

- **改动面**：V38 通用迁移（列无 H2/MySQL 差异，不开分库脚本）；`Footprint` 实体；`FootprintDtos`；`FootprintService.create/update` 映射；**`FootprintItinerarySync`——行程同步足迹没有同行人/人均花费，保持 NULL 不猜**；前端表单（pages/Footprint）+ `types/footprint.ts` + `api/footprint.ts`；列表接口加 `province` 参数（与 E3 的收口改造同处落地）；`npm run api:generate`。
- **下游解锁**：E2 小结卡花费、E4 测试数据、M3 统计页、M4 地图分档、省份筛选、省份统计。
- **门禁**：V1 baseline 不得含新列（R5）；verify 全量 + OpenApiSnapshotTest；api:check；docs：data-model / api-contract / capability-boundaries（口径）+ `node scripts/docs-check.mjs`。

## 4. 测试数据（依赖 F1）

### E4 demo 种子扩展
- **目标**：`DEMO_ACCOUNT=true` 时 3 用户 / 60 足迹 / 15 省 / 30 城，覆盖 V38 全部新字段。
- **现状核查（2026-11-30）**：DataInitializer 目前只种 1 个 demo 用户、足迹为 0——外部清单「已初始化」的勾不成立，此任务未完成。
- **改动面**：`config/DataInitializer` demo 分支。
- **要点**：省份分布故意不均（浙/川多城、多数省 1-2 城）以支撑 M4 四档 visualMap；坐标用城市级近似值；时间跨 3+ 年支撑 E2 年度分组；初始化幂等（重跑不重复）。
- **验收**：生产配置（`DEMO_ACCOUNT=false`）零种子（R7）。

## 5. 中等任务（M1-M6）

### M1 标签系统
- **表**：`tag(id, user_id, name, uk(user_id,name))` + `footprint_tag(footprint_id, tag_id, uk 双列)`——迁移 **V39**（与 F1 错峰）。
- **接口**：`GET /api/tags?keyword=`（联想补全）；足迹创建/更新携带 tags；`GET /api/footprints?tag=`；删标签级联清 footprint_tag。
- **前端**：antd `Select mode="tags"`（自带自由输入）；列表筛选栏接 tag。
- **门禁**：Flyway + verify + OpenApiSnapshotTest + api:check。

### M2 心愿单
- **表**：`wishlist(id, user_id, title, destination, note, target_year, status, footprint_id, created_at, fulfilled_at)`——状态机 `pending → fulfilled | archived`。
- **已实现→生成足迹**：同一 `@Transactional` 内调 `FootprintService.create`（source=manual）+ 回写 footprint_id。**不经 ExecutorAgent，不触发 R2**——心愿单不改行程数据。防重复生成：footprint_id 非空即拒绝 + 接口幂等。
- **状态机简化说明**：外部方案有 pending→completed→generated 三态两步；可做但建议一步 fulfilled（生成足迹即完成），少一个状态少一半边界。
- **接口**：CRUD + `POST /{id}/fulfill`（重复 fulfill → 409，固化为测试）。
- **前端**：心愿单页 + fulfill 确认弹窗（预填足迹表单）。

### M3 统计页
- **后端**：`GET /api/footprints/stats` 聚合接口一次给全——byProvince（省→足迹数/城市数）、byYear（年→足迹数/花费合计）、byTransport（交通占比）、totalMileageKm（按到访顺序 haversine 相邻累加——把 RouteService/TravelCatalogService 里的 haversine 实现抽到 util/GeoUtils 复用；口径=城市坐标直线距离**估算**，进 capability-boundaries）。
- **前端**：pages/Stats 新路由；4 张图（省份分布条形 / 年度足迹柱 / 交通占比环 / 年度花费折线）+ 顶部指标卡（足迹/城市/省份/里程）；复用 BudgetChart 模式、`lib/echarts` 按需注册、chartTheme。
- **端点形态二选一**：单一 `/api/footprints/stats` 聚合（本计划）或拆 `/statistics/provinces`、`/statistics/provinces/{province}`、`/statistics/overview`（更 RESTful，省份下钻更省带宽）；无论哪种，路径风格保持与现有 `/api/footprints` 家族一致。
- **依赖**：F1（花费/交通/省份字段）。
- **门禁**：verify + api:check + build:check（echarts 按需，防包体跳门禁）。

### M4 地图模块（echarts 省份分档）
- **先决**：D1 结论、E5 素材、F1 province 字段。
- **改动面**：echarts `registerMap` 异步 `fetch('/geo/china-provinces.json')`（不 import，绕包体门禁）；visualMap 4 档（1 城 / 2-3 城 / 4-9 城 / ≥10 城）；点击省份 → `useSearchParams` 携 province 跳足迹列表（串 E1/E3 的 URL 筛选链路）；省份聚合**复用 M3 stats 接口**，不单独开接口。
- **测试**：GeoJSON 本地 fixture；地图渲染测试 mock echarts；R6 不触网。

### M5 导入导出
- **导出**：`GET /api/footprints/export?format=json|xlsx`。JSON v1 含元数据与 photo storage keys（不还原照片二进制，文档注明）；xlsx 用 EasyExcel（D3），列含 V38 全字段。
- **导入**：`POST /api/footprints/import`（multipart, mode=dryrun|skip|overwrite）→ 报告 `{created, updated, skipped, errors[]}`；**复用 create/update 校验，不绕过**；dry-run 预览先行再正式导入。**回滚语义**：skip 模式逐条容错（失败行进报告、不整体回滚），整体事务回滚只适用于 overwrite；import_records 表 v1 不建，报告直接返回。
- **依赖**：F1（列结构稳定后再定 Excel schema，避免二次改）。
- **门禁**：verify（含 400/401/409 错误语义）+ OpenApiSnapshotTest；上传文件大小上限校验。

### M6 头像与资料维护
- **后端**：users 加 avatar_key（迁移 **V41**）+ bio 列（**nickname 列已存在，无需重复加**）；`PUT /api/me`；`POST /api/me/avatar`（复用 PhotoStore 存，**不计照片配额**，口径注明）；`GET /api/users/{id}/avatar/raw`（ticket 兜底链路同 MediaRawResponse）。
- **前端**：react-easy-crop 裁剪 → blob 上传；Header/导航显示头像。
- **门禁**：verify + OpenApiSnapshotTest + api:check。

## 6. 前端速赢两条（完整版依赖 F1）

### E1 瀑布流 + URL 可分享筛选
- **改动面**：`pages/Footprint/FootprintRecords.tsx` + `footprint.css`；`useSearchParams` 作为筛选单一数据源（不另设 state，避免双状态源）。
- **要点**：CSS columns（column-count 响应式 1/2/3）——columns 是纵向填充，视觉顺序与时间序有偏差，接受即可；筛选变化用 replace 导航避免历史堆积。**「前进/后退恢复」与 replace 冲突**：后退恢复意味着 push 导航、每次筛选堆积历史——二选一（推荐 replace + 分享按钮复制 URL）。
- **依赖**：E3（后端参数）；M1 后补 tag 参数。
- **验收**：URL 直开还原筛选；前端门禁子集。

### E2 时间线按年分组 + 锚点 + 年度小结卡片
- **改动面**：`pages/Footprint/groupByYear.ts` 纯函数 + `groupByYear.test.ts`（仿 `footprintData.test.ts` 模式）；FootprintRecords.tsx 消费；锚点 IntersectionObserver 高亮。
- **分两步**：分组 + 锚点先行（无花费）；小结卡的「年度足迹数/城市数/新省份/花费合计」中花费字段随 F1 解锁（口径：perCapitaCost × (companions+1)，标注估算）。

## 7. 依赖关系与建议批次

```
E3 ──→ E1                      E5 ──→ M4 ←── D1
F1 ──→ E4 / E2完整版 / M3 / M4 / M5
M3 stats ──→ M4（省份聚合复用）
D2 ──→ E7                      D3 ──→ M5
独立线：E6、E7、M1、M2、M6
```

| 批次 | 内容 | 说明 |
| --- | --- | --- |
| 一 | E3、E5、E6、E7 | 速赢并行；D1-D3 决策在此期间做完 |
| 二 | F1 → E4 → E1 + E2 完整版 | 字段扩展是根，一次到位 |
| 三 | M1、M2、M6 | 三条独立线并行 |
| 四 | M3 → M4；M5 | 统计页先出 stats 接口，地图复用 |

每任务门禁按 `AGENTS.md` §3 取最小证据链；前端门禁需 unrestricted 会话（R10），跑不动就如实报告，不伪造全绿。

## 8. 工程验收（每个任务完成的统一定义）

| 检查项 | 验收标准 |
| --- | --- |
| 数据隔离 | 用户只能读写自己的足迹/标签/心愿单；归属校验在 service 层，404 不泄漏资源存在性 |
| 数据迁移 | V38 升级后存量足迹不丢失，新字段 NULL 可正常展示与导出 |
| 照片 | 绕过前端直传第 10 张被后端拒绝；原图与缩略图均可读；删照片两份文件都清理 |
| URL 筛选 | 刷新、复制、分享后筛选条件保持 |
| 时间线 | 年份分组与小结统计口径一致、可复算 |
| 统计/地图 | 省份数据与库一致；无坐标足迹不计入里程，不虚构距离 |
| 心愿单 | 重复 fulfill/generate 被幂等或 409 拒绝，不重复生成足迹 |
| 导入导出 | 异常文件给报告、不落半截数据；导入不得跨用户写数据 |
| 构建/测试 | AGENTS.md §3 门禁 + docs-check 全过；包体预算（build:check）通过 |

## 9. 批次二具体执行清单（基于批次一后代码现状核查，2026-11-30）

> 现状：`FootprintRepository` 已是 `JpaSpecificationExecutor`；`FootprintController.list` 已有 year/keyword；前端 react-router-dom 7 已装且 App.tsx 在用 `useSearchParams`；表单现有 placeName/cityName/visitedAt/latitude/longitude/note 六字段；`Trip.partySize`（V17，默认 1）可推导同行人；`CityAtlas` 无省份信息；列表接口 offset 上限 200。

### 9.1 F1 字段扩展（V38）— 后端

- [ ] `V38__footprint_fields.sql`（通用脚本）：`ALTER TABLE footprint ADD` province VARCHAR(50) / district VARCHAR(100) / stay_days INT / companions INT / transport_mode VARCHAR(20) / per_capita_cost DECIMAL(12,2)；`CREATE INDEX idx_footprint_user_province ON footprint(user_id, province)`
- [ ] `Footprint` 实体加 6 字段 + `TRANSPORT_MODES` 常量集合（flight/train/drive/bus/ship/walk/other）
- [ ] `FootprintDtos.FootprintRequest` 加 6 字段与校验：province 必须 ∈ 34 省全称集合；stayDays ≥1；companions ≥0；perCapitaCost ≥0；transportMode ∈ 枚举
- [ ] `FootprintDtos.FootprintResponse` 加 6 字段
- [ ] `FootprintService.create/update` 映射；update 保持「非 null 才覆盖」——**同行人清空传 0（独自出行），不用 null**
- [ ] `FootprintService.list` 的 Specification 加 `province` 等值谓词；`FootprintController.list` 加 `@RequestParam(required=false) String province`
- [ ] `FootprintItinerarySync.upsertFromItinerary` 补 `companions = max(trip.partySize - 1, 0)`（用户声明的人数，不是虚构）；其余 5 个新字段**保持 NULL**——城市目录无省份、`item_type=transport` 不知具体方式、预算≠实际花费、单地点停留不可推
- [ ] 测试：`FootprintApiTest` 补 6 字段创建/更新/响应、非法 province 400、province × year × keyword 组合筛选、行程同步带 companions、`DEMO` 存量数据升级后新字段为 NULL 可读
- [ ] 契约：`OpenApiSnapshotTest -Dopenapi.update=true` → `git diff docs/api/openapi.json` 无意外 diff；`npm run api:generate`

### 9.2 F1 — 前端与文档

- [ ] `types/footprint.ts`、`api/footprint.ts` 与 `schema.d.ts` 同步
- [ ] `pages/Footprint/provinces.ts`：34 个全称常量，**逐字等于 GeoJSON `properties.name`**：北京市、天津市、河北省、山西省、内蒙古自治区、辽宁省、吉林省、黑龙江省、上海市、江苏省、浙江省、安徽省、福建省、江西省、山东省、河南省、湖北省、湖南省、广东省、广西壮族自治区、海南省、重庆市、四川省、贵州省、云南省、西藏自治区、陕西省、甘肃省、青海省、宁夏回族自治区、新疆维吾尔自治区、台湾省、香港特别行政区、澳门特别行政区
- [ ] `provinces.test.ts`：读 `public/geo/china-provinces.json`，断言 level=province 的 name 集合与常量完全一致（过滤空名要素 `100000_JD`），防两端漂移
- [ ] 表单加：省份 Select（34 全称）、区县 Input、停留天数 InputNumber(min 1)、同行人数 InputNumber(min 0)、交通方式 Select(7 枚举)、人均花费 InputNumber(min 0, 2 位小数)
- [ ] 卡片/详情展示新字段；缺省份的足迹标「待补省份」（行程同步来源会大量出现）
- [ ] 文档：`data-model.md`（V38 表结构与索引）、`api-contract.md`、`capability-boundaries.md`（companions 不含本人、花费合计口径、行程同步哪些字段留空及原因）；`node scripts/docs-check.mjs`

### 9.3 E4 demo 种子（依赖 9.1）

- [ ] `DataInitializer` 注入 `FootprintRepository`（可选 `PhotoStore` + `FootprintPhotoRepository`）；仍受 `travel.demo-account.enabled` 门控
- [ ] 3 个演示用户：demo（已有）+ demo2 + demo3，密码统一 `demo123`，昵称区分
- [ ] 60 条足迹按 30/20/10 分配；15 省 30 城，**省份分布按四档造**（1 城 / 2-3 城 / 4-9 城 / ≥10 城各至少 1 省，验证 visualMap 最高档）；省份名用 9.2 全称
- [ ] 时间跨 2023-2026、各月均有；7 种交通方式全出现；同行人 0-3；停留 1-5 天；人均花费 80-2000；约 1/3 留空花费验证 NULL 展示
- [ ] 坐标：30 组城市中心真实经纬度手填常量
- [ ] 幂等：用户名存在 + 该用户足迹数 = 0 才种；重跑不重复；`DEMO_ACCOUNT=false` 零种子
- [ ] 可选：6-8 条足迹各 1-3 张 320×240 生成图（ImageIO 生成 → PhotoStore），验证瀑布流与缩略图懒生成
- [ ] 测试 `DataInitializerSeedTest`（内存 H2）：3 用户 / 60 足迹 / 15 省 / 30 城、重跑幂等、禁用时为 0

### 9.4 E1 瀑布流 + URL 可分享筛选

- [ ] 筛选状态进 URL：year / keyword / province / city / tripId；`useSearchParams` 为唯一数据源，不另设 useState
- [ ] 导航策略：筛选变化 `replace`；「分享」按钮复制当前 URL（取舍已定）
- [ ] `FootprintWaterfall.tsx`：CSS columns（≤720px 1 列 / ≤1080px 2 列 / 更宽 3 列），`break-inside: avoid`；图片走 `variant=thumb`
- [ ] 筛选栏：年份 Select（数据源 9.5 的 years 接口）、关键词 Input（防抖 300ms）、省份 Select、城市 Input
- [ ] 加载/空/失败态复用现有 RunStat 组件
- [ ] 测试：URL 直开还原、筛选变化写回 URL、筛选 × 分页组合

### 9.5 E2 时间线（完整版）

- [ ] **后端 `GET /api/footprints/years` → `[{year, count}]`**：一次 group 查询；给年份导航、E1 年份下拉、按年懒加载用。没有它，时间线无法跨 200 条（offset 上限），不是纯前端能解
- [ ] `groupByYear.ts` 纯函数 + 测试：→ `{year, items, cities, provinces, stayDays, cost}`；城市/省份去重；花费合计 = Σ perCapitaCost × (companions+1)，NULL 跳过并标注「含 N 条无花费数据」
- [ ] `FootprintTimeline.tsx`：年份倒序分组；年锚点 `id="year-YYYY"`；年份导航条 `scrollIntoView`；IntersectionObserver 高亮当前年
- [ ] 年度小结卡：足迹数 / 城市数 / 省份数 / 停留天数合计 / 花费合计（标「估算」）
- [ ] 按年懒加载：先取 years，可见年份再拉 `?year=&limit=200`
- [ ] 测试：分组纯函数、锚点渲染、NULL 花费展示

### 9.6 批次二验收与提交

- 后端：`mvn -B -Dtest='Footprint*,DataInitializer*' test` → `mvn -B verify`；契约 `OpenApiSnapshotTest` + `npm run api:check`
- 前端：`typecheck && lint && format:check && test && build:check`（需 unrestricted 会话，R10）
- `node scripts/docs-check.mjs`
- 提交拆分：`feat(footprint): V38 字段扩展与省份筛选` → `feat(footprint): demo 种子 3 用户 60 足迹` → `feat(web): 足迹瀑布流与 URL 筛选` → `feat(web): 时间线按年分组与年度小结`

### 9.7 批次三/四 完成定义（DoD）

| 任务 | 完成即满足 |
| --- | --- |
| M1 标签 | V39 迁移；同用户同名标签唯一；联想接口 ≤10 条按使用频次排序；删标签级联解绑且不删足迹；`?tag=` 与 year/province 可组合 |
| M2 心愿单 | V40 迁移；重复 fulfill 返回 409；生成足迹与状态回写同事务；删生成的足迹不删心愿单（链接置空） |
| M6 头像资料 | V41 迁移（avatar_key + bio，nickname 已有）；头像不计照片配额；删头像清文件；越权读他人资料 404 |
| M3 统计页 | `/stats`（或拆 provinces/overview）按 user_id 聚合；无坐标足迹不计里程并返回 `excludedCount`；前端 4 图 + 指标卡；build:check 通过 |
| M4 地图 | GeoJSON 异步 fetch + 加载/失败态；visualMap 4 档；点击省份跳 `?province=` 列表；九段线要素不参与着色与点击；渲染测试 mock echarts |
| M5 导入导出 | 导出 JSON/xlsx 含 V38 全字段；导入 dry-run 返回报告不落库；skip 逐条容错、overwrite 整体事务；跨用户数据拒绝 |

> 迁移号按执行顺序顺延（F1=V38，M1=V39，M2=V40，M6=V41），若执行顺序改变须同步改号。
