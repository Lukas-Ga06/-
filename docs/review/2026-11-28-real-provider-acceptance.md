# 真实外部服务验收：Embedding 401、S3 与告警真实渠道未验（2026-11-28）

> 快照日期：2026-11-28 18:26–18:40 ｜ 分支 `feat/p0-reliability` @ `20ec697`
> ｜ 范围：真实 S3 兼容存储、告警真实送达、真实 Embedding + RAG 质量
> ｜ 结论：**三类都没有拿到「真实外部服务通过」的读数**。Embedding 端点返回 `401 Token is invalid`（服务按设计锁定降级）；
> S3 的端点/桶/AK/SK 在 `.env.local` 中均为空（脚本以退出码 2 拦在凭证校验，未发起上传）；
> 告警的本地 Sink 全链路复跑 13/13 PASS，但三个真实 webhook 仍为空，**不能**写成「值班人已收到」。

## 0. 结论速览

| 项 | 结论 | 关键读数 |
| --- | --- | --- |
| 真实 S3 兼容存储 | **未验证（阻塞）**：`.env.local` 的 `S3_ENDPOINT` / `S3_BUCKET` / `S3_ACCESS_KEY` / `S3_SECRET_KEY` 全为空；`S3_REGION=us-east-1`、`S3_PATH_STYLE=true` 有值 | `scripts/s3-real-e2e.ps1` 退出码 **2**，0.1 s，未启动服务、未发起网络请求，无 `.evidence/s3-real-*` 目录 |
| 告警本地链路 | **PASS（LOCAL-SINK）**：13/13 检查通过，7 条 delivery（4 firing + 3 resolved） | 退出码 0，约 6 分 21 秒；critical firing 延迟 9.9 s；reload → 首条 resolved 236.9 s（受 `group_interval 5m` 约束） |
| 告警真实渠道 | **未验证（阻塞）**：`ALERT_WEBHOOK_CRITICAL/WARNING/INFO` 全为空；渲染生产配置时退出码 3（3 处占位符未渲染） | 无真实 URL 可 POST，因此没有 `REAL-WEBHOOK` 读数，也没有连通性状态码/耗时 |
| 真实 Embedding | **失败（真实调用已发生）**：SiliconFlow `/embeddings` 返回 **HTTP 401，code=30014，「Token is invalid.」**；服务锁存降级到本地哈希 | `EmbeddingLiveTest` 退出码 1（2 用例 1 失败）；直接探针 401 / 461 ms / 56 B；没有成功调用与 usage |
| RAG 评估集 | **通过，但不是真实质量读数**：同一 401 导致降级后，7 条集在哈希向量上跑出 Recall@5=0.857、MRR=0.714（与既有基线相同） | `RagEvaluationTest` 退出码 0，用例 15.79 s，构建 37.17 s |

## 1. 真实 S3 兼容对象存储

命令（凭证只经进程环境变量注入，未打印；`.env.local` 中为空）：

```powershell
# 环境变量来自 travel-agent-server/.env.local 的 S3_*（本次全为空）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\s3-real-e2e.ps1 `
  -Endpoint $env:S3_ENDPOINT -Bucket $env:S3_BUCKET
```

读数：

| 项 | 值 |
| --- | --- |
| 凭证存在性 | `S3_ENDPOINT`=EMPTY ｜ `S3_BUCKET`=EMPTY ｜ `S3_ACCESS_KEY`=EMPTY ｜ `S3_SECRET_KEY`=EMPTY ｜ `S3_REGION`=us-east-1 ｜ `S3_PATH_STYLE`=true |
| 脚本退出码 | **2**（脚本自身的凭证守卫：`缺少凭证：用 -AccessKey/-SecretKey 或环境变量 S3_ACCESS_KEY/S3_SECRET_KEY。`） |
| 耗时 | 0.1 s |
| 是否启动隔离实例 | 否（守卫早于 jar 启动） |
| 是否发起上传/网络请求 | 否 |
| 端点 host / bucket / 区域 | 无端点、无桶；区域 `us-east-1`（仅配置值，未使用） |
| 结论标记 | **未验证**；不是 `STUB-ONLY`，也没有真实端点 PASS |

补充说明：`powershell -File` 无法把空字符串作为 `-Endpoint` 传入，因此命令在参数绑定阶段就会报 `MissingArgument`（退出码 1）；为触达脚本自身的守卫，本次用「仅传占位 bucket、省略空 endpoint」的方式复跑，仍退出码 2，**没有产生任何外部调用**。两种读数都不构成真实端点验收。

## 2. 告警真实送达

### 2.1 先发现脚本缺陷：`alert-routing-drill.ps1` 缺 UTF-8 BOM

- 文件头注释本身就要求「本文件必须以 UTF-8 with BOM 保存」，但 `HEAD` 与工作树文件的前 3 字节都是 `35,114,101`（`#re`），**没有 BOM**；`scripts/s3-real-e2e.ps1` 则有 BOM（`239,187,191`）。
- Windows PowerShell 5.1 按系统 ANSI（本机 GBK）解码无 BOM 的 UTF-8，导致第 93/94 行附近 `ParseError: UnexpectedToken`；直接执行 `-DryRun` **退出码 1**，整条告警验收被阻断。
- 本次**未修改仓库脚本**（不在允许改动范围）。为取得链路读数，使用「字节内容相同、仅补 BOM」的临时副本 `.evidence/_tmp_alert_routing_drill_bom.ps1` 执行，原文件的解析失败证据保留在 `.evidence/real-provider-20261128/alert-ps51-parse.log`。**该缺陷必须由维护者用 BOM 重新保存后再跑正式演练。**

