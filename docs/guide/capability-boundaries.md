# 能力边界与默认口径

> 状态：当前事实 | 适用版本：0.1.0（Spring Boot 3.5.16 / Node 20） | 最后验证：2026-12-29 | 事实来源：`travel-agent-server/src/main/resources/application.yml`、`src/main/java/com/travel/agent/{agent,rag,service}/`、`travel-agent-web/src/`、`docs/ACCEPTANCE.md`

本文回答一个容易被 README 的「核心能力」列表盖住的问题：**不配置任何 Key 时，产品实际是什么？** 结论先说：

> 默认体验是「**规则规划器 + 内置目录 + 本地估算**」，不是「大模型自主规划真实世界行程」。
> 模型、语义 Embedding、实时路线/POI、对象存储、Redis 与发票 OCR 都是**显式开启的增强项**。
> 天气是唯一一个默认就走真实数据、且失败时**明确说排不了**的数据源。

对外介绍、验收报告和发布判断都以本文口径为准；历史文档里的「自动降级、功能完整」不再作为能力承诺。

---

## 1. 默认路径（零 Key，开箱即跑）

| 能力 | 默认实现 | 数据性质 | 用户能看到的标注 |
| --- | --- | --- | --- |
| 意图识别 | `IntentAgent` 规则优先；`MessageParser` 负责天数 / 预算 / 日期 / 人数 | 确定性规则 | — |
| 目的地补全 | 内置城市目录 + `CityAtlas`；配置 `AMAP_KEY` 后追加高德地理编码候选（不落 Nominatim） | 内置目录 / 真实地理编码 | 候选标 `source=builtin` 或 `amap`；在线失败只降级为内置结果 |
| 行程生成 | 规则规划器：内置城市目录、模板、预算测算 | **目录数据 + 参考价** | `priceProvider=reference-estimate`、「参考价」标签 |
| 审核与重规划 | `ReflectAgent` + `PlanRepairService`（雨天换室内、超预算删条目、转场后移，≤2 次） | 本地确定性计算 | Diff 里的风险/警告清单 |
| RAG | `LocalHashEmbeddingService`（256 维字符 bigram 哈希）+ 内存余弦 | **词面匹配，不是语义向量** | 引用带 `documentId/chunkId/score`；分数只在本向量空间内有意义 |
| 路线 / 转场 | haversine 直线估算 | `estimated` | `source=estimated`；真实路况不可得时不画实线 |
| 价格 | 本地参考价，无房态/库存 | `reference-estimate` | 价格旁固定免责声明 |
| 天气 | **Open-Meteo 真实预报**（免费、无需 Key） | `real` | 不可用即如实说明；依赖天气的修改直接拒绝（见 §3） |
| 黄历 | **lunar-java 本地历法计算**（农历 / 干支 / 宜忌） | `local`（传统文化参考） | `source=lunar-java（本地计算）`；固定附「传统文化参考」提示（见 §1.8） |
| 地图 | 未配 `VITE_AMAP_KEY` 时走 OSM / OpenFreeMap 底图 | 可降级 | 地图不可用时明确提示「时间轴仍可用」 |

空闲时段查询（`QUERY_FREE_TIME`）同样是本地确定性计算：窗口固定 08:00–22:00；只有开始时间的日程与行程条目按 1 小时估算占用（与 `PlanInspector#endOf` 同口径），没有具体时间的日程不阻塞、只在回答里列为「未计入占用」；日期范围默认明天、最多 7 天，建议槽位从空闲段起点按 30 分钟对齐、每天最多 2 个。

批量清空日程（`CLEAR_SCHEDULE`）走确认门、可撤销、范围必填：只说「清空所有日程」不带日期时只追问范围；
方案里是范围内全部日程（含已完成）的删除项，确认后在单事务里删除并写 `SCHEDULE` 域历史，可整体撤销；
单次最多 31 天（超出按前 31 天截断，摘要里写实际范围）。

对话内单条日程命令（`UPDATE_SCHEDULE` / `DELETE_SCHEDULE`）**立即生效、无撤销**：按「标题片段出现在消息里」
定位本人日程，命中多条时再用明确说出的日期筛一次；仍为 0 条或多条时只列候选追问，绝不猜。改期/改名/
标记完成只更新解析到的字段；`取消完成` 置未完成。删除与批量清空是两个入口——批量清空仍走确认门。

判断一个能力是不是「真的」，看 `/api/system/status` 的 `*Provider` / `*Verified` 字段，不要看功能是否存在。

### 1.1 记账口径（V30 起：账单可以没有行程）

- **账单可无行程**：没有当前行程时，「今天买咖啡花了 150」解析成功即落库（`expense.trip_id` 为空），
  回复明确写「这笔未关联行程」。有行程时仍是原口径（落该行程 + 累计支出 + 预算超限提示）。
- **预算聚合口径不变**：`BudgetService` / `TripReviewService` / 单行程汇总只统计 `trip_id` 非空的账单；
  未关联行程的通用账目**不进入任何行程预算**，也不会因为记账把行程预算算超。
- **总览（`/api/expenses/overview`）口径**：`totalSpent` / `monthSpent` / `count` / 分类 / 支付方式包含全部账单；
  `byTrip` 分成三组——真实行程、`tripId=0`「已删除的行程」、`tripId=-1`「未关联行程」，
  三者不混组，**分项之和始终等于 `totalSpent`**；最近记录里未关联账单的 `tripName` 显示「未关联行程」。
