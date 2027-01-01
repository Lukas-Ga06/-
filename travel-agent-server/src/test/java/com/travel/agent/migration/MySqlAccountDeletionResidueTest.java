package com.travel.agent.migration;

import com.travel.agent.service.AbstractAccountDeletionResidueTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.support.NoOpTaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/**
 * {@link AbstractAccountDeletionResidueTest} 的 MySQL 孪生：在真实 MySQL 8 上回答
 * 「Flyway 建出来的全量表（含 H2 测试库里根本不存在的退役表）注销后有没有残留」。
 *
 * <p>H2 版证明不了的事：V13 的 MySQL 方言脚本、V30/V31 的 {@code MODIFY COLUMN}、
 * V22 的重建表、TIMESTAMP/DECIMAL 在真实方言下的绑定——这些都会改变 seed 与 DELETE 的实际行为。
 * 2026-12-01 的漏删缺陷（{@code agent_run_spend} / {@code trip_budget}）就是靠这条孪生在实机上复核的。
 *
 * <p>启用方式与隔离方式同 {@link MySqlFootprintTransferRoundTripTest}：{@code MYSQL_IT=true} 才执行；
 * 上下文启动前建一次性库 {@code travel_agent_it_<yyyyMMddHHmmss>}（同秒重名追加 4 位十六进制后缀），
 * 类结束 DROP 自己的库（数据可由 seed 重建，不留证据库）。只操作 {@code travel_agent_*} 命名空间。
 *
 * <p>环境变量：{@code MYSQL_IT_HOST}（默认 127.0.0.1）、{@code MYSQL_IT_PORT}（默认 3306，本机服务；
 * 便携实例用 3307 覆盖）、{@code MYSQL_IT_USERNAME} / {@code MYSQL_IT_PASSWORD}（默认 root/123456）。
 */
@EnabledIfEnvironmentVariable(named = "MYSQL_IT", matches = "true")
@ActiveProfiles("mysql")
// Spring 会缓存测试上下文，避免后台轮询在 @AfterAll 删库后继续访问临时库。
@Import(NoOpTaskScheduler.class)
@TestPropertySource(properties = {
        // mysql profile 不覆盖 application.yml 的开发默认值，还会读到 .env.local（可能带真实 Key）；
        // 本测试只调 AccountDeletionService，显式关掉一切可能触网的组件，照片落测试目录
        "travel.llm.enabled=false",
        "travel.llm.model-probe-enabled=false",
        "travel.embedding.enabled=false",
        "travel.photos.dir=data/test-photos"
})
class MySqlAccountDeletionResidueTest extends AbstractAccountDeletionResidueTest {

    /**
     * 只有 Flyway 才会建、却没有实体也没有接口的 6 张退役表（办公 / 学习 / 健康产品线），
     * 以及 Flyway 自己的台账。注销 API 不覆盖退役表：历史库若仍有数据，由运维按
     * {@code scripts/cleanup-legacy-tables.sql} 在备份后手工清理。哪天用迁移 DROP 掉它们，这里的
     * 覆盖守卫会失败提醒删条目。
     */
    private static final Set<String> EXCLUDED_TABLES = Set.of(
            "daily_report", "mail_item", "meeting_minutes", "invoice",
            "learning_artifact", "health_record", "flyway_schema_history");

    private static final String HOST = env("MYSQL_IT_HOST", "127.0.0.1");
    private static final String PORT = env("MYSQL_IT_PORT", "3306");
    private static final String ADMIN_USER = env("MYSQL_IT_USERNAME", "root");
    private static final String ADMIN_PASSWORD = env("MYSQL_IT_PASSWORD", "123456");

    private static final DateTimeFormatter DB_NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 一次性测试库名；在上下文装配阶段（{@link DynamicPropertySource}）确定。 */
    private static volatile String databaseName;

    @Override
    protected Set<String> excludedTables() {
        return EXCLUDED_TABLES;
    }

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        createDatabase();

        registry.add("spring.datasource.url", MySqlAccountDeletionResidueTest::jdbcUrl);
        registry.add("spring.datasource.username", () -> ADMIN_USER);
        registry.add("spring.datasource.password", () -> ADMIN_PASSWORD);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");

        // 显式声明本测试依赖的契约，不依赖 profile 继承关系被后人改坏
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations",
                () -> "classpath:db/migration,classpath:db/migration-mysql");
        registry.add("spring.flyway.baseline-on-migrate", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @AfterAll
    static void dropDatabase() {
        String schema = databaseName;
        if (schema == null) {
            return;
        }
        if (!schema.matches("^travel_agent_it_\\d{14}(_[0-9a-f]{4})?$")) {
            System.out.println("[mysql-it] WARN 拒绝 DROP 非本测试命名的库: " + schema);
            return;
        }
        try (Connection connection = DriverManager.getConnection(serverUrl(), ADMIN_USER, ADMIN_PASSWORD);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + schema + "`");
            System.out.println("[mysql-it] 已 DROP 一次性库 " + schema + "（注销残留回归用后 DROP，不留证据库）");
        } catch (SQLException e) {
            System.out.println("[mysql-it] WARN 无法 DROP 一次性库 " + schema + "：" + e.getMessage()
                    + "（不影响测试结论；可手工执行 DROP DATABASE `" + schema + "`）");
        }
    }

    /** 失败信息直接带「连不上 / 认证失败 / 权限不足」的事实与环境变量名，而不是留一个看不懂的 Hikari 超时。 */
    private static void createDatabase() {
        String base = "travel_agent_it_" + LocalDateTime.now().format(DB_NAME_TIME);
        String candidate = base;
        try (Connection connection = DriverManager.getConnection(serverUrl(), ADMIN_USER, ADMIN_PASSWORD)) {
            // 同一秒并发跑两次时避免互相砸库：只追加后缀，绝不 DROP 别人的库
            for (int attempt = 0; attempt < 5 && schemaExists(connection, candidate); attempt++) {
                candidate = base + "_" + String.format("%04x", RANDOM.nextInt(0x10000));
            }
            if (schemaExists(connection, candidate)) {
                throw new IllegalStateException("无法获得唯一的一次性库名（连续 5 次重名）: " + candidate);
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE `" + candidate + "` "
                        + "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            }
            databaseName = candidate;
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "无法在 MySQL 实例 " + HOST + ":" + PORT + " 上创建一次性库。"
                            + "请确认实例已启动、MYSQL_IT_HOST/MYSQL_IT_PORT 正确、"
                            + "MYSQL_IT_USERNAME（" + ADMIN_USER + "）具备 CREATE DATABASE 权限。"
                            + "原始错误: " + e.getMessage(), e);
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
        return "jdbc:mysql://" + HOST + ":" + PORT + "/mysql"
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private static String jdbcUrl() {
        String name = databaseName;
        if (name == null) {
            throw new IllegalStateException("一次性库尚未创建：@DynamicPropertySource 未执行？");
        }
        return "jdbc:mysql://" + HOST + ":" + PORT + "/" + name
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true";
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
