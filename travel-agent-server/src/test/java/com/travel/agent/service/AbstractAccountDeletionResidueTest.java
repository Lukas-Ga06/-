package com.travel.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.User;
import com.travel.agent.rag.RagDocumentKeys;
import com.travel.agent.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 账号注销的逐表残留回归：以 schema 为准，不以手工清单为准。
 *
 * <p>{@link AccountDeletionServiceTest} 按手工维护的 RowRef 清单断言：新表上线后只要没进那份 seed，
 * 测试照样绿——V29 {@code agent_run_spend} 与 V34 {@code trip_budget} 就是这样漏在注销之外的
 * （2026-12-01 发现）。本类反过来先问数据库「有哪些表」，再做四件事：
 * <ol>
 *   <li>覆盖守卫：每张表要么 seed 到了用户 A 名下，要么在 {@link #excludedTables()} 里（带理由），
 *       多一张、少一张都失败——新迁移必须同步进本回归；</li>
 *   <li>列级覆盖：22 张导出表的物理列必须恰好归入 {@link #EXPORTED_COLUMNS} 或带理由的
 *       {@link #OMITTED_COLUMNS}，且导出 JSON 必须带齐所有导出列；新迁移漏归类或 SQL 漏投影直接失败；</li>
 *   <li>逐表残留：注销后按 seed 时记下的行键逐表计数，A 的每一行都必须为 0。行键在注销前就记下，
 *       不依赖父行子查询，不会因父行已删而假通过；</li>
 *   <li>删除报告：{@code DeletionResult.deletedRows} 必须覆盖每张 seed 表，否则日志「删除行数」漏报；</li>
 *   <li>隔离：用户 B 同一套数据逐行保留、照片文件不动。</li>
 * </ol>
 *
 * <p>H2 子类跑 {@code test} profile（Hibernate create-drop，只有实体表）；MySQL 孪生跑 Flyway 全量迁移后的
 * 真实库（多出 6 张退役表与 flyway_schema_history，由孪生显式豁免）。seed 的 SQL 只用两种方言都存在的列。
 */
@SpringBootTest
public abstract class AbstractAccountDeletionResidueTest {

    private static final Map<String, String> EXPORTED_TABLES = Map.ofEntries(
            Map.entry("users", "account"), Map.entry("trip", "trips"),
            Map.entry("itinerary_item", "itineraryItems"), Map.entry("expense", "expenses"),
            Map.entry("memo", "memos"), Map.entry("schedule_item", "schedules"),
            Map.entry("conversation_meta", "conversations"), Map.entry("conversation_message", "messages"),
            Map.entry("rag_document", "knowledgeDocuments"), Map.entry("rag_document_version", "knowledgeVersions"),
            Map.entry("trip_photo", "photos"), Map.entry("footprint", "footprints"),
            Map.entry("footprint_photo", "footprintPhotos"), Map.entry("tag", "tags"),
            Map.entry("footprint_tag", "footprintTags"), Map.entry("travel_diary", "diaries"),
            Map.entry("travel_diary_photo", "diaryPhotos"), Map.entry("wishlist", "wishlist"),
            Map.entry("trip_city", "tripCities"), Map.entry("trip_place", "tripPlaces"),
            Map.entry("trip_budget", "tripBudgets"), Map.entry("trip_event", "tripEvents"));
    private static final Map<String, String> EXPORT_EXEMPTIONS = Map.ofEntries(
            Map.entry("tool_call_trace", "工具运行诊断"),
            Map.entry("agent_task", "内部任务调度"),
            Map.entry("agent_run", "运行状态，用户正文在会话中"),
            Map.entry("agent_run_event", "SSE 回放与恢复日志"),
            Map.entry("agent_run_stage", "内部阶段时序"),
            Map.entry("agent_run_spend", "内部成本与用量快照"),
            Map.entry("agent_command_dedupe", "请求幂等记录"),
            Map.entry("guide_preview", "临时资料核对结果"),
            Map.entry("planning_request", "规划与预览请求摘要"),
            Map.entry("pending_plan", "短时确认草稿和确认指纹"),
            Map.entry("plan_execution", "执行协调状态"),
            Map.entry("plan_outbox", "内部投递队列"),
            Map.entry("operation_history", "回滚使用的内部快照"),
            Map.entry("llm_quota_usage", "限额计数"),
            Map.entry("rag_chunk", "可从正文重建的检索分块与向量"));

    /** 导出 SQL 实际投影的物理列；JSON key 默认按 snake_case → camelCase。 */
    private static final Map<String, List<String>> EXPORTED_COLUMNS = Map.ofEntries(
            Map.entry("users", columns("id", "username", "nickname", "bio", "created_at")),
            Map.entry("trip", columns("id", "name", "destination", "start_date", "end_date", "budget",
                    "party_size", "status", "created_at", "origin", "departure_reminder_dismissed_at")),
            Map.entry("itinerary_item", columns("id", "trip_id", "day_index", "item_type", "title", "start_time",
                    "end_time", "latitude", "longitude", "cost", "tags", "description", "status", "started_at",
                    "completed_at", "visited_at", "trip_place_id")),
            Map.entry("expense", columns("id", "trip_id", "schedule_item_id", "category", "amount", "note",
                    "spent_at", "payment_method", "created_at")),
            Map.entry("memo", columns("id", "content", "done", "created_at", "trip_id", "itinerary_item_id",
                    "source", "travel_day")),
            Map.entry("schedule_item", columns("id", "title", "sched_date", "sched_time", "note", "done",
                    "recurrence", "repeat_until", "reminder_dismissed_at", "created_at", "trip_id",
                    "itinerary_item_id", "source", "travel_day")),
            Map.entry("conversation_meta", columns("conversation_id", "title", "created_at", "updated_at")),
            Map.entry("conversation_message", columns("role", "content", "intent", "scope", "turn_seq", "created_at")),
            Map.entry("rag_document", columns("id", "title", "city", "category", "content", "source", "updated_at")),
            Map.entry("rag_document_version", columns("id", "document_id", "version_no", "content", "status",
                    "created_at")),
            Map.entry("trip_photo", columns("id", "trip_id", "original_name", "content_type", "size_bytes", "kind",
                    "trip_place_id", "created_at")),
            Map.entry("footprint", columns("id", "trip_id", "itinerary_item_id", "city_name", "place_name",
                    "latitude", "longitude", "visited_at", "note", "province", "district", "stay_days",
                    "companions", "transport_mode", "per_capita_cost", "source", "created_at")),
            Map.entry("footprint_photo", columns("id", "footprint_id", "original_name", "content_type",
                    "size_bytes", "sort_order", "created_at")),
            Map.entry("tag", columns("id", "name", "created_at")),
            Map.entry("footprint_tag", columns("footprint_id", "tag_id")),
            Map.entry("travel_diary", columns("id", "trip_id", "footprint_id", "diary_date", "content", "created_at")),
            Map.entry("travel_diary_photo", columns("id", "diary_id", "original_name", "content_type",
                    "size_bytes", "sort_order", "created_at")),
            Map.entry("wishlist", columns("id", "title", "destination", "note", "target_year", "status",
                    "footprint_id", "created_at", "fulfilled_at")),
            Map.entry("trip_city", columns("id", "trip_id", "city_name", "city_code", "sort_order", "start_day",
                    "end_day", "source", "created_at")),
            Map.entry("trip_place", columns("id", "trip_id", "trip_city_id", "poi_id", "name", "address",
                    "latitude", "longitude", "source", "source_fetched_at", "note", "created_at")),
            Map.entry("trip_budget", columns("id", "trip_id", "category", "amount", "created_at", "updated_at")),
            Map.entry("trip_event", columns("id", "trip_id", "itinerary_item_id", "event_type", "source",
                    "summary", "detail", "occurred_at", "created_at")));

    /** 有意不导出的物理列及理由：归属列、内部技术列与敏感存储 key。 */
    private static final Map<String, Map<String, String>> OMITTED_COLUMNS = Map.ofEntries(
            Map.entry("users", Map.of(
                    "password", "密码哈希，敏感字段，绝不导出",
                    "token_version", "会话吊销内部版本号",
                    "avatar_key", "头像对象存储 key；仅导出 hasAvatar/avatarUrl 派生标记")),
            Map.entry("trip", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "version", "乐观锁内部版本号")),
            Map.entry("expense", Map.of("user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("memo", Map.of("user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("schedule_item", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "source_key", "Agent 日程同步幂等键，内部技术字段")),
            Map.entry("conversation_meta", Map.of(
                    "id", "会话元数据行主键，对用户无意义",
                    "user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("conversation_message", Map.of(
                    "id", "消息行主键，对用户无意义",
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "conversation_id", "仅用于分组，已体现在父会话 conversations[].conversationId")),
            Map.entry("rag_document", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "fingerprint", "正文指纹，内部去重字段",
                    "doc_key", "文档去重键，内部技术字段")),
            Map.entry("rag_document_version", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "fingerprint", "正文指纹，内部去重字段",
                    "active_document_id", "MySQL 生成列，仅用于 ACTIVE 版本唯一约束；实体不映射、H2 不存在，不导出")),
            Map.entry("trip_photo", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "stored_name", "对象存储 key，敏感，不导出；只给受控访问 url")),
            Map.entry("footprint", Map.of("user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("footprint_photo", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "stored_name", "对象存储 key，敏感，不导出；只给受控访问 url")),
            Map.entry("tag", Map.of("user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("travel_diary", Map.of("user_id", "归属列，导出范围已按当前用户过滤")),
            Map.entry("travel_diary_photo", Map.of(
                    "user_id", "归属列，导出范围已按当前用户过滤",
                    "stored_name", "对象存储 key，敏感，不导出；只给受控访问 url")),
            Map.entry("wishlist", Map.of("user_id", "归属列，导出范围已按当前用户过滤")));

    /** 少数导出列与物理列名不是默认 camelCase 对应。 */
    private static final Map<String, String> COLUMN_JSON_KEY_OVERRIDES = Map.of(
            "schedule_item.sched_date", "date",
            "schedule_item.sched_time", "time");

    /** 仅部分方言的 schema 存在的物理列（table.column）：缺失可接受，存在则必须已归类。 */
    private static final Set<String> OPTIONAL_SCHEMA_COLUMNS = Set.of(
            "rag_document_version.active_document_id");

    @Autowired
    private AccountDeletionService accountDeletionService;
    @Autowired
    private AccountExportService accountExportService;
    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${travel.photos.dir}")
    private String photoDir;

    /** 一行 seed 的定位：表名 + WHERE 片段 + 参数（footprint_tag 没有主键，按复合键定位）。 */
    protected record RowRef(String table, String where, Object... args) {
    }

    /** 一次 seed 的产物：用户、覆盖到的表、每行的定位、落盘的照片文件。 */
    protected record Seeded(long userId, String username, Set<String> tables, List<RowRef> rows, List<Path> photoFiles) {
    }

    /** 不在注销范围内、也不 seed 的表（小写）；每张都必须在子类里写明理由。 */
    protected abstract Set<String> excludedTables();

    @Test
    @DisplayName("注销后逐表扫描：schema 里每张表都没有 A 的行，B 的全部保留，删除报告覆盖每张表")
    void deletionLeavesNoResidueInAnyTableOfSchema() {
        Seeded userA = seed("a");
        Seeded userB = seed("b");

        // 覆盖守卫：库里的表要么 seed 到了 A 名下，要么被显式豁免；集合必须完全相等（双向）
        Set<String> schemaTables = schemaTables();
        assertThat(schemaTables).as("schema 里没有任何基表").isNotEmpty();
        Set<String> unseeded = new TreeSet<>(schemaTables);
        unseeded.removeAll(userA.tables());
        assertThat(unseeded)
                .as("schema 里没进 seed 的表必须恰好等于豁免清单：多出的是新表（补 seed 并让 AccountDeletionService 删它），"
                        + "少掉的是豁免已过期（删掉对应条目）")
                .isEqualTo(excludedTables());

        assertExportCoverage(userA, userB);

        AccountDeletionService.DeletionResult result =
                accountDeletionService.deleteAccount(userA.userId(), userA.username());

        Map<String, Long> residue = residueOf(userA);
        System.out.println("[account-deletion-it] db=" + productName()
                + " schema=" + schemaTables.size() + " seeded=" + userA.tables().size()
                + " excluded=" + excludedTables() + " residue=" + residue);
        assertThat(residue)
                .as("注销后逐表残留（表 → 用户 A 的剩余行数）")
                .isEmpty();
        assertThat(result.deletedRows().keySet())
                .as("删除报告 DeletionResult.deletedRows 必须覆盖每张 seed 表，否则日志「删除行数」漏报")
                .containsAll(userA.tables());
        assertThat(userA.photoFiles()).allSatisfy(file ->
                assertThat(Files.exists(file)).as("A 的照片文件应在事务提交后被删除: %s", file).isFalse());

        for (RowRef ref : userB.rows()) {
            assertThat(count(ref)).as("用户 B 的 %s 被误删", ref.table()).isEqualTo(1);
        }
        assertThat(userB.photoFiles()).allSatisfy(file ->
                assertThat(Files.exists(file)).as("B 的照片文件不能受影响: %s", file).isTrue());
    }

    private void assertExportCoverage(Seeded userA, Seeded userB) {
        assertThat(EXPORTED_TABLES.keySet()).doesNotContainAnyElementsOf(EXPORT_EXEMPTIONS.keySet());
        assertThat(EXPORT_EXEMPTIONS.values()).allSatisfy(reason -> assertThat(reason).isNotBlank());
        Set<String> classified = new TreeSet<>(EXPORTED_TABLES.keySet());
        classified.addAll(EXPORT_EXEMPTIONS.keySet());
        assertThat(classified).containsExactlyInAnyOrderElementsOf(userA.tables());

        String avatarKey = "export-private-avatar.png";
        jdbcTemplate.update("UPDATE users SET bio = ?, avatar_key = ? WHERE id = ?", "喜欢徒步", avatarKey, userA.userId());
        JsonNode data = objectMapper.valueToTree(accountExportService.export(userA.userId()));
        assertThat(data.path("account").path("id").asLong()).isEqualTo(userA.userId());
        assertThat(data.path("account").path("bio").asText()).isEqualTo("喜欢徒步");
        assertThat(data.path("account").path("hasAvatar").asBoolean()).isTrue();
        assertThat(data.path("account").path("avatarUrl").asText())
                .isEqualTo("/api/users/" + userA.userId() + "/avatar/raw");
        assertThat(data.toString()).doesNotContain(avatarKey, "residue-", "\"password\"", "\"passwordHash\"",
                "\"tokenVersion\"", "\"refreshToken\"", "\"refreshTokenHash\"", "\"storedName\"", "\"storageKey\"",
                "\"avatarKey\"", userB.username());
        assertThat(data.path("conversations").size()).isEqualTo(1);
        assertThat(data.at("/conversations/0/messages").size()).isEqualTo(1);
        assertThat(data.at("/conversations/0/messages/0/content").asText()).isEqualTo("你好");
        assertThat(data.at("/knowledgeVersions/1/content").asText()).isEqualTo("私有内容 v2");
        assertThat(data.at("/diaries/0/content").asText()).startsWith("日记-");

        EXPORTED_TABLES.forEach((table, collection) -> {
            switch (table) {
                case "users", "conversation_meta", "conversation_message" -> { }
                case "footprint_tag" -> {
                    RowRef link = userA.rows().stream().filter(ref -> ref.table().equals(table)).findFirst().orElseThrow();
                    assertThat(data.path(collection).size()).isEqualTo(1);
                    assertThat(data.at("/footprintTags/0/footprintId").asLong()).isEqualTo((Long) link.args()[0]);
                    assertThat(data.at("/footprintTags/0/tagId").asLong()).isEqualTo((Long) link.args()[1]);
                }
                default -> {
                    List<Long> ids = new ArrayList<>();
                    data.path(collection).forEach(row -> ids.add(row.path("id").asLong()));
                    assertThat(ids).as("仅导出本人 %s", table).containsExactlyInAnyOrderElementsOf(
                            userA.rows().stream().filter(ref -> ref.table().equals(table))
                                    .map(ref -> (Long) ref.args()[0]).toList());
                    assertThat(data.path("counts").path(collection).asInt(-1)).isEqualTo(ids.size());
                }
            }
        });
        assertExportColumnCoverage(data);
    }

    /**
     * 列级覆盖守卫：每张导出表的物理列必须恰好归入 exported 或带理由的 omitted。
     * 多出列说明新迁移忘了归类；少掉列说明分类过期；导出缺 key 说明 SQL/映射漏投影。
     */
    private void assertExportColumnCoverage(JsonNode data) {
        assertThat(EXPORTED_COLUMNS.keySet())
                .as("导出列分类必须覆盖全部导出表")
                .containsExactlyInAnyOrderElementsOf(EXPORTED_TABLES.keySet());
        assertThat(EXPORTED_COLUMNS.keySet()).containsAll(OMITTED_COLUMNS.keySet());
        Map<String, Set<String>> schemaColumns = schemaColumns();
        EXPORTED_TABLES.forEach((table, collection) -> {
            Set<String> exported = new TreeSet<>(EXPORTED_COLUMNS.get(table));
            Map<String, String> omitted = OMITTED_COLUMNS.getOrDefault(table, Map.of());
            assertThat(exported).as("导出表 %s 必须声明至少一个导出列", table).isNotEmpty();
            assertThat(omitted.keySet().stream().filter(exported::contains).toList())
                    .as("同名列不能既导出又省略: %s", table)
                    .isEmpty();
            omitted.forEach((column, reason) -> assertThat(reason)
                    .as("省略列 %s.%s 必须写明理由", table, column).isNotBlank());
            Set<String> classified = new TreeSet<>(exported);
            classified.addAll(omitted.keySet());
            Set<String> actual = schemaColumns.getOrDefault(table, Set.of());
            Set<String> unclassified = new TreeSet<>(actual);
            unclassified.removeAll(classified);
            assertThat(unclassified).as("表 %s 有未归类的新物理列", table).isEmpty();
            Set<String> missing = new TreeSet<>(classified);
            missing.removeAll(actual);
            missing.removeIf(column -> OPTIONAL_SCHEMA_COLUMNS.contains(table + "." + column));
            assertThat(missing).as("表 %s 的分类包含未标记为方言可选的缺失列", table).isEmpty();

            List<JsonNode> rows = exportedRows(table, data);
            assertThat(rows).as("导出 %s 应至少有一行样本", table).isNotEmpty();
            for (JsonNode row : rows) {
                for (String column : exported) {
                    String key = jsonKey(table, column);
                    assertThat(row.has(key))
                            .as("导出 %s 缺列 %s（JSON key=%s）", table, column, key)
                            .isTrue();
                }
            }
        });
        assertThat(data.at("/trips/0/origin").asText()).isEqualTo("上海");
        assertThat(data.at("/trips/0/departureReminderDismissedAt").asText()).isNotBlank();
        assertThat(data.at("/expenses/0/scheduleItemId").asLong()).isPositive();
        assertThat(data.at("/photos/0/tripPlaceId").asLong())
                .isEqualTo(data.at("/tripPlaces/0/id").asLong());
        assertThat(data.at("/wishlist/0/fulfilledAt").asText()).isNotBlank();
    }

    private static List<String> columns(String... names) {
        return List.of(names);
    }

    private static String jsonKey(String table, String column) {
        String override = COLUMN_JSON_KEY_OVERRIDES.get(table + "." + column);
        if (override != null) {
            return override;
        }
        StringBuilder key = new StringBuilder(column.length());
        boolean upper = false;
        for (char ch : column.toCharArray()) {
            if (ch == '_') {
                upper = true;
                continue;
            }
            key.append(upper ? Character.toUpperCase(ch) : ch);
            upper = false;
        }
        return key.toString();
    }

    private static List<JsonNode> exportedRows(String table, JsonNode data) {
        List<JsonNode> rows = new ArrayList<>();
        switch (table) {
            case "users" -> rows.add(data.path("account"));
            case "conversation_meta" -> data.path("conversations").forEach(rows::add);
            case "conversation_message" -> data.path("conversations")
                    .forEach(conversation -> conversation.path("messages").forEach(rows::add));
            default -> data.path(EXPORTED_TABLES.get(table)).forEach(rows::add);
        }
        return rows;
    }

    private Map<String, Set<String>> schemaColumns() {
        String schema = jdbcTemplate.queryForObject("SELECT SCHEMA()", String.class);
        Map<String, Set<String>> columns = new TreeMap<>();
        jdbcTemplate.query(
                "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = ?",
                rs -> {
                    String table = rs.getString(1).toLowerCase(Locale.ROOT);
                    String column = rs.getString(2).toLowerCase(Locale.ROOT);
                    columns.computeIfAbsent(table, ignored -> new TreeSet<>()).add(column);
                },
                schema);
        return columns;
    }

    @Test
    @DisplayName("花费快照的两条归属口径都覆盖：user_id 为空但 run 属于本人；run 已被保留期清走但 user_id 仍在")
    void deletesSpendSnapshotsThroughEitherOwnershipColumn() {
        Seeded userB = seed("spend-b");
        Seeded userA = seed("spend-a");
        LocalDateTime now = LocalDateTime.now().withNano(0);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        // ctx 没有用户时快照的 user_id 为空，归属只能从 run 推
        String anonymousRunId = "run-anon-" + suffix;
        insert("INSERT INTO agent_run (run_id, user_id, trip_id, message, intent, status, started_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                anonymousRunId, userA.userId(), null, "测试", "PLAN_TRIP", "SUCCEEDED", now);
        long anonymousSpendId = insert("INSERT INTO agent_run_spend "
                        + "(run_id, user_id, llm_calls, tool_calls, retries, prompt_tokens, completion_tokens, cost_usd, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                anonymousRunId, null, 1, 0, 0, 10L, 5L, BigDecimal.ZERO, now);
        // run 已随 14 天保留期清走、快照落单：只能按冗余的 user_id 删
        long orphanSpendId = insert("INSERT INTO agent_run_spend "
                        + "(run_id, user_id, llm_calls, tool_calls, retries, prompt_tokens, completion_tokens, cost_usd, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "run-purged-" + suffix, userA.userId(), 1, 0, 0, 10L, 5L, BigDecimal.ZERO, now);
        RowRef spendOfB = userB.rows().stream()
                .filter(ref -> "agent_run_spend".equals(ref.table())).findFirst().orElseThrow();

        var result = accountDeletionService.deleteAccount(userA.userId(), userA.username());

        assertThat(count(new RowRef("agent_run_spend", "id = ?", anonymousSpendId)))
                .as("user_id 为空的花费快照必须随本人的 run 一起删除").isZero();
        assertThat(count(new RowRef("agent_run_spend", "id = ?", orphanSpendId)))
                .as("run 已不存在时花费快照必须按 user_id 删除").isZero();
        assertThat(count(spendOfB)).as("用户 B 的花费快照被误删").isEqualTo(1);
        assertThat(result.deletedRows()).containsEntry("agent_run_spend", 3);
    }

    @Test
    void deletesDirectAndTripOwnedRowsAndReportsEachOnlyOnce() {
        Seeded owner = seed("delete-paths-a");
        Seeded other = seed("delete-paths-b");
        long tripId = (Long) owner.rows().stream().filter(ref -> ref.table().equals("trip"))
                .findFirst().orElseThrow().args()[0];
        String historyInsert = "INSERT INTO operation_history (trip_id, user_id, operation_type, status)"
                + " VALUES (?, ?, 'MANUAL_EDIT', 'ACTIVE')";
        long directHistory = insert(historyInsert, null, owner.userId());
        long tripHistory = insert(historyInsert, tripId, null);
        String expenseInsert = "INSERT INTO expense (trip_id, user_id, category, amount, spent_at)"
                + " VALUES (?, ?, 'FOOD', 1, CURRENT_DATE)";
        long directExpense = insert(expenseInsert, null, owner.userId());
        long tripExpense = insert(expenseInsert, tripId, owner.userId() + 100_000);

        var result = accountDeletionService.deleteAccount(owner.userId(), owner.username());

        assertThat(result.deletedRows()).containsEntry("operation_history", 3).containsEntry("expense", 3);
        for (RowRef ref : List.of(new RowRef("operation_history", "id = ?", directHistory),
                new RowRef("operation_history", "id = ?", tripHistory),
                new RowRef("expense", "id = ?", directExpense), new RowRef("expense", "id = ?", tripExpense))) {
            assertThat(count(ref)).as("%s 注销后残留", ref.table()).isZero();
        }
        other.rows().stream().filter(ref -> Set.of("expense", "operation_history").contains(ref.table()))
                .forEach(ref -> assertThat(count(ref)).as("另一账户的 %s", ref.table()).isEqualTo(1));
    }

    // ==================== schema 与残留 ====================

    /** 当前 schema 里的全部基表（小写）。H2 与 MySQL 都有 information_schema.tables 与 SCHEMA()。 */
    private Set<String> schemaTables() {
        String schema = jdbcTemplate.queryForObject("SELECT SCHEMA()", String.class);
        Set<String> tables = new TreeSet<>();
        for (String table : jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE'",
                String.class, schema)) {
            tables.add(table.toLowerCase());
        }
        return tables;
    }

    private String productName() {
        return jdbcTemplate.execute((ConnectionCallback<String>) con -> con.getMetaData().getDatabaseProductName());
    }

    /** 每张 seed 表按行键计数，>0 的才进报告（表 → 剩余行数），一次看全所有残留表。 */
    private Map<String, Long> residueOf(Seeded user) {
        Map<String, Long> residue = new TreeMap<>();
        for (RowRef ref : user.rows()) {
            long remaining = count(ref);
            if (remaining > 0) {
                residue.merge(ref.table(), remaining, Long::sum);
            }
        }
        return residue;
    }

    private long count(RowRef ref) {
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + ref.table() + " WHERE " + ref.where(), Long.class, ref.args());
        return value == null ? 0 : value;
    }

    // ==================== seed ====================

    protected Seeded seed(String prefix) {
        User user = createUser(uniqueUsername(prefix));
        long userId = user.getId();
        LocalDateTime now = LocalDateTime.now().withNano(0);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        List<RowRef> rows = new ArrayList<>();
        List<Path> photoFiles = new ArrayList<>();

        // ---- 行程本体：V33 城市/地点、V34 分类预算都是行程私有数据 ----
        long tripId = insert("INSERT INTO trip "
                        + "(user_id, name, destination, origin, start_date, end_date, budget, status, party_size, "
                        + "departure_reminder_dismissed_at, version, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                userId, "行程-" + suffix, "成都", "上海", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 3),
                new BigDecimal("3000.00"), "PLANNING", 1, now, 0L, now);
        rows.add(new RowRef("trip", "id = ?", tripId));
        long budgetId = insert("INSERT INTO trip_budget (trip_id, category, amount, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                tripId, "餐饮", new BigDecimal("600.00"), now, now);
        rows.add(new RowRef("trip_budget", "id = ?", budgetId));
        long cityId = insert("INSERT INTO trip_city "
                        + "(trip_id, city_name, city_code, sort_order, start_day, end_day, source, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                tripId, "成都", "510100", 1, 1, 3, "manual", now);
        rows.add(new RowRef("trip_city", "id = ?", cityId));
        long placeId = insert("INSERT INTO trip_place "
                        + "(trip_id, trip_city_id, poi_id, name, address, latitude, longitude, source, source_fetched_at, note, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tripId, cityId, "POI-" + suffix, "宽窄巷子", "成都市青羊区宽窄巷子", 30.6693, 104.0553, "amap", now, null, now);
        rows.add(new RowRef("trip_place", "id = ?", placeId));
        long itineraryItemId = insert("INSERT INTO itinerary_item "
                        + "(trip_id, day_index, item_type, title, status) VALUES (?, ?, ?, ?, ?)",
                tripId, 1, "attraction", "宽窄巷子-" + suffix, "PENDING");
        rows.add(new RowRef("itinerary_item", "id = ?", itineraryItemId));
        long tripEventId = insert("INSERT INTO trip_event "
                        + "(trip_id, itinerary_item_id, event_type, source, summary, occurred_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                tripId, itineraryItemId, "CHECK_IN", "user", "打卡-" + suffix, now);
        rows.add(new RowRef("trip_event", "id = ?", tripEventId));
        String tripPhotoStored = "residue-" + suffix + "-trip.png";
        photoFiles.add(writePhotoFile(tripPhotoStored));
        long tripPhotoId = insert("INSERT INTO trip_photo "
                        + "(trip_id, user_id, stored_name, original_name, content_type, size_bytes, trip_place_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                tripId, userId, tripPhotoStored, "照片.png", "image/png", 16L, placeId, now);
        rows.add(new RowRef("trip_photo", "id = ?", tripPhotoId));

        // ---- 足迹 / 标签 / 心愿单 / 日记 ----
        long tagId = insert("INSERT INTO tag (user_id, name, created_at) VALUES (?, ?, ?)",
                userId, "美食-" + suffix, now);
        rows.add(new RowRef("tag", "id = ?", tagId));
        long footprintId = insert("INSERT INTO footprint "
                        + "(user_id, trip_id, itinerary_item_id, city_name, place_name, visited_at, source, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                userId, tripId, itineraryItemId, "成都", "宽窄巷子-" + suffix, now, "itinerary", now);
        rows.add(new RowRef("footprint", "id = ?", footprintId));
        jdbcTemplate.update("INSERT INTO footprint_tag (footprint_id, tag_id) VALUES (?, ?)", footprintId, tagId);
        rows.add(new RowRef("footprint_tag", "footprint_id = ? AND tag_id = ?", footprintId, tagId));
        String footprintPhotoStored = "residue-" + suffix + "-footprint.png";
        photoFiles.add(writePhotoFile(footprintPhotoStored));
        long footprintPhotoId = insert("INSERT INTO footprint_photo "
                        + "(footprint_id, user_id, stored_name, original_name, content_type, size_bytes, sort_order, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                footprintId, userId, footprintPhotoStored, "足迹照片.png", "image/png", 16L, 0, now);
        rows.add(new RowRef("footprint_photo", "id = ?", footprintPhotoId));
        long wishlistId = insert("INSERT INTO wishlist "
                        + "(user_id, title, destination, note, target_year, status, footprint_id, created_at, fulfilled_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                userId, "心愿-" + suffix, "成都", "备注-" + suffix, 2027, "fulfilled", footprintId, now, now);
        rows.add(new RowRef("wishlist", "id = ?", wishlistId));
        long diaryId = insert("INSERT INTO travel_diary "
                        + "(user_id, trip_id, footprint_id, diary_date, content, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                userId, tripId, footprintId, LocalDate.of(2026, 5, 1), "日记-" + suffix, now);
        rows.add(new RowRef("travel_diary", "id = ?", diaryId));
        String diaryPhotoStored = "residue-" + suffix + "-diary.png";
        photoFiles.add(writePhotoFile(diaryPhotoStored));
        long diaryPhotoId = insert("INSERT INTO travel_diary_photo "
                        + "(diary_id, user_id, stored_name, original_name, content_type, size_bytes, sort_order, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                diaryId, userId, diaryPhotoStored, "日记照片.png", "image/png", 16L, 0, now);
        rows.add(new RowRef("travel_diary_photo", "id = ?", diaryPhotoId));

        // ---- 行程关联 ----
        long scheduleId = insert("INSERT INTO schedule_item "
                        + "(user_id, title, sched_date, done, created_at) VALUES (?, ?, ?, ?, ?)",
                userId, "日程-" + suffix, LocalDate.of(2026, 5, 1), false, now);
        rows.add(new RowRef("schedule_item", "id = ?", scheduleId));
        long expenseId = insert("INSERT INTO expense "
                        + "(trip_id, user_id, schedule_item_id, category, amount, note, spent_at, payment_method, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tripId, userId, scheduleId, "餐饮", new BigDecimal("88.00"), "备注-" + suffix,
                LocalDate.of(2026, 5, 1), "现金", now);
        rows.add(new RowRef("expense", "id = ?", expenseId));
        long memoId = insert("INSERT INTO memo (user_id, content, done, created_at) VALUES (?, ?, ?, ?)",
                userId, "备忘-" + suffix, false, now);
        rows.add(new RowRef("memo", "id = ?", memoId));
        long historyId = insert("INSERT INTO operation_history "
                        + "(trip_id, user_id, operation_type, status, created_at) VALUES (?, ?, ?, ?, ?)",
                tripId, userId, "MANUAL_EDIT", "ACTIVE", now);
        rows.add(new RowRef("operation_history", "id = ?", historyId));

        // ---- Agent 运行派生：stage / event 只有 run_id，spend 的 user_id 只是冗余列 ----
        String runId = "run-" + suffix;
        long agentRunId = insert("INSERT INTO agent_run "
                        + "(run_id, user_id, trip_id, message, intent, status, started_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                runId, userId, tripId, "测试", "PLAN_TRIP", "SUCCEEDED", now);
        rows.add(new RowRef("agent_run", "id = ?", agentRunId));
        long stageId = insert("INSERT INTO agent_run_stage (run_id, seq_no, stage, entered_at) VALUES (?, ?, ?, ?)",
                runId, 1, "INTENT", now);
        rows.add(new RowRef("agent_run_stage", "id = ?", stageId));
        long eventId = insert("INSERT INTO agent_run_event (run_id, seq_no, event_type, data_json, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                runId, 1, "stage", "{}", now);
        rows.add(new RowRef("agent_run_event", "id = ?", eventId));
        long spendId = insert("INSERT INTO agent_run_spend "
                        + "(run_id, user_id, llm_calls, tool_calls, retries, prompt_tokens, completion_tokens, cost_usd, exhausted, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                runId, userId, 3, 2, 0, 1200L, 400L, new BigDecimal("0.002100"), null, now);
        rows.add(new RowRef("agent_run_spend", "id = ?", spendId));
        String taskId = "task-" + suffix;
        long agentTaskId = insert("INSERT INTO agent_task "
                        + "(task_id, run_id, user_id, receiver, task_type, status, attempt, started_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                taskId, runId, userId, "intent-agent", "INTENT", "SUCCEEDED", 0, now);
        rows.add(new RowRef("agent_task", "id = ?", agentTaskId));
        long toolTraceId = insert("INSERT INTO tool_call_trace "
                        + "(run_id, task_id, user_id, tool_name, success, started_at) VALUES (?, ?, ?, ?, ?, ?)",
                runId, taskId, userId, "query_weather", true, now);
        rows.add(new RowRef("tool_call_trace", "id = ?", toolTraceId));

        // ---- 方案 / 执行 / Outbox / 幂等 ----
        String planId = "plan-" + suffix;
        jdbcTemplate.update("INSERT INTO pending_plan "
                        + "(plan_id, user_id, trip_id, plan_json, preview_json, status, version, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                planId, userId, tripId, "{}", "{}", "PENDING", 0L, now);
        rows.add(new RowRef("pending_plan", "plan_id = ?", planId));
        String executionId = "exec-" + suffix;
        jdbcTemplate.update("INSERT INTO plan_execution "
                        + "(execution_id, plan_id, user_id, trip_id, status, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                executionId, planId, userId, tripId, "SUCCEEDED", now);
        rows.add(new RowRef("plan_execution", "execution_id = ?", executionId));
        String outboxEventId = "evt-" + suffix;
        long outboxId = insert("INSERT INTO plan_outbox "
                        + "(event_id, plan_id, user_id, trip_id, module, payload_json, status, attempts, next_attempt_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                outboxEventId, planId, userId, tripId, "ITINERARY", "{}", "PENDING", 0, now, now);
        rows.add(new RowRef("plan_outbox", "id = ?", outboxId));
        String requestId = "req-" + suffix;
        String previewId = java.util.UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO guide_preview (preview_id,user_id,revision,payload,expires_at) VALUES (?,?,1,'{}',?)",
                previewId, userId, now.plusHours(2));
        rows.add(new RowRef("guide_preview", "preview_id = ?", previewId));
        jdbcTemplate.update("INSERT INTO planning_request (user_id,kind,request_id,input_hash,status,created_at,expires_at) "
                + "VALUES (?,'PREVIEW',?,'digest','DONE',?,?)", userId, requestId, now, now.plusHours(2));
        rows.add(new RowRef("planning_request", "request_id = ?", requestId));
        jdbcTemplate.update("INSERT INTO agent_command_dedupe "
                        + "(user_id, request_id, intent, status, created_at) VALUES (?, ?, ?, ?, ?)",
                userId, requestId, "ADD_MEMO", "COMPLETED", now);
        rows.add(new RowRef("agent_command_dedupe", "request_id = ?", requestId));

        // ---- 会话 ----
        String conversationId = "conv-" + suffix;
        long conversationMessageId = insert("INSERT INTO conversation_message "
                        + "(user_id, conversation_id, role, content, turn_seq, created_at) VALUES (?, ?, ?, ?, ?, ?)",
                userId, conversationId, "user", "你好", 1L, now);
        rows.add(new RowRef("conversation_message", "id = ?", conversationMessageId));
        long conversationMetaId = insert("INSERT INTO conversation_meta "
                        + "(user_id, conversation_id, title, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
                userId, conversationId, "会话-" + suffix, now, now);
        rows.add(new RowRef("conversation_meta", "id = ?", conversationMetaId));

        // ---- 个人知识库：第二个版本的 user_id 为空，归属只能从 document_id 推 ----
        String docTitle = "攻略-" + suffix;
        long ragDocumentId = insert("INSERT INTO rag_document "
                        + "(title, city, category, content, source, user_id, fingerprint, doc_key, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                docTitle, "成都", "guide", "私有内容", "test", userId, "fp-" + suffix,
                RagDocumentKeys.of(userId, docTitle, "成都"), now);
        rows.add(new RowRef("rag_document", "id = ?", ragDocumentId));
        long ragVersionId = insert("INSERT INTO rag_document_version "
                        + "(document_id, version_no, content, fingerprint, status, user_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ragDocumentId, 1, "私有内容", "fp-" + suffix, "ACTIVE", userId, now);
        rows.add(new RowRef("rag_document_version", "id = ?", ragVersionId));
        long legacyVersionId = insert("INSERT INTO rag_document_version "
                        + "(document_id, version_no, content, fingerprint, status, user_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                ragDocumentId, 2, "私有内容 v2", "fp2-" + suffix, "INACTIVE", null, now);
        rows.add(new RowRef("rag_document_version", "id = ?", legacyVersionId));
        long ragChunkId = insert("INSERT INTO rag_chunk (document_id, version_id, content, embedding, dim) "
                        + "VALUES (?, ?, ?, ?, ?)",
                ragDocumentId, ragVersionId, "知识块-" + suffix, "[0.1,0.2]", 2);
        rows.add(new RowRef("rag_chunk", "id = ?", ragChunkId));
        jdbcTemplate.update("INSERT INTO llm_quota_usage (user_name, usage_date, used_count) VALUES (?, ?, ?)",
                user.getUsername(), LocalDate.now(), 3);
        rows.add(new RowRef("llm_quota_usage", "user_name = ?", user.getUsername()));

        rows.add(new RowRef("users", "id = ?", userId));
        Set<String> tables = new TreeSet<>();
        for (RowRef ref : rows) {
            tables.add(ref.table());
        }
        return new Seeded(userId, user.getUsername(), tables, List.copyOf(rows), List.copyOf(photoFiles));
    }

    protected User createUser(String username) {
        return userRepository.save(User.builder()
                .username(username)
                .password(passwordEncoder.encode("pw123456"))
                .nickname(username)
                .build());
    }

    protected static String uniqueUsername(String prefix) {
        return "res_" + prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private Path writePhotoFile(String storedName) {
        Path file = Paths.get(photoDir).resolve(storedName).toAbsolutePath();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "fake-image-bytes", StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("seed 必须真的落照片文件: " + file, e);
        }
        return file;
    }

    /**
     * 插入并返回自增主键。参数绑定走 {@link StatementCreatorUtils}（与 jdbcTemplate.update 同一条路径），
     * null 参数在 H2 与 MySQL 上行为一致；没有自增主键的表直接用 jdbcTemplate.update。
     */
    protected long insert(String sql, Object... args) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                StatementCreatorUtils.setParameterValue(ps, i + 1, SqlTypeValue.TYPE_UNKNOWN, args[i]);
            }
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        if (key == null) {
            throw new IllegalStateException("插入未返回主键: " + sql);
        }
        return key.longValue();
    }
}
