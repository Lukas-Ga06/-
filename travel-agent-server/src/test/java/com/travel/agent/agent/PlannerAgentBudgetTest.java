package com.travel.agent.agent;

import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;
import com.travel.agent.llm.LlmProperties;
import com.travel.agent.model.Attraction;
import com.travel.agent.model.CityCatalog;
import com.travel.agent.model.ProviderState;
import com.travel.agent.model.ProviderStatus;
import com.travel.agent.model.Restaurant;
import com.travel.agent.model.TransportCompareResult;
import com.travel.agent.model.TransportOption;
import com.travel.agent.service.BudgetService;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.service.TravelCatalogService;
import com.travel.agent.service.transport.TransportCompareService;
import com.travel.agent.tool.ToolInvoker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * P1：plan 阶段的预算降级（研究循环与 LLM 结构化规划都先看剩余预算）。
 *
 * <p>关键不变量：预算耗尽时<b>不调用</b>研究循环与结构化规划，但规则规划照常产出可确认的方案——
 * 降级不等于「什么都不返回」，而是「用确定性的规则路径按时返回，并如实标注降级」。
 */
class PlannerAgentBudgetTest {

    private final CityCatalog city = new CityCatalog(
            "测试市",
            List.of(
                    new Attraction("a1", "故宫", "outdoor", List.of("历史"), 39.9, 116.4, 60, 2, 4.8, "明清皇宫"),
                    new Attraction("a2", "科技馆", "indoor", List.of("亲子"), 39.8, 116.5, 30, 2.5, 4.6, "科技展览")),
            List.of(),
            List.of(new Restaurant("r1", "老字号烤鸭", "京菜", 120, 4.6, 39.91, 116.41, "烤鸭")));

    private LlmProperties usableLlmProperties() {
        LlmProperties props = new LlmProperties();
        props.setEnabled(true);
        props.setApiKey("test-key");
        return props;
    }

    private IntentResult planIntent() {
        return IntentResult.builder()
                .intent(IntentResult.PLAN_TRIP)
                .target(IntentResult.TARGET_NONE)
                .constraints(Map.of())
                .build();
    }

    private AgentContext context(long budgetMs) {
        AgentContext ctx = new AgentContext();
        ctx.setUserId(1L);
        ctx.setUsername("tester");
        ctx.setMessage("帮我规划测试市三日游，2人，预算3000元");
        ctx.setBudget(AgentBudget.start(budgetMs, 30_000));
        return ctx;
    }

    /** 规则路径需要的工具桩：候选清单直接回真实目录数据（与线上工具返回同构） */
    private ToolInvoker tools() {
        ToolInvoker tools = mock(ToolInvoker.class);
        when(tools.invoke(any(), eq("search_attraction"), any())).thenAnswer(invocation -> city.attractions());
        when(tools.invoke(any(), eq("search_restaurant"), any())).thenAnswer(invocation -> city.restaurants());
        return tools;
    }

    private PlannerAgent planner(ToolInvoker tools, TravelCatalogService catalog, StructuredPlanner structured,
                                 AgentToolLoop toolLoop) {
        return planner(tools, catalog, structured, toolLoop, mock(TransportCompareService.class));
    }

    private PlannerAgent planner(ToolInvoker tools, TravelCatalogService catalog, StructuredPlanner structured,
                                 AgentToolLoop toolLoop, TransportCompareService transport) {
        BudgetService budgetService = mock(BudgetService.class);
        when(budgetService.totalOf(any())).thenReturn(BigDecimal.valueOf(500));
        return new PlannerAgent(tools, catalog, mock(ItineraryService.class), budgetService,
                usableLlmProperties(), structured, new PlannerDraftSupport(tools), toolLoop,
                new AgentTaskRecorder(mock(com.travel.agent.service.AgentTraceService.class)),
                mock(com.travel.agent.rag.RagService.class), transport);
    }

