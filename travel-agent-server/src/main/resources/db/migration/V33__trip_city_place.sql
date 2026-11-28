-- ============================================================================
-- V33：行程城市与地点（trip_city / trip_place），并让行程项、照片可以关联地点
--
-- 为什么新增表：行程此前只有一个 destination 文本，多城市行程（例如「上海 → 杭州」）
-- 无法表达顺序与停留天数；地点（POI）也只是行程项上零散的经纬度，无法复用为照片/打卡
-- 归属的地点。两张表把「城市序列」与「城市下的地点」变成可查询、可排序的一等数据；
-- 行程项与照片通过可空的 trip_place_id 关联，既有字段与读取路径都不改变。
--
-- 为什么回填 source='migration'：存量行程的 destination 是唯一现成的城市信息，回填一行
-- 能保证老行程打开城市列表时不为空；source 用来区分「用户手工维护」与「迁移生成」，
-- 后续产品可以选择是否提示用户确认/清理这批数据（服务端对外只写 manual，不接收该值）。
--
-- 回滚方式：本迁移是加法 DDL（两张新表 + 两个可空列），优先回退应用版本即可：旧代码不读
-- 这两张表，Hibernate validate 也不校验多余的表/列。确需回退 schema 时按下列顺序手工执行：
--   DELETE FROM trip_city WHERE source = 'migration';   -- 补偿 SQL：只清迁移回填的行
--   ALTER TABLE trip_photo DROP COLUMN trip_place_id;
--   ALTER TABLE itinerary_item DROP COLUMN trip_place_id;
--   DROP TABLE trip_place;
--   DROP TABLE trip_city;
-- 注意：先回退应用再删表；应用回滚前用户手工创建的城市/地点会被 DROP TABLE 一并删除，需先导出。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本。不建外键（全仓约定，引用完整性由
-- Service 层保证）；ALTER 不带 IF NOT EXISTS（MySQL 8.0 不支持），Flyway 保证每库只跑一次。
-- ============================================================================

CREATE TABLE IF NOT EXISTS trip_city (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  trip_id BIGINT NOT NULL,
  city_name VARCHAR(100) NOT NULL,
  city_code VARCHAR(50),
  sort_order INT NOT NULL DEFAULT 1,
  start_day INT,
  end_day INT,
  source VARCHAR(20) NOT NULL DEFAULT 'manual',
  created_at DATETIME
);
CREATE UNIQUE INDEX uk_trip_city_name ON trip_city (trip_id, city_name);
CREATE INDEX idx_trip_city_order ON trip_city (trip_id, sort_order);

CREATE TABLE IF NOT EXISTS trip_place (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  trip_id BIGINT NOT NULL,
  trip_city_id BIGINT,
  poi_id VARCHAR(100),
  name VARCHAR(200) NOT NULL,
  address VARCHAR(300),
  latitude DOUBLE,
  longitude DOUBLE,
  source VARCHAR(20) NOT NULL DEFAULT 'manual',
  source_fetched_at DATETIME,
  note VARCHAR(300),
  created_at DATETIME
);
CREATE INDEX idx_trip_place_trip ON trip_place (trip_id);
CREATE INDEX idx_trip_place_city ON trip_place (trip_city_id);

ALTER TABLE itinerary_item ADD COLUMN trip_place_id BIGINT NULL;
ALTER TABLE trip_photo ADD COLUMN trip_place_id BIGINT NULL;

INSERT INTO trip_city (trip_id, city_name, sort_order, source, created_at)
SELECT id, LEFT(TRIM(destination), 100), 1, 'migration', CURRENT_TIMESTAMP
FROM trip WHERE destination IS NOT NULL AND TRIM(destination) <> '';