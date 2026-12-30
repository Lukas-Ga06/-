package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.GuideDtos;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.service.TravelCatalogService;
import com.travel.agent.service.guide.GuideExtractionService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GuideExtractionServiceTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    private JsonNode extract(String sources) throws Exception {
        var input = mapper.readValue("{\"previewRequestId\":\"x\",\"destination\":\"杭州\",\"sources\":[" + sources + "]}",
                GuideDtos.PreviewRequest.class);
        var service = new GuideExtractionService(new TravelCatalogService(mapper, null));
        service.validate(input);
        return mapper.valueToTree(service.extract(input));
    }

    @Test
    void neverAdoptTextPricesWithAmbiguousOrInvalidDates() throws Exception {
        for (String dates : new String[]{"有效期至2099-02-30", "2000-01-01至2000-01-02", "截至2000年1月1日",
                "2099-02-300", "2099年001月01日", "999999999999-12-01", "2099-02-01至2099-02-300"}) {
            var result = extract("""
                    {"kind":"TEXT","sourceId":"a","authorized":true,"content":"景点：小桥，门票30元/人，%s"}
                    """.formatted(dates));
            var first = result.at("/candidates/0");
            assertThat(first.path("name").asText()).isEqualTo("小桥");
            assertThat(first.path("amount").isNumber()).as(dates).isFalse();
            assertThat(first.at("/evidence/0/line").asInt()).isOne();
        }
    }

    @Test
    void invalidDayDoesNotDiscardOtherEvidenceOrBlockTheNextSlot() throws Exception {
        var result = extract("""
                {"kind":"TEXT","sourceId":"a","authorized":true,
                 "content":"景点：小桥，门票30元/人，2096年2月29日，第999999999999天 10:00-11:00；景点：书院，第30天 22:00-23:59"}
                """);
        var first = result.at("/candidates/0/evidence/0");
        assertThat(first.path("slot").isObject()).isFalse();
        assertThat(first.path("amount").asInt()).isEqualTo(30);
        assertThat(first.path("terms").hasNonNull("date")).isTrue();
        var next = result.at("/candidates/1/evidence/0/slot");
        assertThat(next.path("day").asInt()).isEqualTo(30);
        assertThat(next.path("end").asText()).isEqualTo("23:59");
    }

    @Test
    void explicitBranchCannotOverwriteContradictoryBranchInName() {
        assertThatThrownBy(() -> extract("""
                {"kind":"PLACE","sourceId":"a","authorized":true,"name":"云舍（东湖店）","place":{"branch":"西湖店"}}
                """)).isInstanceOf(BusinessException.class).hasMessageContaining("分店");
    }

    @Test
    void sourceHostCaseDoesNotInflateTheIndependentCount() throws Exception {
        var result = extract("""
                {"kind":"PLACE","sourceId":"a","authorized":true,"name":"小桥","platform":"BLOG","postId":"x","url":"https://EXAMPLE.org/1"},
                {"kind":"PLACE","sourceId":"b","authorized":true,"name":"小桥","platform":"BLOG","postId":"x","url":"https://example.org/2"},
                {"kind":"PLACE","sourceId":"c","authorized":true,"name":"小桥","platform":"BLOG","postId":"x","url":"https://other.example.org/1"}
                """);
        assertThat(result.at("/candidates/0/independentSources").asInt()).isEqualTo(2);
    }

    @Test
    void copiesAndSimilarPostsHaveDifferentEvidence() throws Exception {
        var result = extract("""
                {"kind":"TEXT","sourceId":"a","authorized":true,"content":"地点：白塔公园，门票40元/人"},
                {"kind":"TEXT","sourceId":"b","authorized":true,"content":"  地点: 白塔公园,门票40元/人 "},
                {"kind":"TEXT","sourceId":"c","authorized":true,"content":"地点：白塔公园，门票60元/人"}
                """);
        assertThat(result.at("/sources/1/groupId").asText()).isEqualTo("a");
        assertThat(result.at("/sources/2/groupId").asText()).isEqualTo("c");
        assertThat(result.at("/sources/2/similarTo").asText()).isEqualTo("a");
    }

    @Test
    void samePlatformPostPreservesVersionsAndLocatableSegments() throws Exception {
        var result = extract("""
                {"kind":"TEXT","sourceId":"a","authorized":true,"platform":"BLOG","postId":"p8",
                 "content":"- 城市：杭州，酒店：云舍（东湖店），房价280元/间夜，2028-04-01，第2天 10:00-11:00；地点：书院"},
                {"kind":"TEXT","sourceId":"b","authorized":true,"platform":"BLOG","postId":"p8","content":"地点：学堂"},
                {"kind":"TEXT","sourceId":"c","authorized":true,"platform":"PERSONAL","postId":"p8","content":"地点：小桥"}
                """);
        assertThat(result.at("/sources/1/groupId").asText()).isEqualTo("a");
        assertThat(result.at("/sources/2/groupId").asText()).isEqualTo("c");
        var first = result.at("/candidates/0/evidence/0");
        assertThat(first.at("/place/branch").asText()).isEqualTo("东湖店");
        assertThat(first.at("/slot/start").asText()).isEqualTo("10:00");
        assertThat(first.at("/terms/date").isMissingNode()).isFalse();
        assertThat(result.at("/candidates/1/evidence/0/segment").asInt()).isEqualTo(2);
        assertThat(result.at("/candidates/1/name").asText()).isEqualTo("书院");
        assertThat(result.toString()).doesNotContain("p8");
    }
}
