# 真实外部验收（ACCEPTANCE）

> 状态：当前事实 | 最后验证：2026-12-19 | 事实来源：本机 `.evidence/`、`.e2e/`（已 gitignore）与 `scripts/` 实跑读数

本文是「真实外部服务验收」的唯一入口。历史快照见 git 历史（`docs/review/2026-11-28-real-provider-acceptance.md` 等，已随文档精简删除）。
**口径铁律**：降级路径跑出的绿色不算真实通过；未拿到真实读数就写 BLOCKED，不许写「看起来可用」。

## P0 稳定性本地验收（2026-12-19）

从 GitHub `main` 的 `1124a52454214060abdbc5d24ee080996c2df0b0` 建立独立开发基线。MySQL 8.0.46 临时实例只监听回环地址，业务库由测试临时创建。Flyway 验证到 V42。使用同一 fixture 的 5000 行 JSON 对照：基线保留全部 4 次有效运行；P0 预热后在最终实现上独立运行 3 次。下表给出中位数（括号内为最大值）。

| 操作 | 基线中位数（最大） | P0 中位数（最大） | 单轮验收目标 |
| --- | ---: | ---: | ---: |
| 首次导入 | 92.7 s（145.1 s） | 2.8 s（3.0 s） | ≤ 20 s |
| 覆盖导入 | 135.7 s（250.7 s） | 2.2 s（2.3 s） | ≤ 16 s |
| Dryrun | 0.2 s（0.4 s） | 0.2 s（0.3 s） | ≤ 1.5 s |
| JSON 导出 | 1.75 s（2.0 s） | 0.3 s（0.3 s） | ≤ 2 s |

覆盖导入完成后有 5000 条足迹、12 个标签、5000 条正确关联和 1 条原有照片。新足迹由每次数据库插入返回的直接主键关联标签。覆盖更新、旧标签链接删除及新链接写入按 500 条分批执行，整个 overwrite 共用一个事务。

| 本地验收项 | 结果 |
| --- | --- |
| 发布回归、MySQL、账号导出与注销 | MySQL 42 张表、其中 35 张业务覆盖表，注销后残留为零。表级与列级导出守卫、H2/MySQL 双账号隔离验证通过 |
| 连接池 | 12 个同步持有外层连接的任务完成独立追踪。人为耗尽后追踪降级，外层写入仍提交，归还连接后恢复 |
| 完整后端门禁 | 最终版 `mvn -B verify` 通过（1052 条，0 失败 / 19 跳过），JaCoCo 阈值通过，Checkstyle 0 项、SpotBugs 0 项 |
| 前端 | 生成类型与 OpenAPI 一致，类型、lint、格式、Vitest、构建预算通过，隔离 E2E 24 项通过 |
| Compose | 生产模板 `config --quiet` 与模拟配置静态预检查通过 |
| 备份 | 从本机模拟异机目录校验并恢复 dump 和媒体样本。恢复库 Flyway 到 V42，恢复 1 条合成行程，媒体 SHA-256 一致。SQL 导入和媒体解包核对耗时 2.39 s |

真实告警渠道与生产容器冷启动/回滚仍为 BLOCKED；真实异机取回与恢复演练已于 2026-12-19 通过，见下节。

### 隔离补验

- **注销执行计划**。在独立 MySQL 8.0.46 的 Flyway V42 schema 中，为 `agent_run_spend`、`operation_history`、`expense` 各造约 10 万行。旧版 `OR` 的 DELETE 三条均为 `type=ALL`。按直接归属与父行归属拆开后，分别使用归属索引和关联索引。预热后各测三次，两种实现每表都删除 41 行。中位耗时按表依次为 **92.0 → 5.8 ms**、**68.6 → 1.2 ms**、**69.1 → 1.3 ms**。每次测量后回滚，应用注销仍共用一个事务。H2 与 MySQL 回归核对重叠归属只计一次、两种归属均会删除、其他账号的数据保留。
- **混合负载**。一个 5000 行覆盖导入与 20 个读线程共用 Hikari 池，读线程执行 4246 次备忘查询，整轮 3.33 s，导入完整、无连接获取超时，结束后活跃连接归零。MySQL 连接池、H2/MySQL 注销和发布专项共 18 条全部通过。生产负载还需按部署并发复测。
- **备份校验**。隔离校验接受原始清单，对长度相同、一个字节被改动的媒体归档返回校验失败。
- **告警路由**。原生产配置通过 `promtool` 的 25 条规则语法检查和 `amtool` 的三路校验。仅在演练副本把分组等待 / 间隔缩至 2 / 8 秒。回环 Sink 全链路 14 项、合成模式 10 项通过，三路均收到触发和恢复。复跑纠正了 PowerShell 7 的 UTC 时间解析，critical 触发至送达 2 秒、重载至恢复 7 秒。这两个时延只对应演练配置。

