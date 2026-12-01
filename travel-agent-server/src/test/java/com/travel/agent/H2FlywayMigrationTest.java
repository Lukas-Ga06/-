package com.travel.agent;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 默认 profile（H2）的迁移链真实执行：V1..V41 在全新库上跑完，
 * 且 V22 / V23 的唯一约束、V30 的记账解绑结构、V31 的日程域历史结构、V32 的照片用途列、
 * V33 的行程城市/地点表、V34 的分类预算表、V35 的足迹/V36 的旅行日记、V38 的足迹扩展字段/
 * V39 的足迹标签表/V40 的心愿单/V41 的资料列真的建出来；另用「先迁到 V34、造数、再迁到最新」验证 V35 的存量回填只认 visited_at。
 *
 * <p>为什么需要：其它测试用 {@code ddl-auto=create-drop} 且关闭 Flyway，覆盖不到迁移脚本；
 * 而默认 profile 是「不装数据库也能跑」的主路径，迁移脚本里的一句方言错误
 * 就会让所有首次启动直接失败。这里用内存 H2 + 与应用相同的 locations 跑一遍，
 * 只做结构断言，不启动 Spring。
 */
class H2FlywayMigrationTest {

    private static final String V22_INDEX = "uk_schedule_source_key";
    private static final String V23_TURN_INDEX = "uk_conv_turn_role";
    private static final String V23_META_INDEX = "uk_conv_meta_user_conv";
    private static final String V30_INDEX = "idx_expense_schedule";
    private static final String V31_INDEX = "idx_history_user_domain";
    private static final String V33_CITY_UNIQUE_INDEX = "uk_trip_city_name";
    private static final String V33_CITY_ORDER_INDEX = "idx_trip_city_order";
    private static final String V33_PLACE_TRIP_INDEX = "idx_trip_place_trip";
    private static final String V33_PLACE_CITY_INDEX = "idx_trip_place_city";
    private static final String V34_BUDGET_UNIQUE_INDEX = "uk_trip_budget_category";
    private static final String V34_BUDGET_TRIP_INDEX = "idx_trip_budget_trip";
    private static final String V35_FOOTPRINT_UNIQUE_INDEX = "uk_footprint_user_item";
    private static final String V35_FOOTPRINT_VISITED_INDEX = "idx_footprint_user_visited";
    private static final String V35_FOOTPRINT_TRIP_INDEX = "idx_footprint_trip";
    private static final String V35_PHOTO_FOOTPRINT_INDEX = "idx_footprint_photo_footprint";
    private static final String V35_PHOTO_USER_INDEX = "idx_footprint_photo_user";
    private static final String V36_DIARY_USER_DATE_INDEX = "idx_travel_diary_user_date";
    private static final String V36_DIARY_TRIP_INDEX = "idx_travel_diary_trip";
    private static final String V36_DIARY_FOOTPRINT_INDEX = "idx_travel_diary_footprint";
    private static final String V36_PHOTO_DIARY_INDEX = "idx_travel_diary_photo_diary";
    private static final String V36_PHOTO_USER_INDEX = "idx_travel_diary_photo_user";
    private static final String V38_FOOTPRINT_PROVINCE_INDEX = "idx_footprint_user_province";
    private static final String V39_TAG_UNIQUE_INDEX = "uk_tag_user_name";
    private static final String V39_FOOTPRINT_TAG_UNIQUE_INDEX = "uk_footprint_tag";
    private static final String V39_FOOTPRINT_TAG_TAG_INDEX = "idx_footprint_tag_tag";
    private static final String V40_WISHLIST_USER_STATUS_INDEX = "idx_wishlist_user_status";
    private static final String V40_WISHLIST_FOOTPRINT_INDEX = "idx_wishlist_footprint";

