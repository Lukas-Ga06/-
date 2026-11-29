-- ============================================================================
-- V34：行程分类预算（trip_budget）
--
-- 为什么新增表：trip.budget 只有总额，分类预算此前只能按计划/实际反推，
-- 无法表达「住宿 1200、餐饮 600」这类用户设定。分类口径与 expense.category
-- 完全一致（餐饮/交通/住宿/门票/购物/其他），一个行程每个分类最多一行。
--
-- 回滚方式：加法 DDL，优先回退应用版本；确需回退 schema 时：
--   DROP TABLE trip_budget;
-- 本表不承载存量数据，无回填、无补偿 SQL。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用；不建外键（全仓约定）。
-- ============================================================================

CREATE TABLE IF NOT EXISTS trip_budget (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  trip_id BIGINT NOT NULL,
  category VARCHAR(30) NOT NULL,
  amount DECIMAL(10, 2) NOT NULL,
  created_at DATETIME,
  updated_at DATETIME
);
CREATE UNIQUE INDEX uk_trip_budget_category ON trip_budget (trip_id, category);
CREATE INDEX idx_trip_budget_trip ON trip_budget (trip_id);