- **数据边界**：`expense.schedule_item_id` 由发票报销（`RECORD_INVOICE`）在确认提交时写入，见 §1.2；
  不代表「任意发票都能自动入账」——识别是可选增强项，默认关闭。旅行域之外仍不记账（办公/学习/健康已退役）。

### 1.2 发票报销口径（V32 起）

- **入口**：先把发票当照片上传（`POST /api/trips/{tripId}/photos`，`kind=INVOICE`），再说「报销这张发票」。
  取该用户**最新一张** INVOICE 照片；不做发票台账、不做历史发票管理、不新建存储——唯一新增的是 `trip_photo.kind` 一列。
- **OCR 是显式增强项**（默认 `travel.ocr.provider=none`）：未配置、调用失败、没识别出金额时
  **明确报不可用/失败并说明原因，不生成方案**，绝不返回模拟识别结果（与其后 §2「可选增强」同一口径）。
- **识别结果先给人看**：金额/商户/日期/类目写在待确认方案的 Diff 与回复里，用户核对无误后再走确认门
  （`contentHash` 单指纹，方案没有行程范围所以不绑 `planRevision`）；确认后由 `ExecutorAgent.commit`
  单事务落一条 `expense`（可带 `trip_id` / `schedule_item_id`）。
- **关联是规则推断，不是事实**：同日未完成日程（有时间优先）+ 覆盖该日期且目的地出现在票面上的行程
  （同城才关联）；匹配不到就明确写「未关联」。账单**不进入行程预算**（口径见 §1.1）。
- **真实识别质量没有验收**：缺百度云 Key（见 §5），CI 只覆盖响应解析与未配置/失败路径。

### 1.3 足迹口径（V38 / V39 起）

- **真数据是「到过」，补充字段是自述**：足迹的地点、坐标与 `visitedAt` 来自手工记录或完成行程项后的自动同步，
  是「真的到过」的事实；V38 的 `district` / `stay_days` / `companions` / `transport_mode` /
  `per_capita_cost` 是用户补录的描述，系统不核实，也不据此反推行程。`province` 例外：命中城市白名单时
  按确定性映射自动补全（见下），其余情况仍以用户补录为准。
- **`companions` 不含本人**：同行人数只数别人，合计人数 = `companions + 1`；`0` 是明确的「独自出行」且参与合计（按 1 人），
  NULL 表示未填、不参与合计——两者不能混为一谈。
- **年度花费是估算，不是记账**：合计 = `Σ per_capita_cost × (companions + 1)`，NULL 跳过；界面与文案必须标「估算」。
  真实支出以 `expense` 账本为准（口径见 §1.1），两者不会自动对账。
- **行程同步补 `companions` 与可确定省份**：`FootprintItinerarySync.upsertFromItinerary` 写
  `companions = max(trip.partySize - 1, 0)`（`partySize` 为空时保持 NULL）；`province` 仅在原值为空时
  按城市白名单补（`CityProvinceResolver`）。`district` / `stay_days` / `transport_mode` / `per_capita_cost`
  仍保持 NULL，因为区县、具体交通方式、实际花费与单个地点的停留天数都推不出来。
  用户补录的 `province` 优先，重复同步 / 重新打卡不会覆盖；`companions` 属于行程声明的快照字段，
  会按当前 `partySize` 重算。
- **省份只认 34 个省级行政区全称**：与前端省份常量、`travel-agent-web/public/geo/china-provinces.json` 的
  `properties.name` 逐字一致（`北京市` / `内蒙古自治区` / `香港特别行政区` …），不接受「北京」「广东」这类简称；
  自动补省也只写这 34 个全称之一。
- **自动补省只认城市白名单**：`travel-agent-server/src/main/resources/data/city-provinces.json` 收录直辖市、
  省会/首府、行程目录 30 城与常见旅游城市（76 个键，含「市」后缀别名）；命中才补，表外城市 / 区县 / 景点名
  一律不猜。手工新增未传省份时同样按城市补；修改接口不补——用户把省份清空就是明确表示「不知道」，不能被悄悄填回。
  存量行（`province IS NULL`）在应用启动时按同一映射回填一次，幂等；回填失败只记 error 日志、不阻断启动。
  表外城市保持空并在足迹列表标「待补省份」，由用户在编辑弹窗补录，不合并成「其他」。
- **年份聚合按 `visited_at` 的本地年份**：`GET /api/footprints/years` 不做时区换算，与界面展示的日期口径一致。
- **标签是用户私有词表（V39）**：同一用户同名标签忽略大小写复用同一行；单条足迹最多 10 个标签、单个标签名最多 20 字；联想候选最多 10 条，按绑定足迹数降序、同频按名称升序。
- **删标签只解绑**：删除标签不删除足迹；删足迹 / 注销账号会清理绑定行，不留悬空引用。
- **列表封面取第一张照片**：`coverThumbUrl` 是 `sort_order`（相同按 id）最小那张照片的缩略图，没有照片时为 `null`；卡片不再逐张请求照片列表。

### 1.4 心愿单口径（V40 起）

