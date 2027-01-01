package com.travel.agent.migration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.FootprintTransferDtos;
import com.travel.agent.entity.User;
import com.travel.agent.repository.UserRepository;
import com.travel.agent.service.FootprintTransferService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 真实 MySQL 上的足迹导入导出往返回归：5000 行 JSON 是否真的能「导入 → 预览 → 导出 → 覆盖回导」
 * 而内容不丢、不重、不新增照片、不重复建标签。
 *
 * <p>这个测试回答 H2 单测回答不了的问题：{@code FootprintTransferApiTest} 证明的是语义，不是
 * 真实 MySQL 的容量与方言行为（MB 级 JSON、5000 行、VARCHAR(500) 里的 emoji、utf8mb4 排序规则、
 * DECIMAL 回读、真实事务里的 5000 次写）。本类把 {@code docs/ACCEPTANCE.md} §4 的一次性手工实跑
 * 固化成可重跑证据：同一份确定性数据（每行带照片元数据，JSON 约 3.5MB，仍压在 10MB 上限内），
 * 第一次 overwrite 全新建 5000 行；同一文件 dryrun 全程
 * skipped=5000 且不写库；导出 JSON 里照片元数据仍在；把导出字节再 overwrite 回去全部命中
 * updated=5000，库内仍是 5000 行、照片仍是 1 行、标签绑定仍是 5000 行。
 *
 * <p><b>启用方式</b>：{@code MYSQL_IT=true} 才执行；普通 {@code mvn test} 下按设计跳过
 * （skipped，不是失败）。本类名以 {@code Test} 结尾，surefire 默认 includes 能收到它。
 *
 * <p><b>隔离方式</b>：上下文启动前用管理员 JDBC 连接在目标实例上创建一次性库
 * {@code travel_agent_it_<yyyyMMddHHmmss>}（同秒重名追加 4 位十六进制后缀），
 * {@code mysql} profile + {@link DynamicPropertySource} 把数据源指过去；<b>类结束 DROP 本类
 * 创建的库</b>（与 {@link MySqlFlywayMigrationTest} 保留证据库的口径不同：往返测试的数据可由
 * 测试本身重建，不需要留库）。只操作 {@code travel_agent_*} 命名空间，绝不触碰实例上的其他库。
 *
 * <p><b>环境变量</b>：{@code MYSQL_IT_HOST}（默认 {@code 127.0.0.1}）、
 * {@code MYSQL_IT_PORT}（默认 {@code 3306}，本机 MySQL 服务；便携实例用 3307 覆盖）、
 * {@code MYSQL_IT_USERNAME} / {@code MYSQL_IT_PASSWORD}（默认 {@code root}/{@code 123456}，
 * 需要 CREATE DATABASE 与 DROP 权限）。
 *
 * <p><b>数据确定性</b>：{@code visitedAt} 从 2020-01-01T00:00:00 起每行 +37 秒（秒级唯一，
 * 匹配键因此天然一一对应）；城市/省份/交通方式取自合法取值集合；每个足迹带 1 个标签
 * （词表 12 个）；每行都带 photos 元数据，用来证明导入侧确实忽略照片。边界行覆盖：
 * 500 字符（含 emoji）备注、纯 emoji 备注、{@code stayDays/companions/perCapitaCost}
 * 全为 null、以及带非零秒的 {@code visited_at}。
 */
@EnabledIfEnvironmentVariable(named = "MYSQL_IT", matches = "true")
@SpringBootTest
@ActiveProfiles("mysql")
// Spring 会缓存测试上下文，避免后台轮询在 @AfterAll 删库后继续访问临时库。
@Import(NoOpTaskScheduler.class)
class MySqlFootprintTransferRoundTripTest {

    /** 单次导入上限 5000 行：正好压在边界上。 */
    private static final int ROWS = 5000;

    /** 测试用户（一次性库内唯一，service 只用 id / username）。 */
    private static final String USERNAME = "mysql-it-roundtrip";

    private static final LocalDateTime BASE_VISITED_AT = LocalDateTime.of(2020, 1, 1, 0, 0, 0);
    private static final long VISITED_AT_STEP_SECONDS = 37L;
    private static final DateTimeFormatter VISITED_AT_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** 边界行下标：与种子数据的分支一一对应。 */
    private static final int ROW_FULL_NOTE = 0;
    private static final int ROW_EMOJI_NOTE = 1;
    private static final int ROW_NULL_FIELDS = 2;
    private static final int ROW_WITH_SECONDS = 4;