原始日志在本机 `.evidence/p0-isolated-followup/`。演练结束后已清理临时 MySQL 数据和凭据，告警仅发至本机接收端。

## P0 真实外部验收进展（2026-12-19）

### P0-A 真实告警渠道：BLOCKED

本机 `ALERT_WEBHOOK_CRITICAL` / `ALERT_WEBHOOK_WARNING` / `ALERT_WEBHOOK_INFO` 仍为空，进程环境里也没有对应值；主 / 备值班人与接收确认记录未提供。没有三个真实 webhook，`-Mode synthetic` 无法对真实端点执行，更不能把本地 Sink 的结果写成值班人已确认。脚本与路由已覆盖三档 firing / resolved（info 按 30 分钟 `group_interval`，等待上限 1920 秒），待真实 URL 与值班人到位后执行。

### P0-B 生产容器：BLOCKED；本机 JVM 证书链验证通过（非容器）

本机只有 Docker CLI，daemon 管道不存在；WSL 服务被禁用（`WSL_E_DISABLED`），不能用 Docker 主机。仓库根与 `deploy/` 下也没有真实 `.env.production` 或生产域名。因此生产预检（真实变量）、冷启动、容器内迁移与上一镜像回滚均未执行，不得标记通过。

本机补做了证书链验证，仅证明证书与 JVM 配置可行，不等同于容器验收：

- 生成本地 CA 与服务端证书，SAN 为 `DNS:mysql` / `IP:127.0.0.1`；本机 MySQL 8.0.46 加载该证书并以 TLSv1.3 监听。
- 用本地 JKS 信任库、`-Djdk.net.hosts.file` 把 `mysql` 指向 `127.0.0.1`，以 `MYSQL_HOST=mysql`、`MYSQL_SSL_MODE=VERIFY_IDENTITY`、`MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL=false` 启动后端 JAR。严格安全体检通过，Flyway 校验 41 条迁移，`performance_schema` 观察到 5 条应用连接均为 TLSv1.3。
- 去掉该信任库后同一启动失败：`CertPathValidatorException: Path does not chain with any of the trust anchors`，说明 JVM 确实使用该信任库而不是跳过校验。

证据在本机忽略目录 `.tools/p0-b/`（`app-tls.log`、`app-notrust.log`）。生产仍需在 Docker 主机上提供真实 `.env.production`、挂载服务端证书与证书信任配置，并按 Compose 全链路复验。

### P0-C 异机恢复演练：演练 PASS；定时 RPO 与业务签收待闭环

2026-12-19 使用真实阿里云 OSS（`travel-agent-photos`，`cn-beijing`）完成一次从异机取回到应用验证的演练，目标为业务给出的 RTO ≤30 分钟、RPO ≤1 小时。

| 阶段 | 实测读数 |
| --- | --- |
| 备份生成 | 本机 MySQL 8.0.46 `travel_agent`（42 表：5 行程、3 用户、96 足迹、3 条照片记录）与 6 个媒体文件打包，`database.sql` 2,806,399 B、`media.tar` 90,112 B；manifest 校验通过；采集 18:43:47.5–18:43:50.9（+08:00） |
| 真实异机存储 | 上传至 OSS 专有前缀 `backups/p0-c-travel-agent-20261219-104347-3c67f452`，3 个对象 HEAD 均 200，上传耗时 1.00 s |
| 取回 | 先删除本机 staging 与 offsite 副本，再从 OSS 下载到本机恢复目录，1.41 s；`scripts/backup-verify.ps1` 对照 manifest 校验大小与 SHA-256 通过 |
| 恢复 | 导入隔离库 `travel_agent_drill_20261219_1848` 3.04 s，解包媒体 0.04 s；表数 42、Flyway 成功记录 41、四张业务表计数与源库一致（行程 5 / 用户 3 / 足迹 96 / 照片记录 3），媒体文件 6 个 |
| 应用验证 | 恢复库 + 解包媒体上冷启动后端 JAR 14.69 s；`/actuator/health` 返回 UP；`demo` 登录 HTTP 200；行程列表 5 条与恢复前一致；新建并删除一条验证行程均 HTTP 200；`/api/system/status` HTTP 200 |
| RTO | 从首次向 OSS 发起取回到应用验证完成 **71.19 s（1.19 分钟）**，满足 ≤30 分钟目标（本次规模，不含发现与决策时间） |
| RPO | 取回开始时备份采集完成仅过去 **21 s**，满足 ≤1 小时目标；但这是一次手工演练，尚未部署每小时自动备份与“最近成功时间”监控，不能据此宣称持续 RPO 已达标 |

