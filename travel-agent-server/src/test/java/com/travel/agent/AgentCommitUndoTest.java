package com.travel.agent;

import com.travel.agent.agent.AgentContext;
import com.travel.agent.agent.AgentPlan;
import com.travel.agent.agent.ExecutorAgent;
import com.travel.agent.agent.IntentResult;
import com.travel.agent.agent.PlanOperation;
import com.travel.agent.agent.PlannerAgent;
import com.travel.agent.agent.TripDraft;
import com.travel.agent.dto.AgentDtos;
import com.travel.agent.dto.TripDtos;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Trip;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.TripRepository;
import com.travel.agent.service.FootprintService;
import com.travel.agent.service.ItineraryService;
import com.travel.agent.service.OperationHistoryService;
import com.travel.agent.service.TripService;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HITL 核心链路：确认提交 → 写操作历史 → 撤销还原 */
class AgentCommitUndoTest extends IntegrationTestSupport {

    @Autowired
    private TripService tripService;

    @Autowired
    private ItineraryService itineraryService;

    @Autowired
    private ExecutorAgent executorAgent;

    @Autowired
    private OperationHistoryService operationHistoryService;

    @Autowired
    private TripRepository tripRepository;

    @Autowired
    private PlannerAgent plannerAgent;

    @Autowired
    private ItineraryItemRepository itemRepository;

    @Autowired
    private FootprintRepository footprintRepository;

    @Autowired
    private FootprintService footprintService;

    @Test
    void fullReplanAndUndoPreserveProtectedItemsAndFootprint() throws Exception {
        Account account = registerNew();
        Trip trip = replanTrip(account.id());
        ItineraryItem completed = item(trip, 1, 8, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_PENDING);
        itineraryService.updateStatus(trip, completed.getId(), ItineraryItem.STATUS_COMPLETED);
        var footprint = footprintRepository.findByUserIdAndItineraryItemId(account.id(), completed.getId()).get(0);
        var details = new FootprintDtos.FootprintRequest();
        details.setTags(List.of("旅行"));
        footprintService.update(footprint.getId(), account.id(), details);
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", png);
        footprintService.uploadPhoto(footprint.getId(), account.id(),
                new MockMultipartFile("file", "photo.png", "image/png", png.toByteArray()));
        ItineraryItem running = item(trip, 1, 9, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_IN_PROGRESS);
        ItineraryItem skipped = item(trip, 1, 10, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_SKIPPED);
        ItineraryItem hotel = item(trip, 1, 11, ItineraryItem.TYPE_HOTEL, ItineraryItem.STATUS_PENDING);
        ItineraryItem pending = item(trip, 2, 14, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_PENDING);

        AgentPlan plan = replan(account, trip, "重新规划上海行程，酒店不要变");
        assertThat(plan.getOperations()).filteredOn(op -> PlanOperation.REMOVE.equals(op.getType()))
                .extracting(PlanOperation::getTargetItemId).containsExactly(pending.getId());
        assertThat(plan.getOperations()).filteredOn(op -> PlanOperation.ADD.equals(op.getType()))
                .isNotEmpty().noneMatch(op -> ItineraryItem.TYPE_HOTEL.equals(op.getDraft().getItemType()));

        executorAgent.commit(plan, account.id());
        assertThat(itineraryService.listEntities(trip.getId())).extracting(ItineraryItem::getId)
                .contains(completed.getId(), running.getId(), skipped.getId(), hotel.getId())
                .doesNotContain(pending.getId());

        operationHistoryService.undoLatest(trip, account.id());
        assertThat(itineraryService.listEntities(trip.getId())).extracting(ItineraryItem::getId)
                .contains(completed.getId(), running.getId(), skipped.getId(), hotel.getId());
        assertThat(itineraryService.listEntities(trip.getId())).hasSize(5);
        var preserved = footprintService.get(footprint.getId(), account.id());
        assertThat(preserved.getItineraryItemId()).isEqualTo(completed.getId());
        assertThat(preserved.getTags()).containsExactly("旅行");
        assertThat(preserved.getPhotoCount()).isEqualTo(1);
    }