- **心愿单是行前愿望，不是足迹事实**：状态只有 `pending → fulfilled | archived` 一步；
  `fulfilled` 以「真的生成了一条手工足迹」为准，不是用户口头确认。
- **fulfill 复用足迹创建链路**：同一事务内调 `FootprintService.create`（`source=manual`）并回写
  `footprint_id`、`status`、`fulfilled_at`；不经过 `ExecutorAgent`，也不改行程数据，因此不触发 R2。
  重复 fulfill / 已归档 409，不会生成第二条足迹。
- **缺省映射**：地点名 → 心愿标题、城市 → 目的地、备注 → 心愿备注、到访时间 → 现在；
  请求里显式传空串仍按足迹的「清空」语义处理，不拿心愿值回填。
- **删足迹只解绑**：删掉生成的那条足迹只把 `footprint_id` 置空，心愿单保留、状态不回退；
  删心愿单不影响已生成的足迹。标签 / 照片 / 配额口径与手工足迹完全一致。

### 1.5 个人资料口径（V41 起）

- **邮箱/手机号等真实身份信息不采集**：资料只有昵称、一句简介与头像；用户名是登录标识，不在资料编辑里改。
- **头像复用 PhotoStore、不计照片配额**：单张 ≤2MB，类型由文件头校验（与照片通道同一策略）；
  换头像 / 删头像都在事务提交后删除旧对象，最坏留孤儿文件、不会裂图。
- **头像是公开资料**：任意已登录用户（或带 `media-read` 票据的 `<img>`）可按用户 id 读取；
  用户不存在、没设置头像或文件缺失一律 404。昵称 / 简介只在本人资料页可写。

### 1.6 统计口径（M3 起）

- **里程是估算**：按到访时间正序（同一时刻按 id 升序）对相邻两个**有坐标**的足迹做球面大圆距离
  （`GeoUtils.haversineKm`，地球半径 6371km）累加，得到的是相邻到访点的城市坐标直线距离，不是道路/航线
  距离；无坐标足迹跳过且**不清空**上一个有效点，条数单独返回 `excludedCount`；结果四舍五入到 0.1km。
- **花费是估算**：`Σ per_capita_cost × (companions + 1)`，按 `visitedAt` 的本地年份分年汇总并取两位小数；
  `companions` 缺失按独自计（不猜同行人数），人均花费缺失跳过并计数 `missingCostCount`。
  不是记账流水，不能当报销依据。
- **交通占比不静默丢样本**：`transport_mode` 为空的足迹归入 `unset`，占比分母是全部足迹。
- **省份/城市维度只认非空字段**：`province` / `cityName` 为空的足迹不计入省份分布与城市数，
  但仍计入总足迹数与年度维度；地图复用 `byProvince`，不单独开接口。命中城市白名单的自动足迹会在写入时补省，
  写入后仍为空的记录在统计页按差额提示「N 条还没有省份」并给记录页补录入口，不把缺失当成「去过 0 个省份」。
- **省份地图分档（M4）**：按该省去重城市数分四档（1 / 2–3 / 4–9 / ≥10 城）；只给有足迹的省份
  上色并允许点击跳记录页 `province` 筛选，无足迹省份（没有 `value`）保持灰色、点击不跳转。
  地图模块按需加载，不进 app shell 预缓存；GeoJSON 拉取失败显示「地图数据加载失败」与重试，
  失败结果不缓存（重试会重新拉取），失败/空态都只遮住地图卡、不影响其余统计。
- **九段线不算省份**：`travel-agent-web/public/geo/china-provinces.json` 的 35 个要素 = 34 个省级要素
  + 1 条九段线（`properties.name` 为空、`adcode=100000_JD`）。GeoJSON 原样注册给 echarts（九段线照常
  画在底图上），但地图 series 的 `data` 只来自 `byProvince`，因此九段线不参与四档着色、不计入省份数；
  点击时因 `name` 为空被忽略，不会触发省份筛选跳转。
- **地图是增强导航，不是唯一入口（M4 定位）**：省份筛选的规范入口是记录页的筛选栏（常规表单控件、
  键盘可达）；地图只做「一眼看到分布」的可视化增强。地图 canvas 没有可聚焦元素、不进入 Tab 顺序，
  因此不构成键盘陷阱。`/footprint/stats` 当前不在 axe 扫描白名单（`/login`、`/`、`/travel`、
  `/expenses`、`/footprint`）；若未来要求它过 axe，优先补一个可键盘导航的省份列表/图例
  （`byProvince` 数据现成），而不是给 canvas 造键盘交互。

### 1.7 导入导出口径（M5 起）

- **导出是快照，不是备份**：JSON 含 V38 全字段 + 标签 + 照片元数据（`storageKey`），**不含照片二进制**；
  xlsx 覆盖同样字段、标签用逗号分隔，但**没有照片列**。导入不会还原照片，照片需另行走原图接口。
- **导入只作用于当前账号**：JSON 的 `username` 必须与登录用户一致（否则 403）；xlsx 没有来源身份，
  但所有 `tripId` 逐行做归属校验，别人的行程引用会被拒绝。
- **匹配键 = 到访时间（秒）+ 城市 + 地点**：`skip` 保留库中旧行，`overwrite` 用导入行**整行替换**
  （含清空字段），不删除库中未出现在文件里的足迹。