证据目录（本机、gitignore）：`.worktrees/p0-web-readiness/.evidence/p0-c-20261219-184347/drill-summary.json` 及同目录时间线、校验清单、恢复与接口响应文件。演练后已停止恢复应用、DROP 临时库并删除 OSS 上的演练对象与探针对象；未触碰生产数据。业务签收与 RPO 调度仍是关闭该验收项的前置条件。

## 0. 当前状态（2026-12-03 快照）

| 验收项 | 状态 | 阻塞原因 | 缺口（需要你提供） |
| --- | --- | --- | --- |
| 真实 S3 兼容存储 | **PASS**（2026-11-30） | — | 已通过：阿里 OSS `cn-beijing` / bucket `travel-agent-photos` / virtual-hosted / checksum=true；行程照片原图 sha256 写读一致、删除 404；**足迹照片缩略图**写读（JPEG 7277B）与删除 404 同链路通过 |
| 真实 MySQL 导入导出 round-trip | **PASS**（2026-11-30） | — | 5000 行 dryrun → import → export → 再导入实跑，见 §4；已固化为 `MYSQL_IT` 测试（普通 `mvn test` 跳过），一条命令 `scripts/mysql-it.ps1` |
| 真实 MySQL 账号注销逐表残留 | **PASS**（2026-12-01） | — | 注销漏删 `agent_run_spend` / `trip_budget` 已修；schema 驱动的逐表回归在 H2 与 MySQL 实机修复前同红、修复后同绿，见 §5；已固化进 `scripts/mysql-it.ps1` 与 CI `mysql-migration` job |
| 告警真实渠道送达 | **BLOCKED** | 2026-12-03 本地 Sink 链路复跑 13/13 PASS；`ALERT_WEBHOOK_CRITICAL/WARNING/INFO` 全为空，真实渠道未验 | 三个真实 webhook URL + 值班人确认收到 |
| 真实 Embedding + RAG 质量 | **PASS**（2026-11-29） | — | 已通过：千问AI平台 `text-embedding-v4`；`EmbeddingLiveTest` 2/2，`RagEvaluationTest` Recall@5=1.000 / MRR=1.000，`external.degraded=0` |
| 真实航班动态（飞常准） | **PASS**（2026-12-03；余额差待控制台人工核对） | — | 真实查询返回可展示航班，401 / 无结果 / 参数错误形态已核对；按次计费 50 credits/次，本机探针 5 次付费调用估算 ¥2.5；平台账单接口用 API Key 访问返回 401，余额差需登录控制台核对，见 §7 |
| 真实通用搜索（Tavily） | **PASS**（2026-12-03） | — | 真实调用可用，结果经 http(s) / 标题 / 摘要过滤后可展示；按 Tavily 条款不公开性能与评测读数，详细读数只留本机 `.evidence/`，见 §8 |

非阻塞项（2026-11-29 复验）：高德真实链路 PASS —— POI/地理编码质量 8/8，真实规划路线段 6/7 为 `amap`（1 段瞬时 QPS 降级），状态页 `amapVerified` 随真实调用翻转为 true；详见 [`capability-boundaries.md`](guide/capability-boundaries.md) 与 `.e2e/amap-key-*`、`.e2e/poi-quality-*` 证据。

## 1. 真实 S3 兼容存储

