package com.travel.agent.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 启动期配置体检：默认只告警、不抛异常（否则 docker compose / 集成测试直接起不来）；
 * 严格模式（SECURITY_FAIL_ON_INSECURE=true）在生产 profile 下才 fail-fast，且必须先打全所有违规项。
 * 同时验证 profile 识别：mysql/prod 视为生产，default/test 视为开发。
 */
class SecurityStartupGuardTest {

    private static SecurityStartupGuard guard(MockEnvironment environment,
                                              boolean h2ConsoleEnabled,
                                              boolean demoAccountEnabled,
                                              boolean cookieSecure) {
        return guard(environment, h2ConsoleEnabled, demoAccountEnabled, cookieSecure, false);
    }

    private static SecurityStartupGuard guard(MockEnvironment environment,
                                              boolean h2ConsoleEnabled,
                                              boolean demoAccountEnabled,
                                              boolean cookieSecure,
                                              boolean failOnInsecure) {
        SecurityStartupGuard guard = new SecurityStartupGuard(environment);
        ReflectionTestUtils.setField(guard, "h2ConsoleEnabled", h2ConsoleEnabled);
        ReflectionTestUtils.setField(guard, "demoAccountEnabled", demoAccountEnabled);
        ReflectionTestUtils.setField(guard, "cookieSecure", cookieSecure);
        ReflectionTestUtils.setField(guard, "failOnInsecure", failOnInsecure);
        return guard;
    }

    /**
     * 用例内自足的日志捕获。
     *
     * <p>全量 surefire 与 {@code @SpringBootTest}/{@code @DataJpaTest} 共用同一个 Logback LoggerContext：
     * 前序 Spring 测试按 {@code src/test/resources/application-test.yml} 的
     * {@code logging.level.com.travel.agent=warn} 把有效级别压到 WARN 且不会随上下文关闭回滚，
     * 于是本类 logger 的 INFO 通过行**根本不会发出**（单跑时默认级别才恰好是 INFO）。
     * 这里显式把被测 logger 抬到 INFO，并在 close 时恢复进入前的原值（可能是 null = 继承父级），
     * 不依赖外部状态、也不把 INFO 泄漏给后续用例。
     */
    private static final class LogCapture implements AutoCloseable {

        private final Logger logger;
        private final Level originalLevel;
        private final List<Appender<ILoggingEvent>> originalAppenders = new ArrayList<>();
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        private LogCapture(Class<?> loggerType) {
            this.logger = (Logger) LoggerFactory.getLogger(loggerType);
            this.originalLevel = logger.getLevel();
            Iterator<Appender<ILoggingEvent>> attached = logger.iteratorForAppenders();
            while (attached.hasNext()) {
                originalAppenders.add(attached.next());
            }
            logger.setLevel(Level.INFO);
            appender.start();
            logger.addAppender(appender);
        }

        static LogCapture of(Class<?> loggerType) {
            return new LogCapture(loggerType);
        }

        List<ILoggingEvent> events() {
            return List.copyOf(appender.list);
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            appender.stop();
            logger.setLevel(originalLevel);
            // 运行期间若有其它测试替换了 appender 列表，只恢复进入时已有的引用，不新增、不丢失
            for (Appender<ILoggingEvent> original : originalAppenders) {
                if (!isAttached(original)) {
                    logger.addAppender(original);
                }
            }
        }

        private boolean isAttached(Appender<ILoggingEvent> candidate) {
            Iterator<Appender<ILoggingEvent>> current = logger.iteratorForAppenders();
            while (current.hasNext()) {
                if (current.next() == candidate) {
                    return true;
                }
            }
            return false;
        }
    }

    @Test
    void productionProfileWithUnsafeDefaultsOnlyWarnsAndNeverThrows() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("mysql");
        SecurityStartupGuard guard = guard(environment, true, true, false);