- **事务语义**：`dryrun` 只预览（按 skip 口径给新增/已存在计数），不写库；`skip` 逐行写、失败行
  进入 `errors`、不回滚已成功行；`overwrite` 先在内存校验全部行，任何一行失败整体回滚、不写任何数据。
- **限制**：单文件 ≤10MB、单次 ≤5000 行；只支持本系统导出的 `.json` / `.xlsx` 表头；导入固定
  `source=manual`，不导入 `id` / `userId` / 照片二进制。
- **photos 元数据在导入时被忽略**：JSON 里的 `photos` 数组不校验、不还原、也不报错（导出仍带
  `storageKey` 供核对/另取）；xlsx 没有照片列。照片二进制只能另走原图接口，导入不会产生照片记录。
- **xlsx 导入的 `province` / `transportMode` 必填**：导入复用 `validateForImport` 与手工写入同一套校验，
  用户手改表格清空这两列会让该行进入 `errors`（skip 模式不中断其余行，overwrite 先在内存校验、
  任何一行失败整体回滚）；JSON 导入同字段同样必填。
- **交付状态（2026-12-03）**：记录墙已挂「导出」下拉（JSON / xlsx，同源直链下载，浏览器自动带
  httpOnly Cookie）与「导入」弹窗（dryrun / skip / overwrite 三模式，dryrun 只预览、不写库，
  导入报告在弹窗内展示），用户可在界面上自助迁移数据；导入仍不重建照片（见上）。

### 1.8 黄历口径（lunar-java 本地计算）

- **纯本地计算**：农历转换、干支与宜忌来自 `cn.6tail:lunar:1.7.8`，不联网、不消耗模型调用；
  固定版本便于回归，升级时先复核闰月 / 春节 / 年末的固定日期断言。
- **两种入口，一份数据**：规划有出发日期时在方案文案追加「黄历参考」；问答经只读工具
  `query_almanac`（`date` 可省略，默认今天）返回完整宜忌词条。两者都走 `AlmanacService`。
- **只作传统文化参考**：`travelAdvice` 只判断宜/忌词条里是否出现「出行」（两侧同时出现按忌处理），
  不参与交通、天气、安全或行程可行性判断；所有对用户可见的结果固定附免责提示。
- **没有日期就不生成**：规划没有出发日期时不查询、不追加；黄历计算失败只省略摘要，
  不阻断方案生成与确认。
- **宜忌是库的原始词条，不是我们的结论**：`suitable` / `unsuitable` 原样透传，不做语义合并；
  「宜出行」只表示词条中出现「出行」，不代表对具体行程的吉凶判断。

### 1.9 私有资料预览（V43 起）

规划页的私有预览需要主动授权。只解析用户提供的文字、地点和报价，链接仅用于标明来源站点。文字按行匹配明确标签和本地目录中的地点，出现多个地点或多笔价格时不猜测价格归属。未识别的地点可改为手填。
同一片段出现多个日期、无效日期或无法判读的有效期时，保留地点和原文位置，价格待核实。站点协议和主机名比较时忽略大小写。地点名称中的分店与单独填写的分店矛盾时，需先更正再预览。

独立来源按相同规范化正文或同平台、同站点的原文编号计算。疑似转载单独提示。优先核对同一供应商的地点编号，城市、分店、地址矛盾时保持分开。名称匹配且使用坐标时，仅在坐标系相同且已知、相距不超过 60 米时辅助归组。距离是本地近似值。用户可拆分已合并的证据，或手动合并没有明确矛盾的记录。

过期、非人民币及来源适用条件不同的价格按证据分列，不推算整单价格。来源日期、录入时间与用户核对时间分开记录。用户标注的官方出处仍待核实，搜索摘要只作线索，其价格不能被选用，不提供官方认证。

候选是待核对的参考信息，不代表实时库存、公开核价或预订结果。预览不写入个人知识库、行程、地点库或账单。结构化预览在最后一次成功修订后保留 2 小时，提交规划时校验引用并按选中版本排程。此入口不识别截图。

报价按人、按间夜或整单三选一。房数留空按每两人一间向上取整，住宿晚数为天数减一。当前支持一处住宿覆盖全程，整单仅计一次，单日不排住宿。成人票未明确儿童适用、缺价、适用数量不符或费用超过入库范围时列为待核实。未核价的往返大交通单列，预览仅汇总已知费用。报价并非支付或预订。
缺少可用坐标时提示转场待核实，不用零坐标补齐位置。首版仅用 GCJ02 或目录坐标参与路线估算，不自动转换用户提供的其他坐标系。排程时长为计划占位，未核实开放时间。

## 2. 可选增强（显式配置后才生效）