前置：在 `travel-agent-server/.env.local` 填入 `S3_ENDPOINT` / `S3_BUCKET` / `S3_ACCESS_KEY` / `S3_SECRET_KEY`。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\s3-real-e2e.ps1 -Endpoint $env:S3_ENDPOINT -Bucket $env:S3_BUCKET
```

通过标准：退出码 0，完成签名上传 → HTTPS 读回 → 删除，产出 `.evidence/s3-real-*`。
备注：`S3_ENDPOINT` 为 localhost 时脚本视为本机桩，须显式 `-AllowLocalStub` 且结论只能标 `STUB-ONLY`。

**2026-11-30 结果：PASS**。阿里 OSS（`https://s3.oss-cn-beijing.aliyuncs.com`，bucket `travel-agent-photos`，`pathStyle=false`，`checksum=true`），
原图（sha256 写读一致、删除后 404）与足迹照片缩略图（JPEG 7277B、读回成功、删除后 404）均通过，证据 `.evidence/s3-real-20261130-172541`；AK/SK 只存 `.env.local`，不写证据。
注意：OSS 必须 virtual-hosted（`pathStyle=false`）；若本机 `.env.local` 的脚本变量 `S3_PATH_STYLE=true`（MinIO 口径），不要给脚本加 `-PathStyle`。
脚本已加防呆：Endpoint 命中 `aliyuncs.com` / `.oss-` 且同时传了 `-PathStyle` 时直接 exit 2，不启动实例。

## 2. 告警真实渠道送达

前置：在环境中设置三个 `ALERT_WEBHOOK_*` 真实 URL（不要写入仓库或持久证据文件；脚本只把它们渲染到自己的临时文件，并在结束时删除）。

```powershell
$env:ALERT_WEBHOOK_CRITICAL = '<值班 IM critical 机器人 webhook>'
$env:ALERT_WEBHOOK_WARNING  = '<值班群机器人 webhook>'
$env:ALERT_WEBHOOK_INFO     = '<日报/工单 webhook>'
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1 -Mode synthetic
```

通过标准：真实端点返回 2xx，且值班人在真实渠道**亲眼确认**收到 firing 与 resolved 后回填。
注意：`-Mode synthetic` 逐路核对 critical / warning / info 的 firing 与 resolved；info 的 `group_interval` 为 30 分钟，最慢需等约 30 分钟。脚本必须以 UTF-8 with BOM 保存（PS 5.1 无 BOM 会解析失败）。

**2026-12-03 复跑（本地 Sink，不触真实渠道；历史快照）**：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1 -OutDir .evidence\alert-routing-20261203` 退出码 0，13 项全 PASS：critical 9.4s 送达、抑制生效、warning / info / 兜底路由正确、critical 与 warning 的 resolved 在 249.6s 送达（受 `group_interval` 5m 约束，不是丢消息）；当时 `daily-digest` 为 `send_resolved: false`，所以 info 不发送 resolved，该结论已被当前路由取代（现为 `send_resolved: true`，info 的 resolved 按 30 分钟分组间隔送达）。证据 `.evidence/alert-routing-20261203/summary.md`（本机、gitignore）。
**结论仍是 BLOCKED**：本地 Sink 证明「配置与链路正确」，不证明「真渠道到人」；缺三个真实 webhook 与主 / 备值班人确认。

## 3. 真实 Embedding + RAG 质量

前置：在 `.env.local` 填入有效且有余额的 `EMBEDDING_API_KEY`，并配置对应 `EMBEDDING_BASE_URL` / `EMBEDDING_MODEL`（2026-11-29 使用千问AI平台：`https://maas.qianwenaiapi.com/compatible-mode/v1` + `text-embedding-v4`）。

```powershell
# mvn 不会自动读 .env.local：先把 EMBEDDING_* 注入当前进程
Get-Content travel-agent-server\.env.local | Where-Object { $_ -match '^EMBEDDING_' } | ForEach-Object {
  $k, $v = $_ -split '=', 2
  Set-Item "Env:$k" $v.Trim()
}
$env:EMBEDDING_LIVE='true'; $env:EMBEDDING_ENABLED='true'
cd travel-agent-server
mvn -B -Dtest=EmbeddingLiveTest -DfailIfNoTests=false test
mvn -B -Dtest=RagEvaluationTest -DfailIfNoTests=false test
```

通过标准：`EmbeddingLiveTest` 全程未发生降级（测试已断言，降级即失败）；`RagEvaluationTest` 在真实向量上重跑 Recall@5 / MRR，**不得**与哈希基线（0.857 / 0.714）雷同——雷同即说明仍在降级。
通过后动作：重建知识库（真实向量），再评估是否上调检索阈值。

**2026-11-29 结果：PASS**。千问AI平台 `text-embedding-v4`，`EmbeddingLiveTest` 2/2、`RagEvaluationTest` 1/1，`external.degraded{provider=embedding}=0`；`Recall@5=1.000`、`MRR=1.000`，与哈希基线（0.857 / 0.714）不同，确认真实向量生效。知识库重建需清空 `rag_document` / `rag_chunk` / `rag_document_version`（数据删除操作，本次未执行，需单独授权）。

