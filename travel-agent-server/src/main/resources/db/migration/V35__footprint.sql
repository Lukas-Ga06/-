-- ============================================================================
-- V35：旅行足迹（footprint / footprint_photo）
--
-- 为什么新增表：P1 的「行后回顾」需要一个与行程解耦的「真的到过」事实表。此前只有
-- itinerary_item.visited_at 一处时间戳，它随行程项生命周期存在——重置打卡、删除行程项
-- 或删掉整个行程都会让「去过」这件事消失；手工记录的地点也无处可存。footprint 把足迹
-- 变成独立的一等数据：trip_id / itinerary_item_id 都是可空逻辑外键，删行程只解绑不删足迹。
--
-- 回填口径：只认 itinerary_item.visited_at IS NOT NULL 的行（真的打过卡）。计划中的地点
-- 无论 start_time 是否已过去都不算「到访」，不做任何按日期推断。回填行 source='itinerary'，
-- 与运行时自动同步（完成行程项）同一取值；手工足迹 source='manual'。唯一键
-- uk_footprint_user_item (user_id, itinerary_item_id) 让回填与自动同步幂等（两边都允许多个
-- NULL：手工足迹 itinerary_item_id 为空，不受唯一约束影响）。
--
-- 回滚方式：本迁移是加法 DDL（两张新表 + 回填），优先回退应用版本即可：旧代码不读这两张表，
-- Hibernate validate 也不校验多余的表。确需回退 schema 时按下列顺序手工执行：
--   DELETE FROM footprint WHERE source = 'itinerary';   -- 补偿 SQL：删掉回填与自动同步的足迹
--   DROP TABLE footprint_photo;
--   DROP TABLE footprint;
-- 注意：手工足迹与全部照片元数据会被 DROP TABLE 一并删除，回滚前需先导出；
-- 照片文件在 travel.photos.dir 下，库内只有元数据，DROP 后需要按导出清单另行清理。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（建表、唯一索引、INSERT...SELECT 都是
-- 双方言中性 SQL）。不建外键（全仓约定，引用完整性由 Service 层保证）；建表带
-- IF NOT EXISTS 只用于「表已存在」的库，Flyway 保证每个库只执行一次。
-- ============================================================================

CREATE TABLE IF NOT EXISTS footprint (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id BIGINT NOT NULL,
  trip_id BIGINT,
  itinerary_item_id BIGINT,
  city_name VARCHAR(100),
  place_name VARCHAR(200) NOT NULL,
  latitude DOUBLE,
  longitude DOUBLE,
  visited_at DATETIME NOT NULL,
  note VARCHAR(500),
  source VARCHAR(20) NOT NULL DEFAULT 'manual',
  created_at DATETIME
);
CREATE UNIQUE INDEX uk_footprint_user_item ON footprint (user_id, itinerary_item_id);
CREATE INDEX idx_footprint_user_visited ON footprint (user_id, visited_at);
CREATE INDEX idx_footprint_trip ON footprint (trip_id);

CREATE TABLE IF NOT EXISTS footprint_photo (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  footprint_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  stored_name VARCHAR(120) NOT NULL,
  original_name VARCHAR(200),
  content_type VARCHAR(80),
  size_bytes BIGINT,
  sort_order INT NOT NULL DEFAULT 0,
  created_at DATETIME
);
CREATE INDEX idx_footprint_photo_footprint ON footprint_photo (footprint_id);
CREATE INDEX idx_footprint_photo_user ON footprint_photo (user_id);

-- 存量回填：只有真的打过卡的行程项才生成足迹；NOT EXISTS 按唯一键去重，重复执行不会多插
INSERT INTO footprint (user_id, trip_id, itinerary_item_id, city_name, place_name,
                       latitude, longitude, visited_at, note, source, created_at)
SELECT t.user_id, i.trip_id, i.id, LEFT(t.destination, 100), i.title,
       i.latitude, i.longitude, i.visited_at, NULL, 'itinerary', CURRENT_TIMESTAMP
  FROM itinerary_item i
  JOIN trip t ON t.id = i.trip_id
 WHERE i.visited_at IS NOT NULL
   AND NOT EXISTS (SELECT 1 FROM footprint f
                    WHERE f.user_id = t.user_id AND f.itinerary_item_id = i.id);