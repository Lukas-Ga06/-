package com.travel.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 交通对比的费用估算参数（{@code travel.transport.*}）。
 *
 * <p>这些是**估算**而不是实时结算：油耗随车型、油价随地区与日期都会变。因此展示时必须把参数
 * 一起带出来（{@link com.travel.agent.service.transport.TransportCostCalculator} 负责拼进
 * costDescription），不能把估算值当报价给用户。
 */
@Data
@Component
@ConfigurationProperties(prefix = "travel.transport")
public class TransportProperties {

    /** 百公里油耗（升），默认 7.5：普通家用车市区+高速混合口径 */
    private double fuelConsumptionPer100Km = 7.5;

    /** 油价（元/升），默认 8.0：92 号汽油参考价，按地区实际价格调整 */
    private double fuelPricePerLiter = 8.0;
}