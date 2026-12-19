# 旅行足迹网站 · 项目说明

> 编写日期：2026-12-07 | 版本：0.1.0 | 基于 `origin/main` 分支 `1124a52` | 最后验证：2026-12-19
>
> 本文是一份综合说明，汇总自 `docs/` 下的权威文档与对仓库的实际清点。细节以 `docs/` 和代码为准；本文与它们冲突时，以它们为准。
>
> 2026-12-19 文档整理：相对链接改为相对 `docs/`、同步 Embedding 配置口径与文档验证日期。

## 1. 项目定位

以旅行为唯一场景的旅行足迹网站，覆盖三个阶段：

| 阶段 | 做什么 |
| --- | --- |
| 行前规划 | 用自然语言描述需求，生成带预算的行程方案，确认后落库 |
| 行中调整 | 按天气或用户要求替换未开始的安排，打卡推进，记账、备忘、日程 |
| 行后回顾 | 完成率、计划与实际对比、足迹地图、统计、日记、心愿单 |

核心闭环：自然语言 → Agent 规划 → 只读工具取数 → 知识库引用 → Diff 预览 → 用户确认 → 落库 → 打卡、回顾、撤销。

办公、学习、健康三条产品线已退役，对应路由只保留到首页的重定向。

### 默认体验的真实口径

不配置任何 Key 时，产品是「规则规划器 + 内置城市目录 + 本地估算」，不是大模型自主规划真实世界行程。大模型、语义检索、实时路线、对象存储等都是显式开启的增强项。天气是唯一默认走真实数据的来源，拿不到预报时明确拒绝，不使用模拟数据。

完整口径见 [能力边界与默认口径](guide/capability-boundaries.md)。

## 2. 技术栈

| 层 | 选型 |
| --- | --- |
| 后端 | Spring Boot 3.5.16、Java 17、Maven 3.9、Spring Data JPA、Flyway |
| 前端 | React 18、TypeScript 5、Vite 6、Ant Design 5、Zustand、React Router 7、ECharts 6、MapLibre GL |
| 数据库 | 默认 H2 文件库；生产 MySQL 8.4 |
| 可选基础设施 | Redis 7（多实例限流）、S3 兼容对象存储（照片） |
| 外部数据 | Open-Meteo（天气，默认）、高德（POI 与路线）、OpenAI 兼容大模型、Jina AI（首选 Embedding）与 OpenAI 兼容 Embedding、MCP 工具（高德、12306、飞常准、Tavily）、百度云 OCR |
| 测试 | JUnit + MockMvc、Vitest、Playwright、axe |
| 质量 | JaCoCo、Checkstyle、SpotBugs、ESLint、Prettier、gitleaks、CodeQL |

## 3. 仓库结构

```
travel-agent/
├── travel-agent-server/   后端
├── travel-agent-web/      前端
├── docs/                  项目说明、路线图、当前事实文档、OpenAPI 快照、运维配置
├── scripts/               文档校验、真实外部验收、备份与告警演练脚本
├── .docgen/               文档端点/环境/路由核对脚本
├── docker-compose*.yml    全栈与本地基础设施编排（.env.production.example 为变量模板）
├── .gitleaks.toml / lychee.toml  密钥与链接检查配置
└── sql/init.sql           已弃用，表结构以 Flyway 为准
```

规模（2026-12-07 实测）：

| 项 | 数量 |
| --- | --- |
| 后端主代码 | 353 个 Java 文件，约 3.5 万行，17 个包 |
| 后端测试 | 217 个 Java 文件 |
| 前端源码（不含生成类型） | 约 4.5 万行，含测试 |
| 接口 | 88 个路径，119 个操作 |
| Flyway 通用迁移 | 38 个脚本，最新 `V42` |

`docs/guide/code-structure.md` 里的文件数（主代码 313 / 335，测试 184）已落后于上表。

## 4. 功能清单

### 4.1 默认具备

