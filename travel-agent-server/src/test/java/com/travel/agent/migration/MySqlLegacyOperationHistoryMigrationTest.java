package com.travel.agent.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 极端旧库收敛验证：只复现 {@code init.sql} 时期的 JSON 快照列，再走真实 MySQL 迁移。
 *
 * <p>与 {@link MySqlFlywayMigrationTest} 的空库路径互补：这里先用真实迁移链建到 V36
 * （即 V37 发布前的最新历史版本），再把 operation_history 的 before/after 回退成旧 JSON 类型
 * 并写入原文。随后 Spring 上下文只增量应用 V37，最后由 Hibernate validate 确认实体契约。
 * 这能覆盖空库新库不可能出现的“存量列类型错误”。
 *
 * <p>隔离边界同全量迁移测试：只在 {@code travel_agent_it_*} 一次性库操作，保留证据库；
 * {@code MYSQL_IT=true} 才执行，普通离线测试自动跳过。
 */
@EnabledIfEnvironmentVariable(named = "MYSQL_IT", matches = "true")
@SpringBootTest
@ActiveProfiles("mysql")
class MySqlLegacyOperationHistoryMigrationTest {

    private static final String HOST = env("MYSQL_IT_HOST", "127.0.0.1");
    private static final String PORT = env("MYSQL_IT_PORT", "3307");
    private static final String ADMIN_USER = env("MYSQL_IT_USERNAME", "root");
    private static final String ADMIN_PASSWORD = env("MYSQL_IT_PASSWORD", "123456");

