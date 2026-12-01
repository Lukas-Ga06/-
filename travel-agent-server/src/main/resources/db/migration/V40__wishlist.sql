-- ============================================================================
-- V40：心愿单（wishlist）
--
-- 为什么新增：足迹回顾的是「去过哪里」，行前还缺一个「想去哪里」的落点。心愿单是用户私有的
-- 轻量待办：先记下目的地与年份，等真的成行后一键转成一条手工足迹，状态从 pending 变 fulfilled。
--
-- 状态机：pending → fulfilled | archived，一步结束（外部方案的三态两步在这里没有收益：
-- 「生成足迹」本身就是完成，再拆 completed/generated 只会多一半边界）。生成足迹与状态回写
-- 在同一个事务里完成（WishlistService.fulfill 调 FootprintService.create），不经过
-- ExecutorAgent，也不改行程数据，因此不触发 R2 的唯一写入口约束。
--
-- 关联：footprint_id 可空逻辑外键——生成足迹后回写；删除该足迹时只把本列置空（心愿单保留，
-- 状态不回退，历史仍是「已实现」）。不建外键，与全仓约定一致，由 Service 层显式清理。
--
-- 索引：idx_wishlist_user_status 服务「按状态看自己的心愿」；idx_wishlist_footprint 服务
-- 「删足迹时按 footprint_id 反查置空」。目标年份不建索引：基数低，单用户数据量很小。
--
-- 回滚方式：加法 DDL（一张新表 + 两个索引），优先回退应用版本（旧代码不读这张表，
-- Hibernate validate 也不校验多余的表）。确需回退 schema 时：
--   DROP TABLE wishlist;
-- 注意会丢掉用户的心愿记录（已生成的足迹不受影响），回滚前先导出。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（建表 / 索引都是双方言中性 SQL）。
-- ============================================================================

CREATE TABLE IF NOT EXISTS wishlist (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  title VARCHAR(200) NOT NULL,
  destination VARCHAR(100),
  note VARCHAR(500),
  target_year INT,
  status VARCHAR(20) NOT NULL DEFAULT 'pending',
  footprint_id BIGINT,
  created_at DATETIME,
  fulfilled_at DATETIME
);
CREATE INDEX idx_wishlist_user_status ON wishlist (user_id, status);
CREATE INDEX idx_wishlist_footprint ON wishlist (footprint_id);