| 增强 | 开启方式 | 开启后得到什么 | 失败/关闭时的实际行为 |
| --- | --- | --- | --- |
| 大模型 | `LLM_API_KEY`（+ `LLM_MODEL`，默认 `deepseek-flash`） | 意图识别、结构化规划、方案润色走模型 | 规则规划器 + 模板兜底；回复来自模板，不声称「模型已审核」 |
| 语义 Embedding | `EMBEDDING_ENABLED=true` + `EMBEDDING_API_KEY` | 真实语义检索 | 进程内**永久锁存**回本地哈希；切换模型必须清库重建（见 [架构](architecture.md) §7） |
| 高德 POI / 路线 | `AMAP_KEY`（Web 服务 Key） | 真实 POI、驾车路线与折线 | QPS 限流/失败时回落估算并标注 `source=estimated`；状态接口 `routeProvider` 如实报 `estimated` |
| 高德 MCP | `MCP_ENABLED=true` + `AMAP_MAPS_API_KEY` | 模型可调用 `mcp_amap_*` 工具 | 单个 server 失败只告警，不影响启动 |
| 12306 车次 | `MCP_12306_ENABLED=true`（本机需能访问 `kyfw.12306.cn`） | 真实车次、到发站、历时与二等座票价/余票文本，进入火车/航班/自驾对比 | 未开启时火车侧状态 `not_configured`；包启动失败/查询超时为 `unavailable`，航班与自驾侧照常返回 |
| 航班动态（飞常准） | `MCP_ENABLED=true` + `MCP_VARIFLIGHT_ENABLED=true` + `VARIFLIGHT_API_KEY`（按次计费 ¥0.5/次，两道闸 6/分钟、40/日） | 真实直飞航班动态：航班号、出发/到达机场、计划时刻、状态、准点率、机型，进入火车/航班/自驾对比；**只查动态，不提供票价、不可预订** | 未开启 / Key 无效 / 额度不足 / 今日配额用尽时航班侧 `not_configured` / `unavailable` 并给出原因；两城直线距离不足 800 km 且火车有结果时 `not_called`（不花钱）；其余两路照常返回 |
| 通用搜索（Tavily） | `MCP_ENABLED=true` + `MCP_TAVILY_ENABLED=true` + `TAVILY_API_KEY`（免费额度约 1000/月，两道闸 6/分钟、30/日） | 知识库无可靠命中时，用公开网页作问答的参考证据：带来源 URL 与「可能过时，以官方渠道为准」声明 | 未配置 / 失败 / 额度用尽时回到「知识库暂无可靠资料 + 原因」；知识库有命中时不搜索；网页内容只作参考，**不写入知识库、不当作事实** |
| 自驾费用估算 | 默认生效，可用 `TRANSPORT_FUEL_CONSUMPTION` / `TRANSPORT_FUEL_PRICE` 调参 | 油费 = 距离 × 百公里油耗 × 油价；过路费取高德返回值 | 过路费缺失时只报油费并标注「不含过路费」，**不折成 0 元**；估算参数随费用一起展示 |
| 前端高德底图 | `VITE_AMAP_KEY` + `VITE_AMAP_SECURITY_CODE` | JS API 地图与真实折线 | 回退 OSM 底图 |
| Redis 限流 | `RATE_LIMIT_STORE=redis` | 多实例共享配额 | fail-open 放行并记指标 |
| S3 照片 | `PHOTOS_STORE=s3` + `S3_*` | 对象存储 | 写入失败返回 500，不静默丢文件 |
| 发票 OCR | `OCR_PROVIDER=baidu` + `OCR_BAIDU_API_KEY` / `OCR_BAIDU_SECRET_KEY`（百度云增值税发票识别） | 把最新一张发票照片识别成金额/商户/日期/类目，生成待确认的记账方案；配置后可被模型经 `INVOKE_TOOL` 调用（只读，识别当前用户最新一张发票照片），未配置时该工具返回 `available=false` | 未配置 / 调用失败 / 没识别出金额时**明确报不可用并说明原因，不生成方案、不用模拟结果**；「报销这张发票」不会凭空记一笔 |

## 3. 天气：默认真实，失败明确说「排不了」

2026-11-23 起，产品路径**没有任何模拟天气**（`travel.weather.simulation` 默认 `false`，仅测试/离线演示可开）。
这条约束由 `WeatherService` 与 `WeatherLookup` 强制：查询要么返回可用预报，要么返回「不可用 + 原因」，不再返回一个猜出来的 `WeatherInfo`。

| 场景 | 系统行为 |
| --- | --- |
| 用户要求依赖天气的修改（消息含「雨 / 天气 / 下雨 / 雪 / 台风」）且真实天气不可用 | **明确拒绝（`status=FAILED`，内部业务码 503）+ 原因文案，不生成修改方案**（不写待确认方案、不出 Diff） |
| 普通规划期间天气不可用 | 方案照常生成，但审核只写「未获取真实天气（原因），本次未做雨天/户外校验」，**不按天气做硬约束**，回复不提「因为下雨」 |
| 真实预报是晴天，用户仍说「明天下雨换掉户外」 | 按用户意图替换（规则路径），回复只说「建议调整」，**不伪造降雨结论** |
| 出发日期超出 Open-Meteo 16 天窗口 | 视为不可用（原因 `outside-forecast-window`），不猜天气 |
| 测试 / 离线演示 | 只有显式 `WEATHER_SIMULATION=true` 才返回确定性模拟数据，`/api/system/status` 自报 `weatherProvider=simulated` |

不可用时的用户文案（`PlannerAgent` 抛出，原文）：

> 没拿到 上海 11月24日 的真实天气（网络不可达）。为避免用模拟天气改错行程，本次没有生成修改方案；可以稍后重试，或直接告诉我换成哪些室内景点。

可观测与自报：