    @Test
    void structuredFullReplanDropsDraftOverlappingCompletedItem() {
        var tools = tools();
        var catalog = mock(TravelCatalogService.class);
        var structured = mock(StructuredPlanner.class);
        var itinerary = mock(ItineraryService.class);
        when(catalog.matchCity(any())).thenReturn(city);
        LocalDate start = LocalDate.now().plusDays(1);
        Trip trip = Trip.builder().id(1L).destination(city.name()).startDate(start)
                .endDate(start.plusDays(2)).budget(BigDecimal.valueOf(3000)).build();
        ItineraryItem completed = attraction(start, 1, 9);
        completed.setId(1L);
        completed.setStatus(ItineraryItem.STATUS_COMPLETED);
        ItineraryItem pending = attraction(start, 2, 14);
        pending.setId(2L);
        when(itinerary.listEntities(1L)).thenReturn(List.of(completed, pending));
        var overlapping = attraction(start, 1, 9);
        var replacement = attraction(start, 2, 14);
        when(structured.planNewTrip(any(), any(), any(), any(), any(), any()))
                .thenReturn(new StructuredPlanner.NewTripParse(List.of(overlapping, replacement), "测试方案", List.of()));
        var toolLoop = mock(AgentToolLoop.class);
        when(toolLoop.run(any(), any(), any(), anyInt()))
                .thenReturn(new AgentToolLoop.LoopResult(false, "", List.of()));
        PlannerAgent planner = new PlannerAgent(tools, catalog, itinerary, new BudgetService(),
                usableLlmProperties(), structured, new PlannerDraftSupport(tools), toolLoop,
                new AgentTaskRecorder(mock(com.travel.agent.service.AgentTraceService.class)),
                mock(com.travel.agent.rag.RagService.class), mock(TransportCompareService.class));

        AgentPlan plan = planner.plan(context(60_000), planIntent(), trip);

        assertThat(plan.getOperations()).filteredOn(op -> PlanOperation.REMOVE.equals(op.getType()))
                .extracting(PlanOperation::getTargetItemId).containsExactly(2L);
        assertThat(plan.getOperations()).filteredOn(op -> PlanOperation.ADD.equals(op.getType()))
                .extracting(PlanOperation::getDraft).contains(replacement).doesNotContain(overlapping);
    }

    private static ItineraryItem attraction(LocalDate start, int day, int hour) {
        var time = start.plusDays(day - 1L).atTime(hour, 0);
        return ItineraryItem.builder().dayIndex(day).itemType(ItineraryItem.TYPE_ATTRACTION)
                .title("景点").startTime(time).endTime(time.plusHours(1)).cost(BigDecimal.TEN).build();
    }

