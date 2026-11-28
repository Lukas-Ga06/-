package com.travel.agent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.entity.RagDocument;
import com.travel.agent.repository.RagDocumentRepository;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 对话内保存攻略（ADD_KNOWLEDGE）的端到端闭环。
 *
 * <p>背景：攻略库页面入口已移除，用户在对话里说「保存攻略：…」就应该把正文写进自己的
 * 个人 RAG 知识库，并且**随后就能被检索到**（规划研究链路与知识问答共用同一份索引）。
 * 测试不打桩：真实走 POST /api/agent/chat → RagDocumentUpsertService → reload →
 * POST /api/knowledge/search 整条链路；test profile 关闭 LLM 与网络，用的是本地哈希 embedding。
 */
class KnowledgeSaveCommandTest extends IntegrationTestSupport {

    @Autowired
    private RagDocumentRepository documentRepository;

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

    /** 知识库检索：公共知识 + 当前用户自己的知识 */
    private JsonNode search(Account account, String query) throws Exception {
        String json = objectMapper.writeValueAsString(Map.of("query", query));
        MvcResult result = mockMvc.perform(post("/api/knowledge/search")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data");
    }

    private static List<String> titles(JsonNode data) {
        List<String> titles = new ArrayList<>();
        data.forEach(node -> titles.add(node.path("title").asText()));
        return titles;
    }

    private static List<String> snippets(JsonNode data) {
        List<String> snippets = new ArrayList<>();
        data.forEach(node -> snippets.add(node.path("snippet").asText()));
        return snippets;
    }

    private List<RagDocument> documentsOf(Account account) {
        return documentRepository.findAll().stream()
                .filter(document -> Long.valueOf(account.id()).equals(document.getUserId()))
                .toList();
    }

    @Test
    @DisplayName("「保存攻略：标题｜正文」写进个人知识库，随后检索能命中该正文")
    void saveKnowledgeWithExplicitTitle() throws Exception {
        Account account = registerNew();
        String marker = "GX-" + UUID.randomUUID().toString().substring(0, 8);
        String body = "清晨六点从断桥出发，沿白堤跑五公里，雨天改走南山路。记录编号 " + marker;

        JsonNode saved = chat(account, "保存攻略：西湖晨跑路线｜" + body);

        assertThat(saved.path("intent").asText()).isEqualTo(IntentResult.ADD_KNOWLEDGE);
        assertThat(saved.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(saved.path("message").asText())
                .contains("已保存到你的个人知识库").contains("西湖晨跑路线");
        assertThat(documentsOf(account)).extracting(RagDocument::getTitle).containsExactly("西湖晨跑路线");

        // 保存后索引已重建：知识库检索（规划与问答共用同一份数据）能命中这篇正文
        JsonNode hits = search(account, marker);
        assertThat(titles(hits)).contains("西湖晨跑路线");
        assertThat(snippets(hits)).anyMatch(snippet -> snippet.contains(marker));
    }

    @Test
    @DisplayName("「把这段存成攻略：正文」缺省标题取正文前 20 字；只给命令不给正文时追问且不写库")
    void saveKnowledgeDefaultsTitleAndAsksForBody() throws Exception {
        Account account = registerNew();
        String body = "清晨六点从断桥出发沿白堤跑五公里雨天改走南山路";
        String expectedTitle = body.substring(0, 20);

        JsonNode saved = chat(account, "把这段存成攻略：" + body);

        assertThat(saved.path("intent").asText()).isEqualTo(IntentResult.ADD_KNOWLEDGE);
        assertThat(saved.path("message").asText()).contains("已保存到你的个人知识库").contains(expectedTitle);
        assertThat(documentsOf(account)).extracting(RagDocument::getTitle).containsExactly(expectedTitle);
        assertThat(documentsOf(account).get(0).getContent()).isEqualTo(body);

        // 没有正文 → 追问示例，绝不写一条空知识
        JsonNode ask = chat(account, "把这段存成攻略");
        assertThat(ask.path("intent").asText()).isEqualTo(IntentResult.ADD_KNOWLEDGE);
        assertThat(ask.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(ask.path("message").asText()).contains("把要保存的攻略内容");
        assertThat(documentsOf(account)).hasSize(1);
    }

    @Test
    @DisplayName("个人攻略在问题带目的地时仍可检索：个人知识不是城市过滤项")
    void personalKnowledgeIsSearchableWhenQuestionMentionsCity() throws Exception {
        Account account = registerNew();
        String marker = "SH-" + UUID.randomUUID().toString().substring(0, 8);

        chat(account, "保存攻略：上海弄堂散步｜从武康路走到安福路，弄堂口有家修鞋铺，记录编号 " + marker);

        // 问题里带「上海」：说明类问题会带城市过滤条件，个人知识（city=个人）不能被过滤掉；
// 同时带上唯一编号，保证个人文档在 topK=3 里排得进来（否则测到的是排序而不是城市过滤）
        JsonNode queried = chat(account, "上海弄堂散步 " + marker + " 有什么推荐");
        assertThat(queried.path("intent").asText()).isEqualTo(IntentResult.QUERY_KNOWLEDGE);
        assertThat(queried.path("message").asText()).contains(marker);
    }

    @Test
    @DisplayName("「保存攻略在哪看 / 有什么要求」是提问，不写库；带冒号的正文仍可保存")
    void questionsAfterSaveCommandAreNotWrites() throws Exception {
        Account account = registerNew();

        for (String question : new String[]{"保存攻略在哪看", "保存攻略有什么要求"}) {
            JsonNode queried = chat(account, question);
            assertThat(queried.path("intent").asText())
                    .as(question)
                    .isEqualTo(IntentResult.QUERY_KNOWLEDGE);
        }
        assertThat(documentsOf(account)).isEmpty();

        // 有显式分隔符时，正文可以以疑问词开头
        JsonNode saved = chat(account, "保存攻略：怎么在香港坐地铁｜用八达通或支付宝乘车码进站");
        assertThat(saved.path("intent").asText()).isEqualTo(IntentResult.ADD_KNOWLEDGE);
        assertThat(documentsOf(account)).hasSize(1);
    }

    @Test
    @DisplayName("查询攻略仍是 QUERY_KNOWLEDGE，不会被保存意图抢走")
    void queryKnowledgeIsNotHijackedBySave() throws Exception {
        Account account = registerNew();

        JsonNode queried = chat(account, "杭州有哪些攻略");

        assertThat(queried.path("intent").asText()).isEqualTo(IntentResult.QUERY_KNOWLEDGE);
        assertThat(documentsOf(account)).isEmpty();
    }

    @Test
    @DisplayName("只读票据会话不能保存攻略：不写库，提示去网页端操作")
    void ticketOnlySessionCannotSaveKnowledge() throws Exception {
        Account account = registerNew();
        String ticket = ticket(account);

        String body = sseDispatch(get("/api/agent/stream")
                .param("message", "保存攻略：西湖晨跑路线｜清晨六点从断桥出发")
                .param("ticket", ticket)).getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(body).contains("只读票据会话");
        assertThat(documentsOf(account)).isEmpty();
    }

    /** 只读票据：仅凭 ?ticket= 认证的 GET /api/agent/stream（没有 Cookie / Authorization） */
    private String ticket(Account account) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/access-ticket").param("purpose", "agent-stream")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("ticket").asText();
    }
}