    /** 标签词表：12 个名字，每行取 1 个 → tag 行数 12、footprint_tag 绑定数 5000。 */
    private static final List<String> TAGS = List.of(
            "蜜月", "带娃", "出差", "周末", "美食", "徒步",
            "摄影", "自驾", "海岛", "古镇", "夜游", "避暑");

    private static final List<City> CITIES = List.of(
            new City("北京市", "北京市"),
            new City("上海市", "上海市"),
            new City("杭州市", "浙江省"),
            new City("成都市", "四川省"),
            new City("广州市", "广东省"),
            new City("西安市", "陕西省"),
            new City("厦门市", "福建省"),
            new City("昆明市", "云南省"),
            new City("南京市", "江苏省"),
            new City("重庆市", "重庆市"));

    private static final List<String> TRANSPORT_MODES = List.of(
            "flight", "train", "drive", "bus", "ship", "walk", "other");

    /** 恰好 500 个 UTF-16 码元，且以 emoji 收尾：Java 侧 @Size(max=500) 与 MySQL VARCHAR(500) 都压在边界上。 */
    private static final String FULL_LENGTH_NOTE = fullLengthNote();

    private static final String EMOJI_NOTE = "🌍🏔✈️🍜📷🚄🌅🏖️";

    /** 测试里手工插入的唯一条足迹照片（导入/导出都只搬元数据，不搬文件）。 */
    private static final String PHOTO_STORED_NAME = "footprints/mysql-it/seed-photo-0.jpg";
    private static final String PHOTO_ORIGINAL_NAME = "原图-0.jpg";
    private static final String PHOTO_CONTENT_TYPE = "image/jpeg";
    private static final long PHOTO_SIZE_BYTES = 12_345L;

    private static final MySqlItDatabase.Server SERVER = MySqlItDatabase.Server.fromEnv("3306");

    /** 一次性测试库名；在上下文装配阶段（{@link DynamicPropertySource}）确定。 */
    private static volatile String databaseName;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private FootprintTransferService transferService;

    @Autowired
    private ObjectMapper objectMapper;

    // ------------------------------------------------------------------
    // 上下文装配：建一次性库 + 把 mysql profile 的数据源指过去
    // ------------------------------------------------------------------

    @DynamicPropertySource
    static void mysqlProperties(DynamicPropertyRegistry registry) {
        databaseName = MySqlItDatabase.create(SERVER);
        MySqlItDatabase.registerDataSource(registry, SERVER, databaseName);
    }

    // ------------------------------------------------------------------
    // 唯一的测试方法：a) 首次 overwrite → b) dryrun → c) 导出 → d) 覆盖回导
    // ------------------------------------------------------------------