    private static final DateTimeFormatter DB_NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile String legacyDatabaseName;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @DynamicPropertySource
    static void legacyMysqlProperties(DynamicPropertyRegistry registry) {
        createLegacyDatabaseWithJsonSnapshots();

        registry.add("spring.datasource.url", MySqlLegacyOperationHistoryMigrationTest::jdbcUrl);
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations",
                () -> "classpath:db/migration,classpath:db/migration-mysql");
        registry.add("spring.flyway.baseline-on-migrate", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Test
    @DisplayName("旧 JSON 快照列经 baseline + V31/V37 迁移收敛为 TEXT，且数据保留、实体可 validate")
    void legacyJsonSnapshotsAreForwardMigratedToText() throws Exception {
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        assertThat(schema).isEqualTo(legacyDatabaseName);

        List<Map<String, Object>> v31AndV37 = jdbc.queryForList(
                "SELECT version, description, success FROM flyway_schema_history "
                        + "WHERE version IN ('31', '37') ORDER BY installed_rank");
        assertThat(v31AndV37)
                .as("旧库必须应用 V31（domain 补齐）和 V37（JSON → TEXT）")
                .hasSize(2)
                .allSatisfy(row -> assertThat(row.get("success"))
                        .as("Flyway success 在 MySQL BIT(1) 下可为 Boolean，在整型驱动下可为 Number")
                        .isInstanceOf(Boolean.class)
                        .isEqualTo(true));

        List<Map<String, Object>> columnRows = jdbc.queryForList(
                "SELECT column_name, data_type FROM information_schema.columns "
                        + "WHERE table_schema = ? AND table_name = 'operation_history' "
                        + "AND column_name IN ('before_state', 'after_state')",
                legacyDatabaseName);
        Map<String, String> columnTypes = columnRows.stream().collect(Collectors.toMap(
                row -> String.valueOf(row.get("column_name")),
                row -> String.valueOf(row.get("data_type"))));

        assertThat(columnTypes)
                .as("极端旧库的快照列必须收敛到 OperationHistory 实体的 TEXT 契约")
                .containsOnlyKeys("before_state", "after_state")
                .containsEntry("before_state", "text")
                .containsEntry("after_state", "text");

        // MODIFY 前写入的 JSON 原文必须保留；TEXT 中仍可按原文读出。
        String beforeState = jdbc.queryForObject(
                "SELECT before_state FROM operation_history WHERE agent_reason = ?",
                String.class, "legacy-json-v37");
        assertThat(beforeState)
                // MySQL JSON→TEXT 会保留解析后的空格；按结构比较，不依赖序列化格式。
                .isEqualToIgnoringWhitespace("{\"source\": \"legacy-json\", \"weight\": 1}");
        String afterState = jdbc.queryForObject(
                "SELECT after_state FROM operation_history WHERE agent_reason = ?",
                String.class, "legacy-json-v37");
        assertThat(afterState)
                .isEqualToIgnoringWhitespace("{\"source\": \"legacy-json\", \"weight\": 2}");

        // 再显式证明 TEXT 列可继续承载普通快照文本（不只迁移成功一次）。
        jdbc.update("UPDATE operation_history SET before_state = ? WHERE agent_reason = ?",
                "{\"migrated\":true}", "legacy-json-v37");
        assertThat(jdbc.queryForObject(
                "SELECT before_state FROM operation_history WHERE agent_reason = ?",
                String.class, "legacy-json-v37")).isEqualTo("{\"migrated\":true}");

        // 引用元数据，证明上下文里的 DataSource 就是迁移后的旧库。
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getCatalog()).isEqualTo(legacyDatabaseName);
        }
    }

    private static void createLegacyDatabaseWithJsonSnapshots() {
        String base = "travel_agent_it_" + LocalDateTime.now().format(DB_NAME_TIME);
        String candidate = base;
        try (Connection connection = DriverManager.getConnection(serverUrl(), ADMIN_USER, ADMIN_PASSWORD)) {
            for (int attempt = 0; attempt < 5 && schemaExists(connection, candidate); attempt++) {
                candidate = base + "_" + String.format("%04x", RANDOM.nextInt(0x10000));
            }
            assertThat(schemaExists(connection, candidate))
                    .as("无法获得唯一的一次性旧库名").isFalse();
            legacyDatabaseName = candidate;

            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE `" + candidate + "` "
                        + "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            }

            // 1) 用发布链本身建到 V36；这是 V37 尚未存在时的真实最新状态。
            Flyway.configure()
                    .dataSource(jdbcUrl(), ADMIN_USER, ADMIN_PASSWORD)
                    .locations("classpath:db/migration", "classpath:db/migration-mysql")
                    .baselineOnMigrate(false)
                    .target("36")
                    .load()
                    .migrate();

            // 2) 把目标列回退到历史 init.sql 时期的 JSON 类型，并写入迁移后必须保留的数据。
            try (Statement statement = connection.createStatement()) {
                statement.execute("USE `" + candidate + "`");
                statement.execute("ALTER TABLE operation_history MODIFY COLUMN before_state JSON");
                statement.execute("ALTER TABLE operation_history MODIFY COLUMN after_state JSON");
                statement.execute("""
                        INSERT INTO operation_history
                            (trip_id, user_id, operation_type, before_state, after_state,
                             agent_reason, status, created_at)
                        VALUES (1, 1, 'LEGACY_JSON',
                                '{\\"source\\":\\"legacy-json\\",\\"weight\\":1}',
                                '{\\"source\\":\\"legacy-json\\",\\"weight\\":2}',
                                'legacy-json-v37', 'ACTIVE', NOW())""");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("无法创建含 JSON 快照列的一次性旧库: " + e.getMessage(), e);
        }
    }

    private static boolean schemaExists(Connection connection, String schema) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name = ?")) {
            ps.setString(1, schema);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private static String serverUrl() {
        // allowMultiQueries 只用于测试管理员连接执行历史 init.sql；业务数据源不开启。
        return "jdbc:mysql://" + HOST + ":" + PORT + "/mysql"
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true&allowMultiQueries=true";
    }

    private static String jdbcUrl() {
        String name = legacyDatabaseName;
        if (name == null) {
            throw new IllegalStateException("一次性旧库尚未创建");
        }
        return "jdbc:mysql://" + HOST + ":" + PORT + "/" + name
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