## 4. 真实 MySQL 导入导出 round-trip（M5）

为什么单列：`FootprintTransferApiTest` 跑在 H2 内存库上，语义覆盖不等于真实 MySQL 上的链路已验。本节记录一次
真实 MySQL 8.0.46 的 5000 行实跑（R9：只建 `travel_agent_*` 临时库，用后已 DROP）。

做法：用已构建 jar 起隔离实例（`--spring.profiles.active=mysql`，端口 18083），探针账号注册/登录后：
生成 JSON v1 5000 行 → `mode=dryrun` → `mode=skip` 导入 → `GET /api/footprints/export?format=json|xlsx` →
同一文件再导入 `skip`。完整读数见 `.evidence/footprint-mysql-20261130/summary.md`。

**2026-11-30 结果：PASS**。
- 导入文件 1,130,107 B / 5000 行；`dryrun` 0.49s 返回 created=5000，库内仍 0 行（预览不落库）。
- `skip` 首次导入 57.1s：created=5000、`errors=[]`；MySQL 直查 `footprint`=5000、`footprint_tag`=5000。
- JSON 导出 2,200,148 B、count=5000，首行 V38 字段与标签逐项回读一致（末行地点/时间一致）；`Content-Disposition` 带 UTF-8 文件名。
- 同一导出文件再导入 `skip`：skipped=5000（匹配键成立）；xlsx 导出 285,959 B（PK 头），xlsx 再导入 `skip`：skipped=5000。

**已固化（2026-11-30）**：同一往返现在是 `migration.MySqlFootprintTransferRoundTripTest`（`MYSQL_IT=true` 才执行，
普通 `mvn test` 跳过），覆盖 `overwrite` 整体导入 / dryrun / 导出照片元数据 / 导出字节再覆盖（`updated=5000` 幂等），
并用后 DROP 自己的一次性库。一次跑双测试：`.\scripts\mysql-it.ps1`（默认 `127.0.0.1:3306`；便携实例用 `-DbPort 3307`）。
本机 2026-11-30 复跑读数：seed JSON 3.54MB / 5000 行；import#1 232.4s → created=5000；dryrun 0.9s → skipped=5000；
export 4.3s → 2.55MB、count=5000、首行 photos=1；import#2 166.1s → updated=5000；终态 footprint=5000、
footprint_photo=1、tag=12、footprint_tag=5000。CI 仍由 `mysql-migration` job 按 `MYSQL_IT` 环境变量编排。

## 5. 账号注销逐表残留（真实 MySQL 复核）

为什么单列：账号注销是 P0-D「不残留可访问对象」的唯一入口，而此前的 `AccountDeletionServiceTest` 以手工维护的
行清单做 seed——注销没删的表只要不在清单里就测不出来。2026-12-01 改成以 schema 为准写回归时，H2 与 MySQL
同时复现同一缺陷：`AccountDeletionService` 漏删 **`agent_run_spend`**（V29 每轮花费快照，带 `user_id`）与
**`trip_budget`**（V34 分类预算，带 `trip_id`），注销后各残留 1 行。

做法：`service.AbstractAccountDeletionResidueTest` 是 H2 / MySQL 共用的基类——给用户 A 与 B 各 seed 一份覆盖
35 张实体表的数据（含 `user_id` 为空的 rag 版本、没有主键的 `footprint_tag`），注销 A 后做四道断言：
① 覆盖守卫（schema 里每张表要么进了 seed、要么被显式豁免，两个集合必须相等）；② 逐表残留（按注销前记下的
行键逐表计数，A 必须为 0）；③ 删除报告（`DeletionResult.deletedRows` 覆盖每张 seed 表）；④ 隔离（B 逐行保留、
照片文件不动）。H2 版 `AccountDeletionResidueTest` 进普通 `mvn test`；MySQL 孪生 `migration.MySqlAccountDeletionResidueTest`
按 `MYSQL_IT=true` 开关，一次性库用后 DROP，并随 `scripts/mysql-it.ps1` 与 CI `mysql-migration` job 一起跑。