        // 三项都不安全，但也只应 WARN：默认（非严格）绝不因为体检失败而阻止启动
        assertDoesNotThrow(guard::check);
    }

    @Test
    void strictModeOnProductionThrowsWithEveryViolationListed() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        SecurityStartupGuard guard = guard(environment, true, true, false, true);

        try (LogCapture logs = LogCapture.of(SecurityStartupGuard.class)) {
            IllegalStateException error = assertThrows(IllegalStateException.class, guard::check);
            String message = error.getMessage();
            // 一次看全：消息里必须带全部违规项与整改环境变量，不是只抛第一条
            assertTrue(message.contains("H2_CONSOLE_ENABLED=false"), message);
            assertTrue(message.contains("DEMO_ACCOUNT=false"), message);
            assertTrue(message.contains("COOKIE_SECURE=true"), message);
            assertTrue(message.contains("profile=[prod]"), message);
            assertTrue(message.contains("JWT_SECRET"), message);
            assertTrue(message.contains("4 项不安全配置"), message);

            List<ILoggingEvent> events = logs.events();
            assertFalse(events.isEmpty(), "拒绝启动前应至少记录 1 条 ERROR（0 条 = 日志被级别过滤，不是文案问题）");
            long errorLines = events.stream().filter(event -> event.getLevel() == Level.ERROR).count();
            assertEquals(4, errorLines, "每个违规项都应有独立 ERROR 行：" + events);
        }
    }

    @Test
    void strictModeOnCleanProductionLogsPassLineAndDoesNotThrow() {
        MockEnvironment environment = new MockEnvironment().withProperty("travel.jwt.secret", "fixture");
        environment.setActiveProfiles("mysql");
        SecurityStartupGuard guard = guard(environment, false, false, true, true);

        try (LogCapture logs = LogCapture.of(SecurityStartupGuard.class)) {
            assertDoesNotThrow(guard::check);
            List<ILoggingEvent> events = logs.events();
            assertFalse(events.isEmpty(), "应至少捕获 1 条通过行；0 条说明共享 LoggerContext 的有效级别把 INFO 过滤了");
            boolean passLine = events.stream().anyMatch(event -> event.getLevel() == Level.INFO
                    && event.getFormattedMessage().contains("[SECURITY] 生产配置体检通过"));
            assertTrue(passLine, "干净的生产配置应留下可证明的通过行：" + events);
            boolean anyWarn = events.stream().anyMatch(event -> event.getLevel() == Level.WARN);
            assertFalse(anyWarn, "干净的生产配置不应再有 [SECURITY] 告警：" + events);
        }
    }

    @Test
    void passLineIsStillCapturedWhenSharedLoggerLevelWasLoweredByEarlierSpringTests() {
        // 复现全量运行的顺序依赖：Spring 测试按 application-test.yml 把 com.travel.agent 压到 WARN 后不回滚，
        // 本用例证明捕获不依赖外部级别残留（回归用例：曾因此在 mvn clean verify 下 0 事件失败）
        Logger agentLogger = (Logger) LoggerFactory.getLogger("com.travel.agent");
        Level originalAgentLevel = agentLogger.getLevel();
        agentLogger.setLevel(Level.WARN);
        try {
            MockEnvironment environment = new MockEnvironment().withProperty("travel.jwt.secret", "fixture");
            environment.setActiveProfiles("prod");
            SecurityStartupGuard guard = guard(environment, false, false, true, true);

            try (LogCapture logs = LogCapture.of(SecurityStartupGuard.class)) {
                assertDoesNotThrow(guard::check);
                List<ILoggingEvent> events = logs.events();
                assertFalse(events.isEmpty(), "父级 logger=WARN 时 INFO 通过行仍应被捕获（0 条 = 级别恢复策略失效）");
                assertTrue(events.stream().anyMatch(event -> event.getLevel() == Level.INFO
                        && event.getFormattedMessage().contains("[SECURITY] 生产配置体检通过")), events.toString());
            }
        }
        finally {
            agentLogger.setLevel(originalAgentLevel);
        }
    }

    @Test
    void strictModeWithoutProductionProfileStaysQuiet() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        // 本地开发即使配置"不安全"、即使打开严格开关，也不该被阻断
        assertDoesNotThrow(() -> guard(environment, true, true, false, true).check());
    }

    @Test
    void prodProfileIsAlsoTreatedAsProduction() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        assertDoesNotThrow(() -> guard(environment, true, true, false).check());
    }

    @Test
    void devOrTestProfileStaysQuiet() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        assertDoesNotThrow(() -> guard(environment, true, true, false).check());

        MockEnvironment noProfile = new MockEnvironment();
        assertDoesNotThrow(() -> guard(noProfile, true, true, false).check());
    }

    @Test
    void profilePropertyFallbackIsRecognized() {
        // 某些启动方式只设置 spring.profiles.active 属性而 history 数组为空
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.profiles.active", "prod");
        assertDoesNotThrow(() -> guard(environment, true, true, false).check());
    }
}
