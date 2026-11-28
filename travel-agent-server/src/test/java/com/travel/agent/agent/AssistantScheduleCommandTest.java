package com.travel.agent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.entity.ScheduleItem;
import com.travel.agent.repository.ScheduleItemRepository;
import com.travel.agent.service.ScheduleService;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 对话式日程增删改查（UPDATE_SCHEDULE / DELETE_SCHEDULE）的端到端闭环。
 *
 * <p>覆盖产品要求：日程要能通过 AI 助手随时改期/改名/标记完成/删除，且**只动用户自己那一条**。
 * 定位规则是「标题出现在消息里（去尾部日程/提醒后缀、长度≥2）」，多条或 0 条时只能列候选追问——
 * 猜错一条就无法撤销，所以宁可多问一句。测试走真实 HTTP（POST /api/agent/chat），
 * test profile 关掉了 LLM 与网络，实际跑的是规则路径。
 */
class AssistantScheduleCommandTest extends IntegrationTestSupport {

    @Autowired
    private ScheduleService scheduleService;

    @Autowired
    private ScheduleItemRepository scheduleRepository;

    /** 走 /api/agent/chat；中文请求体按 UTF-8 编码，响应按 UTF-8 解析 */
    private JsonNode chat(Account account, String message) throws Exception {
        String json = objectMapper.writeValueAsString(Map.of("message", message));
        MvcResult result = mockMvc.perform(post("/api/agent/chat")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data");
    }

    private List<ScheduleItem> schedules(Account account) {
        return scheduleRepository.findByUserIdOrderByDateAscTimeAscIdAsc(account.id());
    }

    private ScheduleItem single(Account account, String title) {
        return schedules(account).stream()
                .filter(item -> title.equals(item.getTitle()))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("对话内日程增删改查：建两条 → 改时间/改名/标记完成 → 删一条 → 查询列表确认")
    void scheduleCrudThroughChat() throws Exception {
        Account account = registerNew();
        LocalDate tomorrow = LocalDate.now().plusDays(1);

        assertThat(chat(account, "明天下午3点开评审会").path("intent").asText())
                .isEqualTo(IntentResult.ADD_SCHEDULE);
        assertThat(chat(account, "后天上午10点项目复盘会议").path("intent").asText())
                .isEqualTo(IntentResult.ADD_SCHEDULE);
        assertThat(schedules(account)).hasSize(2);

        // 改时间：只动时间与日期，标题保持原样
        JsonNode updated = chat(account, "把开评审会改到明天下午4点");
        assertThat(updated.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(updated.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(updated.path("message").asText())
                .contains("已更新日程").contains("15:00").contains("16:00");
        ScheduleItem review = single(account, "开评审会");
        assertThat(review.getDate()).isEqualTo(tomorrow);
        assertThat(review.getTime()).isEqualTo(LocalTime.of(16, 0));
        assertThat(review.isDone()).isFalse();

        // 改标题：只动标题，其余字段不变
        JsonNode renamed = chat(account, "把项目复盘会议改名为季度复盘会议");
        assertThat(renamed.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(renamed.path("message").asText()).contains("项目复盘会议").contains("季度复盘会议");
        assertThat(schedules(account)).extracting(ScheduleItem::getTitle)
                .containsExactly("开评审会", "季度复盘会议");

        // 标记完成
        JsonNode completed = chat(account, "把开评审会标记完成");
        assertThat(completed.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(completed.path("message").asText()).contains("已完成");
        assertThat(single(account, "开评审会").isDone()).isTrue();

        // 取消完成：句子里也有删除动词「取消」，必须先按「置未完成」处理，不能把日程删掉
        JsonNode reopened = chat(account, "把开评审会取消完成");
        assertThat(reopened.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(single(account, "开评审会").isDone()).isFalse();
        assertThat(schedules(account)).hasSize(2);

        // 删除：回复里要能看出删的是哪一条（标题/日期/时间）
        JsonNode deleted = chat(account, "删掉季度复盘会议");
        assertThat(deleted.path("intent").asText()).isEqualTo(IntentResult.DELETE_SCHEDULE);
        assertThat(deleted.path("message").asText()).contains("已删除日程").contains("季度复盘会议");
        assertThat(schedules(account)).extracting(ScheduleItem::getTitle).containsExactly("开评审会");

        // 查询列表确认最终状态
        JsonNode queried = chat(account, "我的日程");
        assertThat(queried.path("intent").asText()).isEqualTo(IntentResult.QUERY_SCHEDULE);
        assertThat(queried.path("message").asText()).contains("开评审会").doesNotContain("季度复盘会议");
    }

    @Test
    @DisplayName("0 条或多条匹配时只追问并列出候选，绝不写库")
    void ambiguousScheduleAsksInsteadOfWriting() throws Exception {
        Account account = registerNew();
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        scheduleService.add(account.id(), "评审会", tomorrow, LocalTime.of(9, 0), null);
        scheduleService.add(account.id(), "评审会", tomorrow.plusDays(7), LocalTime.of(9, 0), null);

        // 多条：同名日程不能替用户挑一条
        JsonNode ambiguous = chat(account, "把评审会改到明天下午4点");
        assertThat(ambiguous.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(ambiguous.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(ambiguous.path("message").asText()).contains("请说清是哪一条").contains("评审会");
        assertThat(schedules(account)).hasSize(2).allSatisfy(item -> {
            assertThat(item.getTitle()).isEqualTo("评审会");
            assertThat(item.getTime()).isEqualTo(LocalTime.of(9, 0));
        });

        // 删除同样不猜
        JsonNode deleteAmbiguous = chat(account, "删掉评审会");
        assertThat(deleteAmbiguous.path("intent").asText()).isEqualTo(IntentResult.DELETE_SCHEDULE);
        assertThat(deleteAmbiguous.path("message").asText()).contains("请说清是哪一条");
        assertThat(schedules(account)).hasSize(2);

        // 0 条：给出候选而不是「按日期猜一个」
        JsonNode noMatch = chat(account, "把明天的安排改到后天下午4点");
        assertThat(noMatch.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(noMatch.path("message").asText()).contains("没找到匹配的日程").contains("评审会");
        assertThat(schedules(account)).hasSize(2);

        JsonNode deleteNoMatch = chat(account, "删掉明天的会议");
        assertThat(deleteNoMatch.path("intent").asText()).isEqualTo(IntentResult.DELETE_SCHEDULE);
        assertThat(deleteNoMatch.path("message").asText()).contains("没找到匹配的日程");
        assertThat(schedules(account)).hasSize(2);
    }

    @Test
    @DisplayName("只读票据会话不能改/删日程：与记账/备忘同一道闸，不写库")
    void ticketOnlySessionCannotMutateSchedules() throws Exception {
        Account account = registerNew();
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        scheduleService.add(account.id(), "评审会", tomorrow, LocalTime.of(15, 0), null);
        String ticket = ticket(account);

        assertThat(stream(ticket, "把评审会改到明天下午4点")).contains("只读票据会话");
        assertThat(stream(ticket, "删掉评审会")).contains("只读票据会话");

        List<ScheduleItem> items = schedules(account);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).getTitle()).isEqualTo("评审会");
        assertThat(items.get(0).getTime()).isEqualTo(LocalTime.of(15, 0));
    }

    @Test
    @DisplayName("用户隔离：改/删只动自己的日程，别人同名日程不受影响")
    void cannotTouchOtherUsersSchedules() throws Exception {
        Account owner = registerNew();
        Account stranger = registerNew();
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        scheduleService.add(owner.id(), "评审会", tomorrow, LocalTime.of(15, 0), null);

        JsonNode strangerUpdate = chat(stranger, "把评审会改到后天下午4点");
        assertThat(strangerUpdate.path("intent").asText()).isEqualTo(IntentResult.UPDATE_SCHEDULE);
        assertThat(strangerUpdate.path("message").asText()).contains("没找到匹配的日程");

        JsonNode strangerDelete = chat(stranger, "删掉评审会");
        assertThat(strangerDelete.path("intent").asText()).isEqualTo(IntentResult.DELETE_SCHEDULE);
        assertThat(strangerDelete.path("message").asText()).contains("没找到匹配的日程");

        assertThat(schedules(stranger)).isEmpty();
        List<ScheduleItem> ownerItems = schedules(owner);
        assertThat(ownerItems).hasSize(1);
        assertThat(ownerItems.get(0).getTitle()).isEqualTo("评审会");
        assertThat(ownerItems.get(0).getDate()).isEqualTo(tomorrow);
        assertThat(ownerItems.get(0).getTime()).isEqualTo(LocalTime.of(15, 0));
        assertThat(ownerItems.get(0).isDone()).isFalse();
    }

    /** 只读票据：仅凭 ?ticket= 认证的 GET /api/agent/stream（没有 Cookie / Authorization） */
    private String ticket(Account account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/access-ticket").param("purpose", "agent-stream")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("ticket").asText();
    }

    private String stream(String ticket, String message) throws Exception {
        return sseDispatch(get("/api/agent/stream")
                .param("message", message)
                .param("ticket", ticket)).getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}