| 功能 | 说明 |
| --- | --- |
| 行程规划 | 规则规划器按内置目录、模板和预算生成方案；缺目的地、天数或人数时合并追问一次 |
| 方案确认 | 所有改动先出 Diff 和预算对比，用户确认后才落库；风险分 LOW、MEDIUM、HIGH 三级 |
| 行程修改 | 只调整未开始的条目；已开始、已完成、已跳过的不被自动改动 |
| 审核与重规划 | 检查预算、转场时间、天气和时间冲突；有硬约束问题时自动修复，最多 2 次 |
| 撤销 | 按操作历史的前后快照还原上一步，含打卡状态 |
| 打卡与事件 | 时间轴推进开始、完成、跳过，写到访时间和旅行事件 |
| 旅行回顾 | 完成率、计划与实际花费、计划地点与实际到访、事件和修改历史、总结 |
| 记账 | 对话记账，账单可不关联行程；总览按行程、分类、支付方式汇总 |
| 分类预算 | 按类别设置行程预算 |
| 备忘与日程 | 对话或界面增删改查；空闲时段查询；批量清空日程走确认且可撤销 |
| 足迹 | 地图与时间线、记录墙、标签、照片、统计图、省份地图、JSON 与 xlsx 导入导出 |
| 日记与心愿单 | 旅行日记带照片；心愿单兑现时生成一条足迹 |
| 知识库 | 规划和问答时检索攻略并带引用；可通过对话保存攻略 |
| 天气 | Open-Meteo 真实预报，覆盖 16 天 |
| 黄历 | 本地计算农历、干支、宜忌，只作传统文化参考 |
| 路书导出 | 行程导出为 PDF |
| 账号 | 注册登录、个人资料与头像、账号数据导出、账号注销 |
| 前端体验 | 暗色模式、桌面优先布局、PWA 离线查看行程 |

### 4.2 配置后开启

| 增强 | 开关 | 效果 |
| --- | --- | --- |
| 大模型 | `LLM_API_KEY` | 意图识别、结构化规划、文案润色走模型；失败回落规则 |
| 语义检索 | 首选 `JINA_API_KEY`；备用 `EMBEDDING_API_KEY` + `EMBEDDING_BASE_URL` + `EMBEDDING_MODEL`（`EMBEDDING_PROVIDER=auto` 自动选择，无 Key 用本地哈希） | 真实语义向量；切换供应商或模型后知识库必须清库重建 |
| 高德 POI 与路线 | `AMAP_KEY` | 真实 POI 和驾车路线；失败回落估算并标注 |
| 高德 MCP | `MCP_ENABLED` + `AMAP_MAPS_API_KEY` | 模型可调用地图工具回答查询类问题 |
| 12306 车次 | `MCP_12306_ENABLED` | 真实车次、历时、二等座票价，进入交通方式对比 |
| 航班动态 | `MCP_VARIFLIGHT_ENABLED` | 真实航班动态；不含票价，按次计费 |
| 网页搜索 | `MCP_TAVILY_ENABLED` | 知识库无命中时用公开网页作参考证据 |
| 发票识别 | `OCR_PROVIDER=baidu` | 识别最新一张发票照片，生成待确认的记账方案 |
| 前端高德底图 | `VITE_AMAP_KEY` | 高德地图与真实折线；未配置时用 OSM 底图 |
| Redis 限流 | `RATE_LIMIT_STORE=redis` | 多实例共享配额 |
| S3 照片 | `PHOTOS_STORE=s3` | 照片存对象存储 |
| 多渠道 | 各渠道配置 | Telegram、微信公众号、通用 Webhook 复用同一引擎；渠道内不能确认方案 |

### 4.3 已知的功能限制

- 不能预订：酒店价格是参考估算，无库存；航班只查动态；车次只查询。
- 未配高德时，路线是直线估算。
- 默认知识库检索是词面匹配，不是语义检索。
- 对话内单条日程的修改和删除立即生效，没有撤销。
- 足迹导入导出不含照片二进制。
- 账号导出不含足迹、日记、心愿单、标签等，但注销会删除它们。
- 只承诺桌面布局；手机浏览器只保证不横向溢出。
- 没有多语言层，界面文案是中文。

