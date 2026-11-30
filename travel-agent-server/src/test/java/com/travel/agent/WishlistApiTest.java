package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 心愿单 API（V40）：CRUD、归属隔离、状态机（pending → fulfilled | archived）、
 * fulfill 生成手工足迹并回写、重复 fulfill 409、删足迹只解绑。
 *
 * <p>产品口径（断言钉死的是它，不是实现）：
 * <ul>
 *   <li>状态不接收客户端直接赋值，只能走 fulfill / archive；</li>
 *   <li>fulfill 的缺省映射：地点名 → 标题、城市 → 目的地、备注 → 心愿备注；请求里的空串仍按清空处理；</li>
 *   <li>生成足迹与状态回写同事务：失败不留下半条数据，重复 fulfill 不会生成第二条足迹；</li>
 *   <li>删掉生成的那条足迹只把 footprintId 置空，心愿单保留、状态不回退。</li>
 * </ul>
 */
class WishlistApiTest extends IntegrationTestSupport {

    private JsonNode createWish(Account account, String json) throws Exception {
        return body(mockMvc.perform(post("/api/wishlist")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    private JsonNode listWishes(Account account, String query) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/wishlist" + query)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data");
    }

    private JsonNode wishTitled(Account account, String title) throws Exception {
        for (JsonNode node : listWishes(account, "")) {
            if (title.equals(node.path("title").asText())) {
                return node;
            }
        }
        throw new AssertionError("列表里找不到心愿: " + title);
    }

    private JsonNode footageByPlace(Account account, String placeName) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        for (JsonNode node : body(result).path("data")) {
            if (placeName.equals(node.path("placeName").asText())) {
                return node;
            }
        }
        throw new AssertionError("列表里找不到足迹: " + placeName);
    }

