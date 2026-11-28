package com.travel.agent.release;

import com.travel.agent.agent.AgentContext;
import com.travel.agent.agent.AgentEngine;
import com.travel.agent.dto.AgentDtos;
import com.travel.agent.dto.ItineraryDtos;
import com.travel.agent.dto.TripDtos;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.PlanExecution;
import com.travel.agent.entity.PlanOutbox;
import com.travel.agent.entity.Trip;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.OperationHistoryRepository;
import com.travel.agent.repository.PlanExecutionRepository;
import com.travel.agent.repository.PlanOutboxRepository;
import com.travel.agent.repository.ScheduleItemRepository;
import com.travel.agent.repository.TripRepository;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.service.PlanOutboxDispatcher;
import com.travel.agent.service.PlanOutboxService;
import com.travel.agent.service.TripService;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 发布验收套件（P0 可靠执行链路）。
 *
 * <p>这 5 条用例是「可信执行系统」的最小承诺面，CI 里以独立命名步骤运行
 * （见 {@code .github/workflows/ci.yml} 的 Release acceptance）：
 * <ol>
 *   <li>连续两次确认同一方案，只产生一次有效提交；</li>
 *   <li>方案看到后行程被别端修改，旧方案确认必须失败且不落库；</li>
 *   <li>提交成功但跨模块同步未完成时，系统能独立补投（Outbox 崩溃恢复）；</li>
 *   <li>规划中断开连接，后续阶段不再产生无意义调用，也不落库半成品；</li>
 *   <li>LLM 完全不可用时，规则规划器仍产出合法可审核方案。</li>
 * </ol>
 *
 * <p>本类<b>刻意重复</b>了分散在各专项测试里的关键断言：专项测试证明实现细节，
 * 这里只证明「用户可观察的承诺」在合并后的代码上同时成立。断言文案面向发布记录。
 */
@Tag("release-acceptance")
@TestPropertySource(properties = "travel.llm.enabled=false")
class ReleaseAcceptanceTest extends IntegrationTestSupport {

    @Autowired
    private AgentEngine agentEngine;

    @Autowired
    private TripService tripService;

    @Autowired
    private ItineraryService itineraryService;

    @Autowired
    private TripRepository tripRepository;

    @Autowired
    private ItineraryItemRepository itineraryItemRepository;

    @Autowired
    private OperationHistoryRepository operationHistoryRepository;

    @Autowired
    private PlanOutboxService outboxService;

    @Autowired
    private PlanOutboxDispatcher outboxDispatcher;

    @Autowired
    private PlanOutboxRepository outboxRepository;

    @Autowired
    private PlanExecutionRepository planExecutionRepository;

    @Autowired
    private ScheduleItemRepository scheduleItemRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private AgentContext context(Account account, Long tripId, String message) {
        AgentContext ctx = new AgentContext();
        ctx.setUserId(account.id());
        ctx.setUsername(account.username());
        ctx.setSessionId(UUID.randomUUID().toString());
        ctx.setTripId(tripId);
        ctx.setMessage(message);
        return ctx;
    }

    private AgentDtos.AgentResult askForNewTripPlan(Account account) {
        return agentEngine.handle(context(account, null, "帮我规划上海三日游，2人，预算3000元"));
    }

    private record Outcome(String status, String message, String error) {
    }