    @Test
    @DisplayName("真实 MySQL 5000 行 JSON：overwrite 导入 → dryrun → 导出 → 覆盖回导，计数/字段/照片/标签一致")
    void fiveThousandRowJsonRoundTripKeepsDataIntact() throws Exception {
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        assertThat(schema)
                .as("测试必须运行在本次创建的一次性库上（实际 schema=%s）", schema)
                .isEqualTo(databaseName);
        String product = jdbc.queryForObject("SELECT @@version_comment", String.class);
        assertThat(product)
                .as("目标数据库应为真实 MySQL（H2 上跑本测试没有意义）")
                .containsIgnoringCase("MySQL");
        String serverVersion = jdbc.queryForObject("SELECT VERSION()", String.class);
        System.out.println("[mysql-it] schema=" + schema + " server=MySQL " + serverVersion);
        System.out.println("[mysql-it] 往返测试用后 DROP，不留证据库");

        User user = userRepository.save(User.builder()
                .username(USERNAME)
                .password("it-only-not-a-credential")
                .nickname("mysql-it")
                .build());
        Long userId = user.getId();
        assertThat(userId).as("测试用户必须落库并拿到 id").isNotNull();

        byte[] seedJson = objectMapper.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(FootprintTransferDtos.ExportBundle.builder()
                        .formatVersion(FootprintTransferDtos.FORMAT_VERSION)
                        .exportedAt(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                        .username(USERNAME)
                        .count(ROWS)
                        .footprints(seedRows())
                        .build());
        assertThat(FULL_LENGTH_NOTE).hasSize(500).contains("🌍");
        System.out.println("[mysql-it] seed json=" + seedJson.length + "B rows=" + ROWS
                + " fullNoteChars=" + FULL_LENGTH_NOTE.length());

        // ---------- a) 空库 overwrite：created=5000、updated=skipped=0、errors 空 ----------
        long importStarted = System.nanoTime();
        FootprintTransferDtos.ImportReport first =
                transferService.importFile(user, jsonFile(seedJson), FootprintTransferService.MODE_OVERWRITE);
        long importMillis = elapsedMillis(importStarted);

        assertThat(first.getMode()).isEqualTo(FootprintTransferService.MODE_OVERWRITE);
        assertThat(first.isDryRun()).isFalse();
        assertThat(first.getTotal()).isEqualTo(ROWS);
        assertThat(first.getCreated()).isEqualTo(ROWS);
        assertThat(first.getUpdated()).isZero();
        assertThat(first.getSkipped()).isZero();
        assertThat(first.getErrors()).isEmpty();

        assertThat(countFootprints(userId)).isEqualTo(ROWS);
        assertThat(countRows("footprint_photo")).isZero();
        assertThat(countTags(userId)).isEqualTo(TAGS.size());
        assertThat(countRows("footprint_tag")).isEqualTo(ROWS);
        assertTagAssociations(userId);

        // 抽样回读：500 字符 + emoji 完整、null 字段保持 null、visited_at 秒级一致
        assertThat((String) readFootprint(userId, placeName(ROW_FULL_NOTE)).get("note"))
                .as("500 字符（含 emoji）备注应逐字回读，不能被 MySQL 截断或转码")
                .isEqualTo(FULL_LENGTH_NOTE);
        assertThat((String) readFootprint(userId, placeName(ROW_EMOJI_NOTE)).get("note"))
                .as("纯 emoji 备注应完整回读（utf8mb4 连接字符集）")
                .isEqualTo(EMOJI_NOTE);

        Map<String, Object> nullRow = readFootprint(userId, placeName(ROW_NULL_FIELDS));
        assertThat(nullRow.get("stay_days")).as("stayDays=null 应保持 null 而不是 0").isNull();
        assertThat(nullRow.get("companions")).as("companions=null 应保持 null").isNull();
        assertThat(nullRow.get("per_capita_cost")).as("perCapitaCost=null 应保持 null").isNull();

        Map<String, Object> secondsRow = readFootprint(userId, placeName(ROW_WITH_SECONDS));
        assertThat(secondsRow.get("visited_at_text"))
                .as("visited_at 应按秒级回读，不能被四舍五入/时区偏移")
                .isEqualTo(visitedAt(ROW_WITH_SECONDS));
        City secondsCity = CITIES.get(ROW_WITH_SECONDS % CITIES.size());
        assertThat(secondsRow.get("city_name")).isEqualTo(secondsCity.name());
        assertThat(secondsRow.get("province")).isEqualTo(secondsCity.province());
        assertThat(secondsRow.get("transport_mode"))
                .isEqualTo(TRANSPORT_MODES.get(ROW_WITH_SECONDS % TRANSPORT_MODES.size()));

        System.out.println("[mysql-it] import#1 mode=overwrite bytes=" + seedJson.length
                + " created=" + first.getCreated() + " updated=" + first.getUpdated()
                + " skipped=" + first.getSkipped() + " errors=" + first.getErrors().size()
                + " elapsed=" + seconds(importMillis));
        System.out.println("[mysql-it] after import#1 db footprint=" + countFootprints(userId)
                + " footprint_photo=" + countRows("footprint_photo")
                + " tag=" + countTags(userId) + " footprint_tag=" + countRows("footprint_tag"));
        System.out.println("[mysql-it] readback note500=complete emojiNote=complete"
                + " stay_days=null companions=null per_capita_cost=null"
                + " visited_at=" + visitedAt(ROW_WITH_SECONDS));

        // ---------- b) 同一 JSON dryrun：created=0、skipped=5000、dryRun=true、不写库 ----------
        long dryRunStarted = System.nanoTime();
        FootprintTransferDtos.ImportReport dryRun =
                transferService.importFile(user, jsonFile(seedJson), "dryrun");
        long dryRunMillis = elapsedMillis(dryRunStarted);

        assertThat(dryRun.getMode()).isEqualTo("dryrun");
        assertThat(dryRun.isDryRun()).isTrue();
        assertThat(dryRun.getTotal()).isEqualTo(ROWS);
        assertThat(dryRun.getCreated()).isZero();
        assertThat(dryRun.getUpdated()).isZero();
        assertThat(dryRun.getSkipped()).isEqualTo(ROWS);
        assertThat(dryRun.getErrors()).isEmpty();
        assertThat(countFootprints(userId)).as("dryrun 不得写库").isEqualTo(ROWS);
        assertThat(countRows("footprint_photo")).isZero();

        System.out.println("[mysql-it] dryrun bytes=" + seedJson.length
                + " created=" + dryRun.getCreated() + " skipped=" + dryRun.getSkipped()
                + " dryRun=" + dryRun.isDryRun() + " elapsed=" + seconds(dryRunMillis)
                + " db_footprint=" + countFootprints(userId));

        // ---------- c) 手工插 1 行照片元数据 → 导出 JSON，照片元数据必须带上 ----------
        Long fullNoteFootprintId = jdbc.queryForObject(
                "SELECT id FROM footprint WHERE user_id = ? AND place_name = ?",
                Long.class, userId, placeName(ROW_FULL_NOTE));
        jdbc.update("INSERT INTO footprint_photo "
                        + "(footprint_id, user_id, stored_name, original_name, content_type, "
                        + "size_bytes, sort_order, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, NOW())",
                fullNoteFootprintId, userId, PHOTO_STORED_NAME, PHOTO_ORIGINAL_NAME,
                PHOTO_CONTENT_TYPE, PHOTO_SIZE_BYTES, 0);
        assertThat(countRows("footprint_photo")).isEqualTo(1);

        long exportStarted = System.nanoTime();
        byte[] exported = transferService.exportJson(user);
        long exportMillis = elapsedMillis(exportStarted);

        FootprintTransferDtos.ExportBundle bundle =
                objectMapper.readValue(exported, FootprintTransferDtos.ExportBundle.class);
        assertThat(bundle.getFormatVersion()).isEqualTo(FootprintTransferDtos.FORMAT_VERSION);
        assertThat(bundle.getUsername()).isEqualTo(USERNAME);
        assertThat(bundle.getCount()).isEqualTo(ROWS);
        assertThat(bundle.getFootprints()).hasSize(ROWS);
        assertThat(bundle.getFootprints())
                .as("导出的每行都应带标签（标签是 JSON 快照的一部分）")
                .noneMatch(row -> row.getTags() == null || row.getTags().isEmpty());

        FootprintTransferDtos.ExportRow firstRow = bundle.getFootprints().get(0);
        assertThat(firstRow.getPlaceName()).as("导出按 visitedAt 升序，第一行应是种子首行")
                .isEqualTo(placeName(ROW_FULL_NOTE));
        assertThat(firstRow.getVisitedAt()).isEqualTo(visitedAt(ROW_FULL_NOTE));
        assertThat(firstRow.getNote()).isEqualTo(FULL_LENGTH_NOTE);
        assertThat(firstRow.getTags()).containsExactly(TAGS.get(ROW_FULL_NOTE % TAGS.size()));
        assertThat(firstRow.getPhotos()).as("导出必须带照片元数据").hasSize(1);
        FootprintTransferDtos.PhotoMeta photoMeta = firstRow.getPhotos().get(0);
        assertThat(photoMeta.getOriginalName()).isEqualTo(PHOTO_ORIGINAL_NAME);
        assertThat(photoMeta.getContentType()).isEqualTo(PHOTO_CONTENT_TYPE);
        assertThat(photoMeta.getSizeBytes()).isEqualTo(PHOTO_SIZE_BYTES);
        assertThat(photoMeta.getSortOrder()).isZero();
        assertThat(photoMeta.getStorageKey()).isEqualTo(PHOTO_STORED_NAME);

        System.out.println("[mysql-it] export formatVersion=" + bundle.getFormatVersion()
                + " username=" + bundle.getUsername() + " count=" + bundle.getCount()
                + " bytes=" + exported.length + " elapsed=" + seconds(exportMillis)
                + " firstRowPhotos=" + firstRow.getPhotos().size());

        // ---------- d) 导出字节再 overwrite 回去：全部命中 updated=5000，无重复/不还原照片 ----------
        long reimportStarted = System.nanoTime();
        FootprintTransferDtos.ImportReport second =
                transferService.importFile(user, jsonFile(exported), FootprintTransferService.MODE_OVERWRITE);
        long reimportMillis = elapsedMillis(reimportStarted);

        assertThat(second.getMode()).isEqualTo(FootprintTransferService.MODE_OVERWRITE);
        assertThat(second.isDryRun()).isFalse();
        assertThat(second.getTotal()).isEqualTo(ROWS);
        assertThat(second.getCreated()).as("匹配键（秒级到访时间+城市+地点）应全部命中").isZero();
        assertThat(second.getUpdated()).isEqualTo(ROWS);
        assertThat(second.getSkipped()).isZero();
        assertThat(second.getErrors()).isEmpty();

        assertThat(countFootprints(userId)).as("覆盖回导不得新增行").isEqualTo(ROWS);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(DISTINCT visited_at) FROM footprint WHERE user_id = ?",
                Integer.class, userId)).as("秒级到访时间仍应一一对应").isEqualTo(ROWS);
        assertThat(countRows("footprint_photo")).as("导入不还原照片（不新增/不删除元数据行）").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM footprint_photo WHERE footprint_id = ? AND stored_name = ?",
                Integer.class, fullNoteFootprintId, PHOTO_STORED_NAME))
                .as("原照片元数据仍挂在同一条足迹上（覆盖是原地更新，不重建）").isEqualTo(1);
        assertThat(countTags(userId)).as("覆盖回导不得重复创建标签").isEqualTo(TAGS.size());
        assertThat(countRows("footprint_tag")).isEqualTo(ROWS);
        assertTagAssociations(userId);
        assertThat((String) readFootprint(userId, placeName(ROW_FULL_NOTE)).get("note"))
                .as("覆盖回导后 500 字符备注仍完整")
                .isEqualTo(FULL_LENGTH_NOTE);
        Map<String, Object> nullRowAfter = readFootprint(userId, placeName(ROW_NULL_FIELDS));
        assertThat(nullRowAfter.get("stay_days")).isNull();
        assertThat(nullRowAfter.get("companions")).isNull();
        assertThat(nullRowAfter.get("per_capita_cost")).isNull();

        System.out.println("[mysql-it] import#2 mode=overwrite bytes=" + exported.length
                + " created=" + second.getCreated() + " updated=" + second.getUpdated()
                + " skipped=" + second.getSkipped() + " errors=" + second.getErrors().size()
                + " elapsed=" + seconds(reimportMillis));
        System.out.println("[mysql-it] round-trip db footprint=" + countFootprints(userId)
                + " distinct_visited_at=" + ROWS
                + " footprint_photo=" + countRows("footprint_photo")
                + " tag=" + countTags(userId) + " footprint_tag=" + countRows("footprint_tag"));
        System.out.println("[mysql-it] 耗时: import#1=" + seconds(importMillis)
                + " dryrun=" + seconds(dryRunMillis)
                + " export=" + seconds(exportMillis)
                + " import#2=" + seconds(reimportMillis));
    }

    // ------------------------------------------------------------------
    // 种子数据（确定性）
    // ------------------------------------------------------------------

    private static List<FootprintTransferDtos.ExportRow> seedRows() {
        List<FootprintTransferDtos.ExportRow> rows = new ArrayList<>(ROWS);
        for (int index = 0; index < ROWS; index++) {
            City city = CITIES.get(index % CITIES.size());
            boolean nullFields = index == ROW_NULL_FIELDS;
            rows.add(FootprintTransferDtos.ExportRow.builder()
                    .tripId(null)
                    .cityName(city.name())
                    .placeName(placeName(index))
                    .latitude(20.0 + (index % 200) / 10.0)
                    .longitude(100.0 + (index % 300) / 10.0)
                    .visitedAt(visitedAt(index))
                    .note(note(index, city))
                    .province(city.province())
                    .district("区县" + (index % 13))
                    .stayDays(nullFields ? null : 1 + index % 5)
                    .companions(nullFields ? null : index % 3)
                    .transportMode(TRANSPORT_MODES.get(index % TRANSPORT_MODES.size()))
                    .perCapitaCost(nullFields ? null
                            : BigDecimal.valueOf(120L + index % 880L)
                                    .setScale(2, RoundingMode.UNNECESSARY))
                    .source("manual")
                    .tags(List.of(TAGS.get(index % TAGS.size())))
                    // 每行都带照片元数据：导入侧必须忽略（不还原、不报错），导出侧才从库里读
                    .photos(List.of(photoMeta(index)))
                    .build());
        }
        return rows;
    }

    private static String visitedAt(int index) {
        return BASE_VISITED_AT.plusSeconds(index * VISITED_AT_STEP_SECONDS).format(VISITED_AT_FORMAT);
    }

    private static String note(int index, City city) {
        if (index == ROW_FULL_NOTE) {
            return FULL_LENGTH_NOTE;
        }
        if (index == ROW_EMOJI_NOTE) {
            return EMOJI_NOTE;
        }
        if (index % 97 == 0) {
            return null;
        }
        return "第 " + index + " 条足迹：在" + city.name() + "停留，天气晴。";
    }

    /** 地点名唯一（含行号），抽样回读与导出定位都按它来。 */
    private static String placeName(int index) {
        return CITIES.get(index % CITIES.size()).name() + "·地标" + index;
    }

    private static FootprintTransferDtos.PhotoMeta photoMeta(int index) {
        return FootprintTransferDtos.PhotoMeta.builder()
                .originalName("照片-" + index + ".jpg")
                .contentType(PHOTO_CONTENT_TYPE)
                .sizeBytes(10_000L + index)
                .sortOrder(0)
                .storageKey("footprints/mysql-it/photo-" + index + ".jpg")
                .build();
    }

    private static String fullLengthNote() {
        StringBuilder builder = new StringBuilder(500);
        while (builder.length() < 496) {
            builder.append("边界备注");
        }
        builder.setLength(496);
        // 496 + emoji（2 个 UTF-16 码元）+ "ok"（2）= 500；结尾不是空白，不会被 trim 掉
        builder.append("🌍").append("ok");
        return builder.toString();
    }

    // ------------------------------------------------------------------
    // 断言辅助
    // ------------------------------------------------------------------

    private int countFootprints(Long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM footprint WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private int countTags(Long userId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tag WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private int countRows(String table) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return count == null ? 0 : count;
    }

    private Map<String, Object> readFootprint(Long userId, String place) {
        return jdbc.queryForMap(
                "SELECT note, stay_days, companions, per_capita_cost, city_name, province, transport_mode, "
                        + "DATE_FORMAT(visited_at, '%Y-%m-%dT%H:%i:%s') AS visited_at_text "
                        + "FROM footprint WHERE user_id = ? AND place_name = ?",
                userId, place);
    }

    private static MockMultipartFile jsonFile(byte[] bytes) {
        return new MockMultipartFile(
                "file", "footprints-mysql-it.json", "application/json", bytes);
    }

    private void assertTagAssociations(long userId) {
        List<String> tags = jdbc.queryForList("""
                SELECT t.name FROM footprint f
                JOIN footprint_tag l ON l.footprint_id = f.id
                JOIN tag t ON t.id = l.tag_id AND t.user_id = f.user_id
                WHERE f.user_id = ? ORDER BY f.visited_at, f.id
                """, String.class, userId);
        assertThat(tags).containsExactlyElementsOf(
                IntStream.range(0, ROWS).mapToObj(i -> TAGS.get(i % TAGS.size())).toList());
    }

    private static long elapsedMillis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000L;
    }

    private static String seconds(long millis) {
        return String.format(Locale.ROOT, "%.1fs", millis / 1000.0);
    }

    /** 城市 → 省份映射：province 必须是 Footprint.PROVINCES 的 34 选一。 */
    private record City(String name, String province) {
    }

    @AfterAll
    static void dropDatabase() {
        if (databaseName != null) {
            MySqlItDatabase.drop(SERVER, databaseName);
        }
    }
}
