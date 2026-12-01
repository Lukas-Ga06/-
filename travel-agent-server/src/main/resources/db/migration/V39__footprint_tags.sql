-- ============================================================================
-- V39：足迹标签（tag / footprint_tag）
--
-- 为什么新增：批次二的足迹只有省份 / 城市 / 关键词这类「事实维度」，用户想按自己的
-- 组织方式回看（「蜜月」「带娃」「出差顺路」）没有落点。标签是用户私有词表：
-- 同一用户同名标签唯一，不同用户可以各用各的；标签与足迹多对多。
--
-- 为什么单独建 join 表而不是在 footprint 上存 JSON 数组：按标签筛选要走索引，
-- JSON 数组只能全表扫描 + 应用层过滤，翻页总数与排序都会失真；另外「删标签只解绑、
-- 不删足迹」在关系表里是一句 DELETE，在 JSON 里要先读改写，容易并发覆盖。
--
-- 归属：tag.user_id 是唯一归属依据（标签是用户私有词表）；footprint_tag 不存 user_id，
-- 足迹侧归属由 footprint.user_id 保证，避免同一行两处归属口径。
--
-- 唯一约束：uk_tag_user_name (user_id, name) 保证同用户同名标签只一行。注意两库默认
-- 排序规则不同（MySQL 8 默认大小写不敏感，H2 敏感），服务层写入前先按忽略大小写查找
-- 现有标签再复用，因此正常路径不会出现仅大小写不同的两行；唯一索引兜底并发写入。
-- uk_footprint_tag (footprint_id, tag_id) 防止同一足迹重复挂同一标签；
-- idx_footprint_tag_tag (tag_id) 服务「删标签解绑」与「按使用频次排序联想」的计数。
--
-- 回滚方式：加法 DDL（两张新表），优先回退应用版本（旧代码不读这两张表，
-- Hibernate validate 也不校验多余的表）。确需回退 schema 时按依赖顺序手工执行：
--   DROP TABLE footprint_tag;
--   DROP TABLE tag;
-- 注意 DROP TABLE 会丢掉用户的标签词表与全部绑定关系（足迹本身不受影响），回滚前需先导出。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（建表、唯一索引都是双方言中性 SQL）。
-- 不建外键：全仓约定，引用完整性由 Service 层保证（删足迹 / 删标签 / 注销账号都显式清 join 行）。
-- ============================================================================

CREATE TABLE IF NOT EXISTS tag (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  name VARCHAR(20) NOT NULL,
  created_at DATETIME
);
CREATE UNIQUE INDEX uk_tag_user_name ON tag (user_id, name);

CREATE TABLE IF NOT EXISTS footprint_tag (
  footprint_id BIGINT NOT NULL,
  tag_id BIGINT NOT NULL
);
CREATE UNIQUE INDEX uk_footprint_tag ON footprint_tag (footprint_id, tag_id);
CREATE INDEX idx_footprint_tag_tag ON footprint_tag (tag_id);