-- ============================================================================
-- V38：足迹字段扩展（province / district / stay_days / companions / transport_mode /
-- per_capita_cost）+ idx_footprint_user_province
--
-- 为什么新增：批次二的「足迹地图 + 年度回看」要有稳定的省级维度做筛选与聚合；此前 footprint
-- 只有 city_name（自由文本），按省筛选只能靠前端猜城市属于哪个省，既不可靠也没法建索引。
-- 另外用户手工补记时缺结构化事实（停留天数、同行人数、交通方式、人均花费），这些恰好是
-- 「一次旅行花了多少、和谁、怎么去」的最小集合，能支撑后续统计而不必再抓行程表。
--
-- 口径：六列全部可空。行程同步（source=itinerary）只写 companions（由 trip.party_size - 1
-- 推出，用户的声明值），其余五列保持 NULL 等用户补记 —— 不猜测（行程目的地是城市不是省，
-- 停留天数与交通方式在行程里也没有可信来源）。存量行（V35 回填与 V35 之前的手工足迹）
-- 同样全为 NULL：读出来是 null 而不是 0，前端据此区分「没填」与「填了 0」。
-- companions 不含本人：独自出行 = 0，两人同行 = 1。province 取值见 Footprint.PROVINCES
-- （34 个省级行政区全称），transport_mode 取值见 Footprint.TRANSPORT_MODES
-- （flight/train/drive/bus/ship/walk/other）；成员校验在 Service 层做，库层不加 CHECK，
-- 避免以后加取值时被已有库的约束挡住。
--
-- 回滚方式：加法 DDL（六列 + 一个索引），优先回退应用版本（旧代码不读这些列，Hibernate
-- validate 也不校验多余列）。确需回退 schema 时按依赖顺序手工执行：
--   DROP INDEX idx_footprint_user_province ON footprint;
--   ALTER TABLE footprint DROP COLUMN per_capita_cost;
--   ALTER TABLE footprint DROP COLUMN transport_mode;
--   ALTER TABLE footprint DROP COLUMN companions;
--   ALTER TABLE footprint DROP COLUMN stay_days;
--   ALTER TABLE footprint DROP COLUMN district;
--   ALTER TABLE footprint DROP COLUMN province;
-- 注意 DROP COLUMN 会丢掉用户补记的六项事实，回滚前需先导出。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（ADD COLUMN / CREATE INDEX 都是双方言
-- 中性 SQL）。索引 (user_id, province) 同时服务「按省筛选列表」与「按省聚合」两类查询，
-- 用户维度在前保持与 idx_footprint_user_visited 相同的过滤前缀。
-- ============================================================================

ALTER TABLE footprint ADD COLUMN province VARCHAR(50);
ALTER TABLE footprint ADD COLUMN district VARCHAR(100);
ALTER TABLE footprint ADD COLUMN stay_days INT;
ALTER TABLE footprint ADD COLUMN companions INT;
ALTER TABLE footprint ADD COLUMN transport_mode VARCHAR(20);
ALTER TABLE footprint ADD COLUMN per_capita_cost DECIMAL(12, 2);
CREATE INDEX idx_footprint_user_province ON footprint (user_id, province);