- `/api/system/status`：`weatherProvider`（`open-meteo|simulated|unavailable`）、`weatherLastError`、`weatherHint`。
- 指标：`external.degraded{provider="weather",reason=...}`，reason 复用统一词表（`timeout/rate_limited/server_error/bad_response/connection_error`）。
- 失败负缓存默认 60 秒（`WEATHER_FAILURE_CACHE_SECONDS`）：离线时一次三日游审核不会每次都等连接超时。

## 4. RAG 的真实性边界

「攻略库」页面已从一级导航移除，保存攻略的主入口是 AI 对话（`ADD_KNOWLEDGE`）：说「保存攻略：标题｜正文」
即写入本人知识库并重建索引；检索仍走 RAG 问答与 `/api/knowledge/search`。写入与页面接口共用
`RagDocumentUpsertService`（同用户同标题同城市幂等），不改向量与检索口径。

- 默认向量是**字符哈希**（一元 + 二元组投影、L2 归一化），相似度反映的是字面重合，不是语义。
- 问答阈值 `RAG_MIN_SCORE=0.05` 只用于滤掉几乎无关的片段；**分数不能跨 Embedding 模型比较，也不能当作置信度**。
- 评估集约 7 条，基线就是本地哈希（`RagEvaluationTest`，Recall@5=0.857 / MRR=0.714）。2026-11-29 真实 provider 验收 PASS：千问AI平台 `text-embedding-v4`，`external.degraded=0`，评估集 Recall@5=1.000 / MRR=1.000。**默认仍是本地哈希**，真实语义检索只在显式开启后生效，且已建知识库要重建后才按新向量检索（重建待授权；快照与重跑命令见 [ACCEPTANCE](../ACCEPTANCE.md)）。即便验收通过，也仍然不要把「RAG 引用」当作语义正确的证据。
- 切换 `travel.embedding.model` 或开关真实 Embedding 后必须清空 `rag_document` / `rag_chunk` / `rag_document_version` 重建，详见 [架构](architecture.md) §7.4。

## 5. 验收与发布门槛现状

| 项 | 现状 | 是否发布门槛 |
| --- | --- | --- |
| 后端回归 | `mvn -B verify`：单元/集成测试 + JaCoCo + Checkstyle + SpotBugs，离线、不调真实模型 | ✅ CI 硬门禁 |
| 前端回归 | typecheck + lint + format + Vitest 覆盖率 + 构建预算 + OpenAPI 类型漂移 | ✅ CI 硬门禁 |
| 端到端 | `npm run e2e:isolated`：独立 H2，LLM / Embedding / AMAP / MCP 全关，天气用模拟开关 | ✅ CI 硬门禁（不联网） |
| 真实模型 | 2026-11-22 手工快照：2 次真实调用（余额 ¥0.80），已验证 `llmVerified=true`；模型名默认值已修正为 `deepseek-flash` | ❌ 手工验收，未进门禁 |
| 真实 Embedding | 2026-11-29 真实 provider PASS：千问AI平台 `text-embedding-v4`（`maas.qianwenaiapi.com`），`external.degraded=0`；RAG 评估 Recall@5=1.000 / MRR=1.000（与哈希基线 0.857/0.714 不同）；知识库重建待授权（见 [ACCEPTANCE](../ACCEPTANCE.md)） | ❌ 手工验收，未进门禁 |
| 真实高德 / MCP | POI/地理编码质量 8/8（2026-11-29 复验 PASS：5 个跨城地标 + 3 个地址，命中/同城/坐标合规）；真实规划链路 PASS（2026-11-29：7 段中 6 段 `amap`、1 段瞬时 QPS 降级；状态页随真实调用翻转为 `amap`）；生产 Key 容器内与长期配额未验 | ❌ 手工验收，未进门禁 |
| 真实航班动态（飞常准） | 2026-12-03 真实 Key PASS：9 个工具、正常 / 无结果 / 参数错误 / 401 形态核对；计费 50 credits/次，探针 5 次付费调用估算 ¥2.5；余额差待控制台人工核对（见 [ACCEPTANCE](../ACCEPTANCE.md) §7） | ❌ 手工验收，未进门禁 |
| 真实通用搜索（Tavily） | 2026-12-03 真实 Key PASS：结果可展示、http(s) 与标题 / 摘要过滤生效；按条款不公开性能与评测读数，读数只留本机证据（见 [ACCEPTANCE](../ACCEPTANCE.md) §8） | ❌ 手工验收，未进门禁 |
| 真实 S3 兼容存储 | 2026-11-29 真实 OSS PASS：阿里 OSS `cn-beijing` / bucket `travel-agent-photos` / virtual-hosted / checksum=true，上传 → 读回 sha256 一致 → 删除；证据 `.evidence/s3-real-20261129-211502`（见 [ACCEPTANCE](../ACCEPTANCE.md)） | ❌ 手工验收，未进门禁 |
| 真实发票 OCR | 未做质量验收：百度云 Key 已配置，但缺真实票面样本（`.env.local` 的 `OCR_SAMPLE_INVOICE` 为空，2026-12-03）；CI 只覆盖响应解析与未配置/失败路径，**真实票面识别率未知** | ❌ 手工验收，未进门禁 |
| 移动端 / Linux 视觉基线 | 移动端布局与模拟套件已移除（2026-11-27）：只承诺桌面布局，手机浏览器仅保证不横向溢出；Linux 视觉基线 2026-11-29 已按当前 UI 重建（9 张，CI `visual` job 为硬门禁） | 移动端 ❌ 不在承诺范围；Linux 基线 ✅ |

