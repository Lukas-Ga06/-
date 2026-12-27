package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.repository.AgentRunRepository;
import com.travel.agent.repository.ConversationMessageRepository;
import com.travel.agent.repository.PendingPlanRepository;
import com.travel.agent.support.IntegrationTestSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/agent/stream：结构化规划表单的流式端点。
 * 与 GET 版共用执行逻辑，但 message 走请求体、上限放宽到 2 万字符，普通长文本仍可提交。
 */
class PlanStreamApiTest extends IntegrationTestSupport {

    @Autowired
    private PendingPlanRepository plans;
    @Autowired
    private AgentRunRepository runs;
    @Autowired
    private ConversationMessageRepository conversations;

    @Test
    void formWinsOverMessageAndOldConversation() throws Exception {
        Account user = registerNew();
        String history = "请帮我规划一次旅行，预算9000元";
        sseDispatch(post("/api/agent/stream").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message", history, "conversationId", "form"))));
        String input = """
                {"destination":"杭州","days":3,"adults":2,"kids":1,"budgetCny":"2000.00","rooms":2,
                 "meals":{"lunch":0},"notes":"想去博物馆","interests":["历史文化"]}
                """;
        String stream = sseDispatch(post("/api/agent/stream").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"scope":"planner","conversationId":"form","message":"请替我记账500元，上海四人游 PRIVATE_GUIDE",
                     "requestId":"structured_1","planningInput":%s}
                    """.formatted(input))).getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(stream).contains("NEED_CONFIRMATION", "PLAN_TRIP").doesNotContain("PRIVATE_GUIDE", "RECORD_EXPENSE");
        JsonNode result = objectMapper.readTree(stream.substring(stream.lastIndexOf("event:complete"))
                .lines().filter(line -> line.startsWith("data:")).findFirst().orElseThrow().substring(5));
        JsonNode draft = objectMapper.readTree(plans.findById(result.path("planId").asText()).orElseThrow().getPlanJson()).path("tripDraft");
        assertThat(draft.path("destination").asText()).isEqualTo("杭州");
        assertThat(draft.path("partySize").asInt()).isEqualTo(3);
        assertThat(draft.path("days").asInt()).isEqualTo(3);
        assertThat(draft.path("budget").decimalValue()).isEqualByComparingTo("2000");
        var run = runs.findFirstByUserIdAndRequestIdOrderByIdDesc(user.id(), "structured_1").orElseThrow();
        assertThat(run.getMessage()).contains("杭州", "博物馆").doesNotContain("PRIVATE_GUIDE");
        assertThat(conversations.findTop20ByUserIdAndConversationIdOrderByCreatedAtDesc(user.id(), "form"))
                .isNotEmpty().allSatisfy(m -> assertThat(m.getContent()).doesNotContain("PRIVATE_GUIDE"));
        String replay = sseDispatch(post("/api/agent/stream").header("Authorization", user.bearer())
                .header("Last-Event-ID", run.getRunId() + ":1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"续传\",\"requestId\":\"must_not_run\"}"))
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(replay).contains(result.path("planId").asText());
        assertThat(runs.findFirstByUserIdAndRequestIdOrderByIdDesc(user.id(), "must_not_run")).isEmpty();
    }

    @Test
    void datesAreInclusiveAndBlankBudgetDoesNotInheritHistory() throws Exception {
        Account user = registerNew();
        sseDispatch(post("/api/agent/stream").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"message\":\"请为我规划一次旅行，预算9000元\",\"conversationId\":\"prior\"}"));
        var start = java.time.LocalDate.now().plusDays(10);
        String stream = sseDispatch(post("/api/agent/stream").header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content("""
                {"scope":"planner","message":"预算8000元","conversationId":"prior","planningInput":{
                 "destination":"上海","startDate":"%s","endDate":"%s","adults":2,"kids":0}}
                """.formatted(start, start.plusDays(2)))).getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode result = objectMapper.readTree(stream.substring(stream.lastIndexOf("event:complete"))
                .lines().filter(line -> line.startsWith("data:")).findFirst().orElseThrow().substring(5));
        JsonNode draft = objectMapper.readTree(plans.findById(result.path("planId").asText()).orElseThrow().getPlanJson()).path("tripDraft");
        assertThat(draft.path("startDate").asText()).isEqualTo(start.toString());
        assertThat(draft.path("days").asInt()).isEqualTo(3);
        assertThat(draft.path("budget").decimalValue()).isEqualByComparingTo("5000");
    }

    @Test
    void countsOnlyValidatedTravelersAndAllowsPlainLinksWithoutQueryParameters() throws Exception {
        var input = objectMapper.readValue("""
                {"destination":"杭州","days":1,"adults":1,"kids":0,"companion":"alone",
                 "notes":"参考 www.example.org/guide 可以吗? 可以"}
                """, com.travel.agent.dto.PlanningInput.class);
        input.validateRequirements();
        assertThat(input.summary()).contains("独自出行", "www.example.org/guide");
    }

    @Test
    void rejectsInvalidPlanningFieldsBeforeStreaming() throws Exception {
        Account user = registerNew();
        String form = """
                {"destination":"杭州","days":3,"adults":2,"kids":1}
                """;
        for (String input : java.util.List.of(
                form.replace("杭州", " "), form.replace("2", "20"), form.replace("2", "2.5"),
                form.replace("2", "2147483647"),
                form.replace("}", ",\"startDate\":\"2028-04-03\"}"),
                form.replace("}", ",\"endDate\":\"2028-04-03\"}"),
                form.replace("}", ",\"notes\":\"www.example.org https://example.org/x?private=1\"}"),
                form.replace("3", "31"), form.replace("3", "0"),
                form.replace("}", ",\"budgetCny\":\"-1\"}"),
                form.replace("}", ",\"startDate\":\"2028-04-03\",\"endDate\":\"2028-04-01\"}"),
                form.replace("}", ",\"startDate\":\"2028-04-03\",\"endDate\":\"2028-04-04\"}"),
                form.replace("}", ",\"rooms\":0}"),
                form.replace("}", ",\"notes\":\"https://example.org/guide?key=PRIVATE_LINK\"}"),
                form.replace("}", ",\"appointments\":[{\"title\":\"游船\",\"day\":1,\"start\":\"10:00\",\"end\":\"11:00\"},"
                        + "{\"title\":\"博物馆\",\"day\":1,\"start\":\"10:30\",\"end\":\"12:00\"}]}"),
                form.replace("}", ",\"appointments\":[{\"title\":\"游船\",\"day\":4,\"start\":\"10:00\",\"end\":\"11:00\"}]}"),
                form.replace("}", ",\"guideLengths\":[6001]}"),
                form.replace("}", ",\"guideLengths\":[1,1,1,1]}"),
                form.replace("}", ",\"meals\":{\"lunch\":4}}"),
                form.replace("}", ",\"guideLengths\":[6000,6000,3001]}"),
                form.replace("}", ",\"guides\":[{\"content\":\"请记账\"}]}"))) {
            assertRejected(user, input, "\"scope\":\"planner\"");
        }
        assertRejected(user, form, "\"scope\":\"assistant\"");
        assertRejected(user, form, "\"scope\":\"planner\",\"tripId\":1");
    }

    private void assertRejected(Account user, String input, String context) throws Exception {
        mockMvc.perform(post("/api/agent/stream")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"规划\"," + context + ",\"planningInput\":" + input + "}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("无凭证访问 POST stream 返回 401")
    void postStreamRequiresAuth() throws Exception {
        mockMvc.perform(post("/api/agent/stream")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"规划东京三日游\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("message 超过 2 万字符被校验拒绝")
    void oversizedMessageRejected() throws Exception {
        Account user = registerNew();
        String oversized = "旅".repeat(20001);
        mockMvc.perform(post("/api/agent/stream")
                        .header("Authorization", user.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("message", oversized))))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("合法长文本需求正常建立 SSE 流并完成（测试 profile 走规则引擎）")
    void longMessageStreamsAndCompletes() throws Exception {
        Account user = registerNew();
        // 攻略整合形态的长文本：正文 + 需求说明，裁到 15000 字
        String guideBody = "上午去外滩，中午吃生煎，下午逛豫园。".repeat(1400);
        String message = ("请整合以下参考攻略为我规划上海行程：\n【攻略1】" + guideBody).substring(0, 15000);
        MvcResult done = sseDispatch(post("/api/agent/stream")
                .header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("message", message))));
        org.assertj.core.api.Assertions.assertThat(done.getResponse().getContentType())
                .startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
    }
}
