package com.travel.agent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class MySqlConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
            .withUserConfiguration(MySqlDataSourceConfiguration.class)
            .withPropertyValues("spring.profiles.active=mysql");

    @Test
    void mysqlRequiresAnExplicitUsername() {
        runner.withPropertyValues("MYSQL_USERNAME=", "MYSQL_PASSWORD=fixture")
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "MySQL 账号不能为空，请设置 MYSQL_USERNAME"));
    }

    @Test
    void mysqlRequiresAnExplicitPassword() {
        runner.withPropertyValues("MYSQL_USERNAME=fixture", "MYSQL_PASSWORD=")
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "MySQL 密码不能为空，请设置 MYSQL_PASSWORD"));
    }

    @Test
    void mysqlProfileUsesVerifiedTlsAndBindsPoolSettings() {
        runner.withPropertyValues("MYSQL_USERNAME=fixture", "MYSQL_PASSWORD=fixture", "DB_POOL_MAX=18")
                .run(context -> {
                    HikariDataSource dataSource = context.getBean(HikariDataSource.class);
                    assertThat(dataSource.getJdbcUrl()).contains("sslMode=VERIFY_IDENTITY",
                            "allowPublicKeyRetrieval=false", "rewriteBatchedStatements=true",
                            "connectTimeout=5000", "socketTimeout=60000");
                    assertThat(dataSource.getMaximumPoolSize()).isEqualTo(18);
                    assertThat(dataSource.getMinimumIdle()).isEqualTo(5);
                });
    }
}
