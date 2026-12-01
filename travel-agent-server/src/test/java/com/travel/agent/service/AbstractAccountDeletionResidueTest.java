package com.travel.agent.service;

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

    @Autowired
    private AccountDeletionService accountDeletionService;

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

        accountDeletionService.deleteAccount(userA.userId(), userA.username());

        assertThat(count(new RowRef("agent_run_spend", "id = ?", anonymousSpendId)))
                .as("user_id 为空的花费快照必须随本人的 run 一起删除").isZero();
        assertThat(count(new RowRef("agent_run_spend", "id = ?", orphanSpendId)))
                .as("run 已不存在时花费快照必须按 user_id 删除").isZero();
        assertThat(count(spendOfB)).as("用户 B 的花费快照被误删").isEqualTo(1);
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
                        + "(user_id, name, destination, start_date, end_date, budget, status, party_size, version, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                userId, "行程-" + suffix, "成都", LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 3),
                new BigDecimal("3000.00"), "PLANNING", 1, 0L, now);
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
                        + "(trip_id, user_id, stored_name, original_name, content_type, size_bytes, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                tripId, userId, tripPhotoStored, "照片.png", "image/png", 16L, now);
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
                        + "(user_id, title, destination, note, target_year, status, footprint_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                userId, "心愿-" + suffix, "成都", "备注-" + suffix, 2027, "pending", footprintId, now);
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
        long expenseId = insert("INSERT INTO expense "
                        + "(trip_id, user_id, category, amount, note, spent_at, payment_method, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                tripId, userId, "餐饮", new BigDecimal("88.00"), "备注-" + suffix, LocalDate.of(2026, 5, 1), "现金", now);
        rows.add(new RowRef("expense", "id = ?", expenseId));
        long memoId = insert("INSERT INTO memo (user_id, content, done, created_at) VALUES (?, ?, ?, ?)",
                userId, "备忘-" + suffix, false, now);
        rows.add(new RowRef("memo", "id = ?", memoId));
        long scheduleId = insert("INSERT INTO schedule_item "
                        + "(user_id, title, sched_date, done, created_at) VALUES (?, ?, ?, ?, ?)",
                userId, "日程-" + suffix, LocalDate.of(2026, 5, 1), false, now);
        rows.add(new RowRef("schedule_item", "id = ?", scheduleId));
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