## 5. 系统架构

### 5.1 分层

```
HTTP / SSE / 渠道 / MCP
        │
controller · channel · mcp        只做协议适配
        │
agent                             状态机、任务图、四个 Agent、确认编排
        │
service · tool（只读）· rag · llm
        │
repository · entity               JPA
```

依赖规则：`controller` 不直接访问 `repository`；`service` 不反向依赖 `agent`；`tool` 只读。

### 5.2 一条消息的处理过程

1. `AgentController` 建立 SSE 连接，创建运行记录。
2. `IntentAgent` 识别意图：有模型时走模型并复核，否则走规则。
3. 查询类意图（知识问答、预算、记账、备忘、日程、外部工具）直接应答。
4. 规划类意图进入任务图：`PlannerAgent` 生成方案 → `ExecutorAgent.preview` 与 `ReflectAgent` 并行出 Diff 和审核结论 → 有硬约束问题时重规划 → 方案写入待确认表。
5. 用户调用确认接口，`ExecutorAgent.commit` 在单事务里写行程和操作历史。
6. 日程、预算快照、足迹的同步经事务性 Outbox 异步投递。

任务图由引擎写死，模型只执行任务内容，不参与调度。

### 5.3 四个 Agent

| Agent | 职责 |
| --- | --- |
| `IntentAgent` | 意图识别；规则与模型双路径，模型结果不可信时回落规则 |
| `PlannerAgent` | 生成方案；规则路径调只读工具，结构化路径让模型从目录清单里选并逐条校验 |
| `ExecutorAgent` | `preview` 无副作用算 Diff；`commit` 是唯一落库入口 |
| `ReflectAgent` | 审核预算、转场、天气、时间冲突 |

### 5.4 关键设计约束

| 约束 | 内容 |
| --- | --- |
| 工具层只读 | 注册表拒绝写工具；改数据的能力必须表达为方案操作项 |
| 唯一写入口 | `ExecutorAgent.commit`，行程变更与操作历史同事务 |
| 只动未开始条目 | 自动重规划不碰已开始、已完成、已跳过的安排 |
| 确认门双指纹 | 行程状态指纹加方案内容指纹，任一变化则方案失效 |
| 确认租约与栅栏 | 并发确认只有一个成功；租约失效后旧请求整体回滚 |
| 事务性 Outbox | 提交后进程崩溃，同步任务仍可补投；至少一次投递，消费幂等 |
| SSE 可续传 | 事件先落库再下发；断线后按序号补发，不重新规划 |
| 运行可恢复 | 运行阶段和心跳落库；心跳超时的运行标记为 `ABANDONED` |
| 外部依赖失败不阻断 | 模型、Embedding、高德、MCP 失败时降级并如实标注；天气例外，失败即拒绝 |

详见 [架构与核心设计](guide/architecture.md) 和 [代码结构手册](guide/code-structure.md)。

## 6. 后端模块

| 包 | 职责 |
| --- | --- |
| `agent` | 引擎、状态机、任务图、四个 Agent、待确认方案、对话命令处理 |
| `controller` | REST 与 SSE 接口 |
| `service` | 行程、预算、记账、足迹、历史、天气、路线、回顾、Outbox、运行恢复；子包 `ocr`、`transport`、`almanac` |
| `tool` | 只读工具契约、注册表、风险分级、调用门面、内置工具 |
| `rag` | Embedding、向量库、检索、引用、知识库引导与版本 |
| `llm` | 统一模型接口、OpenAI 兼容实现、配额与降级 |
| `mcp` | 外部 MCP 工具桥接，支持 HTTP 与本机子进程 |
| `channel` | Telegram、微信公众号、Webhook 入口 |
| `security` | JWT、Cookie、短期访问票据、限流 |
| `config` | 配置属性、安全与异步装配、引导数据 |
| `entity` / `repository` | JPA 实体与仓储 |
| `dto` / `model` / `util` / `exception` / `observability` | 传输对象、领域模型、通用工具、异常处理、业务指标 |

