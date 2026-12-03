package com.travel.agent;

import com.travel.agent.config.DataInitializer;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.User;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * demo 种子（9.3 E4）：3 个演示用户 + 60 条手工足迹（30 / 20 / 10）、15 省 30 城。
 *
 * <p>用独立内存库，避免与其它 {@code @SpringBootTest} 共享数据；断言对着 ApplicationRunner
 * 在上下文启动时跑的那一次种子，最后再手动调用一次验证幂等。禁用分支是纯单测（不起容器）。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "logging.level.com.travel.agent.config.DataInitializer=info")
class DataInitializerSeedTest {

    private static final String DB_URL =
            "jdbc:h2:mem:demo-seed-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB_URL);
    }

    @Autowired
    private DataInitializer dataInitializer;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private FootprintRepository footprintRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("启动即种入 3 用户 / 60 足迹（30-20-10）/ 15 省 30 城 / 字段全覆盖；再跑一次不重复")
    void seedIsCompleteAndIdempotent() {
        User demo = userRepository.findByUsername("demo").orElseThrow();
        User demo2 = userRepository.findByUsername("demo2").orElseThrow();
        User demo3 = userRepository.findByUsername("demo3").orElseThrow();

        assertThat(userRepository.count()).isEqualTo(3);
        assertThat(List.of(demo, demo2, demo3)).extracting(User::getNickname)
                .containsExactly("演示用户", "演示用户二号", "演示用户三号");
        assertThat(passwordEncoder.matches("demo123", demo.getPassword())).isTrue();
        assertThat(passwordEncoder.matches("demo123", demo2.getPassword())).isTrue();
        assertThat(passwordEncoder.matches("demo123", demo3.getPassword())).isTrue();

        assertThat(footprintRepository.count()).isEqualTo(60);
        assertThat(footprintRepository.countByUserId(demo.getId())).isEqualTo(30);
        assertThat(footprintRepository.countByUserId(demo2.getId())).isEqualTo(20);
        assertThat(footprintRepository.countByUserId(demo3.getId())).isEqualTo(10);

        List<Footprint> all = footprintRepository.findAll();
        assertThat(all).hasSize(60);
        assertThat(all).allSatisfy(row -> {
            assertThat(row.getSource()).isEqualTo(Footprint.SOURCE_MANUAL);
            assertThat(row.getDistrict()).isNotBlank();
            assertThat(row.getNote()).isNull();
            assertThat(row.getProvince()).isIn(Footprint.PROVINCES);
            assertThat(row.getTransportMode()).isIn(Footprint.TRANSPORT_MODES);
            assertThat(row.getCompanions()).isBetween(0, 3);
            assertThat(row.getStayDays()).isBetween(1, 5);
            assertThat(row.getLatitude()).isNotNull();
            assertThat(row.getLongitude()).isNotNull();
        });
        // demo（前 30 条）按城市顺序覆盖全部 30 城
        assertThat(all.stream().filter(row -> row.getUserId().equals(demo.getId()))
                .map(Footprint::getCityName).collect(Collectors.toSet())).hasSize(30);

        assertThat(all.stream().map(Footprint::getProvince).collect(Collectors.toSet())).hasSize(15);
        assertThat(all.stream().map(Footprint::getCityName).collect(Collectors.toSet())).hasSize(30);
        // V38 的 district 字段也要被种子覆盖：30 城各填真实区县，且不同区县足够多
        assertThat(all.stream().map(Footprint::getDistrict).filter(Objects::nonNull)
                .collect(Collectors.toSet())).hasSizeGreaterThanOrEqualTo(20);

        Map<String, Long> cityCountByProvince = all.stream().collect(Collectors.groupingBy(
                Footprint::getProvince,
                Collectors.collectingAndThen(
                        Collectors.mapping(Footprint::getCityName, Collectors.toSet()),
                        cities -> (long) cities.size())));
        assertThat(cityCountByProvince).hasSize(15)
                .containsEntry("浙江省", 10L)
                .containsEntry("四川省", 4L)
                .containsEntry("江苏省", 2L)
                .containsEntry("广东省", 2L)
                .containsEntry("云南省", 2L)
                .containsEntry("北京市", 1L)
                .containsEntry("上海市", 1L)
                .containsEntry("天津市", 1L)
                .containsEntry("重庆市", 1L)
                .containsEntry("福建省", 1L)
                .containsEntry("贵州省", 1L)
                .containsEntry("陕西省", 1L)
                .containsEntry("湖南省", 1L)
                .containsEntry("广西壮族自治区", 1L)
                .containsEntry("山东省", 1L);
        assertThat(cityCountByProvince.values().stream().filter(count -> count == 1L).count())
                .as("四档分布：单城省份 10 个")
                .isEqualTo(10);
        assertThat(cityCountByProvince.values()).contains(10L, 4L, 2L, 1L);

        assertThat(all.stream().map(Footprint::getTransportMode).collect(Collectors.toSet()))
                .isEqualTo(Footprint.TRANSPORT_MODES);
        assertThat(all.stream().map(Footprint::getCompanions).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(0, 1, 2, 3);
        assertThat(all.stream().map(Footprint::getStayDays).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(1, 2, 3, 4, 5);

        List<Footprint> withCost = all.stream().filter(row -> row.getPerCapitaCost() != null).toList();
        assertThat(withCost).hasSize(40);
        assertThat(all.stream().filter(row -> row.getPerCapitaCost() == null).count()).isEqualTo(20);
        BigDecimal min = withCost.stream().map(Footprint::getPerCapitaCost)
                .min(Comparator.naturalOrder()).orElseThrow();
        BigDecimal max = withCost.stream().map(Footprint::getPerCapitaCost)
                .max(Comparator.naturalOrder()).orElseThrow();
        // 口径是 80~2000 元的区间；公式 (i * 37) % 1921 在 i < 60 下取不到 0 / 1920，实际样本为 83~1930
        assertThat(min).isEqualByComparingTo("83.00");
        assertThat(max).isEqualByComparingTo("1930.00");
        assertThat(withCost).allSatisfy(row -> {
            assertThat(row.getPerCapitaCost()).isBetween(new BigDecimal("80"), new BigDecimal("2000"));
            assertThat(row.getPerCapitaCost().scale()).isEqualTo(2);
        });

        Set<Integer> yearMonths = all.stream()
                .map(row -> row.getVisitedAt().getYear() * 100 + row.getVisitedAt().getMonthValue())
                .collect(Collectors.toSet());
        assertThat(yearMonths).hasSize(48);
        OptionalInt minYear = all.stream().mapToInt(row -> row.getVisitedAt().getYear()).min();
        OptionalInt maxYear = all.stream().mapToInt(row -> row.getVisitedAt().getYear()).max();
        assertThat(minYear).hasValue(2023);
        assertThat(maxYear).hasValue(2026);

        dataInitializer.run(new DefaultApplicationArguments(new String[0]));
        assertThat(userRepository.count()).isEqualTo(3);
        assertThat(footprintRepository.count()).isEqualTo(60);
        assertThat(footprintRepository.countByUserId(demo.getId())).isEqualTo(30);
        assertThat(footprintRepository.countByUserId(demo2.getId())).isEqualTo(20);
        assertThat(footprintRepository.countByUserId(demo3.getId())).isEqualTo(10);
    }

    @Test
    @DisplayName("travel.demo-account.enabled=false：不读不写、不编码密码")
    void disabledSkipsEverything() {
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        FootprintRepository footprints = mock(FootprintRepository.class);
        DataInitializer initializer = new DataInitializer(users, encoder, footprints);
        ReflectionTestUtils.setField(initializer, "enabled", false);

        initializer.run(new DefaultApplicationArguments(new String[0]));

        verifyNoInteractions(users, encoder, footprints);
    }
}