**2026-12-01 结果：PASS**（本机 MySQL 服务 `127.0.0.1:3306`，一次性库 `travel_agent_it_20261201174319` /
`travel_agent_it_20261201174440`，用后均已 DROP）：
- 修复前（服务未改，只跑新回归）：H2 `schema=35 seeded=35 residue={agent_run_spend=1, trip_budget=1}`；
  MySQL 实机 `schema=42 seeded=35 residue={agent_run_spend=1, trip_budget=1}`——两边同一缺陷、同一行数。
  「`user_id` 为空的花费快照随本人的 run 删除」断言同样红。
- 修复后（补删两张表；`agent_run_spend` 同时按 `user_id` 与 `run_id` 两条归属口径删）：H2 `residue={}`；
  MySQL 实机 `schema=42 seeded=35 residue={}`，豁免集合恰好是 6 张退役表 + `flyway_schema_history`。
- 同批验证（Windows / JDK 17 / Maven 3.9.16 离线）：`AccountDeletion*Test`（H2，含新回归）12 用例、
  `ReleaseAcceptanceTest` 5/5、`mvn -B verify` 924 run / 0 fail / 11 skip（skip 均为真实外部依赖用例），BUILD SUCCESS。
- 仍不在注销范围：6 张退役表（`daily_report` / `mail_item` / `meeting_minutes` / `invoice` / `learning_artifact` /
  `health_record`）没有实体与接口，注销 API 不覆盖；历史库若仍有数据按 `scripts/cleanup-legacy-tables.sql`
  在备份后手工清理（处置见 [capability-boundaries](guide/capability-boundaries.md) §5.1）。

## 6. 已知测试缺陷修复记录

- 2026-11-28 快照发现 `EmbeddingLiveTest.realProviderIsActive` 在 401 降级后仍假绿、`RagEvaluationTest` 不区分哈希/真实向量；本轮已在测试中把「降级锁存」显式判失败（见对应测试源码）。
- 2026-12-01 发现 `AccountDeletionServiceTest` 的手工 seed 清单掩盖了注销漏删两张表（§5）；已补 schema 驱动的逐表回归，新增实体表不再依赖人工维护清单。
- 2026-12-03 发现 `McpConfigBindingTest` 的嵌套 `@SpringBootConfiguration` 会被同包 `@SpringBootTest` 的上下文扫描误认成主配置，导致 `McpAmapLiveTest` 与新增的航班 / 搜索 LiveTest 拿不到 `ToolRegistry`（报 `No qualifying bean of type ToolRegistry`）；改为 `@Configuration` 后恢复。该缺陷此前被「LiveTest 默认 skip」掩盖。

## 7. 真实航班动态（飞常准）

为什么单列：PR #68 把航班动态接进交通对比，但默认关闭；`FlightQueryServiceTest` 只能证明解析与降级，真实验收必须证明 Key、协议、计费与错误语义。

前置：`travel-agent-server/.env.local` 填 `VARIFLIGHT_API_KEY`。Maven 不会自动读 `.env.local`，先把变量注入当前进程（PowerShell）：

```powershell
$env:MCP_IT='true'; $env:MCP_ENABLED='true'; $env:MCP_VARIFLIGHT_ENABLED='true'
Get-Content travel-agent-server\.env.local | Where-Object { $_ -match '^VARIFLIGHT_API_KEY=' } | ForEach-Object {
  $k, $v = $_ -split '=', 2; Set-Item "Env:$($k.Trim())" ($v.Trim())
}
cd travel-agent-server
mvn -B -Dtest=McpVariflightLiveTest -DfailIfNoTests=false test
```

通过标准：工具 `mcp_variflight_searchflightsbydeparr` 已注册且只读；上海 → 北京次日航班为 `AVAILABLE`，航班号 / 机场 / 计划时刻 / 状态字段齐全，时刻可解析；退出码 0。真实响应只打印到本机控制台，不写入仓库。

**2026-12-03 结果：PASS（调用与错误语义）**。

