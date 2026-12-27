package com.travel.agent.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 启动期配置体检：把"默认配置安全"变成可见的告警，并允许生产显式要求 fail-fast。
 *
 * <p>背景：H2 控制台（sa 空密码）、demo/demo123 演示账号、cookie-secure=false 这三项在本地开发很顺手，
 * 但一旦随默认配置上生产就是"匿名读写全库 / 公开弱口令 / 登录态明文传输"。
 *
 * <p>策略：默认**只 WARN，不抛异常**——抛异常会让 docker compose 快速体验与集成测试直接起不来，
 * 反而促使运维关掉这项检查。生产模板把 {@code SECURITY_FAIL_ON_INSECURE} 设为 true 时，
 * 先逐条 ERROR 打出全部违规项，再一次性抛 {@link IllegalStateException}（运维要一次看全，不是只看第一条）；
 * 无违规时打一条 INFO 通过行，让"启动日志无生产告警"可被证明。
 * 默认（H2/test）profile 只输出 debug，避免正常开发被噪音淹没。
 *
 * <p>注意边界：LLM/高德/MCP/S3 缺 Key 属于**有意的能力降级**（不阻断启动，状态接口如实报未配置），
 * 与本类检查的"不安全配置"是两回事，不要混进 fail-fast。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityStartupGuard implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SecurityStartupGuard.class);

    /** 触发"生产告警"的 profile 关键字：mysql 与 prod 都属于对外部署形态 */
    private static final String[] PRODUCTION_PROFILE_HINTS = {"mysql", "prod"};

    private final Environment environment;

    @Value("${spring.h2.console.enabled:false}")
    private boolean h2ConsoleEnabled;

    @Value("${travel.demo-account.enabled:true}")
    private boolean demoAccountEnabled;

    @Value("${travel.jwt.cookie-secure:false}")
    private boolean cookieSecure;

    /**
     * 严格模式开关：@Value 不做 relaxed binding，嵌套占位符让
     * 配置键 {@code travel.security.fail-on-insecure} 与环境变量 {@code SECURITY_FAIL_ON_INSECURE} 都生效。
     */
    @Value("${travel.security.fail-on-insecure:${SECURITY_FAIL_ON_INSECURE:false}}")
    private boolean failOnInsecure;

    public SecurityStartupGuard(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        check();
    }

    /** 可单独调用，便于测试 */
    public void check() {
        String[] activeProfiles = activeProfiles();
        boolean production = isProduction(activeProfiles);
        if (!production) {
            log.debug("配置体检：非生产 profile（active={}），H2 控制台={}，demo 账号={}，cookie-secure={}，fail-on-insecure={}",
                    Arrays.toString(activeProfiles), h2ConsoleEnabled, demoAccountEnabled, cookieSecure, failOnInsecure);
            return;
        }
        String profileText = Arrays.toString(activeProfiles);
        List<String> violations = new ArrayList<>();
        if (h2ConsoleEnabled) {
            violations.add("H2 控制台未关闭（应设 H2_CONSOLE_ENABLED=false）："
                    + "控制台以 sa 空密码直连数据库，暴露即等于匿名读写全库");
        }
        if (demoAccountEnabled) {
            violations.add("demo 账号未关闭（应设 DEMO_ACCOUNT=false）："
                    + "demo/demo123 是公开弱口令，公网可被直接登录");
        }
        if (!cookieSecure) {
            violations.add("cookie-secure=false（HTTPS 部署应设 COOKIE_SECURE=true）："
                    + "登录 Cookie 无 Secure 属性，http 下可被嗅探");
        }
        if (!StringUtils.hasText(environment.getProperty("travel.jwt.secret"))) {
            violations.add("缺少 JWT_SECRET，重启后全部登录态将失效");
        }

        if (!failOnInsecure) {
            for (String violation : violations) {
                log.warn("[SECURITY] 生产 profile {} 下{}", profileText, violation);
            }
            return;
        }
        if (violations.isEmpty()) {
            log.info("[SECURITY] 生产配置体检通过：demo 账号关闭 / Cookie Secure / H2 控制台关闭 / JWT 密钥已提供（profile={}）",
                    profileText);
            return;
        }
        for (String violation : violations) {
            log.error("[SECURITY] 生产 profile {} 下{}", profileText, violation);
        }
        throw new IllegalStateException("生产配置体检失败（profile=" + profileText + "，共 " + violations.size()
                + " 项不安全配置，已逐条记录 ERROR）：" + String.join("；", violations)
                + "。整改后重启；本地/体验环境可设 SECURITY_FAIL_ON_INSECURE=false 退回告警模式");
    }

    private String[] activeProfiles() {
        String[] active = environment.getActiveProfiles();
        if (active.length > 0) {
            return active;
        }
        // 某些启动方式（直接 -Dspring.profiles.active）只设置属性而非 profile 数组
        String property = environment.getProperty("spring.profiles.active", "");
        return property.isBlank() ? new String[0] : property.split(",");
    }

    private static boolean isProduction(String[] profiles) {
        for (String profile : profiles) {
            if (profile == null) {
                continue;
            }
            String normalized = profile.trim().toLowerCase(Locale.ROOT);
            for (String hint : PRODUCTION_PROFILE_HINTS) {
                if (normalized.contains(hint)) {
                    return true;
                }
            }
        }
        return false;
    }
}