## 7. 数据模型

按 [数据模型](guide/data-model.md) 的口径：35 张映射表，另有 6 张已下线模块的遗留表，共 41 张。该文档最后验证于 2026-12-19。

| 分组 | 表 |
| --- | --- |
| 用户与行程 | `users`、`trip`、`itinerary_item`、`trip_city`、`trip_place`、`trip_budget`、`trip_photo`、`trip_event` |
| 记账与事务 | `expense`、`memo`、`schedule_item` |
| 足迹 | `footprint`、`footprint_photo`、`tag`、`footprint_tag`、`travel_diary`、`travel_diary_photo`、`wishlist` |
| 确认与历史 | `pending_plan`、`operation_history`、`plan_outbox`、`plan_execution` |
| 会话 | `conversation_message`、`conversation_meta` |
| 知识库 | `rag_document`、`rag_document_version`、`rag_chunk` |
| 运行追踪 | `agent_run`、`agent_run_event`、`agent_run_stage`、`agent_run_spend`、`agent_task`、`tool_call_trace` |
| 配额 | `llm_quota_usage` |

设计约定：

- 实体之间不用 JPA 关联，只存扁平的 `Long` 外键；数据库也不建外键和 CHECK 约束。引用完整性由 Service 层保证。
- 级联删除靠事务内显式调用仓储方法。
- 表结构变更只走 Flyway。通用脚本在 `db/migration/`，MySQL 专属在 `db/migration-mysql/`，H2 专属在 `db/migration-h2/`。已发布脚本原则上不改。
- Hibernate 的 `ddl-auto` 为 `validate`，只校验不建表。

## 8. 接口概览

统一前缀 `/api`，响应统一包装为 `ApiResponse`。字段口径以 [docs/api/openapi.json](api/openapi.json) 为准。

| 前缀 | 路径数 | 内容 |
| --- | --- | --- |
| `/api/trips` | 17 | 行程、条目、照片、回顾、事件、预算、城市与地点 |
| `/api/agent` | 14 | 对话流、确认、取消、撤销、待确认方案、运行追踪 |
| `/api/footprints` | 8 | 足迹、统计、年份、导入导出 |
| `/api/auth` | 6 | 注册、登录、当前用户、导出、注销 |
| `/api/knowledge` | 5 | 知识库文档与检索 |
| `/api/memos`、`/api/wishlist` | 各 4 | 备忘、心愿单 |
| `/api/expenses`、`/api/schedule`、`/api/reminders`、`/api/diaries` | 各 3 | 记账、日程、提醒、日记 |
| 其余 | 16 | 照片、标签、地点、行程条目、渠道、城市、系统状态、访问票据、用户 |

鉴权：

- 登录态用 httpOnly Cookie，也接受 `Authorization` 头。
- `EventSource` 和 `<img>` 无法带请求头，改用查询参数里的短期只读票据（默认 300 秒），由 `POST /api/access-ticket` 签发。

对话流 `GET` 或 `POST /api/agent/stream` 是 SSE，共 18 种事件，如 `intent`、`tool_call`、`plan_update`、`confirmation`、`complete`。

改接口后要更新 OpenAPI 快照并重新生成前端类型，见 [API 契约](guide/api-contract.md)。

## 9. 前端

| 路由 | 页面 |
| --- | --- |
| `/login` | 登录 |
| `/` | 首页，输入需求 |
| `/planner` | 规划表单 |
| `/trip/:id` | 行程主界面：地图、助手、时间轴 |
| `/trip/:id/review` | 旅行回顾 |
| `/travel` | 行程列表 |
| `/expenses` | 记账总览 |
| `/memos` | 备忘 |
| `/footprint` | 足迹地图与时间线 |
| `/footprint/records` | 足迹记录墙 |
| `/footprint/wishlist` | 心愿单 |
| `/footprint/stats` | 足迹统计 |
| `/knowledge` | 知识库 |
| `/profile` | 个人资料 |
| `/settings/diagnostics` | 诊断页 |
| `/assistant` | 助手兜底页；日常以全局抽屉形式出现 |