**因此：CI 全绿只能证明「离线可回归」，不能证明「真实世界可用」。** 上线分级与剩余缺口见 §5.2。

### 5.1 账号注销逐表残留：缺陷、修复与真实 MySQL 复核（2026-12-01）

- **缺陷**：`AccountDeletionService` 漏删 `agent_run_spend`（V29 每轮花费快照，带 `user_id`）与 `trip_budget`（V34 分类预算，带 `trip_id`），注销后各残留 1 行。此前的 `AccountDeletionServiceTest` 以手工行清单做 seed，V29/V34 上线时没进清单，漏删因此没被发现。
- **修复**：`agent_run_spend` 按 `user_id = ? OR run_id IN (本人的 agent_run)` 删——快照的 `user_id` 只是冗余列（ctx 无用户时为空，归属只能从 run 推），`user_id` 分支兜住 run 已被 14 天保留期清走、快照落单的行；`trip_budget` 按 `trip_id IN (本人的 trip)` 删。两者都在父表之前执行；`DeletionResult.deletedRows` 多出这两个键。
- **回归形态**：`service.AbstractAccountDeletionResidueTest` 是 H2 / MySQL 共用基类，`AccountDeletionResidueTest`（H2，普通 `mvn test`）与 `migration.MySqlAccountDeletionResidueTest`（MySQL 孪生，`MYSQL_IT=true`，一次性库用后 DROP；随 `scripts/mysql-it.ps1` 与 CI `mysql-migration` job 执行）只是给出各自的豁免清单。四道断言：覆盖守卫（schema 里每张表要么进 seed、要么被豁免，集合相等）、逐表残留（按注销前记下的行键计数，A 必须为 0）、删除报告（`deletedRows` 覆盖每张 seed 表）、隔离（B 逐行保留）。新增实体表不再依赖人工维护清单：多一张表，守卫直接红。
- **真实 MySQL 复核读数**：修复前 `schema=42 seeded=35 residue={agent_run_spend=1, trip_budget=1}`，修复后 `residue={}`；H2 同红同绿（`schema=35`）。完整读数与一次性库名见 [ACCEPTANCE](../ACCEPTANCE.md) §5。
- **注销 SQL 执行计划**：`agent_run_spend`、`operation_history`、`expense` 现在按行的 `user_id` 和父记录归属分两次删除。两次删除同事务，重叠的行只计一次。MySQL 合成负载证实三表从全表扫描改为使用现有索引。详见 [隔离补验](../ACCEPTANCE.md#隔离补验)。
- **注销仍不覆盖的范围**（边界，不是缺陷）：
  - **6 张退役表**（`daily_report` / `mail_item` / `meeting_minutes` / `invoice` / `learning_artifact` / `health_record`，办公 / 学习 / 健康产品线）：V1 基线建的，没有实体与接口，Flyway 永远不会删它们。注销 API 不碰；H2 测试库（create-drop）里根本不存在，只有 Flyway 管理的真实库才有，孪生用例把它们显式豁免。历史库若仍有某用户的数据，按 `scripts/cleanup-legacy-tables.sql` 先只读盘点、备份后手工删（runbook 附录 D）。

- **账号导出 v2**覆盖 22 张本人业务表。操作历史快照、Agent 运行及重放日志、确认与投递内部状态、限额计数、可重建的知识库分块与向量共 13 张表，逐项记录在 H2/MySQL 共用的覆盖测试中。头像及照片提供本人可访问的地址和元数据，用户可在注销前另存原文件。提供访问地址的字段采用白名单，口令、令牌和内部对象键不进入账号导出。

### 5.2 上线分级与剩余缺口（2026-12-03 复核）

| 级别 | 现状 | 主要卡点 |
| --- | --- | --- |
| A 内部演示（桌面 Web） | **具备** | 无（航班 / 搜索已真实 provider 验收但默认关闭，不计入本级别） |
| B 受控灰度 | **未具备** | 下表 #1–#3 |
| C 公网 v1 | **未具备** | B 全部 + 下表 #4–#7 |

已关闭的缺口（成果落地、MySQL 8.4 全量迁移与备份恢复、GitHub 安全开关、LLM 连压测、高德真实链路、账号级数据导出、注销逐表残留、Linux 视觉基线、航班与搜索真实 provider 验收）的读数见 [ACCEPTANCE](../ACCEPTANCE.md) 与 git 历史。

| # | 缺口 | 现状 | 关闭动作 | 归属 |
| --- | --- | --- | --- | --- |
| 1 | 告警真实渠道送达 | 2026-12-19 复核仍 **BLOCKED**：`ALERT_WEBHOOK_CRITICAL/WARNING/INFO` 全为空，主/备值班人未提供；脚本与路由已覆盖三档 firing / resolved（info 按 30 分钟 `group_interval`） | 填 3 个真实 webhook → `scripts/alert-routing-drill.ps1 -Mode synthetic` → 主/备值班人在真实渠道确认 critical / warning / info 的 firing 与 resolved | 运营方给 webhook 与主/备值班人；工程跑演练 |
| 2 | 生产容器冷启动、迁移与回滚 | 2026-12-19 复核 **BLOCKED**：只有 Docker CLI，daemon 不可用，WSL 服务被禁用；无真实 `.env.production` 与生产域名。本机 JVM 证书链验证通过（SAN `mysql` + JKS 信任库，MySQL TLSv1.3，Flyway validate 41 条；无信任库时 PKIX 拒绝），但**不是容器验收** | 提供可用 Docker 主机与真实 `.env.production`；通过挂载覆盖 `mysql` 主机名的服务端证书/CA，并让后端 JVM 信任签发 CA；先跑 `scripts/production-preflight.ps1`，再冷启动、迁移、回滚复验 | 运营方 / 工程 |
| 3 | RTO/RPO 目标值 | 2026-12-19 真实 OSS 异机恢复演练通过：RTO 71.19 s、取回时备份年龄 21 s（单次，42 表）；需求目标为灰度 RTO ≤30 min / RPO ≤1 h。自动每小时备份、异机保留与最近成功时间监控尚未部署，业务签收记录待回填；公网目标 RTO ≤15 min / RPO ≤15 min 仍需 binlog/PITR 与自动切换 | 部署定时备份与监控，保持连续达标后由业务签收并写入发布记录，见 [runbook](../operations/runbook.md) 附录 E | 运营方 / 工程 |
| 4 | 法务与许可 | `docs/legal/` 已随文档精简删除；隐私政策 5 个占位（运营主体 / 注册地址 / 隐私邮箱 / 生效日期 / 版本号）、留存期等 5 项裁定、许可证路线均未定（签署单见 git 历史 `2bc4c3d^:docs/legal/signoff-sheet.md`） | 法务定稿 → 回填占位 → 隐私页上线 | 运营方 / 法务（外部） |
| 5 | 生产环境 | 主机 / 域名 / 备案 / TLS 证书在仓库内无记录；`.env.production.example` 的 `CORS_ALLOWED_ORIGINS` 仍是占位域名 | 确定部署目标；面向国内公网需先完成 ICP 备案 | 运营方 |
| 6 | 发布记录与生产回滚 | 回滚只在本机演练过（N-1 jar，RTO≈15 s，无需恢复数据库） | 生产环境回滚一次；发布记录写 commit / 迁移版本 / 门禁链接 / 真实验收结果 / 已知风险 | 工程（#5 就绪后） |
| 7 | 灰度观察 | 未开始 | 灰度名单 + 反馈渠道 + 值班表 → 观察 1–2 周无 P0/P1 → 决定公网日期 | 共同 |

**2026-12-03 推进记录**：#1 本地链路重新演练 PASS（证据 `.evidence/alert-routing-20261203/summary.md`），阻塞只剩真实 webhook 与值班人；#2 修掉「容器不传航班 / 搜索 Key」的接线缺口并静态验证 `docker compose config`，实际容器复验因本机 WSL/Docker 不可用而阻塞；#3 给出可执行的目标建议与实测依据。三项都**没有**关闭，不得在对外材料里写成「已具备灰度」。

不阻断本轮内部演示、但对外发布前要有结论的项：真实发票 OCR 识别率未知（见 §5 表格）；真实 Embedding 切换后知识库需清库重建（数据删除，待授权，见 §4）；移动端只承诺桌面布局，真机验收为可选批次；航班（飞常准）与 Tavily 搜索已在 2026-12-03 完成真实 provider 验收（[ACCEPTANCE](../ACCEPTANCE.md) §7 / §8），但在 PR #68 中默认关闭，不计入任何发布级别；启用前需配置生产 Key 并确认上游条款义务。

## 6. 对外表述守则

| 可以这样说 | 不要这样说 |
| --- | --- |
| 「可内部演示的旅行规划助手：默认规则规划器，配置模型后获得 AI 增强」 | 「AI 自动规划真实世界行程」 |
| 「RAG 引用可追溯到文档与片段；默认向量是词面哈希」 | 「语义检索 / 语义理解」 |
| 「天气走真实预报，拿不到就明确拒排」 | 「天气自动降级、功能完整」 |
| 「路线未配高德时为本地估算，界面标注 estimated」 | 「高德实时路线」 |
| 「酒店价格为参考估算，无实时库存」 | 「实时房价」 |
| 「配置后可选择的发票识别：识别结果先给你核对，确认后才落账」 | 「自动报销 / 发票自动入账（无需核对）」 |
| 「黄历宜忌只作传统文化参考，不影响行程安排」 | 「按黄历择日决定能否出行」 |
| 「可查询真实航班动态，不含票价、不可预订，仅供参考」 | 「实时票价 / 可订票」 |
| 「知识库无可靠命中时用公开网页作参考证据；结果可能过时，以官方渠道为准」 | 「联网搜索保证准确 / 实时事实」 |
| 「桌面 Web 布局（≤1080px 收成图标栏）；手机可打开但不承诺移动布局」 | 「移动端 App」「手机端体验完整」 |

相关文档：[真实外部验收](../ACCEPTANCE.md) · [架构与核心设计](architecture.md) · [开发与配置](../DEVELOPMENT.md)
