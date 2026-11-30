package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 足迹统计 API（M3）：总数/城市/省份/里程/花费与三个维度聚合。
 *
 * <p>断言钉死的是口径而不是实现：
 * <ul>
 *   <li>无坐标足迹计入总数、不计里程，条数单独返回 {@code excludedCount}（不静默丢数据）；</li>
 *   <li>里程按到访时间正序的相邻有效坐标球面距离累加（估算，不是道路距离）；</li>
 *   <li>花费 = {@code per_capita_cost × (companions + 1)}，companions 缺失按独自计；缺花费单独计数；</li>
 *   <li>省份/年度/交通三维只作用于当前登录用户；空数据返回零值而不是 null。</li>
 * </ul>
 */
class FootprintStatsApiTest extends IntegrationTestSupport {

    private JsonNode create(Account account, String json) throws Exception {
        return body(mockMvc.perform(post("/api/footprints")
                        .header("Authorization", account.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isOk())
                .andReturn()).path("data");
    }

    private JsonNode stats(Account account) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/footprints/stats")
                        .header("Authorization", account.bearer()))
                .andExpect(status().isOk())
                .andReturn();
        return body(result).path("data");
    }

    @Test
    @DisplayName("空数据：全部零值，三个维度为空数组")
    void emptyStatsAreZeroed() throws Exception {
        Account account = registerNew();
        JsonNode data = stats(account);
        assertThat(data.path("footprintCount").asLong()).isZero();
        assertThat(data.path("cityCount").asLong()).isZero();
        assertThat(data.path("provinceCount").asLong()).isZero();
        assertThat(data.path("excludedCount").asLong()).isZero();
        assertThat(data.path("totalMileageKm").asDouble()).isZero();
        assertThat(data.path("totalCost").decimalValue()).isEqualByComparingTo("0");
        assertThat(data.path("byProvince").size()).isZero();
        assertThat(data.path("byYear").size()).isZero();
        assertThat(data.path("byTransport").size()).isZero();
    }

    @Test
    @DisplayName("聚合：无坐标只计数、里程按相邻有效点、花费估算、三维排序与归属隔离")
    void aggregatesFootprintsAndKeepsOwnership() throws Exception {
        Account account = registerNew();
        create(account, """
                {"placeName":"故宫","cityName":"北京","latitude":39.9042,"longitude":116.4074,
                 "province":"北京市","visitedAt":"2024-05-01T09:00:00","transportMode":"flight",
                 "perCapitaCost":1000,"companions":1}
                """);
        create(account, """
                {"placeName":"外滩","cityName":"上海","latitude":31.2304,"longitude":121.4737,
                 "province":"上海市","visitedAt":"2025-06-01T09:00:00","transportMode":"train"}
                """);
        create(account, """
                {"placeName":"西湖","cityName":"杭州","latitude":30.2741,"longitude":120.1551,
                 "province":"浙江省","visitedAt":"2025-07-01T09:00:00","transportMode":"train",
                 "perCapitaCost":500,"companions":0}
                """);
        create(account, """
                {"placeName":"宽窄巷子","cityName":"成都","latitude":30.6598,"longitude":104.0633,
                 "province":"四川省","visitedAt":"2025-08-01T09:00:00","transportMode":"flight",
                 "perCapitaCost":300,"companions":2}
                """);
        // 无坐标：不计里程，但计入总数与城市数，交通方式归 unset
        create(account, """
                {"placeName":"某个古镇","cityName":"古镇","visitedAt":"2026-01-01T09:00:00"}
                """);

        JsonNode data = stats(account);
        assertThat(data.path("footprintCount").asLong()).isEqualTo(5);
        assertThat(data.path("cityCount").asLong()).isEqualTo(5);
        assertThat(data.path("provinceCount").asLong()).isEqualTo(4);
        assertThat(data.path("excludedCount").asLong()).isEqualTo(1);
        // 北京→上海→杭州→成都 的直线估算，量级约 2770km（不是道路距离）
        assertThat(data.path("totalMileageKm").asDouble()).isBetween(2600.0, 3000.0);

        // 花费：2024 2000；2025 500 + 300×(2+1)=1400；上海与古镇未填人均
        assertThat(data.path("totalCost").decimalValue()).isEqualByComparingTo("3400");
        assertThat(data.path("missingCostCount").asLong()).isEqualTo(2);

        JsonNode byYear = data.path("byYear");
        assertThat(byYear.size()).isEqualTo(3);
        assertThat(byYear.get(0).path("year").asInt()).isEqualTo(2026);
        assertThat(byYear.get(0).path("missingCostCount").asLong()).isEqualTo(1);
        assertThat(byYear.get(1).path("year").asInt()).isEqualTo(2025);
        assertThat(byYear.get(1).path("footprintCount").asLong()).isEqualTo(3);
        assertThat(byYear.get(1).path("cost").decimalValue()).isEqualByComparingTo("1400");
        assertThat(byYear.get(2).path("year").asInt()).isEqualTo(2024);
        assertThat(byYear.get(2).path("cost").decimalValue()).isEqualByComparingTo("2000");

        JsonNode byProvince = data.path("byProvince");
        assertThat(byProvince.size()).isEqualTo(4);
        assertThat(byProvince.get(0).path("province").asText()).isEqualTo("上海市"); // 同频按名称升序
        for (JsonNode province : byProvince) {
            assertThat(province.path("footprintCount").asLong()).isEqualTo(1);
            assertThat(province.path("cityCount").asLong()).isEqualTo(1);
        }

        JsonNode byTransport = data.path("byTransport");
        assertThat(byTransport.size()).isEqualTo(3);
        assertThat(byTransport.get(0).path("count").asLong()).isEqualTo(2);
        assertThat(byTransport.get(0).path("transportMode").asText()).isEqualTo("flight");
        assertThat(byTransport.get(1).path("transportMode").asText()).isEqualTo("train");
        assertThat(byTransport.get(2).path("transportMode").asText()).isEqualTo("unset");

        // 归属隔离：别人的统计从零开始
        Account other = registerNew();
        assertThat(stats(other).path("footprintCount").asLong()).isZero();
    }

    @Test
    @DisplayName("未登录 401")
    void unauthenticatedStatsAreRejected() throws Exception {
        mockMvc.perform(get("/api/footprints/stats")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("单条有坐标：里程 0；加一条无坐标不改变里程但 excludedCount+1")
    void singlePointHasZeroMileage() throws Exception {
        Account account = registerNew();
        create(account, """
                {"placeName":"故宫","cityName":"北京","latitude":39.9042,"longitude":116.4074}
                """);
        assertThat(stats(account).path("totalMileageKm").asDouble()).isZero();

        create(account, """
                {"placeName":"某个古镇","cityName":"古镇"}
                """);
        JsonNode data = stats(account);
        assertThat(data.path("excludedCount").asLong()).isEqualTo(1);
        assertThat(data.path("totalMileageKm").asDouble()).isZero();
    }
}