    @Test
    void dayOnlyInputDoesNotQueryTransportForTheDefaultDate() throws Exception {
        var form = new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                {"origin":"太原","destination":"测试市","days":3,"adults":2,"kids":1,"rooms":2,
                 "meals":{"breakfast":0},"appointments":[{"day":1,"title":"展览","start":"10:00","end":"11:00"}]}
                """, com.travel.agent.dto.PlanningInput.class);
        form.validateRequirements();
        var ctx = context(0L);
        ctx.setMessage(form.summary());
        ctx.setPlanningConstraints(PlanningConstraints.from(form));
        var constraints = ctx.getPlanningConstraints();
        assertThat(constraints.rooms()).isEqualTo(2);
        assertThat(constraints.meals().breakfast()).isZero();
        assertThat(constraints.appointments()).hasSize(1);
        assertThat(constraints.slots().startDate()).isNull();

        var catalog = mock(TravelCatalogService.class);
        when(catalog.matchCity(anyString())).thenReturn(city);
        var compare = mock(TransportCompareService.class);
        var intent = planIntent();
        intent.setSlots(constraints.slots().withDefaults(LocalDate.now()));
        var plan = planner(tools(), catalog, mock(StructuredPlanner.class), mock(AgentToolLoop.class), compare)
                .plan(ctx, intent, null);

        assertThat(plan.getTripDraft().getOrigin()).isEqualTo("太原");
        assertThat(plan.getTripDraft().getPartySize()).isEqualTo(3);
        verifyNoInteractions(compare);
    }

    @Test
    @DisplayName("消息里能确定出发地时：交通对比挂进 extras（键固定），并携带两侧状态")
    void transportCompareIsAttachedToPlanExtras() {
        ToolInvoker tools = tools();
        TravelCatalogService catalog = mock(TravelCatalogService.class);
        when(catalog.matchCity(anyString())).thenReturn(city);
        TransportCompareService compare = mock(TransportCompareService.class);
        TransportCompareResult result = new TransportCompareResult("太原", "测试市",
                LocalDate.of(2026, 12, 10), 2,
                List.of(new TransportOption("train", "G1", "太原南", "测试", "06:38", "10:25", 227,
                        BigDecimal.valueOf(560), "二等座 ¥280 × 2 人（余票：有）", null, "mcp-train12306",
                        true, null, Instant.now())),
                ProviderStatus.of("train", ProviderState.AVAILABLE, null),
                ProviderStatus.of("driving", ProviderState.UNAVAILABLE, "未配置高德数据源"),
                Instant.now());
        when(compare.compare(any())).thenReturn(result);

        AgentContext ctx = context(0L);
        ctx.setMessage("从太原到测试市三日游，2人");
        AgentPlan plan = planner(tools, catalog, mock(StructuredPlanner.class), mock(AgentToolLoop.class), compare)
                .plan(ctx, planIntent(), null);

        assertThat(plan.getExtras().get(TransportCompareResult.EXTRA_KEY)).isSameAs(result);
        verify(compare).compare(any());
    }

    @Test
    @DisplayName("预算耗尽：不跑研究循环/结构化规划，规则规划照常产出方案，并记录 research/plan 降级")
    void exhaustedBudgetSkipsLlmStagesButStillProducesPlan() {
        ToolInvoker tools = tools();
        TravelCatalogService catalog = mock(TravelCatalogService.class);
        when(catalog.matchCity(anyString())).thenReturn(city);
        StructuredPlanner structured = mock(StructuredPlanner.class);
        AgentToolLoop toolLoop = mock(AgentToolLoop.class);
        AgentContext ctx = context(0L);

        AgentPlan plan = planner(tools, catalog, structured, toolLoop).plan(ctx, planIntent(), null);

        assertThat(plan).isNotNull();
        assertThat(plan.getOperations()).as("降级不等于不返回：规则规划仍要产出可确认的操作").isNotEmpty();
        verifyNoInteractions(structured);
        verifyNoInteractions(toolLoop);
        assertThat(ctx.getBudgetDegradations())
                .extracting(AgentContext.BudgetDegradation::stage)
                .contains(AgentBudget.STAGE_RESEARCH, AgentBudget.STAGE_PLAN);
        assertThat(ctx.getBudgetDegradations())
                .allSatisfy(d -> assertThat(d.detail()).contains("预算"));
    }

    @Test
    @DisplayName("预算充足：研究循环与结构化规划照常调用，不产生降级")
    void sufficientBudgetCallsLlmStages() {
        ToolInvoker tools = tools();
        TravelCatalogService catalog = mock(TravelCatalogService.class);
        when(catalog.matchCity(anyString())).thenReturn(city);
        StructuredPlanner structured = mock(StructuredPlanner.class);
        AgentToolLoop toolLoop = mock(AgentToolLoop.class);
        when(toolLoop.run(any(), anyString(), any(), anyInt()))
                .thenReturn(new AgentToolLoop.LoopResult(false, "测试跳过研究", List.of()));
        AgentContext ctx = context(30_000L);

        AgentPlan plan = planner(tools, catalog, structured, toolLoop).plan(ctx, planIntent(), null);

        assertThat(plan).isNotNull();
        assertThat(ctx.hasBudgetDegradations()).isFalse();
        verify(toolLoop).run(any(), anyString(), any(), anyInt());
        verify(structured).planNewTrip(any(), any(), anyString(), any(), any(), any(AgentBudget.class));
    }

    @Test
    @DisplayName("需求槽位的出发地会落进方案草稿（确认后写 trip.origin）")
    void originFromSlotsReachesTripDraft() {
        ToolInvoker tools = tools();
        TravelCatalogService catalog = mock(TravelCatalogService.class);
        when(catalog.matchCity(anyString())).thenReturn(city);
        StructuredPlanner structured = mock(StructuredPlanner.class);
        AgentToolLoop toolLoop = mock(AgentToolLoop.class);
        when(toolLoop.run(any(), anyString(), any(), anyInt()))
                .thenReturn(new AgentToolLoop.LoopResult(false, "测试跳过研究", List.of()));
        AgentContext ctx = context(30_000L);
        ctx.setMessage("帮我规划测试市三日游，2人，预算3000元，从南京出发");

        AgentPlan plan = planner(tools, catalog, structured, toolLoop).plan(ctx, planIntent(), null);

        assertThat(plan).isNotNull();
        assertThat(plan.getTripDraft()).isNotNull();
        assertThat(plan.getTripDraft().getOrigin()).isEqualTo("南京");
        assertThat(plan.getTripDraft().getDestination()).isEqualTo("测试市");
    }
}