    @Test
    @DisplayName("全新 H2 库跑完默认 profile 的全部迁移，并创建 V22 / V23 唯一约束与 V30–V41 结构")
    void migrationsApplyOnFreshH2Database() throws Exception {
        // 与 application.yml 的默认 datasource 保持同一模式（MODE=MySQL），内存库避免落盘
        String url = "jdbc:h2:mem:flyway-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";

        MigrateResult result = Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("classpath:db/migration", "classpath:db/migration-h2")
                .load()
                .migrate();

        assertThat(result.success).isTrue();
        // 默认 profile 的 locations 里 H2 侧脚本数随版本增长（V8/V12 只在 MySQL 目录，V13/V14 只在 H2 方言目录）。
        // 这里不锁死具体数字，只保证不是「一个都没跑」；真正的结构断言在下面。
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(20);

        try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
            assertThat(uniqueIndexNames(connection, "SCHEDULE_ITEM"))
                    .as("V22 必须创建 %s，否则同步日程的并发幂等仍然只有 check-then-act", V22_INDEX)
                    .contains(V22_INDEX);
            assertThat(uniqueIndexNames(connection, "CONVERSATION_MESSAGE"))
                    .as("V23 必须创建 %s，否则会话并发时轮次序号只有 check-then-act", V23_TURN_INDEX)
                    .contains(V23_TURN_INDEX);
            assertThat(uniqueIndexNames(connection, "CONVERSATION_META"))
                    .as("V23 必须创建 %s，否则同一会话可能写出两行标题覆盖", V23_META_INDEX)
                    .contains(V23_META_INDEX);

            assertThat(nullableOf(connection, "EXPENSE", "TRIP_ID"))
                    .as("V30 必须把 expense.trip_id 放开为可空，否则没有当前行程时写不进通用账目")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(nullableOf(connection, "EXPENSE", "SCHEDULE_ITEM_ID"))
                    .as("V30 必须新增可空的 expense.schedule_item_id（批次 3 发票报销预留）")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(indexNames(connection, "EXPENSE"))
                    .as("V30 必须创建 %s，否则按报销条目反查账单退化为全表扫描", V30_INDEX)
                    .contains(V30_INDEX);

            // V31：日程域历史（批量清空日程可撤销）——trip_id 必须可空，domain 列与撤销索引必须在
            assertThat(nullableOf(connection, "OPERATION_HISTORY", "TRIP_ID"))
                    .as("V31 必须把 operation_history.trip_id 放开为可空，否则日程清空历史写不进去")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(nullableOf(connection, "OPERATION_HISTORY", "DOMAIN"))
                    .as("V31 必须新增可空的 operation_history.domain（存量行由 DEFAULT 'ITINERARY' 回填）")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(indexNames(connection, "OPERATION_HISTORY"))
                    .as("V31 必须创建 %s，否则按用户取最近一条日程历史退化为全表扫描", V31_INDEX)
                    .contains(V31_INDEX);

            // V32：照片用途（发票报销复用照片通道）——kind 列必须建出来，存量行由 DEFAULT 'PHOTO' 回填
            assertThat(nullableOf(connection, "TRIP_PHOTO", "KIND"))
                    .as("V32 必须新增可空的 trip_photo.kind（存量行由 DEFAULT 'PHOTO' 回填）")
                    .isEqualTo(DatabaseMetaData.columnNullable);

            // V33：行程城市与地点——两张新表、地点关联列与列表索引必须建出来
            assertThat(nullableOf(connection, "TRIP_CITY", "CITY_NAME"))
                    .as("V33 必须建出 trip_city.city_name（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TRIP_CITY"))
                    .as("V33 必须创建 %s / %s（同行程城市去重与按顺序取列表）",
                            V33_CITY_UNIQUE_INDEX, V33_CITY_ORDER_INDEX)
                    .contains(V33_CITY_UNIQUE_INDEX, V33_CITY_ORDER_INDEX);
            assertThat(nullableOf(connection, "TRIP_PLACE", "NAME"))
                    .as("V33 必须建出 trip_place.name（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TRIP_PLACE"))
                    .as("V33 必须创建 %s / %s（按行程、按城市查地点）",
                            V33_PLACE_TRIP_INDEX, V33_PLACE_CITY_INDEX)
                    .contains(V33_PLACE_TRIP_INDEX, V33_PLACE_CITY_INDEX);
            assertThat(nullableOf(connection, "ITINERARY_ITEM", "TRIP_PLACE_ID"))
                    .as("V33 必须新增可空的 itinerary_item.trip_place_id")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(nullableOf(connection, "TRIP_PHOTO", "TRIP_PLACE_ID"))
                    .as("V33 必须新增可空的 trip_photo.trip_place_id")
                    .isEqualTo(DatabaseMetaData.columnNullable);

            // V34：分类预算——表、必填列、同行程同分类唯一性
            assertThat(nullableOf(connection, "TRIP_BUDGET", "CATEGORY"))
                    .as("V34 必须建出 trip_budget.category（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "TRIP_BUDGET", "AMOUNT"))
                    .as("V34 必须建出 trip_budget.amount（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TRIP_BUDGET"))
                    .as("V34 必须创建 %s / %s（同行程同分类唯一与按行程取设置）",
                            V34_BUDGET_UNIQUE_INDEX, V34_BUDGET_TRIP_INDEX)
                    .contains(V34_BUDGET_UNIQUE_INDEX, V34_BUDGET_TRIP_INDEX);

            // V35：足迹——必填列、行程项唯一键与两个查询索引
            assertThat(nullableOf(connection, "FOOTPRINT", "USER_ID"))
                    .as("V35 必须建出 footprint.user_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "FOOTPRINT", "PLACE_NAME"))
                    .as("V35 必须建出 footprint.place_name（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "FOOTPRINT", "VISITED_AT"))
                    .as("V35 必须建出 footprint.visited_at（NOT NULL：足迹只认真的到访时间）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "FOOTPRINT", "TRIP_ID"))
                    .as("V35 的 footprint.trip_id 必须可空（删行程只解绑，足迹保留）")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(nullableOf(connection, "FOOTPRINT", "ITINERARY_ITEM_ID"))
                    .as("V35 的 footprint.itinerary_item_id 必须可空（手工足迹没有来源行程项）")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(uniqueIndexNames(connection, "FOOTPRINT"))
                    .as("V35 必须创建 %s，否则同一行程项自动同步会产生多条足迹", V35_FOOTPRINT_UNIQUE_INDEX)
                    .contains(V35_FOOTPRINT_UNIQUE_INDEX);
            assertThat(indexNames(connection, "FOOTPRINT"))
                    .as("V35 必须创建 %s / %s（按用户+时间取列表、按行程过滤）",
                            V35_FOOTPRINT_VISITED_INDEX, V35_FOOTPRINT_TRIP_INDEX)
                    .contains(V35_FOOTPRINT_VISITED_INDEX, V35_FOOTPRINT_TRIP_INDEX);
            assertThat(nullableOf(connection, "FOOTPRINT_PHOTO", "FOOTPRINT_ID"))
                    .as("V35 必须建出 footprint_photo.footprint_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "FOOTPRINT_PHOTO", "SORT_ORDER"))
                    .as("V35 必须建出 footprint_photo.sort_order（NOT NULL DEFAULT 0）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "FOOTPRINT_PHOTO"))
                    .as("V35 必须创建 %s / %s（按足迹取照片、按用户统计容量）",
                            V35_PHOTO_FOOTPRINT_INDEX, V35_PHOTO_USER_INDEX)
                    .contains(V35_PHOTO_FOOTPRINT_INDEX, V35_PHOTO_USER_INDEX);

            // V36：旅行日记——正文/日期必填、三个过滤索引、照片表与索引
            assertThat(nullableOf(connection, "TRAVEL_DIARY", "USER_ID"))
                    .as("V36 必须建出 travel_diary.user_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "TRAVEL_DIARY", "DIARY_DATE"))
                    .as("V36 必须建出 travel_diary.diary_date（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "TRAVEL_DIARY", "CONTENT"))
                    .as("V36 必须建出 travel_diary.content（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TRAVEL_DIARY"))
                    .as("V36 必须创建 %s / %s / %s（按用户+日期取列表、按行程/足迹过滤）",
                            V36_DIARY_USER_DATE_INDEX, V36_DIARY_TRIP_INDEX, V36_DIARY_FOOTPRINT_INDEX)
                    .contains(V36_DIARY_USER_DATE_INDEX, V36_DIARY_TRIP_INDEX, V36_DIARY_FOOTPRINT_INDEX);
            assertThat(nullableOf(connection, "TRAVEL_DIARY_PHOTO", "DIARY_ID"))
                    .as("V36 必须建出 travel_diary_photo.diary_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TRAVEL_DIARY_PHOTO"))
                    .as("V36 必须创建 %s / %s（按日记取照片、按用户统计容量）",
                            V36_PHOTO_DIARY_INDEX, V36_PHOTO_USER_INDEX)
                    .contains(V36_PHOTO_DIARY_INDEX, V36_PHOTO_USER_INDEX);

            // V38：足迹扩展字段——六列全部可空（行程同步与存量行都只填一部分），按省筛选索引必须在
            for (String column : List.of("PROVINCE", "DISTRICT", "STAY_DAYS", "COMPANIONS",
                    "TRANSPORT_MODE", "PER_CAPITA_COST")) {
                assertThat(nullableOf(connection, "FOOTPRINT", column))
                        .as("V38 必须新增可空的 footprint.%s（NULL = 未填，不能给默认值）", column)
                        .isEqualTo(DatabaseMetaData.columnNullable);
            }
            assertThat(indexNames(connection, "FOOTPRINT"))
                    .as("V38 必须创建 %s，否则按省筛选与按省聚合退化为全表扫描",
                            V38_FOOTPRINT_PROVINCE_INDEX)
                    .contains(V38_FOOTPRINT_PROVINCE_INDEX);

            // V39：足迹标签——tag 的两个业务列必填、词表唯一键与 join 表索引必须在
            assertThat(nullableOf(connection, "TAG", "USER_ID"))
                    .as("V39 必须建出 tag.user_id（NOT NULL，归属隔离靠它）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "TAG", "NAME"))
                    .as("V39 必须建出 tag.name（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "TAG"))
                    .as("V39 必须创建 %s（同用户同名标签唯一）", V39_TAG_UNIQUE_INDEX)
                    .contains(V39_TAG_UNIQUE_INDEX);
            assertThat(nullableOf(connection, "FOOTPRINT_TAG", "FOOTPRINT_ID"))
                    .as("V39 必须建出 footprint_tag.footprint_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "FOOTPRINT_TAG", "TAG_ID"))
                    .as("V39 必须建出 footprint_tag.tag_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "FOOTPRINT_TAG"))
                    .as("V39 必须创建 %s / %s（防重复绑定、按标签反查与解绑）",
                            V39_FOOTPRINT_TAG_UNIQUE_INDEX, V39_FOOTPRINT_TAG_TAG_INDEX)
                    .contains(V39_FOOTPRINT_TAG_UNIQUE_INDEX, V39_FOOTPRINT_TAG_TAG_INDEX);

            // V40：心愿单——归属/标题/状态必填，按用户+状态与按足迹的索引必须在
            assertThat(nullableOf(connection, "WISHLIST", "USER_ID"))
                    .as("V40 必须建出 wishlist.user_id（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "WISHLIST", "TITLE"))
                    .as("V40 必须建出 wishlist.title（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(nullableOf(connection, "WISHLIST", "STATUS"))
                    .as("V40 必须建出 wishlist.status（NOT NULL）")
                    .isEqualTo(DatabaseMetaData.columnNoNulls);
            assertThat(indexNames(connection, "WISHLIST"))
                    .as("V40 必须创建 %s / %s（按状态取列表、删足迹时反查置空）",
                            V40_WISHLIST_USER_STATUS_INDEX, V40_WISHLIST_FOOTPRINT_INDEX)
                    .contains(V40_WISHLIST_USER_STATUS_INDEX, V40_WISHLIST_FOOTPRINT_INDEX);

            // V41：个人资料——头像 key 与简介都可空（NULL = 没设置 / 没填）
            assertThat(nullableOf(connection, "USERS", "AVATAR_KEY"))
                    .as("V41 必须新增可空的 users.avatar_key（NULL = 没设置头像）")
                    .isEqualTo(DatabaseMetaData.columnNullable);
            assertThat(nullableOf(connection, "USERS", "BIO"))
                    .as("V41 必须新增可空的 users.bio")
                    .isEqualTo(DatabaseMetaData.columnNullable);
        }
    }

    /**
     * V35 的存量回填：只有 {@code visited_at IS NOT NULL} 的行程项才生成足迹。
     * 做法是「先迁到 V34 → 造数（两条行程项，一条真打卡一条只计划）→ 再迁到最新」，
     * 这样才真正执行回填 SQL；全新库上空跑的回填什么都证明不了。
     */
    @Test
    @DisplayName("V35 回填：只有 visited_at 非空的行程项生成 source=itinerary 足迹，计划中的地点不算到访")
    void backfillCreatesFootprintsOnlyForVisitedItems() throws Exception {
        String url = "jdbc:h2:mem:flyway-backfill-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
        String[] locations = {"classpath:db/migration", "classpath:db/migration-h2"};

        Flyway.configure().dataSource(url, "sa", "").locations(locations)
                .target(org.flywaydb.core.api.MigrationVersion.fromVersion("34"))
                .load().migrate();

        LocalDateTime visitedAt = LocalDateTime.of(2026, 5, 2, 10, 30);
        try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
            long userId = insertReturningId(connection,
                    "INSERT INTO users (username, password) VALUES (?, ?)", "backfill-user", "hash");
            long tripId = insertReturningId(connection,
                    "INSERT INTO trip (user_id, name, destination, party_size) VALUES (?, ?, ?, ?)",
                    userId, "回填行程", "成都", 1);
            insertReturningId(connection,
                    "INSERT INTO itinerary_item (trip_id, day_index, item_type, title, status,"
                            + " latitude, longitude, visited_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    tripId, 1, "attraction", "宽窄巷子", "COMPLETED", 30.66, 104.06,
                    java.sql.Timestamp.valueOf(visitedAt));
            insertReturningId(connection,
                    "INSERT INTO itinerary_item (trip_id, day_index, item_type, title, status)"
                            + " VALUES (?, ?, ?, ?, ?)",
                    tripId, 1, "attraction", "只计划没去", "PENDING");
        }

        Flyway.configure().dataSource(url, "sa", "").locations(locations).load().migrate();

        try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
            assertThat(count(connection, "SELECT COUNT(*) FROM footprint"))
                    .as("V35 回填必须只生成 1 条足迹（只有一条行程项真的打过卡）")
                    .isEqualTo(1);
            try (java.sql.PreparedStatement ps = connection.prepareStatement(
                    "SELECT user_id, trip_id, itinerary_item_id, city_name, place_name, visited_at, source"
                            + " FROM footprint");
                    ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("source")).isEqualTo("itinerary");
                assertThat(rs.getString("place_name")).isEqualTo("宽窄巷子");
                assertThat(rs.getString("city_name")).isEqualTo("成都");
                assertThat(rs.getTimestamp("visited_at").toLocalDateTime()).isEqualTo(visitedAt);
                assertThat(rs.getLong("trip_id")).isPositive();
                assertThat(rs.getLong("itinerary_item_id")).isPositive();
            }
        }
    }

    private static long insertReturningId(Connection connection, String sql, Object... args) throws Exception {
        try (java.sql.PreparedStatement ps =
                     connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static long count(Connection connection, String sql) throws Exception {
        try (java.sql.Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static int nullableOf(Connection connection, String table, String column) throws Exception {
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet columns = metaData.getColumns(null, "PUBLIC", table, column)) {
            if (!columns.next()) {
                throw new AssertionError("列不存在: " + table + "." + column);
            }
            return columns.getInt("NULLABLE");
        }
    }

    private static java.util.Set<String> indexNames(Connection connection, String table) throws Exception {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        DatabaseMetaData metaData = connection.getMetaData();
        try (ResultSet indexes = metaData.getIndexInfo(null, "PUBLIC", table, false, false)) {
            while (indexes.next()) {
                String name = indexes.getString("INDEX_NAME");
                if (name != null) {
                    names.add(name.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        return names;
    }

    private static java.util.Set<String> uniqueIndexNames(Connection connection, String table) throws Exception {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        DatabaseMetaData metaData = connection.getMetaData();
        java.util.Set<String> expected = java.util.Set.of(
                V22_INDEX, V23_TURN_INDEX, V23_META_INDEX, V35_FOOTPRINT_UNIQUE_INDEX);
        try (ResultSet indexes = metaData.getIndexInfo(null, "PUBLIC", table, true, false)) {
            while (indexes.next()) {
                String name = indexes.getString("INDEX_NAME");
                if (name == null) {
                    continue;
                }
                // H2 把未加引号的标识符折叠成大写（PRIMARY_KEY_694 / UK_CONV_TURN_ROLE），
                // 断言按小写比较，避免「索引明明建了却因为大小写判失败」
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                names.add(expected.contains(lower) ? lower : name);
            }
        }
        return names;
    }
}