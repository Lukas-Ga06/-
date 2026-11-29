-- ============================================================================
-- V36：旅行日记（travel_diary / travel_diary_photo）
--
-- 为什么新增表：P1 的「行后回顾」需要一篇按日期记录的正文，而 trip / itinerary_item /
-- footprint 都只表达「什么时候在哪儿」。日记是自由文本 + 照片墙，可以只挂日期（旅行外的
-- 日常回顾）、挂行程，也可以挂到某个足迹上说明「在这里发生了什么」；三种归属都可空，
-- 因此不塞进任何既有表，也不复用 trip_photo（照片归属语义不同，配额口径另行统一）。
--
-- 回滚方式：本迁移是纯加法 DDL，无回填、无补偿 SQL。优先回退应用版本即可（旧代码不读
-- 这两张表）；确需回退 schema 时：
--   DROP TABLE travel_diary_photo;
--   DROP TABLE travel_diary;
-- 注意：全部日记正文与照片元数据会被 DROP TABLE 一并删除，回滚前需先导出；照片文件在
-- travel.photos.dir 下，库内只有元数据，DROP 后需要按导出清单另行清理。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（建表 + 普通索引均为双方言中性 SQL）。
-- 不建外键（全仓约定）；建表带 IF NOT EXISTS 只用于「表已存在」的库，Flyway 保证只执行一次。
-- ============================================================================

CREATE TABLE IF NOT EXISTS travel_diary (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  trip_id BIGINT,
  footprint_id BIGINT,
  diary_date DATE NOT NULL,
  content TEXT NOT NULL,
  created_at DATETIME
);
CREATE INDEX idx_travel_diary_user_date ON travel_diary (user_id, diary_date);
CREATE INDEX idx_travel_diary_trip ON travel_diary (trip_id);
CREATE INDEX idx_travel_diary_footprint ON travel_diary (footprint_id);

CREATE TABLE IF NOT EXISTS travel_diary_photo (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  diary_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  stored_name VARCHAR(120) NOT NULL,
  original_name VARCHAR(200),
  content_type VARCHAR(80),
  size_bytes BIGINT,
  sort_order INT NOT NULL DEFAULT 0,
  created_at DATETIME
);
CREATE INDEX idx_travel_diary_photo_diary ON travel_diary_photo (diary_id);
CREATE INDEX idx_travel_diary_photo_user ON travel_diary_photo (user_id);