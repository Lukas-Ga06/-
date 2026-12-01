package com.travel.agent.migration;

import org.springframework.test.context.DynamicPropertyRegistry;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * {@code MYSQL_IT} 用例共用的一次性库骨架：建库、数据源 URL、用后 DROP。
 *
 * <p>隔离边界：只操作 {@code travel_agent_it_<yyyyMMddHHmmss>} 命名空间（同秒重名追加 4 位十六进制后缀），
 * DROP 前按该命名规则二次校验，绝不触碰实例上的其他库。建库失败时直接把「连不上 / 认证失败 / 权限不足」
 * 的事实与环境变量名抛出，而不是留一个看不懂的 Hikari 超时。
 */
final class MySqlItDatabase {

    /** 目标实例；端口默认值由各用例按自己针对的实例给出（本机服务 3306 / 便携 8.4 实例 3307）。 */
    record Server(String host, String port, String user, String password) {

        static Server fromEnv(String defaultPort) {
            return new Server(env("MYSQL_IT_HOST", "127.0.0.1"), env("MYSQL_IT_PORT", defaultPort),
                    env("MYSQL_IT_USERNAME", "root"), env("MYSQL_IT_PASSWORD", "123456"));
        }

        String describe() {
            return host + ":" + port;
        }
    }

    private static final Pattern ONE_OFF_NAME = Pattern.compile("^travel_agent_it_\\d{14}(_[0-9a-f]{4})?$");
    private static final DateTimeFormatter DB_NAME_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 业务数据源的连接参数；管理员连接复用同一组，不开启 allowMultiQueries。 */
    private static final String OPTIONS =
            "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
                    + "&useSSL=false&allowPublicKeyRetrieval=true";

    private MySqlItDatabase() {
    }

    /** 建一个唯一的一次性库并返回库名（自开自关管理员连接）。 */
    static String create(Server server) {
        try (Connection connection = openAdminConnection(server)) {
            return create(connection);
        } catch (SQLException e) {
            throw new IllegalStateException(
                    "无法在 MySQL 实例 " + server.describe() + " 上创建一次性库。"
                            + "请确认实例已启动、MYSQL_IT_HOST/MYSQL_IT_PORT 正确、"
                            + "MYSQL_IT_USERNAME（" + server.user() + "）具备 CREATE DATABASE 权限。"
                            + "原始错误: " + e.getMessage(), e);
        }
    }

    /** 在给定的管理员连接上建一个唯一的一次性库并返回库名。 */
    static String create(Connection adminConnection) throws SQLException {
        String base = "travel_agent_it_" + LocalDateTime.now().format(DB_NAME_TIME);
        String candidate = base;
        // 同一秒并发跑两次时避免互相砸库：只追加后缀，绝不 DROP 别人的库
        for (int attempt = 0; attempt < 5 && schemaExists(adminConnection, candidate); attempt++) {
            candidate = base + "_" + String.format("%04x", RANDOM.nextInt(0x10000));
        }
        if (schemaExists(adminConnection, candidate)) {
            throw new IllegalStateException("无法获得唯一的一次性库名（连续 5 次重名）: " + candidate);
        }
        try (Statement statement = adminConnection.createStatement()) {
            statement.execute("CREATE DATABASE `" + candidate + "` "
                    + "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }
        return candidate;
    }

    /** 管理员连接（接到 mysql 系统库），供需要自建连接的用例使用。 */
    static Connection openAdminConnection(Server server) throws SQLException {
        return DriverManager.getConnection("jdbc:mysql://" + server.describe() + "/mysql" + OPTIONS,
                server.user(), server.password());
    }

    /** 指向一次性库的 JDBC URL（业务数据源用）。 */
    static String jdbcUrl(Server server, String database) {
        return "jdbc:mysql://" + server.describe() + "/" + database + OPTIONS;
    }

    /** 把 mysql profile 的数据源与 Flyway / Hibernate 契约指到一次性库上。 */
    static void registerDataSource(DynamicPropertyRegistry registry, Server server, String database) {
        registry.add("spring.datasource.url", () -> jdbcUrl(server, database));
        registry.add("spring.datasource.username", server::user);
        registry.add("spring.datasource.password", server::password);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        // 显式声明契约，不依赖 profile 继承关系被后人改坏
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.locations",
                () -> "classpath:db/migration,classpath:db/migration-mysql");
        registry.add("spring.flyway.baseline-on-migrate", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    /** 用后 DROP 一次性库；库名不符合命名规则时拒绝执行，失败只告警不掩盖测试结论。 */
    static void drop(Server server, String database) {
        if (!ONE_OFF_NAME.matcher(database).matches()) {
            System.out.println("[mysql-it] WARN 拒绝 DROP 非一次性库命名的库: " + database);
            return;
        }
        try (Connection connection = openAdminConnection(server);
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
            System.out.println("[mysql-it] 已 DROP 一次性库 " + database);
        } catch (SQLException e) {
            System.out.println("[mysql-it] WARN 无法 DROP 一次性库 " + database + "：" + e.getMessage()
                    + "（不影响测试结论；可手工执行 DROP DATABASE `" + database + "`）");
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

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
