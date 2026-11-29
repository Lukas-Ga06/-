package com.travel.agent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 行程城市与地点接口（P0-2）的 HTTP 契约：城市增查/排序/更新校验、地点归属与筛选、
 * 删除地点后行程项解绑、跨用户 404 与未登录 401。
 *
 * <p>日期用未来日期，不访问网络；城市/地点都只落内存 H2。
 */
class TripCityPlaceApiTest extends IntegrationTestSupport {

    private long createTrip(Account owner) throws Exception {
        LocalDate start = LocalDate.now().plusDays(30);
        LocalDate end = start.plusDays(3);
        MvcResult result = mockMvc.perform(post("/api/trips")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"name\":\"城市地点测试\",\"destination\":\"上海\","
                                + "\"startDate\":\"%s\",\"endDate\":\"%s\",\"budget\":3000}")
                                .formatted(start, end)))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("id").asLong();
    }

    private long createCity(Account owner, long tripId, String cityName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/trips/" + tripId + "/cities")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"%s\"}".formatted(cityName)))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("id").asLong();
    }

    private long createPlace(Account owner, long tripId, Long cityId, String name) throws Exception {
        String payload = cityId == null
                ? "{\"name\":\"%s\",\"address\":\"中山东一路\",\"latitude\":31.24,\"longitude\":121.49}"
                        .formatted(name)
                : ("{\"tripCityId\":%d,\"name\":\"%s\",\"address\":\"中山东一路\","
                        + "\"latitude\":31.24,\"longitude\":121.49}").formatted(cityId, name);
        MvcResult result = mockMvc.perform(post("/api/trips/" + tripId + "/places")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data").path("id").asLong();
    }

    @Test
    @DisplayName("创建城市后列表可见；同行程重名城市 409")
    void citiesCanBeCreatedListedAndDuplicatesRejected() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account);

        MvcResult first = mockMvc.perform(post("/api/trips/" + tripId + "/cities")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\" 上海 \",\"cityCode\":\"310100\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cityName").value("上海"))
                .andExpect(jsonPath("$.data.cityCode").value("310100"))
                .andExpect(jsonPath("$.data.sortOrder").value(1))
                // source 不对外接收，服务端固定写 manual
                .andExpect(jsonPath("$.data.source").value("manual"))
                .andReturn();
        long cityId = body(first).path("data").path("id").asLong();
        assertThat(cityId).isPositive();

        createCity(account, tripId, "杭州");

        mockMvc.perform(get("/api/trips/" + tripId + "/cities").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].cityName").value("上海"))
                .andExpect(jsonPath("$.data[0].sortOrder").value(1))
                .andExpect(jsonPath("$.data[1].cityName").value("杭州"))
                .andExpect(jsonPath("$.data[1].sortOrder").value(2));

        mockMvc.perform(post("/api/trips/" + tripId + "/cities")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"上海\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("该城市已存在"));
    }

    @Test
    @DisplayName("城市更新按合并后的停留天数校验；重名 409")
    void cityUpdateValidatesMergedDaysAndDuplicateName() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account);
        long cityId = createCity(account, tripId, "上海");
        long otherId = createCity(account, tripId, "杭州");

        mockMvc.perform(put("/api/trips/" + tripId + "/cities/" + cityId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"苏州\",\"cityCode\":\"320500\",\"startDay\":2,\"endDay\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.cityName").value("苏州"))
                .andExpect(jsonPath("$.data.startDay").value(2))
                .andExpect(jsonPath("$.data.endDay").value(3));

        // 行程共 4 天：只改 startDay 也要和原 endDay 合并后再校验
        mockMvc.perform(put("/api/trips/" + tripId + "/cities/" + cityId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"苏州\",\"startDay\":5}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/trips/" + tripId + "/cities/" + cityId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"苏州\",\"startDay\":3,\"endDay\":2}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(put("/api/trips/" + tripId + "/cities/" + otherId)
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityName\":\"苏州\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    @DisplayName("城市排序按请求数组重写 1..N；缺 id / 多 id / 重复 id 都 400 且不改原顺序")
    void cityOrderIsRewrittenByRequestSequence() throws Exception {
        Account account = registerNew();
        long tripId = createTrip(account);
        long beijing = createCity(account, tripId, "北京");
        long shanghai = createCity(account, tripId, "上海");
        long hangzhou = createCity(account, tripId, "杭州");

        mockMvc.perform(put("/api/trips/" + tripId + "/cities/order")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityIds\":[%d,%d,%d]}".formatted(hangzhou, beijing, shanghai)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[0].cityName").value("杭州"))
                .andExpect(jsonPath("$.data[0].sortOrder").value(1))
                .andExpect(jsonPath("$.data[1].cityName").value("北京"))
                .andExpect(jsonPath("$.data[2].cityName").value("上海"));

        mockMvc.perform(get("/api/trips/" + tripId + "/cities").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].cityName").value("杭州"))
                .andExpect(jsonPath("$.data[1].cityName").value("北京"))
                .andExpect(jsonPath("$.data[2].cityName").value("上海"));

        // 缺 id
        mockMvc.perform(put("/api/trips/" + tripId + "/cities/order")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityIds\":[%d,%d]}".formatted(hangzhou, beijing)))
                .andExpect(status().isBadRequest());
        // 多一个不存在 id
        mockMvc.perform(put("/api/trips/" + tripId + "/cities/order")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityIds\":[%d,%d,%d,999999]}".formatted(hangzhou, beijing, shanghai)))
                .andExpect(status().isBadRequest());
        // 重复 id（数量相同但集合不一致）
        mockMvc.perform(put("/api/trips/" + tripId + "/cities/order")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cityIds\":[%d,%d,%d]}".formatted(hangzhou, hangzhou, beijing)))
                .andExpect(status().isBadRequest());

        // 失败的排序请求不能留下部分写入
        mockMvc.perform(get("/api/trips/" + tripId + "/cities").header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].cityName").value("杭州"))
                .andExpect(jsonPath("$.data[1].cityName").value("北京"))
                .andExpect(jsonPath("$.data[2].cityName").value("上海"));
    }

    @Test
    @DisplayName("地点挂城市后可按城市筛选；来源非法归一成 manual；跨用户读写删都 404")
    void placesAreScopedToTripCityAndOwner() throws Exception {
        Account owner = registerNew();
        Account intruder = registerNew();
        long tripId = createTrip(owner);
        long cityId = createCity(owner, tripId, "上海");
        long emptyCityId = createCity(owner, tripId, "杭州");

        MvcResult created = mockMvc.perform(post("/api/trips/" + tripId + "/places")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"tripCityId\":%d,\"name\":\"外滩\",\"address\":\"中山东一路\","
                                + "\"latitude\":31.24,\"longitude\":121.49,\"source\":\"mapbox\",\"note\":\"夜景\"}")
                                .formatted(cityId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tripCityId").value((int) cityId))
                .andExpect(jsonPath("$.data.name").value("外滩"))
                .andExpect(jsonPath("$.data.source").value("manual"))
                .andReturn();
        long placeId = body(created).path("data").path("id").asLong();

        mockMvc.perform(get("/api/trips/" + tripId + "/places")
                        .param("cityId", String.valueOf(cityId))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value((int) placeId))
                .andExpect(jsonPath("$.data[0].source").value("manual"));

        mockMvc.perform(get("/api/trips/" + tripId + "/places")
                        .param("cityId", String.valueOf(emptyCityId))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        mockMvc.perform(get("/api/trips/" + tripId + "/places").header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/trips/" + tripId + "/cities").header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());
        mockMvc.perform(put("/api/places/" + placeId)
                        .header("Authorization", intruder.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"越权修改\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/places/" + placeId).header("Authorization", intruder.bearer()))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/trips/" + tripId + "/places").header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)));
    }

    @Test
    @DisplayName("地点部分更新只覆盖传入字段；latitude=0 是合法坐标")
    void placePartialUpdateKeepsUnsetFields() throws Exception {
        Account owner = registerNew();
        long tripId = createTrip(owner);
        long placeId = createPlace(owner, tripId, null, "外滩");

        mockMvc.perform(put("/api/places/" + placeId)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"note\":\"夜景\",\"latitude\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("外滩"))
                .andExpect(jsonPath("$.data.note").value("夜景"))
                .andExpect(jsonPath("$.data.latitude").value(0.0));

        // name 传了空白必须 400，而不是把已有名字清空
        mockMvc.perform(put("/api/places/" + placeId)
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"   \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("删除地点后行程项的 trip_place_id 解绑，行程项本身保留")
    void deletingPlaceUnbindsItineraryItem() throws Exception {
        Account owner = registerNew();
        long tripId = createTrip(owner);
        long placeId = createPlace(owner, tripId, null, "外滩");

        MvcResult itemResult = mockMvc.perform(post("/api/trips/" + tripId + "/itinerary")
                        .header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(("{\"dayIndex\":1,\"itemType\":\"attraction\",\"title\":\"外滩游览\","
                                + "\"tripPlaceId\":%d}").formatted(placeId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tripPlaceId").value((int) placeId))
                .andReturn();
        long itemId = body(itemResult).path("data").path("id").asLong();

        mockMvc.perform(delete("/api/places/" + placeId).header("Authorization", owner.bearer()))
                .andExpect(status().isOk());

        MvcResult after = mockMvc.perform(get("/api/trips/" + tripId + "/itinerary")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode saved = null;
        for (JsonNode item : body(after).path("data")) {
            if (item.path("id").asLong() == itemId) {
                saved = item;
            }
        }
        assertThat(saved).as("删除地点不应删除行程项").isNotNull();
        assertThat(saved.path("tripPlaceId").isNull())
                .as("地点删除后行程项必须解绑，不能留悬空 tripPlaceId").isTrue();
    }

    @Test
    @DisplayName("照片可关联地点；地点不属于该行程时上传 404")
    void photoCanReferencePlaceOfSameTrip() throws Exception {
        Account owner = registerNew();
        long tripId = createTrip(owner);
        long placeId = createPlace(owner, tripId, null, "外滩");
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};

        mockMvc.perform(multipart("/api/trips/" + tripId + "/photos")
                        .file(new MockMultipartFile("file", "外滩.png", "image/png", png))
                        .param("placeId", String.valueOf(placeId))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tripPlaceId").value((int) placeId));

        long otherTripId = createTrip(owner);
        long otherPlaceId = createPlace(owner, otherTripId, null, "西湖");
        mockMvc.perform(multipart("/api/trips/" + tripId + "/photos")
                        .file(new MockMultipartFile("file", "西湖.png", "image/png", png))
                        .param("placeId", String.valueOf(otherPlaceId))
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("未登录访问城市/地点接口返回 401")
    void unauthenticatedRequestsAreRejected() throws Exception {
        mockMvc.perform(get("/api/trips/1/cities"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
        mockMvc.perform(get("/api/trips/1/places"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }
}