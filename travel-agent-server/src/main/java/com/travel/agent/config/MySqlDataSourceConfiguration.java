package com.travel.agent.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.util.StringUtils;

@Profile("mysql")
@Configuration(proxyBeanMethods = false)
public class MySqlDataSourceConfiguration {

    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource dataSource(DataSourceProperties properties) {
        if (!StringUtils.hasText(properties.getUsername())) {
            throw new IllegalStateException("MySQL 账号不能为空，请设置 MYSQL_USERNAME");
        }
        if (!StringUtils.hasText(properties.getPassword())) {
            throw new IllegalStateException("MySQL 密码不能为空，请设置 MYSQL_PASSWORD");
        }
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }
}