要点：

- 页面懒加载，受保护路由统一包裹。
- 状态用 Zustand；`agentStore` 处理对话流，最复杂。
- `api/client.ts` 统一拦截和 401 处理；`api/agent.ts` 是 SSE 客户端，含断线续传。
- 地图有高德与 MapLibre 两套实现，按配置切换。
- PWA 只缓存 3 条只读请求，用于离线查看行程。

详见 [前端结构](guide/frontend.md)。

## 10. 运行与部署

### 10.1 本地开发

环境：JDK 17、Maven 3.8 以上、Node 20。默认 H2，不需要安装数据库。

```bash
# 后端，端口 8080
cd travel-agent-server
mvn spring-boot:run

# 前端，端口 5173
cd travel-agent-web
npm install
npm run dev
```

Windows 下后端推荐用 `run-dev.ps1`，它读取 `travel-agent-server/.env.local`。首次启动会自动执行迁移、创建演示账号 `demo / demo123`、加载城市目录和知识库。

### 10.2 主要配置

| 变量 | 说明 |
| --- | --- |
| `JWT_SECRET` | 生产必配；缺省时每次启动随机生成 |
| `DEMO_ACCOUNT` | 默认 `true`，生产必须 `false` |
| `COOKIE_SECURE` | HTTPS 部署设为 `true` |
| `LLM_API_KEY`、`LLM_BASE_URL`、`LLM_MODEL` | 大模型；默认地址为 DeepSeek |
| `AMAP_KEY` | 后端高德 Web 服务 Key |
| `MYSQL_*` | 仅 `mysql` profile 生效 |
| `WEATHER_SIMULATION` | 仅测试和离线演示可开 |

密钥只经环境变量或 `.env.local` 注入，不入库、不进提交。完整变量表见 [开发与配置](DEVELOPMENT.md)。

### 10.3 部署

| 方式 | 命令 |
| --- | --- |
| 本地 MySQL 与 Redis | `docker compose -f docker-compose.infra.yml up -d`，后端加 `-Dspring-boot.run.profiles=mysql` |
| 全栈容器 | `docker compose -f docker-compose.yml --env-file .env up -d --build`，访问 `http://localhost:8081` |

全栈 compose 包含四个服务：`mysql`（8.4）、`redis`（7）、`backend`、`web`（nginx 反代 `/api`）。

运维资料在 `docs/operations/`：告警规则、Alertmanager 配置、Grafana 面板和 [Runbook](operations/runbook.md)。

## 11. 质量保障

### 11.1 本地门禁

```bash
# 后端
cd travel-agent-server && mvn -B verify

# 前端
cd travel-agent-web
npm run typecheck && npm run lint && npm run format:check
npm test
npm run build
npm run e2e:isolated
```

### 11.2 阈值

以下阈值来自 [质量门禁](guide/quality-gates.md)（最后验证 2026-12-19）；实测读数沿用文档记录，本次整理没有重新测量覆盖率。

| 门禁 | 阈值 | 文档记录的实测 |
| --- | --- | --- |
| JaCoCo 指令覆盖率 | ≥ 0.76 | 79.73% |
| JaCoCo 分支覆盖率 | ≥ 0.57 | 60.81% |
| JaCoCo 行覆盖率 | ≥ 0.76 | 79.15% |
| Checkstyle | 0 违规 | 0 |
| SpotBugs（Max / High） | 0 发现 | 0 |

阈值只许上调；Checkstyle 与 SpotBugs 的豁免条目只减不增。

### 11.3 CI

