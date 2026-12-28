package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.GuideDtos;
import com.travel.agent.service.TravelCatalogService;
import com.travel.agent.service.guide.GuideExtractionService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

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