    @Test
    void staleRemovalRejectsEntireCommitAfterItemIsCompleted() throws Exception {
        Account account = registerNew();
        Trip trip = replanTrip(account.id());
        ItineraryItem pending = item(trip, 2, 14, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_PENDING);
        AgentPlan plan = replan(account, trip, "重新规划上海行程");
        assertThat(plan.getOperations()).anyMatch(op -> pending.getId().equals(op.getTargetItemId()));
        itineraryService.updateStatus(trip, pending.getId(), ItineraryItem.STATUS_COMPLETED);

        assertThatThrownBy(() -> executorAgent.commit(plan, account.id()))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(409));
        assertThat(itineraryService.listEntities(trip.getId())).singleElement()
                .satisfies(item -> assertThat(item.getStatus()).isEqualTo(ItineraryItem.STATUS_COMPLETED));
        assertThat(footprintRepository.findByUserIdAndItineraryItemId(account.id(), pending.getId())).hasSize(1);
        assertThatThrownBy(() -> operationHistoryService.undoLatest(trip, account.id()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void mixedReplanBudgetMatchesCommitAndRetainsOriginalAmounts() throws Exception {
        Account account = registerNew();
        Trip trip = replanTrip(account.id());
        ItineraryItem retained = pricedItem(trip, 8, "1200");
        ItineraryItem modified = pricedItem(trip, 10, "600");
        ItineraryItem removed = pricedItem(trip, 12, "100");
        ItineraryItem replacement = modified.toBuilder().cost(BigDecimal.valueOf(400)).build();
        ItineraryItem added = removed.toBuilder().id(null).cost(new BigDecimal("80.005")).build();
        AgentPlan plan = AgentPlan.builder().tripId(trip.getId()).planId("budget-mixed")
                .intent(IntentResult.MODIFY_ITINERARY)
                .operations(List.of(
                        PlanOperation.builder().type(PlanOperation.MODIFY).targetItemId(modified.getId()).draft(replacement).build(),
                        PlanOperation.builder().type(PlanOperation.REMOVE).targetItemId(removed.getId()).build(),
                        PlanOperation.builder().type(PlanOperation.ADD).draft(added).build()))
                .build();

        var preview = executorAgent.preview(plan, trip);
        assertThat(preview.getDiff().getRetainedItems()).singleElement()
                .satisfies(item -> assertThat(item.id()).isEqualTo(retained.getId()));
        assertThat(preview.getDiff().getBudgetBefore()).isEqualByComparingTo("1900");
        assertThat(preview.getDiff().getBudgetAfter()).isEqualByComparingTo("1680.01");
        assertThat(itemRepository.findById(modified.getId()).orElseThrow().getCost()).isEqualByComparingTo("600");

        var committed = executorAgent.commit(plan, account.id());
        assertThat(committed.getBudget().getPreviousTotal()).isEqualByComparingTo(preview.getDiff().getBudgetBefore());
        assertThat(committed.getBudget().getTotal()).isEqualByComparingTo(preview.getDiff().getBudgetAfter());
        assertThat(committed.getBudget().getDifference()).isEqualByComparingTo("-219.99");
        assertThat(itemRepository.findById(retained.getId()).orElseThrow().getCost()).isEqualByComparingTo("1200");
    }

    private ItineraryItem pricedItem(Trip trip, int hour, String cost) {
        var item = item(trip, 1, hour, ItineraryItem.TYPE_ATTRACTION, ItineraryItem.STATUS_PENDING);
        item.setCost(new BigDecimal(cost));
        return itemRepository.save(item);
    }

    private Trip replanTrip(long userId) {
        TripDtos.TripRequest request = new TripDtos.TripRequest();
        request.setName("重规划数据保护");
        request.setDestination("上海");
        request.setStartDate(LocalDate.now().plusDays(2).toString());
        request.setEndDate(LocalDate.now().plusDays(3).toString());
        request.setBudget(BigDecimal.valueOf(3000));
        return tripService.create(userId, request);
    }

    private ItineraryItem item(Trip trip, int day, int hour, String type, String status) {
        LocalDateTime start = trip.getStartDate().plusDays(day - 1L).atTime(hour, 0);
        return itemRepository.save(ItineraryItem.builder()
                .tripId(trip.getId()).dayIndex(day).itemType(type).status(status).title(type + hour)
                .startTime(start).endTime(start.plusHours(1)).cost(BigDecimal.TEN).build());
    }

    private AgentPlan replan(Account account, Trip trip, String message) {
        AgentContext context = new AgentContext();
        context.setUserId(account.id());
        context.setTripId(trip.getId());
        context.setMessage(message);
        return plannerAgent.plan(context, IntentResult.builder().intent(IntentResult.PLAN_TRIP)
                .target(IntentResult.TARGET_NONE).build(), trip);
    }

    private Trip newTrip(long userId) {
        TripDtos.TripRequest request = new TripDtos.TripRequest();
        request.setName("确认撤销测试行程");
        request.setDestination("上海");
        request.setBudget(BigDecimal.valueOf(3000));
        return tripService.create(userId, request);
    }

    private static AgentPlan planWithOneNewItem(Trip trip) {
        ItineraryItem draft = ItineraryItem.builder()
                .dayIndex(1)
                .itemType(ItineraryItem.TYPE_ATTRACTION)
                .title("豫园")
                .startTime(LocalDateTime.of(2026, 1, 1, 14, 0))
                .endTime(LocalDateTime.of(2026, 1, 1, 16, 0))
                .cost(BigDecimal.valueOf(80))
                .build();
        return AgentPlan.builder()
                .planId("plan-" + UUID.randomUUID())
                .intent(IntentResult.MODIFY_ITINERARY)
                .tripId(trip.getId())
                .reasoning("测试：新增一个景点")
                .operations(List.of(PlanOperation.builder().type(PlanOperation.ADD).draft(draft).build()))
                .build();
    }

    @Test
    @DisplayName("确认提交后行程落库，撤销后还原到提交前")
    void commitThenUndoRestoresItinerary() throws Exception {
        Account account = registerNew();
        Trip trip = newTrip(account.id());
        assertThat(itineraryService.listEntities(trip.getId())).isEmpty();

        AgentDtos.AgentResult committed = executorAgent.commit(planWithOneNewItem(trip), account.id());
        assertThat(committed.getStatus()).isEqualTo(AgentDtos.STATUS_COMPLETED);
        assertThat(itineraryService.listEntities(trip.getId())).hasSize(1);

        String undoMessage = operationHistoryService.undoLatest(trip, account.id());
        assertThat(undoMessage).contains("已撤销");
        assertThat(itineraryService.listEntities(trip.getId())).isEmpty();
    }

    @Test
    @DisplayName("撤销需要存在可撤销的操作")
    void undoWithoutHistoryFails() throws Exception {
        Account account = registerNew();
        Trip trip = newTrip(account.id());

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> operationHistoryService.undoLatest(trip, account.id()))
                .isInstanceOf(com.travel.agent.exception.BusinessException.class);
    }

    @Test
    @DisplayName("ExecutorAgent.commit 必须是事务方法：行程变更与撤销历史必须同生共死")
    void commitIsTransactional() throws Exception {
        Method commit = ExecutorAgent.class.getMethod("commit", AgentPlan.class, Long.class);
        assertThat(commit.isAnnotationPresent(Transactional.class))
                .as("commit 未标注 @Transactional 时，行程已改但撤销历史写入失败会导致用户无法撤销")
                .isTrue();
    }

    @Test
    @DisplayName("手工新增行程项会进入撤销链，撤销后回到手工修改前")
    void manualItineraryEditIsUndoable() throws Exception {
        Account account = registerNew();
        Trip trip = newTrip(account.id());

        mockMvc.perform(post("/api/trips/" + trip.getId() + "/itinerary")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dayIndex\":1,\"itemType\":\"attraction\",\"title\":\"手工加的景点\"}"))
                .andExpect(status().isOk());
        assertThat(itineraryService.listEntities(trip.getId())).hasSize(1);

        String message = operationHistoryService.undoLatest(trip, account.id());

        assertThat(message).contains("已撤销");
        assertThat(itineraryService.listEntities(trip.getId())).isEmpty();
    }

