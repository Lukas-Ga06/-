-- ============================================================================
-- V37：收敛极端旧库的 operation_history 快照列类型（forward-only）
--
-- 背景：历史 init.sql 用 JSON 建过 before_state / after_state；当前实体契约是
-- TEXT（columnDefinition = "TEXT"）。V1 等价基线已改为 TEXT，但存量旧库只被
-- Flyway baseline 跳过，这两列不会被后续迁移改写，ddl-auto=validate 会在启动时
-- 报 wrong column type。
--
-- 为什么现在收敛：V31 已证明该表可迁移；JSON 原文与 TEXT 均为字符串存储，MODIFY
-- 不改业务数据。列可空与实体一致，不加默认值；JSON 列在 MySQL 上不能有默认值。
--
-- 边界：health_record.weight 的 DECIMAL(5,1) 只存在于已退役、无实体映射的历史表；
-- Hibernate validate 不校验，不能为它制造无消费者迁移。旧文档已同步更正。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 共用；与 V31 相同的 MODIFY 写法。
-- ============================================================================

ALTER TABLE operation_history MODIFY COLUMN before_state TEXT NULL;

ALTER TABLE operation_history MODIFY COLUMN after_state TEXT NULL;
