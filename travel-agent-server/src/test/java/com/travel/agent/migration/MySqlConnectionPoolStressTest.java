package com.travel.agent.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.FootprintTransferDtos;
import com.travel.agent.entity.AgentRun;
import com.travel.agent.entity.User;
import com.travel.agent.repository.UserRepository;
import com.travel.agent.service.AgentTraceService;
import com.travel.agent.service.FootprintTransferService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.scheduling.support.NoOpTaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@EnabledIfEnvironmentVariable(named = "MYSQL_IT", matches = "true")
@ActiveProfiles("mysql")
// 活跃连接数是全池快照，隔离定时轮询，避免后台任务在压测归还连接时借走连接。
@Import(NoOpTaskScheduler.class)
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
    @Autowired
    private UserRepository users;
    @Autowired
    private FootprintTransferService footprints;
    @Autowired
    private ObjectMapper mapper;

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

    @Test
    void fiveThousandRowImportAndTwentyReadersShareThePool() throws Exception {
        User user = users.save(User.builder().username("mysql-it-mixed-pool").password("fixture").build());
        int rows = 5000;
        int readers = 20;
        var file = footprintFile(user, rows);
        long userId = user.getId();
        jdbc.update(INSERT_MEMO, userId, "pool-read-fixture", false);
        CyclicBarrier start = new CyclicBarrier(readers + 1);
        CountDownLatch importDone = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(readers + 1);
        List<Future<Integer>> queries = new ArrayList<>();
        long started = System.nanoTime();
        try {
            for (int i = 0; i < readers; i++) {
                queries.add(workers.submit(() -> {
                    awaitAll(start);
                    int count = 0;
                    do {
                        Integer memos = jdbc.queryForObject("SELECT COUNT(*) FROM memo WHERE user_id = ?",
                                Integer.class, userId);
                        assertThat(memos).isEqualTo(1);
                        count++;
                    } while (!importDone.await(10, TimeUnit.MILLISECONDS));
                    return count;
                }));
            }
            var importResult = workers.submit(() -> {
                awaitAll(start);
                try {
                    return footprints.importFile(user, file, FootprintTransferService.MODE_OVERWRITE);
                } finally {
                    importDone.countDown();
                }
            });
            var report = importResult.get(45, TimeUnit.SECONDS);
            assertThat(report.getCreated()).isEqualTo(rows);
            assertThat(report.getErrors()).isEmpty();
            int readCount = 0;
            for (Future<Integer> read : queries) {
                readCount += read.get(5, TimeUnit.SECONDS);
            }
            assertThat(readCount).isGreaterThan(readers);
            System.out.printf("[mysql-pool-it] importRows=%d readers=%d reads=%d elapsedMs=%d%n",
                    rows, readers, readCount, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        } finally {
            importDone.countDown();
            workers.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM footprint WHERE user_id = ?", Integer.class, userId))
                .isEqualTo(rows);
        assertThat(dataSource.getHikariPoolMXBean().getActiveConnections()).isZero();
    }

    private MockMultipartFile footprintFile(User user, int rows) throws Exception {
        LocalDateTime visitStart = LocalDateTime.of(2024, 1, 1, 0, 0);
        var bundle = FootprintTransferDtos.ExportBundle.builder()
                .formatVersion(FootprintTransferDtos.FORMAT_VERSION)
                .username(user.getUsername())
                .count(rows)
                .footprints(IntStream.range(0, rows).mapToObj(index -> FootprintTransferDtos.ExportRow.builder()
                        .placeName("并发测试地点").visitedAt(visitStart.plusMinutes(index).toString())
                        .tags(List.of("并发测试")).build()).toList())
                .build();
        return new MockMultipartFile("file", "pool-import.json", "application/json", mapper.writeValueAsBytes(bundle));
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