`ci.yml` 有 10 个 job：后端 verify、真实 MySQL 迁移、前端门禁、OpenAPI 契约、文档校验、依赖漏洞、密钥扫描、Playwright 冒烟、弱网与多端并发、视觉回归。另有 CodeQL 和视觉基线更新两个工作流。

测试不访问真实网络、真实模型和生产数据。因此 CI 全绿只能证明离线可回归，不能证明真实外部服务可用；后者靠 [ACCEPTANCE](ACCEPTANCE.md) 里的手工验收。

## 12. 当前状态

### 12.1 上线分级

| 级别 | 状态 |
| --- | --- |
| 内部演示（桌面 Web） | 具备 |
| 受控灰度 | 未具备 |
| 公网 v1 | 未具备 |

### 12.2 剩余缺口

| 缺口 | 现状 | 归属 |
| --- | --- | --- |
| 告警真实渠道 | 本地链路演练通过；3 个 webhook 为空，值班人未定 | 运营方提供，工程演练 |
| 生产 Key 容器内复验 | compose 已接线；本机 Docker 不可用，生产 Key 未提供 | 工程 |
| RTO 与 RPO 目标 | 有实测数据和建议值，待业务确认 | 运营方与工程 |
| 法务与许可 | 隐私政策等已随文档精简删除，未定稿 | 运营方与法务 |
| 生产环境 | 主机、域名、备案、证书无记录 | 运营方 |
| 发布记录与生产回滚 | 回滚只在本机演练过 | 工程 |
| 灰度观察 | 未开始 | 共同 |

### 12.3 真实外部验收

| 项 | 结果 |
| --- | --- |
| 阿里 OSS、真实 Embedding、MySQL 8.4 迁移与备份恢复、高德真实链路、飞常准、Tavily | 已实测通过 |
| 真实大模型 | 2026-11-22 手工验证过 2 次调用 |
| 发票 OCR 真票识别率 | 未验收，缺票面样本 |
| 告警真实渠道 | 未验收 |

### 12.4 技术债

- 超大类：`AgentEngine` 1145 行、`MessageParser` 982 行、`PlannerAgent` 933 行、`AgentController` 746 行，均超过项目自定的 500 行红线。
- 超大组件：`pages/Home/index.tsx` 938 行、`components/FootprintMap/index.tsx` 833 行。
- SpotBugs 阈值从 High 收紧到 Medium 的路线未完成。
- 知识库评估集只有约 7 条。

## 13. 开发约定

| 主题 | 约定 |
| --- | --- |
| 分支 | 从 `main` 切功能分支，经 PR 合入；不直接推 `main` |
| 提交信息 | `type(scope): 中文描述` |
| 文档 | 与代码冲突时以代码为准，并在同一次改动里修文档；改 `docs/` 后跑 `node scripts/docs-check.mjs` |
| 测试 | 后端集成测试继承 `IntegrationTestSupport`；错误语义是测试契约 |
| 本机 MySQL | 只建 `travel_agent_*` 临时库，用完删除 |
| 许可 | 专有许可，未授予开源许可 |

完整约束见 [AGENTS.md](../AGENTS.md)。

## 14. 文档索引

| 我想 | 看这篇 |
| --- | --- |
| 跑起来、配环境变量 | [开发与配置](DEVELOPMENT.md) |
| 弄清默认能力和数据边界 | [能力边界与默认口径](guide/capability-boundaries.md) |
| 理解架构与状态机 | [架构与核心设计](guide/architecture.md) |
| 知道新代码放哪 | [代码结构手册](guide/code-structure.md) |
| 改表、写迁移 | [数据模型](guide/data-model.md) |
| 改接口、生成前端类型 | [API 契约](guide/api-contract.md) |
| 改前端页面 | [前端结构](guide/frontend.md) |
| 提交前过门禁 | [质量门禁](guide/quality-gates.md) |
| 告警处置与值班 | [Runbook](operations/runbook.md) |
| 跑真实外部验收 | [ACCEPTANCE](ACCEPTANCE.md) |