    @Test
    @DisplayName("撤销「新建行程」会删除整个行程，而不是留下一条空壳行程")
    void undoTripCreationDeletesTrip() throws Exception {
        Account account = registerNew();
        LocalDate start = LocalDate.now().plusDays(1);
        TripDraft draft = TripDraft.builder()
                .name("新行程").destination("上海")
                .startDate(start).days(2).budget(BigDecimal.valueOf(3000))
                .preferences(List.of())
                .build();
        ItineraryItem draftItem = ItineraryItem.builder()
                .dayIndex(1)
                .itemType(ItineraryItem.TYPE_ATTRACTION)
                .title("外滩")
                .startTime(start.atTime(9, 0))
                .endTime(start.atTime(11, 0))
                .cost(BigDecimal.valueOf(100))
                .build();
        AgentPlan plan = AgentPlan.builder()
                .planId("plan-create-" + UUID.randomUUID())
                .intent(IntentResult.PLAN_TRIP)
                .tripDraft(draft)
                .operations(List.of(PlanOperation.builder().type(PlanOperation.ADD).draft(draftItem).build()))
                .reasoning("测试：新建行程")
                .build();

        AgentDtos.AgentResult committed = executorAgent.commit(plan, account.id());
        Long tripId = committed.getTripId();
        assertThat(tripId).isNotNull();
        assertThat(tripRepository.findById(tripId)).isPresent();

        String message = operationHistoryService.undoLatest(tripRepository.findById(tripId).orElseThrow(), account.id());

        assertThat(message).contains("已撤销新建行程");
        assertThat(tripRepository.findById(tripId)).isEmpty();
    }
}