### 2.2 本地 Sink 全链路（LOCAL-SINK）

```powershell
# 临时副本内容与 scripts/alert-routing-drill.ps1 相同，仅补 UTF-8 BOM
powershell -NoProfile -ExecutionPolicy Bypass -File .evidence\_tmp_alert_routing_drill_bom.ps1
```

| 检查 | 结果 | 读数 |
| --- | --- | --- |
| C0a 规则可被 Prometheus 解析 | PASS | 10 组 / 25 条规则，`promtool` SUCCESS |
| C0b 渲染后的 Alertmanager 配置 | PASS | `amtool check-config` SUCCESS：3 receivers / 1 inhibit rule |
| C0c 演练 Prometheus 配置 | PASS | `promtool check config` SUCCESS |
| C0d 三进程就绪 / C0e firing | PASS | sink / alertmanager / prometheus 均就绪；state=firing |
| C0f 四路 firing 送达 | PASS | 240 s 内收到 4 条 |
| C1 critical 路由与延迟 | PASS | `oncall-critical`，延迟 **9.9 s**，summary/severity/runbook_url 齐全 |
| C2 抑制 | PASS | 同实例 `TravelPlanOutcomeFailed` 未单独通知 |
| C3 warning / C4 info / C7 兜底 | PASS | 各命中 1 条 |
| C5 resolved | PASS | critical、warning 各 1 条；实测 236.9 s |
| C6 info 不发送 resolved | PASS | daily-digest resolved=0 |
| **总判定** | **PASS / LOCAL-SINK** | 13/13；退出码 0；约 6 分 21 秒（18:29:37→18:35:58） |

证据目录（本机、已 gitignore）：`.evidence/alert-routing-20261128-182937/`（`summary.md`、`checks.json`、7 条 `deliveries/`、三份进程日志）。

### 2.3 真实 webhook 连通性：无 URL，未验

```powershell
node scripts/render-alertmanager-config.mjs -Out .evidence\_tmp-alertmanager-rendered.yml --check
# 退出码 3：[FAIL] 仍有 3 处占位符未渲染：${ALERT_WEBHOOK_CRITICAL}, ${ALERT_WEBHOOK_WARNING}, ${ALERT_WEBHOOK_INFO}
```

- `.env.local` 中三个 `ALERT_WEBHOOK_*` 均为空；没有真实接收端 URL，**无法**按 Alertmanager 格式向真实渠道 POST 测试 payload，因此没有 HTTP 状态码/耗时，也没有 `REAL-WEBHOOK` 标记。
- 结论必须写成「**配置与本地链路已验 / 真实渠道送达未验**」；本地 Sink 的 13/13 **不能**读成「值班人已收到」。

## 3. 真实 Embedding 与 RAG 质量

### 3.1 配置与调用方式

- 来源：`travel-agent-server/.env.local`（`EMBEDDING_BASE_URL=https://api.siliconflow.cn/v1`、`EMBEDDING_MODEL=BAAI/bge-m3`、`EMBEDDING_API_KEY` 已设置）。
- 文件默认 `EMBEDDING_ENABLED=false`、`EMBEDDING_LIVE=false`；本次只在测试子进程里覆盖为 `true`，**未改 `.env.local`**。
- Key 形状：长度 116、以 `sk-` 开头、无引号/首尾空白/非 ASCII 字符；因此 401 **不是**加载或引号问题，而是凭证被上游拒绝（另用独立 HttpClient 探针复验，见 3.2）。

### 3.2 读数

```powershell
$env:EMBEDDING_LIVE = 'true'; $env:EMBEDDING_ENABLED = 'true'
cd travel-agent-server
mvn -B -Dtest=EmbeddingLiveTest -DfailIfNoTests=false test
```

