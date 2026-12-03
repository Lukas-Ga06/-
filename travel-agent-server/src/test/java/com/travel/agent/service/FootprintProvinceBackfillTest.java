package com.travel.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.Footprint;
import com.travel.agent.repository.FootprintRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 存量省份回填：只补能确定省份的行，未知城市保持 NULL；重复运行不重复写库，失败不阻断启动。
 */
class FootprintProvinceBackfillTest {

    private final FootprintRepository footprintRepository = mock(FootprintRepository.class);
    private final FootprintProvinceBackfill backfill =
            new FootprintProvinceBackfill(footprintRepository, resolver());

    private static CityProvinceResolver resolver() {
        CityProvinceResolver resolver = new CityProvinceResolver(new ObjectMapper());
        resolver.load();
        return resolver;
    }

    private static Footprint footprint(String cityName) {
        return Footprint.builder()
                .userId(1L)
                .cityName(cityName)
                .placeName("某个地点")
                .visitedAt(LocalDateTime.of(2026, 5, 1, 9, 0))
                .source(Footprint.SOURCE_MANUAL)
                .build();
    }

    @Test
    @DisplayName("只补能解析的城市；未知城市保持 NULL，二次运行不再写库")
    void backfillsOnlyResolvableRowsAndIsIdempotent() {
        Footprint known = footprint("北京");
        Footprint unknown = footprint("古镇");
        // 回填后的行不再满足 province IS NULL：第二次查询只会看到解析不出的那条
        when(footprintRepository.findByProvinceIsNull())
                .thenReturn(List.of(known, unknown), List.of(unknown));

        assertThat(backfill.backfill()).isEqualTo(1);
        assertThat(known.getProvince()).isEqualTo("北京市");
        assertThat(unknown.getProvince()).isNull();
        verify(footprintRepository).saveAll(List.of(known));

        assertThat(backfill.backfill()).isZero();
        verify(footprintRepository, times(1)).saveAll(any());
    }

    @Test
    @DisplayName("回填异常只降级：run 不抛出，应用启动不被回填打失败")
    void failuresAreLoggedInsteadOfThrown() {
        when(footprintRepository.findByProvinceIsNull()).thenThrow(new IllegalStateException("boom"));
        assertThatCode(() -> backfill.run(null)).doesNotThrowAnyException();
    }
}