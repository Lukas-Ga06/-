package com.travel.agent.migration;

import com.travel.agent.entity.AgentRun;
import com.travel.agent.service.AgentTraceService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "MYSQL_IT", matches = "true")
@ActiveProfiles("mysql")
@SpringBootTest(properties = {
    "travel.llm.enabled=false",
    "travel.llm.model-probe-enabled=false",
    "travel.embedding.enabled=false",
    "spring.datasource.hikari.connection-timeout=2000"
})
class MySqlConnectionPoolStressTest {

    private static final MySqlItDatabase.Server SERVER = MySqlItDatabase.Server.fromEnv("3306");
    private static String database;
    private static final String INSERT_MEMO = "INSERT INTO memo (user_id, content, done) VALUES (?, ?, ?)";

    @Autowired
    private HikariDataSource dataSource;
    @Autowired
    private AgentTraceService traces;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        database = MySqlItDatabase.create(SERVER);
        MySqlItDatabase.registerDataSource(registry, SERVER, database);
    }

    @AfterAll
    static void cleanUp() {
        if (database != null) {
            MySqlItDatabase.drop(SERVER, database);
        }
    }

    @Test
    void twelveOuterTransactionsCanAllWriteIndependentTraces() throws Exception {
        int concurrent = 12;
        long userId = 42L;
        CyclicBarrier activeOuterTransactions = new CyclicBarrier(concurrent);
        ExecutorService workers = Executors.newFixedThreadPool(concurrent);
        List<Future<AgentRun>> results = new ArrayList<>();
        try {
            for (int i = 0; i < concurrent; i++) {
                results.add(workers.submit(() -> new TransactionTemplate(transactionManager).execute(status -> {
                    jdbc.update(INSERT_MEMO, userId, "pool-parallel", false);
                    awaitAll(activeOuterTransactions);
                    return traces.startRun(userId, null, "pool-parallel");
                })));
            }
            for (Future<AgentRun> result : results) {
                assertThat(result.get(25, TimeUnit.SECONDS)).isNotNull();
            }
        } finally {
            workers.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM memo WHERE user_id = ?", Integer.class, userId))
                .isEqualTo(concurrent);
        assertThat(dataSource.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    @Test
    void connectionExhaustionDegradesTracingAndPoolRecovers() {
        List<Connection> held = new ArrayList<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.update(INSERT_MEMO, 43L, "pool-saturated", false);
            try {
                for (int i = 1; i < dataSource.getMaximumPoolSize(); i++) {
                    held.add(dataSource.getConnection());
                }
                assertThatThrownBy(dataSource::getConnection).isInstanceOf(SQLException.class);
                assertThat(traces.startRun(43L, null, "pool-saturated")).isNull();
            } catch (SQLException e) {
                throw new IllegalStateException("未能构造连接池饱和场景", e);
            } finally {
                held.forEach(MySqlConnectionPoolStressTest::release);
            }
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM memo WHERE user_id = ?", Integer.class, 43L))
                .isEqualTo(1);
        assertThat(traces.startRun(43L, null, "pool-recovered")).isNotNull();
        assertThat(dataSource.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    private static void awaitAll(CyclicBarrier barrier) {
        try {
            barrier.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("并发连接测试被中断", e);
        } catch (Exception e) {
            throw new IllegalStateException("事务未同时获取外层连接", e);
        }
    }

    private static void release(Connection connection) {
        try {
            connection.close();
        } catch (SQLException e) {
            throw new IllegalStateException("归还测试连接失败", e);
        }
    }
}
