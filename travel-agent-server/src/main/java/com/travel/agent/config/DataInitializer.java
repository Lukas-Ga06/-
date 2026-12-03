package com.travel.agent.config;

import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.User;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 初始化演示账号与演示足迹（travel.demo-account.enabled=false 可关闭，生产部署建议关闭）。
 *
 * <p>demo / demo2 / demo3 三个账号密码同为 demo123，昵称区分；账号已存在时沿用，不覆盖已有密码或昵称。
 * 每个用户只在自己足迹数为 0 时写入演示足迹，因此重复启动不会重复插入。60 条足迹按 30 / 20 / 10
 * 分配，全部是手工记录（source=manual），不带行程、照片或日记：演示数据只满足列表、地图与年度小结的展示需要。
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DataInitializer implements ApplicationRunner {

    private static final String DEMO_PASSWORD = "demo123";
    private static final int TOTAL_FOOTPRINTS = 60;

    /** 30 城演示足迹：省份用 {@link Footprint#PROVINCES} 的全称逐字对齐，区县取景点所在行政区的全称，坐标取城市中心 */
    private static final List<CitySeed> CITY_SEEDS = List.of(
            new CitySeed("浙江省", "杭州", "西湖区", "西湖", 30.2741, 120.1551),
            new CitySeed("浙江省", "宁波", "鄞州区", "东钱湖", 29.8683, 121.5440),
            new CitySeed("浙江省", "温州", "乐清市", "雁荡山", 27.9938, 120.6994),
            new CitySeed("浙江省", "绍兴", "越城区", "鲁迅故里", 30.0303, 120.5802),
            new CitySeed("浙江省", "嘉兴", "南湖区", "南湖", 30.7522, 120.7550),
            new CitySeed("浙江省", "湖州", "吴兴区", "太湖", 30.8703, 120.0933),
            new CitySeed("浙江省", "金华", "东阳市", "横店影视城", 29.0792, 119.6474),
            new CitySeed("浙江省", "台州", "仙居县", "神仙居", 28.6564, 121.4208),
            new CitySeed("浙江省", "丽水", "莲都区", "古堰画乡", 28.4672, 119.9229),
            new CitySeed("浙江省", "舟山", "普陀区", "普陀山", 29.9853, 122.2072),
            new CitySeed("四川省", "成都", "青羊区", "宽窄巷子", 30.5728, 104.0668),
            new CitySeed("四川省", "乐山", "市中区", "乐山大佛", 29.5521, 103.7656),
            new CitySeed("四川省", "绵阳", "游仙区", "越王楼", 31.4675, 104.6796),
            new CitySeed("四川省", "宜宾", "长宁县", "蜀南竹海", 28.7602, 104.6308),
            new CitySeed("江苏省", "南京", "玄武区", "中山陵", 32.0603, 118.7969),
            new CitySeed("江苏省", "苏州", "姑苏区", "拙政园", 31.2989, 120.5853),
            new CitySeed("广东省", "广州", "海珠区", "广州塔", 23.1291, 113.2644),
            new CitySeed("广东省", "深圳", "南山区", "深圳湾", 22.5431, 114.0579),
            new CitySeed("云南省", "昆明", "西山区", "滇池", 24.8801, 102.8329),
            new CitySeed("云南省", "大理", "大理市", "洱海", 25.6065, 100.2676),
            new CitySeed("北京市", "北京", "东城区", "故宫", 39.9042, 116.4074),
            new CitySeed("上海市", "上海", "黄浦区", "外滩", 31.2304, 121.4737),
            new CitySeed("天津市", "天津", "和平区", "五大道", 39.0842, 117.2009),
            new CitySeed("重庆市", "重庆", "渝中区", "洪崖洞", 29.5630, 106.5516),
            new CitySeed("福建省", "厦门", "思明区", "鼓浪屿", 24.4798, 118.0894),
            new CitySeed("贵州省", "贵阳", "南明区", "甲秀楼", 26.6470, 106.6302),
            new CitySeed("陕西省", "西安", "临潼区", "兵马俑", 34.3416, 108.9398),
            new CitySeed("湖南省", "长沙", "岳麓区", "橘子洲", 28.2282, 112.9388),
            new CitySeed("广西壮族自治区", "桂林", "象山区", "漓江", 25.2736, 110.2900),
            new CitySeed("山东省", "青岛", "市南区", "栈桥", 36.0671, 120.3826));

    /** 三个演示账号各自覆盖的全局下标区间：demo 按顺序覆盖全部 30 城，demo2 / demo3 按步长 7 抽样 */
    private static final List<DemoUser> DEMO_USERS = List.of(
            new DemoUser("demo", "演示用户", 0, 30),
            new DemoUser("demo2", "演示用户二号", 30, 50),
            new DemoUser("demo3", "演示用户三号", 50, 60));

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final FootprintRepository footprintRepository;

    /** 生产部署设 DEMO_ACCOUNT=false 关闭公开弱密码账号 */
    @Value("${travel.demo-account.enabled:true}")
    private boolean enabled;

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("演示账号已禁用（travel.demo-account.enabled=false）");
            return;
        }
        List<Footprint> pending = new ArrayList<>(TOTAL_FOOTPRINTS);
        for (DemoUser demoUser : DEMO_USERS) {
            Long userId = ensureUser(demoUser.username(), demoUser.nickname());
            long existing = footprintRepository.countByUserId(userId);
            if (existing > 0) {
                log.info("演示足迹跳过：用户 {} 已有 {} 条", demoUser.username(), existing);
                continue;
            }
            List<Footprint> rows = buildFootprints(userId, demoUser.from(), demoUser.to());
            pending.addAll(rows);
            log.info("演示足迹准备写入：用户 {} {} 条", demoUser.username(), rows.size());
        }
        if (pending.isEmpty()) {
            return;
        }
        // 一次性写入同一个事务：避免中途失败留下半截种子
        footprintRepository.saveAll(pending);
        log.info("演示足迹已写入：共 {} 条", pending.size());
    }

    private Long ensureUser(String username, String nickname) {
        Optional<User> existing = userRepository.findByUsername(username);
        if (existing.isPresent()) {
            return existing.get().getId();
        }
        User saved = userRepository.save(User.builder()
                .username(username)
                .password(passwordEncoder.encode(DEMO_PASSWORD))
                .nickname(nickname)
                .build());
        log.info("已创建演示账号: {} / {}", username, DEMO_PASSWORD);
        return saved.getId();
    }

    private List<Footprint> buildFootprints(Long userId, int from, int to) {
        List<String> transports = List.copyOf(Footprint.TRANSPORT_MODES);
        List<Footprint> rows = new ArrayList<>(to - from);
        for (int i = from; i < to; i++) {
            CitySeed city = CITY_SEEDS.get(cityIndex(i));
            rows.add(Footprint.builder()
                    .userId(userId)
                    .cityName(city.city())
                    .placeName(city.place())
                    .province(city.province())
                    .district(city.district())
                    .latitude(city.latitude())
                    .longitude(city.longitude())
                    .visitedAt(visitedAt(i))
                    .transportMode(transports.get(i % transports.size()))
                    .companions(i % 4)
                    .stayDays(1 + i % 5)
                    .perCapitaCost(perCapitaCost(i))
                    .source(Footprint.SOURCE_MANUAL)
                    .build());
        }
        return rows;
    }

    /** 前 30 条按城市顺序覆盖 30 城；之后的用户用步长 7 抽样，避免 60 条全挤在同几座城 */
    private static int cityIndex(int i) {
        return i < CITY_SEEDS.size() ? i : (i * 7) % CITY_SEEDS.size();
    }

    /** 前 48 条覆盖 2023-01 ~ 2026-12 的 48 个月，其余按下标模数落回这四年 */
    private static LocalDateTime visitedAt(int i) {
        int year;
        int month;
        if (i < 48) {
            year = 2023 + i / 12;
            month = i % 12 + 1;
        } else {
            year = 2023 + i % 4;
            month = (i * 5) % 12 + 1;
        }
        int day = 1 + (i * 7) % 27;
        int hour = 8 + i % 12;
        int minute = (i * 13) % 60;
        return LocalDateTime.of(year, month, day, hour, minute);
    }

    /** 每三条留一条未填花费（NULL 展示）；非空值落在 80~2000 元的设计区间内 */
    private static BigDecimal perCapitaCost(int i) {
        if (i % 3 == 0) {
            return null;
        }
        return BigDecimal.valueOf(80 + (i * 37) % 1921).setScale(2);
    }

    private record CitySeed(String province, String city, String district, String place,
                            double latitude, double longitude) {
    }

    private record DemoUser(String username, String nickname, int from, int to) {
    }
}