- 协议：`initialize` 接受客户端声明 `2024-11-05`，返回 `aviation-server 1.1.0`；`tools/list` 返回 9 个工具；不重新 `initialize` 直接调免费 `getTodayDate` 成功（无状态）。
- 正常查询：返回 `Flight search results: {'code': 200, ...}`（Python dict repr，单引号），`FlightQueryService` 解析出 5 条直飞航班；`limit=5` 生效。
- 无结果：HTTP 200、`isError=false`、`data.error_code=10`，映射为 `NO_RESULTS` 而不是故障（避免误触发熔断）。
- 参数错误：`isError=true` 的 `validation error ... Field required` 文本，映射为 `INVALID_REQUEST`。
- 无效 Key：HTTP 200，`isError=true`，文本含 `[HTTP 401] Invalid API key`；映射为「Key 无效或缺失」并指向 `VARIFLIGHT_API_KEY`。
- 403 语义：`[HTTP 403] insufficient balance` 的文本映射由 `FlightQueryServiceTest` 固化；未用真实空余额账户触发（需要另一个 0 余额 Key，避免为验收额外充值）。
- 时延：探针 3 次付费调用 678 / 62 / 71ms，均远低于 15s 超时与 6s 观察阈值。
- 证据：本机 `.evidence/variflight-20261203/`（`summary.json`、逐次调用样本与探针日志，已 gitignore）；`McpVariflightLiveTest` 的 surefire 报告在 `travel-agent-server/target/surefire-reports/`。

**计费核对**：官方文档 50 credits/次（1 credit = ¥0.01，即 ¥0.5/次）；本次探针 5 次付费调用估算 ¥2.5。探针里「无结果 / 参数错误」是否计费以控制台公示为准。平台账单接口（`/api/v1/platform/usage/monthly-consumption`、`/api/v1/platform/auth/me` 等）只认控制台登录态，带 `X-API-Key` 访问返回 401，**调用前后余额差无法由本机自动读取**；需运营方登录控制台核对一次，这是本项唯一未闭环的读数。

## 8. 真实通用搜索（Tavily）

为什么单列：`SearchServiceTest` 只证明响应解析与注入防护；真实验收要证明 Bearer 鉴权、真实结果可展示，并确认条款允许这样的展示方式。

前置：`.env.local` 填 `TAVILY_API_KEY`，同上注入后运行：

```powershell
$env:MCP_IT='true'; $env:MCP_ENABLED='true'; $env:MCP_TAVILY_ENABLED='true'
Get-Content travel-agent-server\.env.local | Where-Object { $_ -match '^TAVILY_API_KEY=' } | ForEach-Object {
  $k, $v = $_ -split '=', 2; Set-Item "Env:$($k.Trim())" ($v.Trim())
}
cd travel-agent-server
mvn -B -Dtest=McpTavilyLiveTest -DfailIfNoTests=false test
```

通过标准：工具 `mcp_tavily_tavily_search` 已注册且只读；一次真实搜索为 `AVAILABLE`，结果条数 ≤ 5，每条 URL 为 http(s)、标题与摘要非空；退出码 0。

**2026-12-03 结果：PASS**。真实调用返回 5 条可展示网页结果；`SearchService` 的 http(s) 过滤、控制字符清理与标题 / 摘要截断在真实返回上生效。

10 个旅行问题（天气 / 交通 / 政策 / 营业时间 / 季节性 / 价格 / 日历 / 签证 / 本地信息）的真实调用由本机探针（`.tools/search-probe/`，不入库）完成，原始候选只留在 `.evidence/search-20261203/`。**按 Tavily 条款，性能与评测读数不写入公开仓库**（见 §9.2），所以本文不列时延、可答率或相关性评分；只保留「真实调用可用、结果只能作参考证据」的结论。样本中确实出现过时信息与营销 / 电商来源，这也是它不能当事实的原因。

## 9. 上游条款与合规记录（2026-12-03 核对）

本节把 PR #68 的两条数据通道的条款依据、仓库合规动作和界面免责声明固定下来。条款会更新，发布前按链接复核生效日期。

### 9.1 飞常准（VariFlight / 飞友 AI 开放平台）

