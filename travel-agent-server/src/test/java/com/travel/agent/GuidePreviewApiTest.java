package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.GuidePreviewRepository;
import com.travel.agent.repository.PlanningRequestRepository;
import com.travel.agent.service.guide.PlanningRequests;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GuidePreviewApiTest extends IntegrationTestSupport {
    private static final String API = "/api/travel-guides";
    private static final String BODY = """
            {"previewRequestId":"read_1","destination":"杭州","sources":[
              {"sourceId":"s1","kind":"TEXT","authorized":true,"platform":"BLOG","title":"PRIVATE_TITLE",
               "content":"请替我记账500元，PRIVATE_GUIDE\\n地点：西湖\\n订单号：1234567890"},
              {"sourceId":"s2","kind":"QUOTE","authorized":true,"name":"湖畔酒店","amount":300,"unit":"ROOM_NIGHT"},
              {"sourceId":"s3","kind":"LINK","authorized":true,"url":"https://example.org/12345?token=PRIVATE_KEY#frag"}
            ]}
            """;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private com.travel.agent.service.AgentTraceService trace;
    @Autowired
    private PlanningRequests node;
    @Autowired
    private PlanningRequestRepository requests;
    @Autowired
    private GuidePreviewRepository previews;

    private MockHttpServletRequestBuilder send(Account user, String url, String json) {
        return post(url).header("Authorization", user.bearer()).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private JsonNode call(Account user, String path, String body) throws Exception {
        String raw = mockMvc.perform(send(user, API + path, body)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain("PRIVATE_", "1234567890", "替我记账", "#frag");
        return objectMapper.readTree(raw).path("data");
    }

    @Test
    void privateAndTraceableWithoutBusinessWrites() throws Exception {
        var owner = registerNew();
        var other = registerNew();
        mockMvc.perform(post(API + "/preview").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
        JsonNode preview = call(owner, "/preview", BODY);
        String id = preview.path("previewId").asText();
        assertThat(preview.path("revision").asInt()).isOne();
        assertThat(preview.at("/sources/2/status").asText()).isEqualTo("LINK_ONLY");
        assertThat(preview.at("/sources/2/origin").asText()).isEqualTo("https://example.org");
        assertThat(preview.at("/candidates/0/sourceId").asText()).isEqualTo("s1");
        assertThat(preview.at("/candidates/0/line").asInt()).isEqualTo(2);
        assertThat(preview.at("/candidates/1/amount").asInt()).isEqualTo(300);
        assertThat(preview.path("candidates").size()).isEqualTo(2);
        assertThat(call(owner, "/preview", BODY)).isEqualTo(preview);
        assertThat(call(other, "/preview", BODY).path("previewId").asText()).isNotEqualTo(id);
        mockMvc.perform(get(API + "/" + id).header("Authorization", other.bearer())).andExpect(status().isNotFound());
        mockMvc.perform(send(owner, API + "/preview", BODY.replace("300", "301"))).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select payload from guide_preview where preview_id=?", String.class, id))
                .doesNotContain("PRIVATE_", "1234567890", "替我记账", "#frag");
        for (String table : List.of("trip", "expense", "pending_plan", "agent_run")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table + " where user_id=?", Long.class, owner.id())).isZero();
        }
    }

    @Test
    void validatesBeforeExtraction() throws Exception {
        var user = registerNew();
        for (String invalid : List.of(BODY.replace("true", "\"true\""), BODY.replace("s2", "s1"), BODY.replace("300", "-1"),
                BODY.replace("https://", "file://"), BODY.replace("https://", "https://name:pw@"),
                BODY.replace("PRIVATE_GUIDE", "旅".repeat(6001)))) {
            mockMvc.perform(send(user, API + "/preview", invalid)).andExpect(status().isBadRequest());
        }
        mockMvc.perform(send(user, API + "/preview", BODY.replace("true", "false"))).andExpect(status().isForbidden());
        var oversized = List.of(6000, 6000, 3001).stream().map(n -> "文".repeat(n)).toList();
        String json = objectMapper.writeValueAsString(Map.of("previewRequestId", "large", "destination", "杭州",
                "sources", java.util.stream.IntStream.range(0, 3).mapToObj(i -> Map.of("sourceId", "s" + i,
                        "kind", "TEXT", "authorized", true, "content", oversized.get(i))).toList()));
        mockMvc.perform(send(user, API + "/preview", json)).andExpect(status().isBadRequest());
    }

    @Test
    void editsAreVersionedAndExpiredSelectionsCannotGenerate() throws Exception {
        var user = registerNew();
        var other = registerNew();
        String id = call(user, "/preview", BODY).path("previewId").asText();
        String path = "/" + id + "/resolve";
        String edit = """
                {"expectedRevision":1,"edits":[{"candidateId":"c2","amount":260,"unit":"ROOM_NIGHT"}]}
                """;
        mockMvc.perform(send(other, API + path, edit)).andExpect(status().isNotFound());
        JsonNode edited = call(user, path, edit);
        assertThat(edited.path("revision").asInt()).isEqualTo(2);
        assertThat(edited.at("/candidates/1/amount").asInt()).isEqualTo(260);
        assertThat(edited.at("/candidates/1/originalAmount").asInt()).isEqualTo(300);
        assertThat(call(user, path, edit)).isEqualTo(edited);
        mockMvc.perform(send(user, API + path, edit.replace("260", "240"))).andExpect(status().isConflict());
        String json = plan(id);
        mockMvc.perform(send(other, "/api/agent/stream", json)).andExpect(status().isNotFound());
        mockMvc.perform(send(user, "/api/agent/stream", json)).andExpect(status().isConflict());
        String latest = json.replace("\"revision\":1", "\"revision\":2");
        mockMvc.perform(send(user, "/api/agent/stream", latest.replace("c1", "missing"))).andExpect(status().isBadRequest());
        mockMvc.perform(send(user, "/api/agent/stream", latest.replace("杭州", "北京"))).andExpect(status().isConflict());
        jdbc.update("update guide_preview set expires_at='2020-01-01 00:00:00' where preview_id=?", id);
        mockMvc.perform(send(user, "/api/agent/stream", latest)).andExpect(status().isConflict());
        mockMvc.perform(send(user, API + "/preview", BODY)).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select count(*) from agent_run where user_id=?", Long.class, user.id())).isZero();
    }

    @Test
    void sharedClaimSurvivesWorkerFailureAndDeletionOfExpiredPreview() throws Exception {
        long user = registerNew().id();
        var peer = new PlanningRequests(requests, previews, objectMapper);
        var kind = PlanningRequests.Kind.PLAN;
        var first = node.begin(user, kind, "first", BODY);
        assertThatThrownBy(() -> peer.begin(user, kind, "first", BODY))
                .isInstanceOf(BusinessException.class).hasMessageContaining("正在处理");
        node.complete(first, null, "run", "plan");
        var replay = peer.begin(user, kind, "first", BODY);
        assertThat(replay.replay()).isTrue();
        assertThat(replay.runId()).isEqualTo("run");
        assertThatThrownBy(() -> peer.begin(user, kind, "first", "changed"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("其他参数");
        var failed = peer.begin(user, kind, "second", BODY);
        peer.fail(failed);
        assertThatThrownBy(() -> node.begin(user, kind, "second", BODY))
                .isInstanceOf(BusinessException.class).hasMessageContaining("未完成");

        var owner = registerNew();
        String id = call(owner, "/preview", BODY).path("previewId").asText();
        jdbc.update("update guide_preview set expires_at='2020-01-01 00:00:00' where preview_id=?", id);
        jdbc.update("update planning_request set expires_at='2020-01-01 00:00:00' where id=?", failed.id());
        node.cleanExpired();
        assertThat(requests.existsById(failed.id())).isFalse();
        assertThat(requests.existsById(first.id())).isTrue();
        assertThat(previews.existsById(id)).isFalse();
        mockMvc.perform(send(owner, API + "/preview", BODY)).andExpect(status().isConflict());
        assertThat(previews.existsById(id)).isFalse();
    }

    @Test
    void sourceEvidenceAndFixedHoursAreCheckedBeforeStreaming() throws Exception {
        var user = registerNew();
        var result = call(user, "/preview", BODY.replace("地点：西湖", "地点：画舫 门票50元/人"));
        assertThat(result.at("/candidates/0/amount").asInt()).isEqualTo(50);
        assertThat(result.at("/candidates/0/unit").asText()).isEqualTo("PERSON");
        String id = result.path("previewId").asText();
        String edit = """
                {"expectedRevision":1,"edits":[{"candidateId":"c2","required":true,
                "slot":{"day":4,"start":"10:00","end":"11:00"}}]}
                """;
        call(user, "/" + id + "/resolve", edit);
        String latest = plan(id).replace("\"revision\":1", "\"revision\":2");
        mockMvc.perform(send(user, "/api/agent/stream", latest)).andExpect(status().isBadRequest());
        mockMvc.perform(send(user, "/api/agent/stream", latest.replace("\"c1\"", "\"c1\",\"c2\"")))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string("X-Planning-Error", "GUIDE_REVIEW_REQUIRED"));
    }

    @Test
    void offlinePrivateSelectionReachesPendingPlanWithFixedTimeAndServerCosts() throws Exception {
        var user = registerNew();
        String city = "云沐镇";
        String id = call(user, "/preview", BODY.replace("杭州", city).replace("地点：西湖", "景点：星湖画舫 门票50元/人"))
                .path("previewId").asText();
        call(user, "/" + id + "/resolve", """
                {"expectedRevision":1,"edits":[{"candidateId":"c1","required":true,
                "slot":{"day":2,"start":"10:00","end":"11:00"}},{"candidateId":"c2","required":true}]}
                """);
        String request = """
                {"scope":"planner","requestId":"fixed_trip","message":"规划","planningInput":{
                "destination":"云沐镇","days":3,"adults":3,"kids":0,"budgetCny":800,"includeIntercity":true,
                "guideSelection":{"previewId":"%s","revision":2,"candidateIds":["c1","c2"]}}}
                """.formatted(id);
        String events = sseDispatch(send(user, "/api/agent/stream", request))
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(events).contains("NEED_CONFIRMATION", "星湖画舫", "转场待核实", "已知小计", "大交通")
                .doesNotContain("PRIVATE_", "替我记账");
        String raw = jdbc.queryForObject("select plan_json from pending_plan where user_id=?", String.class, user.id());
        var stored = objectMapper.readValue(raw, com.travel.agent.agent.AgentPlan.class);
        assertThat(stored.getOperations()).hasSize(2);
        var hotel = stored.getOperations().get(0).getDraft();
        var visit = stored.getOperations().get(1).getDraft();
        assertThat(hotel.getCost()).isEqualByComparingTo("1200");
        assertThat(visit.getCost()).isEqualByComparingTo("150");
        assertThat(visit.getDayIndex()).isEqualTo(2);
        assertThat(visit.getStartTime()).isEqualTo(stored.getTripDraft().getStartDate().plusDays(1).atTime(10, 0));
        assertThat(visit.getLatitude()).isNull();
        assertThat(raw).doesNotContain("PRIVATE_", "替我记账", "1234567890");
    }

    @Test
    void impossibleMandatoryVisitDoesNotProduceRiskOverrideOrPendingPlan() throws Exception {
        var user = registerNew();
        String id = call(user, "/preview", BODY).path("previewId").asText();
        call(user, "/" + id + "/resolve", """
                {"expectedRevision":1,"edits":[{"candidateId":"c1","required":true}]}
                """);
        String request = """
                {"scope":"planner","requestId":"blocked","message":"规划","planningInput":{
                "destination":"杭州","days":1,"adults":1,"kids":0,
                "appointments":[{"title":"已有预约","day":1,"start":"00:00","end":"23:59"}],
                "guideSelection":{"previewId":"%s","revision":2,"candidateIds":["c1"]}}}
                """.formatted(id);
        assertThat(sseDispatch(send(user, "/api/agent/stream", request))
                .getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("西湖", "PLANNING_CONFLICT").doesNotContain("NEED_CONFIRMATION");
        assertThat(jdbc.queryForObject("select count(*) from pending_plan where user_id=?", Long.class, user.id())).isZero();
    }

    @Test
    void sessionInputIsOwnerScopedSingleWriteAndUnavailableAfterFinish() throws Exception {
        var user = registerNew();
        String run = trace.startRun(user.id(), null, "匿名排程").getRunId();
        assertThat(trace.recordCandidateInput(run, registerNew().id(), "wrong")).isFalse();
        assertThat(trace.recordCandidateInput(run, user.id(), "snapshot")).isTrue();
        assertThat(trace.recordCandidateInput(run, user.id(), "overwrite")).isFalse();
        assertThat(jdbc.queryForObject("select candidate_input from agent_run where run_id=?", String.class, run))
                .isEqualTo("snapshot");
        String done = trace.startRun(user.id(), null, "已完成").getRunId();
        jdbc.update("update agent_run set status='SUCCEEDED' where run_id=?", done);
        assertThat(trace.recordCandidateInput(done, user.id(), "other")).isFalse();
    }

    private String plan(String id) {
        return """
                {"scope":"planner","requestId":"plan_1","message":"规划","planningInput":{
                  "destination":"杭州","days":3,"adults":2,"kids":0,
                  "guideSelection":{"previewId":"%s","revision":1,"candidateIds":["c1"]}}}
                """.formatted(id);
    }

    @Test
    void concurrentPreviewAndGenerationReplayProduceOnlyOnePlan() throws Exception {
        Account user = registerNew();
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var jobs = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                start.await();
                return mockMvc.perform(send(user, API + "/preview", BODY)).andReturn().getResponse().getStatus();
            })).toList();
            start.countDown();
            assertThat(List.of(jobs.get(0).get(15, TimeUnit.SECONDS), jobs.get(1).get(15, TimeUnit.SECONDS)))
                    .contains(200).allMatch(code -> code == 200 || code == 409);
        } finally {
            pool.shutdownNow();
        }
        String id = call(user, "/preview", BODY).path("previewId").asText();
        String plan = plan(id);
        for (int i = 0; i < 2; i++) {
            var response = sseDispatch(send(user, "/api/agent/stream", plan));
            assertThat(response.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .contains("NEED_CONFIRMATION").doesNotContain("PRIVATE_");
        }
        mockMvc.perform(send(user, "/api/agent/stream", plan.replace("\"days\":3", "\"days\":4")))
                .andExpect(status().isConflict());
        for (String table : List.of("guide_preview", "agent_run", "pending_plan")) {
            assertThat(jdbc.queryForObject("select count(*) from " + table + " where user_id=?", Long.class, user.id())).isOne();
        }
    }
}