    /** confirm 不应抛异常：业务失败必须以 status=FAILED 返回，否则前端拿到的是 500 */
    private Outcome confirmSafely(String planId, long userId) {
        try {
            AgentDtos.AgentResult result = agentEngine.confirm(planId, userId);
            return new Outcome(result.getStatus(), result.getMessage(), null);
        } catch (RuntimeException e) {
            return new Outcome("EXCEPTION", null, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ==================== 用例 1：双确认只提交一次 ====================

    @Test
    @DisplayName("验收 1/5：并发两次确认同一方案，只创建一个行程、一条操作历史")
    void doubleConfirmCommitsExactlyOnce() throws Exception {
        Account account = registerNew();
        AgentDtos.AgentResult preview = askForNewTripPlan(account);
        assertThat(preview.getStatus()).isEqualTo(AgentDtos.STATUS_NEED_CONFIRMATION);
        String planId = preview.getConfirmation().getPlanId();
        int expectedItems = preview.getDiff() == null ? 0
                : (int) preview.getDiff().getChanges().stream()
                        .filter(c -> "ADD".equals(c.getType())).count();
        assertThat(expectedItems).as("规则引擎应产出新增条目").isPositive();
        long historyBefore = operationHistoryRepository.count();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        Outcome first;
        Outcome second;
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return confirmSafely(planId, account.id());
                }));
            }
            start.countDown();
            first = futures.get(0).get(30, TimeUnit.SECONDS);
            second = futures.get(1).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(first.error()).as("确认不应抛异常").isNull();
        assertThat(second.error()).as("确认不应抛异常").isNull();
        assertThat(List.of(first.status(), second.status()))
                .as("一个成功、一个明确业务失败")
                .containsExactlyInAnyOrder(AgentDtos.STATUS_COMPLETED, AgentDtos.STATUS_FAILED);