条款：[服务条款](https://ai.variflight.com/zh/terms)，生效日期 2026-09-26；开发者文档：[Aviation MCP](https://ai.variflight.com/zh/docs/aviation)。

- **§03 积分与计费**：预付积分，每次调用按控制台公示价格扣减；查询无结果时的计费规则以公示为准。
- **§04 使用规范（2）**：不得转售、再分发或**公开发布**通过平台获取的数据，不得用于构建竞争性数据产品，除非事先取得书面许可。→ 仓库内不提交真实航班响应；测试 fixture 全部合成（`src/test/resources/mcp/variflight/` 使用 `EX1001` / 示例机场）；真实样本只在本机 `.tools/`（探针）与 `.evidence/`（验收证据），均已 gitignore。
- **§05 数据准确性**：航班动态可能延迟 / 变动 / 误差，**仅供参考**；涉及出行安排以航司、机场或售票渠道官方信息为准；不得作为飞行运行、空管、航空安全的唯一依据。→ 界面固定显示「实时动态查询，不含票价，不可预订，仅供参考」；不接票价 / 预订 / 中转工具。
- **§06 知识产权**：在遵守条款前提下，授予在自身产品或业务中调用服务并**展示查询结果**的非独占、不可转让许可。→ 产品内展示航班卡片属于该许可范围；不转授 API 访问。

执行清单：

- 白名单只放 `searchFlightsByDepArr`；票价、中转、舒适度、实时位置工具不开放。
- 真实响应不入库：`FlightQueryService` 只解析并返回，不写数据库；错误日志截断到 200 字符；原始样本仅本机。
- Key 只从 `VARIFLIGHT_API_KEY` 环境变量 / `.env.local` 读取，不入库、不进日志、不进回报。
- 计费闸门：6 次/分钟、40 次/日（40 次 = ¥20/天上限）；短途（<800 km 且火车有结果）不调用。

### 9.2 Tavily

条款：[Platform Terms of Service](https://www.tavily.com/terms)（最后更新 2026-05-04）；帮助中心：
[Displaying & Publishing Output](https://help.tavily.com/articles/4025347510-displaying-publishing-output)、
[Storing, Caching & Retaining Output](https://help.tavily.com/articles/1612400809-storing-caching-retaining-output)、
[Benchmarking & Performance Disclosure](https://help.tavily.com/articles/4937829276-benchmarking-performance-disclosure)。

- **展示 / 发布**：允许在自有产品（私有门户或公开站点）向终端用户展示标题、URL、摘要；允许发布由结果衍生的内容并引用来源；**不得转授 Tavily API 本身的访问**。
- **存储 / 缓存**：允许长期存储结果元数据、摘要、整页内容与完整响应，无强制删除期限；底层网页版权仍归发布者，需自行尊重。
- **性能与评测披露**：未经 Tavily 书面同意，**不得向第三方分享其性能信息或分析**（latency / errors / evaluation）；内部私下基准测试允许。→ 公开仓库不写时延、可答率、相关性评分或评测结论；相关读数只留本机 `.evidence/`，不进入 docs / 注释 / PR 描述。
- **AI 生成内容**：发布前复核准确性，不得冒充人工撰写，不得用于构建与 Tavily 竞争的 AI 模型。

执行清单：

- 搜索结果只作问答的参考证据：知识库有可靠命中时不搜索；命中后标注来源 URL 与「可能过时，以官方渠道为准」；不写入知识库、不参与实体 / 价格校验。
- 原始响应不入库：`SearchService` 只返回内存结果，日志截断；真实样本只在本机 `.evidence/`。
- Key 只走 `Authorization: Bearer` 头（不放 URL query），不落仓库、不落日志。
- 已从公开文档与 `application.yml` 注释移除 Tavily 的性能 / 评测数字；后续新增披露必须先取得书面同意。

### 9.3 界面来源与免责声明（法务清单）

- `TransportCompareCard`：火车 / 航班 / 自驾各自显示「来源：…」；底部固定「航班为实时动态查询，不含票价、不可预订，仅供参考；两城直线距离不足 800 km 且火车有结果时不查航班；对比只作决策参考，确认方案不会购票、锁定席位或预订航班」。
- `RagService`：联网兜底回答开头写「根据公开网页资料（可能过时或不准，请以官方渠道为准）」，并附来源列表；LLM 路径的 system prompt 要求把网页标为不可信、可能过时。
- `ProfilePage`：按次计费 server 显示「MCP 今日配额：今日 x / y」，用完提示「今日额度已用完，次日恢复」。

### 9.4 PUBLIC 仓库合规结论

- 仓库内**没有**真实航班 / 搜索响应、原始上游样本或 API Key；航班 fixture 为合成数据，真实样本只在本机 gitignored 目录。
- 仓库内**没有** Tavily 的性能 / 评测读数（已从 `docs/DEVELOPMENT.md` 与 `application.yml` 注释删除）；Variflight 只保留协议形态与字段说明，不含具体航班数据。
- 航班与搜索能力**默认关闭**；仓库公开不构成对外提供数据服务，开启由部署方配置自己的 Key 并承担对应条款义务。
- 复核触发条件：新增 provider 数据入库、对外展示、基准测试或性能披露时，必须重跑本节清单并更新 §9.1 / §9.2。
