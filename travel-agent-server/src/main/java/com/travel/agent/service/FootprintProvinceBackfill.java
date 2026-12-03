package com.travel.agent.service;

import com.travel.agent.entity.Footprint;
import com.travel.agent.repository.FootprintRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 存量足迹的省份回填：启动时按城市白名单补齐 province，只补空值、不覆盖用户已填的值。
 *
 * <p>为什么是启动 Runner 而不是 Flyway 脚本：城市 → 省份是应用侧参照数据（随白名单演进），
 * 不是 schema 变更；且只查 {@code province IS NULL}，回填过的行不再命中，重复启动无副作用。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class FootprintProvinceBackfill implements ApplicationRunner {

    private final FootprintRepository footprintRepository;
    private final CityProvinceResolver cityProvinceResolver;

    /**
     * 回填失败只降级：存量省份缺失不该把应用启动打失败，记 error 后照常启动。
     */
    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = backfill();
            if (updated > 0) {
                log.info("足迹省份回填完成：更新 {} 条", updated);
            }
        } catch (RuntimeException e) {
            log.error("足迹省份回填失败，应用继续启动", e);
        }
    }

    /** 返回实际写入的行数；解析不出省份的行保持 NULL（不猜），下次启动还会再看一次 */
    int backfill() {
        List<Footprint> pending = footprintRepository.findByProvinceIsNull();
        if (pending.isEmpty()) {
            return 0;
        }
        List<Footprint> resolved = new ArrayList<>();
        for (Footprint footprint : pending) {
            String province = cityProvinceResolver.resolve(footprint.getCityName());
            if (province != null) {
                footprint.setProvince(province);
                resolved.add(footprint);
            }
        }
        if (resolved.isEmpty()) {
            return 0;
        }
        footprintRepository.saveAll(resolved);
        return resolved.size();
    }
}