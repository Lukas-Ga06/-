# 真实外部验收（ACCEPTANCE）

> 状态：当前事实 | 最后验证：2026-11-30 | 事实来源：本机 `.evidence/`、`.e2e/`（已 gitignore）与 `scripts/` 实跑读数

本文是「真实外部服务验收」的唯一入口。历史快照见 git 历史（`docs/review/2026-11-28-real-provider-acceptance.md` 等，已随文档精简删除）。
**口径铁律**：降级路径跑出的绿色不算真实通过；未拿到真实读数就写 BLOCKED，不许写「看起来可用」。

## 0. 当前状态（2026-11-30 快照）

| 验收项 | 状态 | 阻塞原因 | 缺口（需要你提供） |
| --- | --- | --- | --- |
| 真实 S3 兼容存储 | **PASS**（2026-11-30） | — | 已通过：阿里 OSS `cn-beijing` / bucket `travel-agent-photos` / virtual-hosted / checksum=true；行程照片原图 sha256 写读一致、删除 404；**足迹照片缩略图**写读（JPEG 7277B）与删除 404 同链路通过 |
| 真实 MySQL 导入导出 round-trip | **PASS**（2026-11-30） | — | 5000 行 dryrun → import → export → 再导入实跑，见 §4；已固化为 `MYSQL_IT` 测试（普通 `mvn test` 跳过），一条命令 `scripts/mysql-it.ps1` |
| 告警真实渠道送达 | **BLOCKED** | `ALERT_WEBHOOK_CRITICAL/WARNING/INFO` 全为空（本地 Sink 链路 13/13 PASS 已验） | 三个真实 webhook URL + 值班人确认收到 |
| 真实 Embedding + RAG 质量 | **PASS**（2026-11-29） | — | 已通过：千问AI平台 `text-embedding-v4`；`EmbeddingLiveTest` 2/2，`RagEvaluationTest` Recall@5=1.000 / MRR=1.000，`external.degraded=0` |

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

前置：在 `.env.local` 填入三个 `ALERT_WEBHOOK_*` 真实 URL。

```powershell
node scripts/render-alertmanager-config.mjs -Out .evidence\_tmp-alertmanager-rendered.yml --check   # 须无未渲染占位符
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\alert-routing-drill.ps1 -Mode synthetic
```

通过标准：真实端点返回 2xx，且值班人在真实渠道**亲眼确认**收到 firing 与 resolved 后回填。
注意：`-Mode synthetic` 含 resolved 等待，约 5–6 分钟；脚本必须以 UTF-8 with BOM 保存（PS 5.1 无 BOM 会解析失败）。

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

## 5. 已知测试缺陷修复记录

- 2026-11-28 快照发现 `EmbeddingLiveTest.realProviderIsActive` 在 401 降级后仍假绿、`RagEvaluationTest` 不区分哈希/真实向量；本轮已在测试中把「降级锁存」显式判失败（见对应测试源码）。