        List<Trip> trips = tripRepository.findByUserIdOrderByCreatedAtDesc(account.id());
        assertThat(trips).as("并发确认后只应创建一个行程").hasSize(1);
        assertThat(itineraryItemRepository
                .findByTripIdOrderByDayIndexAscStartTimeAsc(trips.get(0).getId()))
                .as("计划条目只应落库一遍").hasSize(expectedItems);
        assertThat(operationHistoryRepository.count() - historyBefore)
                .as("只应写一条操作历史").isEqualTo(1);
    }

    // ==================== 用例 2：旧方案确认必失败 ====================

    @Test
    @DisplayName("验收 2/5：方案生成后行程被别端修改，旧方案确认失败且不落库")
    void stalePlanCannotBeConfirmed() throws Exception {
        Account account = registerNew();
        TripDtos.TripRequest request = new TripDtos.TripRequest();
        request.setName("验收-版本冲突");
        request.setDestination("上海");
        request.setBudget(BigDecimal.valueOf(3000));
        Trip trip = tripService.create(account.id(), request);
        itineraryService.addItem(trip, new ItineraryDtos.AddItemRequest(
                1, ItineraryItem.TYPE_ATTRACTION, "原有安排", "09:00", "10:00",
                BigDecimal.ZERO, null, null, null, null, null));

        AgentDtos.AgentResult plan = agentEngine.handle(
                context(account, trip.getId(), "帮我重新规划上海三日游，2人，预算3000元"));
        assertThat(plan.getStatus()).isEqualTo(AgentDtos.STATUS_NEED_CONFIRMATION);

        // 方案看到之后，另一个标签页/设备改了行程
        itineraryService.addItem(trip, new ItineraryDtos.AddItemRequest(
                2, ItineraryItem.TYPE_ATTRACTION, "确认前新增", "09:00", "10:00",
                BigDecimal.ZERO, null, null, null, null, null));

        AgentDtos.AgentResult result = agentEngine.confirm(plan.getConfirmation().getPlanId(), account.id());

        assertThat(result.getStatus()).as("旧方案必须失败").isEqualTo(AgentDtos.STATUS_FAILED);
        assertThat(result.getMessage()).as("失败原因要能让用户理解").contains("已经发生变化");
        assertThat(itineraryService.listEntities(trip.getId()))
                .as("旧方案不能覆盖别端修改后的行程，也不能落库半成品").hasSize(2);
    }

    // ==================== 用例 4：断线后不再产生无意义调用 ====================

    @Test
    @DisplayName("验收 4/5：规划中断开连接后，引擎在阶段边界停止且不落库半成品")
    void disconnectStopsFurtherWork() throws Exception {
        Account account = registerNew();
        AgentContext ctx = context(account, null, "帮我规划上海三日游，2人，预算3000元");
        List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();

        // 客户端在 planning 事件之后断开：后续阶段边界必须短路
        ctx.addListener(event -> {
            events.add(event.event());
            if ("planning".equals(event.event())) {
                ctx.cancel();
            }
        });

        AgentDtos.AgentResult result = agentEngine.handle(ctx);

        assertThat(result.getIntent()).isEqualTo(AgentEngine.CANCELLED_INTENT);
        assertThat(result.getStatus()).isEqualTo(AgentDtos.STATUS_FAILED);
        assertThat(events).as("取消后不再产出 complete / 规划事件").doesNotContain("complete");
        assertThat(tripRepository.findByUserIdOrderByCreatedAtDesc(account.id()))
                .as("半途取消不能创建行程").isEmpty();
    }

    // ==================== 用例 3：提交与同步之间崩溃可自愈 ====================

    private List<PlanOutbox> outboxRows(String planId) {
        return outboxRepository.findByPlanIdOrderByIdAsc(planId);
    }

    /**
     * 把到期时间推到未来：投递器只领 {@code next_attempt_at <= now} 的行，
     * 推到未来期间任何调度线程都看不见它们，崩溃现场才能被稳定断言。
     */
    private void parkOutbox(String planId, Duration ahead) {
        LocalDateTime notDue = LocalDateTime.now().plus(ahead);
        for (PlanOutbox row : outboxRows(planId)) {
            row.setNextAttemptAt(notDue);
            outboxRepository.save(row);
        }
    }

    /** 恢复到期：等价于进程重启后第一轮投递看到的现场 */
    private void makeOutboxDue(String planId) {
        LocalDateTime due = LocalDateTime.now().minusSeconds(1);
        for (PlanOutbox row : outboxRows(planId)) {
            row.setNextAttemptAt(due);
            outboxRepository.save(row);
        }
    }

    /**
     * 有界等待三个模块全部 DONE。
     *
     * <p>只等「最终状态」，不用定长 sleep 去赌后台调度是否正好跑完一轮：没投完就继续轮询，
     * 到截止时间仍未完成即失败，并带上每行最后的 status / attempts 作为读数。
     */
    private void awaitOutboxDone(String planId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            List<PlanOutbox> rows = outboxRows(planId);
            if (rows.size() == 3 && rows.stream().allMatch(row -> PlanOutbox.STATUS_DONE.equals(row.getStatus()))) {
                return;
            }
            sleep(50L);
        }
        List<PlanOutbox> last = outboxRows(planId);
        assertThat(last)
                .as("有界等待 " + timeout.toMillis() + "ms 后三个模块仍未全部投递完成: "
                        + last.stream().map(row -> row.getModule() + "=" + row.getStatus()
                                + "(attempts=" + row.getAttempts() + ")").toList())
                .hasSize(3)
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo(PlanOutbox.STATUS_DONE));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 Outbox 收敛时线程被中断", e);
        }
    }

    @Test
    @DisplayName("验收 3/5：行程已提交但同步未跑（进程崩溃）时，Outbox 投递器能独立补齐且不重复")
    void syncRecoversAfterCrashBetweenCommitAndDelivery() throws Exception {
        Account account = registerNew();
        TripDtos.TripRequest request = new TripDtos.TripRequest();
        request.setName("验收-崩溃恢复");
        request.setDestination("上海");
        request.setBudget(BigDecimal.valueOf(3000));
        request.setStartDate(java.time.LocalDate.now().plusDays(3).toString());
        request.setEndDate(java.time.LocalDate.now().plusDays(5).toString());
        Trip trip = tripService.create(account.id(), request);

        String planId = "release-acceptance-" + UUID.randomUUID();
        // 模拟崩溃现场：行程事务已提交（trip 存在）、Outbox 待投递、同步台账根本不存在。
        //
        // 「入队」与「把到期时间推到未来」必须在同一个事务里完成：本上下文开着 @EnableScheduling
        // （ConversationSchedulingConfig），PlanOutboxDispatcher#scheduledDispatch 默认每 5s 一轮、
        // 启动后首轮立即执行；同一 JVM 里其它缓存上下文（共用 jdbc:h2:mem:travel-agent-test）的调度线程
        // 也会投递同一张表。行一提交就是「已到期」，后台线程随时能在下面那条断言之前把它领走。
        // 未提交的行别的连接看不见，所以先入队、再把到期时间推远、最后一起提交，崩溃现场才是确定的。
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(outboxService.enqueueAll(planId, account.id(), trip.getId())).isEqualTo(3);
            parkOutbox(planId, Duration.ofMinutes(5));
        });
        assertThat(outboxRows(planId))
                .as("崩溃现场：三条待投递事件都在，且都还是 PENDING")
                .hasSize(3)
                .allSatisfy(row -> assertThat(row.getStatus()).isEqualTo(PlanOutbox.STATUS_PENDING));
        assertThat(planExecutionRepository.findByPlanId(planId))
                .as("崩溃现场：台账尚未生成").isEmpty();

        // 进程重启后的第一轮投递：把到期时间放回过去，由本线程驱动一轮（等价于 scheduledDispatch 首轮）
        makeOutboxDue(planId);
        outboxDispatcher.dispatchDue();

        // 这里不能断言「一次 dispatchDue() 必须领满 3 条」：行级条件领取（PlanOutboxService#claim）
        // 本来就允许多个投递者各领一部分，后台调度线程可能已经先领走 1~2 行，这一轮只投递剩下的；
        // 返回值还是「本轮全部领取条数」（含其它方案的到期行），与本方案的 3 行不构成等式。
        // 验收的是用户可观察的承诺：3 个模块最终都被投出去、台账与日程被补建、且没有任何一行被重复投递。
        awaitOutboxDone(planId, Duration.ofSeconds(5));
        assertThat(outboxRows(planId))
                .as("三个模块最终都必须投递完成，且没有一行被重试过（attempts=0）")
                .hasSize(3)
                .allSatisfy(row -> {
                    assertThat(row.getStatus()).isEqualTo(PlanOutbox.STATUS_DONE);
                    assertThat(row.getAttempts()).isZero();
                });

        java.util.Optional<PlanExecution> recovered = planExecutionRepository.findByPlanId(planId);
        assertThat(recovered).as("迟到路径必须补建执行台账").isPresent();
        PlanExecution execution = recovered.orElseThrow();
        assertThat(execution.getStatus()).isEqualTo(PlanExecution.STATUS_SUCCEEDED);
        assertThat(execution.getModulesJson())
                .contains(PlanExecution.MODULE_CALENDAR, PlanExecution.MODULE_BUDGET, PlanExecution.MODULE_FOOTPRINT);
        for (int day = 1; day <= 3; day++) {
            assertThat(scheduleItemRepository.findBySourceKey("plan-sync:" + planId + ":day:" + day))
                    .as("日程必须由补投真正写出来：day=" + day)
                    .isPresent();
        }
        assertThat(scheduleItemRepository.countByTripId(trip.getId()))
                .as("三天行程各一条日程，没有重复创建")
                .isEqualTo(3);

        // 再投递一轮：幂等，不重复创建日程，也不重建执行台账
        long schedulesBefore = scheduleItemRepository.countByTripId(trip.getId());
        outboxDispatcher.dispatchDue();
        assertThat(scheduleItemRepository.countByTripId(trip.getId()))
                .as("重复投递不得重复创建").isEqualTo(schedulesBefore);
        assertThat(planExecutionRepository.findByPlanId(planId).orElseThrow().getId())
                .as("重复投递不得重建执行台账").isEqualTo(execution.getId());
    }

    // ==================== 用例 5：LLM 不可用仍能产出可审核方案 ====================

    @Test
    @DisplayName("验收 5/5：LLM 完全不可用时，规则规划器仍产出合法可审核方案")
    void rulePlannerWorksWithoutLlm() throws Exception {
        Account account = registerNew();
        AgentDtos.AgentResult plan = askForNewTripPlan(account);

        assertThat(plan.getStatus()).as("必须产出待确认方案，而不是失败").isEqualTo(AgentDtos.STATUS_NEED_CONFIRMATION);
        assertThat(plan.getConfirmation()).as("用户能看到确认入口").isNotNull();
        assertThat(plan.getConfirmation().getPlanId()).isNotBlank();
        assertThat(plan.getConfirmation().getContentHash()).as("内容指纹必须绑定").isNotBlank();
        assertThat(plan.getDiff()).as("方案 Diff 必须可展示").isNotNull();
        assertThat(plan.getDiff().getChanges()).as("方案必须有可执行变更").isNotEmpty();
        assertThat(plan.getReview()).as("必须经过审核（风险分级可见）").isNotNull();
    }
}