-- ============================================================================
-- V41：用户资料扩展（avatar_key / bio）
--
-- 为什么新增：足迹与心愿单都在积累「旅行者自己的数据」，但个人资料只有 nickname，既没有
-- 头像也没有一句自我介绍。头像走现有 PhotoStore（与行程/足迹/日记照片同一条本地/S3 链路），
-- 只存对象 key；bio 是一句自由文本，属于展示资料，不参与任何推荐或统计口径。
--
-- 口径：
--   - avatar_key 可空：NULL = 没设置头像，前端回退到昵称首字；设置后旧对象在事务提交后删除。
--   - 头像**不计照片配额**：PhotoQuotaService 只统计 trip_photo / footprint_photo /
--     travel_diary_photo 三表，本列不在其中（产品口径：头像是账号资料，不是旅行照片）。
--   - 头像单张上限 2MB（ProfileService），小于照片通道的 10MB；选图与裁剪在前端完成。
--   - bio 可空；空白串按「清空」处理，不写空字符串。
--
-- 回滚方式：加法 DDL（两列），优先回退应用版本（旧代码不读这两列，Hibernate validate
-- 也不校验多余列）。确需回退 schema：
--   ALTER TABLE users DROP COLUMN bio;
--   ALTER TABLE users DROP COLUMN avatar_key;
-- 注意回滚会丢用户头像与简介；头像对象文件不在库内，需按 avatar_key 清单另行清理。
--
-- 方言：H2(MODE=MySQL) 与 MySQL 8.0 共用同一份脚本（ADD COLUMN 是双方言中性 SQL）。
-- ============================================================================

ALTER TABLE users ADD COLUMN avatar_key VARCHAR(120);
ALTER TABLE users ADD COLUMN bio VARCHAR(500);