    @Test
    @DisplayName("心愿 CRUD：状态恒为 pending、PUT 只覆盖传入字段、空白标题 400、别人的心愿 404")
    void wishlistCrudAndOwnership() throws Exception {
        Account owner = registerNew();
        Account other = registerNew();

        JsonNode created = createWish(owner, """
                {"title":"去冰岛看极光","destination":"雷克雅未克","note":"冬天去","targetYear":2027}
                """);
        assertThat(created.path("status").asText()).isEqualTo("pending");
        assertThat(created.path("footprintId").isNull()).isTrue();
        long id = created.path("id").asLong();

        // PUT：只带 title + note 空串；destination / targetYear 保持原值
        JsonNode updated = body(mockMvc.perform(put("/api/wishlist/" + id)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"去冰岛看极光（改）\",\"note\":\"\"}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(updated.path("title").asText()).isEqualTo("去冰岛看极光（改）");
        assertThat(updated.path("note").isNull()).isTrue();
        assertThat(updated.path("destination").asText()).isEqualTo("雷克雅未克");
        assertThat(updated.path("targetYear").asInt()).isEqualTo(2027);

        // 空白标题：创建与修改都 400
        mockMvc.perform(post("/api/wishlist")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"   \"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/wishlist/" + id)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"  \"}"))
                .andExpect(status().isBadRequest());

        // 归属隔离：别人的读/改/删/状态动作一律 404
        mockMvc.perform(get("/api/wishlist").header("Authorization", other.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mockMvc.perform(put("/api/wishlist/" + id)
                        .header("Authorization", other.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"偷改\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/wishlist/" + id).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/wishlist/" + id + "/fulfill")
                        .header("Authorization", other.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/wishlist/" + id).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());
        assertThat(listWishes(owner, "").size()).isZero();
    }

    @Test
    @DisplayName("fulfill：按心愿默认值生成手工足迹；重复 fulfill 409 且只生成一条")
    void fulfillCreatesFootprintOnce() throws Exception {
        Account account = registerNew();
        long id = createWish(account, """
                {"title":"去冰岛看极光","destination":"雷克雅未克","note":"冬天去"}
                """).path("id").asLong();

        JsonNode fulfilled = body(mockMvc.perform(post("/api/wishlist/" + id + "/fulfill")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(fulfilled.path("status").asText()).isEqualTo("fulfilled");
        assertThat(fulfilled.path("fulfilledAt").isNull()).isFalse();
        long footprintId = fulfilled.path("footprintId").asLong();

        JsonNode footprint = footageByPlace(account, "去冰岛看极光");
        assertThat(footprint.path("id").asLong()).isEqualTo(footprintId);
        assertThat(footprint.path("cityName").asText()).isEqualTo("雷克雅未克");
        assertThat(footprint.path("note").asText()).isEqualTo("冬天去");
        assertThat(footprint.path("source").asText()).isEqualTo("manual");

        // 重复 fulfill：409，足迹仍然只有一条
        mockMvc.perform(post("/api/wishlist/" + id + "/fulfill")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(1));
    }

    @Test
    @DisplayName("fulfill：请求里的足迹字段覆盖默认映射，空串仍按清空语义")
    void fulfillUsesOverrides() throws Exception {
        Account account = registerNew();
        long id = createWish(account, """
                {"title":"去冰岛看极光","destination":"雷克雅未克","note":"计划中的备注"}
                """).path("id").asLong();

        JsonNode fulfilled = body(mockMvc.perform(post("/api/wishlist/" + id + "/fulfill")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"placeName":"蓝湖温泉","cityName":"格林达维克","visitedAt":"2026-02-01T10:00:00",
                                 "province":"北京市","district":"西城区","stayDays":2,"companions":1,
                                 "transportMode":"flight","perCapitaCost":1200,"tags":["蜜月"],
                                 "note":""}
                                """))
                .andExpect(status().isOk())
                .andReturn()).path("data");

        JsonNode footprint = footageByPlace(account, "蓝湖温泉");
        assertThat(footprint.path("id").asLong()).isEqualTo(fulfilled.path("footprintId").asLong());
        assertThat(footprint.path("cityName").asText()).isEqualTo("格林达维克");
        assertThat(footprint.path("province").asText()).isEqualTo("北京市");
        assertThat(footprint.path("stayDays").asInt()).isEqualTo(2);
        assertThat(footprint.path("transportMode").asText()).isEqualTo("flight");
        assertThat(footprint.path("tags").size()).isEqualTo(1);
        // 显式空串清空备注，不拿心愿备注回填
        assertThat(footprint.path("note").isNull()).isTrue();
    }

    @Test
    @DisplayName("删掉生成的手工足迹：心愿单保留、footprintId 置空、状态不回退")
    void deletingGeneratedFootprintOnlyClearsLink() throws Exception {
        Account account = registerNew();
        long id = createWish(account, """
                {"title":"去冰岛看极光","destination":"雷克雅未克"}
                """).path("id").asLong();
        JsonNode fulfilled = body(mockMvc.perform(post("/api/wishlist/" + id + "/fulfill")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        long footprintId = fulfilled.path("footprintId").asLong();

        mockMvc.perform(delete("/api/footprints/" + footprintId)
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk());

        JsonNode after = wishTitled(account, "去冰岛看极光");
        assertThat(after.path("footprintId").isNull()).isTrue();
        assertThat(after.path("status").asText()).isEqualTo("fulfilled");
        mockMvc.perform(get("/api/footprints").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pagination.total").value(0));
    }

    @Test
    @DisplayName("归档与状态过滤：只有 pending 能归档；archived 不能再 fulfill；非法 status 400")
    void archiveAndFilter() throws Exception {
        Account account = registerNew();
        long first = createWish(account, "{\"title\":\"去冰岛\"}").path("id").asLong();
        createWish(account, "{\"title\":\"去挪威\"}");

        JsonNode archived = body(mockMvc.perform(post("/api/wishlist/" + first + "/archive")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(archived.path("status").asText()).isEqualTo("archived");

        // 已归档不能再 fulfill / 再归档
        mockMvc.perform(post("/api/wishlist/" + first + "/fulfill")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/wishlist/" + first + "/archive")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isConflict());

        assertThat(listWishes(account, "?status=archived").size()).isEqualTo(1);
        assertThat(listWishes(account, "?status=pending").size()).isEqualTo(1);
        mockMvc.perform(get("/api/wishlist?status=bad").header("Authorization", account.bearer()))
                .andExpect(status().isBadRequest());
    }
}