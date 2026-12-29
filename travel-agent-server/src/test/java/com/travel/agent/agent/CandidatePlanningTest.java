package com.travel.agent.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.GuideDtos;
import com.travel.agent.dto.PlanningInput;
import com.travel.agent.llm.LlmClient;
import com.travel.agent.llm.LlmMessage;
import com.travel.agent.llm.LlmProperties;
import com.travel.agent.model.Attraction;
import com.travel.agent.model.CityCatalog;
import com.travel.agent.model.Hotel;
import com.travel.agent.model.Restaurant;
import com.travel.agent.model.RouteInfo;
import com.travel.agent.service.RouteService;
import com.travel.agent.rag.RagService;
import com.travel.agent.service.AgentTraceService;
import com.travel.agent.service.BudgetService;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.service.TravelCatalogService;
import com.travel.agent.service.guide.GuidePreviewService.Reviewed;
import com.travel.agent.service.transport.TransportCompareService;
import com.travel.agent.tool.ToolInvoker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CandidatePlanningTest {
    private final ObjectMapper mapper = org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json().build();
    private final TravelCatalogService catalog = mock(TravelCatalogService.class);
    private final AgentTraceService traces = mock(AgentTraceService.class);
    private final ToolInvoker tools = mock(ToolInvoker.class);
    private final RagService rag = mock(RagService.class);
    private final AgentToolLoop research = mock(AgentToolLoop.class);
    private final List<String> prompts = new ArrayList<>();
    private final List<String> replies = new ArrayList<>();

    private static final String VALID = """
            [{"id":"c1","day":2,"start":"10:00","end":"11:00","reason":"锁定"},
             {"id":"c2","day":1,"start":"15:00","end":"16:30"}]
            """;

    private GuideDtos.Candidate visit(String id, String name, String amount, String unit) {
        var place = new GuideDtos.GuidePlace("测试城", null, null, null, null, null, null, null);
        BigDecimal price = amount == null ? null : new BigDecimal(amount);
        var basis = unit == null ? null : GuideDtos.Unit.valueOf(unit);
        var evidence = new GuideDtos.GuideEvidence(id, "s1", 1, 1, name, place, price, basis, null, null, false, null);
        return GuideDtos.Candidate.builder().candidateId(id).name(name).amount(price).unit(basis).quoteId(id)
                .category(GuideDtos.Category.ATTRACTION).required(true).included(true).evidence(List.of(evidence)).build();
    }

    private List<GuideDtos.Candidate> pair() {
        return List.of(visit("c1", "私有景点", "50", "PERSON").toBuilder()
                .slot(new GuideDtos.Slot(2, "10:00", "11:00")).build(), visit("c2", "另一个景点", "0", "TOTAL"));
    }

    private AgentPlan plan(List<GuideDtos.Candidate> items, String fields, List<String> excluded) throws Exception {
        var json = mapper.createObjectNode().put("destination", "测试城").put("adults", 3).put("kids", 0)
                .put("days", 3).put("budgetCny", 3000);
        var selection = json.putObject("guideSelection").put("previewId", "p1").put("revision", 7).putArray("candidateIds");
        items.forEach(c -> selection.add(c.candidateId()));
        if (!fields.isBlank()) {
            json.setAll((com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree("{" + fields.strip().substring(1) + "}"));
        }
        var input = mapper.treeToValue(json, PlanningInput.class);
        input.validateRequirements();
        var requirements = PlanningConstraints.from(input, new Reviewed(items, excluded));
        var ctx = new AgentContext();
        ctx.setRunId("run42");
        ctx.setUserId(42L);
        ctx.setMessage("不应发送给模型的私人备注");
        ctx.setPlanningConstraints(requirements);
        var properties = new LlmProperties();
        properties.setEnabled(!replies.isEmpty());
        properties.setApiKey("test-key");
        var scripted = new LlmClient() {
            @Override
            public String chat(List<LlmMessage> messages, double temperature) {
                prompts.add(messages.get(1).content());
                return replies.remove(0);
            }

            @Override
            public boolean available() {
                return true;
            }
        };
        var planner = new PlannerAgent(tools, catalog, mock(ItineraryService.class), new BudgetService(),
                properties, new StructuredPlanner(scripted, mapper, new SimpleMeterRegistry()),
                new PlannerDraftSupport(tools), research, new AgentTaskRecorder(traces), rag, mock(TransportCompareService.class));
        return planner.plan(ctx, IntentResult.builder().intent(IntentResult.PLAN_TRIP)
                .slots(requirements.slots().withDefaults(LocalDate.now())).build(), null);
    }

    @Test
    void validModelUsesOpaqueIdsAndRebuildablePromptOnly() throws Exception {
        replies.add(VALID);
        when(traces.recordCandidateInput(eq("run42"), eq(42L), anyString())).thenReturn(true);
        var result = plan(pair(), "", List.of());
        assertThat(result.getExtras()).containsEntry("planner", "model");
        assertThat(result.getOperations()).extracting(o -> o.getCandidate().id()).containsExactly("c2", "c1");
        assertThat(result.getOperations().get(1).getDraft().getCost()).isEqualByComparingTo("150");
        var logged = ArgumentCaptor.forClass(String.class);
        verify(traces).recordCandidateInput(eq("run42"), eq(42L), logged.capture());
        assertThat(logged.getValue()).doesNotContain("私有景点", "私人备注", "另一个景点", "测试城", "s1");
        var snapshot = mapper.readTree(logged.getValue());
        assertThat(snapshot.path("template").asText()).isEqualTo("guide-schedule-v1");
        assertThat(snapshot.path("revision").asInt()).isEqualTo(7);
        assertThat(prompts).containsExactly(snapshot.at("/messages/1/content").asText());
        verifyNoInteractions(tools, rag, research);
    }

    @Test
    void modelCannotSwitchTheBookedBranchToACheaperApprovedNamesake() throws Exception {
        var booked = branch("c1", "湖东店", "1100").toBuilder()
                .slot(new GuideDtos.Slot(1, "15:00", "15:30")).build();
        var other = branch("c2", "湖西店", "300");
        var choices = List.of(booked, other);
        var rules = plan(choices, "", List.of());
        String correct = """
                [{"id":"c1","day":1,"start":"15:00","end":"15:30"}]
                """;
        when(traces.recordCandidateInput(eq("run42"), eq(42L), anyString())).thenReturn(true);
        replies.add(correct);
        var model = plan(choices, "", List.of());
        assertThat(model.getExtras()).containsEntry("planner", "model");
        replies.add(correct.replace("c1", "c2"));
        replies.add(correct.replace("c1", "c2"));
        var fallback = plan(choices, "", List.of());
        assertThat(fallback.getExtras()).containsEntry("planner", "rules");
        for (var result : List.of(rules, model, fallback)) {
            assertThat(result.getOperations()).singleElement().satisfies(op -> {
                assertThat(op.getCandidate().id()).isEqualTo("c1");
                assertThat(op.getDraft().getTitle()).contains("湖东店");
                assertThat(op.getDraft().getStartTime().toLocalTime()).hasToString("15:00");
                assertThat(op.getDraft().getCost()).isEqualByComparingTo("1100");
            });
        }
        assertThat(prompts).hasSize(3).allSatisfy(prompt -> assertThat(prompt)
                .contains("c1 hotel", "c2 hotel").doesNotContain("湖东店", "湖西店", "1100", "300"));
    }

    private GuideDtos.Candidate branch(String id, String branch, String price) {
        var candidate = visit(id, "旅舍", price, "TOTAL");
        var place = new GuideDtos.GuidePlace("测试城", branch, null, null, null, null, null, null);
        var evidence = new GuideDtos.GuideEvidence(id, "s1", 1, 1, candidate.name(), place, candidate.amount(),
                candidate.unit(), null, null, false, null);
        return candidate.toBuilder().evidence(List.of(evidence)).category(GuideDtos.Category.HOTEL).required(false).build();
    }

    @Test
    void mergedHotelKeepsBranchAndLocationFromTheSecondSourceInRulesAndModel() throws Exception {
        var first = visit("c1", "旅舍", null, null);
        var place = new GuideDtos.GuidePlace("测试城", "湖东店", "东路", null, null, BigDecimal.valueOf(30),
                BigDecimal.valueOf(120), GuideDtos.CoordinateSystem.GCJ02);
        var quote = new GuideDtos.GuideEvidence("c2", "s2", null, null, "旅舍", place, BigDecimal.valueOf(1100),
                GuideDtos.Unit.TOTAL, null, null, false, GuideDtos.Category.HOTEL);
        var booked = first.toBuilder().category(GuideDtos.Category.HOTEL).evidence(List.of(first.evidence().get(0), quote))
                .amount(quote.amount()).unit(quote.unit()).quoteId(quote.id()).slot(new GuideDtos.Slot(1, "15:00", "15:30")).build();
        var rules = plan(List.of(booked), "", List.of());
        when(traces.recordCandidateInput(eq("run42"), eq(42L), anyString())).thenReturn(true);
        replies.add("""
                [{"id":"c1","day":1,"start":"15:00","end":"15:30"}]
                """);
        var model = plan(List.of(booked), "", List.of());
        assertThat(model.getExtras()).containsEntry("planner", "model");
        for (var plan : List.of(rules, model)) {
            var hotel = plan.getOperations().get(0).getDraft();
            assertThat(hotel.getTitle()).isEqualTo("入住 · 旅舍（湖东店）");
            assertThat(hotel.getLatitude()).isEqualTo(30.0);
            assertThat(hotel.getLongitude()).isEqualTo(120.0);
            assertThat(hotel.getCost()).isEqualByComparingTo("1100");
            assertThat(plan.getPendingCosts()).doesNotContain("转场待核实");
        }
        assertThat(prompts).allSatisfy(p -> assertThat(p).doesNotContain("湖东店", "东路", "1100"));
    }

    @Test
    void modelCannotBypassLunchLimitByListingCatalogMealBeforeReservation() throws Exception {
        var booked = visit("c1", "约好的午餐", "60", "TOTAL").toBuilder().category(GuideDtos.Category.RESTAURANT)
                .slot(new GuideDtos.Slot(1, "13:00", "14:00")).build();
        when(catalog.matchCity("测试城")).thenReturn(new CityCatalog("测试城", List.of(), List.of(),
                List.of(new Restaurant("3", "备选餐厅", "小吃", 10, 4, 30, 120, ""))));
        when(traces.recordCandidateInput(eq("run42"), eq(42L), anyString())).thenReturn(true);
        String extra = """
                {"id":"r1","day":1,"start":"11:30","end":"12:30"}
                """;
        String fixed = """
                {"id":"c1","day":1,"start":"13:00","end":"14:00"}
                """;
        replies.add("[" + extra + "," + fixed + "]");
        replies.add("[" + fixed + "," + extra + "]");
        var result = plan(List.of(booked), """
                ,"days":1,"meals":{"breakfast":0,"lunch":1,"dinner":0}
                """, List.of());
        assertThat(result.getExtras()).containsEntry("planner", "rules");
        assertThat(result.getOperations()).extracting(o -> o.getDraft().getTitle()).containsExactly("午餐 · 约好的午餐");
        assertThat(prompts).hasSize(2);
    }

    @Test
    void inputRecordFailurePreventsAnyModelCall() throws Exception {
        replies.add(VALID);
        var result = plan(pair(), "", List.of());
        assertThat(prompts).isEmpty();
        assertThat(result.getExtras()).containsEntry("planner", "rules");
        verifyNoInteractions(tools, rag, research);
    }

    @Test
    void invalidIdentityPriceTimeOrMissingAppointmentRejectsEntireAnswerAndFallsBack() throws Exception {
        when(traces.recordCandidateInput(eq("run42"), eq(42L), anyString())).thenReturn(true);
        for (String invalid : List.of(VALID.replace("c2", "other"), VALID.replace("c2", "c1"),
                VALID.replace("\"day\":2", "\"day\":4"), VALID.replace("10:00", "11:00").replace("\"end\":\"11:00", "\"end\":\"12:00"),
                VALID.replace("\"reason\"", "\"price\""), VALID.replace("16:30", "16:20"),
                VALID.substring(0, VALID.indexOf("},") + 1) + "]", "[]", "null", "[] {}")) {
            replies.add(invalid);
            replies.add(invalid);
            prompts.clear();
            var result = plan(pair(), "", List.of());
            assertThat(result.getExtras()).as(invalid).containsEntry("planner", "rules");
            assertThat(prompts).hasSize(2);
            assertThat(CandidatePlan.preserves(result, result)).isTrue();
        }
        replies.add("bad");
        replies.add(VALID);
        assertThat(plan(pair(), "", List.of()).getExtras()).containsEntry("planner", "model");
    }

    @Test
    void commitmentsSurviveSerializationAndRejectDroppedShiftedOrRepricedItems() throws Exception {
        var source = plan(pair(), "", List.of());
        var copy = mapper.readValue(mapper.writeValueAsString(source), AgentPlan.class);
        assertThat(CandidatePlan.preserves(source, copy)).isTrue();
        var op = copy.getOperations().get(1);
        var row = op.getDraft();
        row.setStartTime(row.getStartTime().plusMinutes(10));
        row.setEndTime(row.getEndTime().plusMinutes(10));
        assertThat(CandidatePlan.preserves(source, copy)).isFalse();
        row.setStartTime(row.getStartTime().minusMinutes(10));
        row.setEndTime(row.getEndTime().minusMinutes(10));
        row.setCost(BigDecimal.ONE);
        assertThat(CandidatePlan.preserves(source, copy)).isFalse();
        copy.removeOperation(op);
        assertThat(CandidatePlan.preserves(source, copy)).isFalse();
    }

    @Test
    void lodgingExplicitRoomsTotalAndOneDayAreMutuallyExclusive() throws Exception {
        var hotel = visit("c1", "云间", "300", "ROOM_NIGHT").toBuilder().category(GuideDtos.Category.HOTEL).build();
        var trip = List.of(hotel);
        assertThat(plan(trip, "", List.of()).getExtras().get("total")).isEqualTo(new BigDecimal("1200"));
        assertThat(plan(trip, ",\"rooms\":1", List.of()).getExtras().get("total")).isEqualTo(new BigDecimal("600"));
        var total = hotel.toBuilder().unit(GuideDtos.Unit.TOTAL).amount(new BigDecimal("1100")).build();
        assertThat(plan(List.of(total), "", List.of()).getExtras().get("total")).isEqualTo(new BigDecimal("1100"));
        var day = plan(List.of(hotel.toBuilder().required(false).build(), pair().get(1)), ",\"days\":1", List.of());
        assertThat(day.getOperations()).singleElement().satisfies(o -> assertThat(o.getDraft().getItemType()).isEqualTo("attraction"));
        assertThat(plan(trip, ",\"days\":1", List.of()).getOperations()).isEmpty();
    }

    @Test
    void missingFreeManualAndUnverifiedChildrenAreDistinct() throws Exception {
        var items = List.of(visit("c1", "未知", null, null), visit("c2", "免费", "0", "TOTAL"),
                visit("c3", "手填", "20", "TOTAL").toBuilder().manualPrice(true).build(),
                visit("c4", "成人门票", "50", "PERSON"));
        var plan = plan(items, ",\"kids\":1", List.of());
        assertThat(plan.getOperations()).extracting(o -> o.getDraft().getCost())
                .containsExactly(null, BigDecimal.ZERO, new BigDecimal("20"), null);
        assertThat(plan.getPendingCosts()).contains("未知价格", "成人门票价格");
        assertThat(plan.getOperations().get(2).getDetail()).contains("手填估价");
    }

    @Test
    void hardExclusionsProtectCatalogFallbackAndBudgetCannotReplaceLodging() throws Exception {
        var hotel = visit("c1", "云间", "300", "ROOM_NIGHT").toBuilder().category(GuideDtos.Category.HOTEL).build();
        var catalogCity = new CityCatalog("测试城",
                List.of(new Attraction("1", "西湖", "outdoor", List.of(), 30, 120, 20, 1, 4, "")),
                List.of(new Hotel("2", "云间", false, 50, 4, 30, 120, "")),
                List.of(new Restaurant("3", "早餐店", "小吃", 10, 4, 30, 120, "")));
        when(catalog.matchCity("测试城")).thenReturn(catalogCity);
        var result = plan(List.of(hotel), """
                ,"budgetCny":50,"meals":{"breakfast":2,"lunch":0,"dinner":0}
                """, List.of("西 湖"));
        assertThat(result.getOperations()).extracting(o -> o.getDraft().getTitle())
                .containsExactly("早餐 · 早餐店", "入住 · 云间");
        assertThat(result.getReasoning()).contains("早餐缺 1 餐");
        assertThat(result.getOperations().get(1).getDraft().getCost()).isEqualByComparingTo("1200");
        assertThat(catalogCity.attractions()).hasSize(1);
        var repair = new PlanRepairService(mock(PlanInspector.class), mock(RouteService.class));
        assertThat(repair.repair(result, null).changed()).isFalse();
    }
    private GuideDtos.Candidate located(String id, int latitude) {
        var candidate = visit(id, "地点" + latitude, "20", "PERSON");
        var place = new GuideDtos.GuidePlace("测试城", null, null, null, null, BigDecimal.valueOf(latitude),
                BigDecimal.valueOf(120), GuideDtos.CoordinateSystem.GCJ02);
        var evidence = new GuideDtos.GuideEvidence(id, "s1", 1, 1, candidate.name(), place, candidate.amount(),
                candidate.unit(), null, null, false, null);
        return candidate.toBuilder().evidence(List.of(evidence)).build();
    }

    @Test
    void finalAdjacentLocationsDetermineFareAndFixedVisitCannotBeRetimed() throws Exception {
        var route = new RouteInfo(12, 120, 35, 45, "estimated");
        var first = located("c1", 30).toBuilder().slot(new GuideDtos.Slot(1, "09:00", "10:00")).build();
        var middle = located("c2", 31).toBuilder().required(false).build();
        var last = located("c3", 32).toBuilder().slot(new GuideDtos.Slot(1, "12:30", "13:00")).build();
        when(tools.invoke(any(), eq("calculate_route"), any())).thenReturn(route);
        var result = plan(List.of(first, middle, last), ",\"budgetCny\":170,\"pace\":\"packed\"", List.of());
        assertThat(result.getOperations()).extracting(o -> o.getDraft().getTitle())
                .containsExactly("地点30", "市内交通 · 地点30 → 地点32", "地点32");
        assertThat((BigDecimal) result.getExtras().get("total")).isEqualByComparingTo("165");
        var service = mock(RouteService.class);
        var repair = new PlanRepairService(mock(PlanInspector.class), service);
        assertThat(repair.repair(result, null).changed()).isFalse();
        verifyNoInteractions(service);
    }

    @Test
    void failedRouteQuoteIsNotAFreeRide() throws Exception {
        var result = plan(List.of(located("c1", 30), located("c2", 31)), "", List.of());
        assertThat(result.getPendingCosts()).containsExactly("转场待核实", "住宿");
        assertThat(result.getOperations()).hasSize(2);
        assertThat(result.getReasoning()).contains("已知小计");
    }

    @Test
    void transferRepairMovesFlexibleVisitWithoutChangingCostOrLength() throws Exception {
        var route = new RouteInfo(12, 120, 35, 45, "estimated");
        var first = located("c1", 30).toBuilder().slot(new GuideDtos.Slot(1, "09:00", "10:00")).build();
        when(tools.invoke(any(), eq("calculate_route"), any())).thenReturn(route);
        var result = plan(List.of(first, located("c2", 31)), "", List.of());
        var service = mock(RouteService.class);
        when(service.route(30, 120, 31, 120)).thenReturn(route);
        var repair = new PlanRepairService(mock(PlanInspector.class), service);
        assertThat(repair.repair(result, null).changed()).isTrue();
        var moved = result.getOperations().get(2).getDraft();
        assertThat(moved.getStartTime().toLocalTime()).hasToString("10:40");
        assertThat(moved.getCost()).isEqualByComparingTo("60");
        assertThat(CandidatePlan.preserves(result, result)).isTrue();
    }
}