| 项 | 读数 |
| --- | --- |
| `EmbeddingLiveTest` 退出码 | **1**（BUILD FAILURE） |
| 用例 | Tests run: 2, Failures: 1, Errors: 0, Skipped: 0；用例耗时 16.25 s；构建 36.14 s |
| 真实端点响应 | **HTTP 401**，body 56 B，`code=30014`，`message=Token is invalid.`；独立探针耗时 **461 ms** |
| 服务行为 | 首次调用失败后按设计**锁存降级**为本地字符哈希（日志：`真实 Embedding 调用失败…401 Unauthorized: [no body]`） |
| 失败断言 | 「故宫博物院 ↔ 紫禁城」余弦 **0.0000**，未高于「故宫 ↔ 手机屏幕维修」0.1555 + 0.05 |
| 真实外呼次数 | **1 次**（RagBootstrap 处理首个知识块时；此后 29 个知识块与全部测试向量都走本地哈希，未再外呼） |
| 费用 | 无成功调用、无 `usage` 字段，**不记费用**（不编造单价或金额） |

**测试设计缺陷（只报告，未改）**：`EmbeddingLiveTest.realProviderIsActive` 在 401 后仍通过——它只断言 `properties.usable()` 为真、Bean 类型是真实实现、返回向量非空且归一化；而 `embed()` 失败会返回本地哈希向量，三点仍成立。真正暴露问题的是第二个语义用例。建议后续让 live 测试能断言「未发生降级」（例如暴露 `degraded` 状态或校验维度来自真实模型），否则这个用例会在 Key 失效时给出假绿。

### 3.3 RAG 评估集（7 条）

```powershell
$env:EMBEDDING_LIVE = 'true'; $env:EMBEDDING_ENABLED = 'true'
cd travel-agent-server
mvn -B -Dtest=RagEvaluationTest -DfailIfNoTests=false test
```

| 指标 | 读数 |
| --- | --- |
| 退出码 | **0**（Tests run: 1, Failures: 0；用例 15.79 s；构建 37.17 s） |
| Recall@5 | **0.857**（6/7） |
| MRR | **0.714** |
| 拒答率 | **未测**：评估集只算 Recall/MRR；低相似度拒答由 `RagServiceThresholdTest` 用 mock 验证，本次未跑真实 provider 拒答 |
| 调用次数/耗时 | 真实外呼 **1 次**（401，约 0.6 s，与 3.2 同一锁存路径）；30 个知识块 + 7 次查询全部由本地哈希完成，未产生真实 embedding |
| 费用 | 无成功调用、无 usage，不记费用 |

**口径**：这次 0.857 / 0.714 与 2026-11-26 的哈希基线完全相同，原因就是 401 降级；**不能**当作真实 provider 的 RAG 质量，也不能据此上调阈值。真实质量仍为未验证。

## 4. 脚本 / 测试缺陷（按约定只报告，不改）

1. **`scripts/alert-routing-drill.ps1` 无 UTF-8 BOM**：PowerShell 5.1 直接执行解析失败（退出码 1），与文件头自己的要求冲突；影响告警演练的可执行性。修复：用 UTF-8 with BOM 重新保存（不改逻辑），并考虑加 `.gitattributes`/CI 检查。
2. **`EmbeddingLiveTest.realProviderIsActive` 会在真实端点鉴权失败时假绿**（见 3.2），live 测试应把「降级锁存」当作失败。
3. **`RagEvaluationTest` 没有区分哈希/真实向量**：阈值断言在降级路径同样通过，绿色输出不能证明真实 provider；如需可审计，应额外断言 `OpenAiCompatibleEmbeddingService` 未降级或记录 provider 状态。

以上均不在本次允许改动范围（`src/main/java/**`、`src/test/**`、`scripts/**` 未改）。

## 5. 未验证项与下一步

| 项 | 现状 | 下一步 |
| --- | --- | --- |
| 真实 S3 端点（签名/HTTPS/读回/删除） | 无端点、桶、AK/SK | 在 `.env.local` 或环境变量提供真实 MinIO/AWS/OSS 的端点、桶、AK/SK；`S3_ENDPOINT` 非 localhost 时直接跑；本机桩自测需显式 `-AllowLocalStub` 并标 `STUB-ONLY` |
| 告警真实渠道送达 | 三个 webhook 为空 | 提供三个真实 URL；先修 BOM，再跑 `-Mode synthetic`（约 5–6 分钟，含 resolved 等待），确认端点返回 2xx 并由值班人回填「已看到」 |
| 真实 Embedding 质量 | 401，Key 无效 | 换有效 Key 后重跑 `EmbeddingLiveTest` + `RagEvaluationTest`；重建知识库后再比较哈希基线 |
| 拒答率 | 评估集不测拒答 | 若要可审计的拒答率，应新增真实 provider 下的低相似度用例（属测试改动，需另开任务） |

## 6. 证据位置（本机 `.evidence/`，已 gitignore，不入库）

- `real-provider-20261128/embedding-live.log`、`embedding-key-probe.log`、`rag-evaluation.log`
- `real-provider-20261128/s3-guard.log`、`alert-ps51-parse.log`、`alert-render-missing-webhooks.log`
- `alert-routing-20261128-182937/summary.md`、`checks.json`、`deliveries/`（LOCAL-SINK）

> 本快照不含任何 Key/Secret/签名 URL；S3 与 webhook 在本次运行中本来就为空。