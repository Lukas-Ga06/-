package com.travel.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.travel.agent.support.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class GuideResolutionTest extends IntegrationTestSupport {
    private static final String API = "/api/travel-guides";
    private static final String HOTEL = """
            {"sourceId":"a","kind":"QUOTE","name":"栖湖","authorized":true,"amount":300,"unit":"ROOM_NIGHT"}
            """;
    private Account user;
    private String id;

    private JsonNode call(String url, String json, int status) throws Exception {
        var response = mockMvc.perform(post(url).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(json)).andReturn().getResponse();
        var raw = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(raw).isEqualTo(status);
        return objectMapper.readTree(raw).path("data");
    }

    private JsonNode preview(String sources) throws Exception {
        user = registerNew();
        var result = call(API + "/preview", """
                {"previewRequestId":"test","destination":"杭州","sources":[%s]}
                """.formatted(sources), 200);
        id = result.path("previewId").asText();
        return result;
    }

    private JsonNode resolve(int revision, String fields, int status) throws Exception {
        return call(API + "/" + id + "/resolve", """
                {"expectedRevision":%d,"edits":[{"candidateId":"c1",%s}]}
                """.formatted(revision, fields), status);
    }

    private void blocked() throws Exception {
        call("/api/agent/stream", """
                {"scope":"planner","requestId":"t","message":"规划","planningInput":{
                 "destination":"杭州","days":3,"adults":2,"kids":0,
                 "guideSelection":{"previewId":"%s","revision":1,"candidateIds":["c1"]}}}
                """.formatted(id), 409);
    }

    @Test
    void repostsCountOnceCanBeSplitAndMergedAgain() throws Exception {
        var p = preview("""
                {"sourceId":"a","kind":"TEXT","content":"地点：西湖","authorized":true},
                {"sourceId":"b","kind":"TEXT","content":"地点: 西湖","authorized":true},
                {"sourceId":"c","kind":"PLACE","name":"西湖","authorized":true}
                """);
        assertThat(p.path("candidates").size()).isOne();
        assertThat(p.at("/candidates/0/evidence").size()).isEqualTo(3);
        assertThat(p.at("/candidates/0/independentSources").asInt()).isEqualTo(2);
        var split = resolve(1, "\"split\":true", 200);
        assertThat(split.path("candidates").size()).isEqualTo(3);
        assertThat(resolve(1, "\"split\":true", 200)).isEqualTo(split);
        var merged = resolve(2, "\"mergeWith\":\"c2\"", 200);
        assertThat(merged.path("candidates").size()).isEqualTo(2);
        assertThat(merged.at("/candidates/0/independentSources").asInt()).isOne();
        resolve(3, "\"mergeWith\":\"missing\"", 400);
        resolve(3, "\"mergeWith\":\"c1\"", 400);
    }

    @Test
    void identityUsesPoiAndRejectsConflictingBranchesOrCoordinates() throws Exception {
        String place = """
                {"kind":"PLACE","authorized":true,"name":"湖边茶室","sourceId":"a","place":%s}
                """;
        for (String pair : new String[]{"\"branch\":\"东店\"|\"branch\":\"西店\"", "\"city\":\"杭州\"|\"city\":\"苏州\"",
                "\"provider\":\"A\",\"poiId\":\"P1\"|\"provider\":\"A\",\"poiId\":\"P2\"",
                "\"lat\":30,\"lng\":120,\"system\":\"GCJ02\"|\"lat\":30,\"lng\":120,\"system\":\"WGS84\"",
                "\"lat\":30,\"lng\":120|\"lat\":30,\"lng\":120",
                "\"lat\":30,\"lng\":120,\"system\":\"GCJ02\"|\"lat\":31,\"lng\":120,\"system\":\"GCJ02\""}) {
            String[] parts = pair.split("\\|");
            var result = preview(place.formatted("{" + parts[0] + "}") + "," +
                    place.replace("\"a\"", "\"b\"").formatted("{" + parts[1] + "}"));
            assertThat(result.path("candidates").size()).as(pair).isEqualTo(2);
        }
        String poi = place.formatted("{\"provider\":\"A\",\"poiId\":\"P1\"}");
        var result = preview(poi + "," + poi.replace("\"a\"", "\"b\"").replace("湖边茶室", "茶室"));
        assertThat(result.path("candidates").size()).isOne();
    }

    @Test
    void cannotSilentlyAdoptAConflictingQuote() throws Exception {
        String b = HOTEL.replace("\"a\"", "\"b\"").replace("ROOM_NIGHT", "TOTAL");
        var p = preview(HOTEL + "," + b);
        assertThat(p.path("conflicts").size()).isPositive();
        blocked();
        resolve(1, "\"quoteId\":\"c3\"", 400);
        var picked = resolve(1, "\"quoteId\":\"c2\"", 200);
        assertThat(picked.at("/candidates/0/unit").asText()).isEqualTo("TOTAL");
        assertThat(picked.path("conflicts").size()).isZero();
        var pending = resolve(2, "\"pricePending\":true", 200);
        assertThat(pending.at("/candidates/0/amount").isNumber()).isFalse();
        assertThat(pending.at("/candidates/0/evidence/1/amount").asInt()).isEqualTo(300);
        assertThat(resolve(3, "\"amount\":0,\"unit\":\"PERSON\"", 200)
                .at("/candidates/0/amount").asInt(-1)).isZero();
    }

    @Test
    void differentTermsAndExpiredOffersAreNotInterchangeable() throws Exception {
        var result = preview(HOTEL + "," + HOTEL.replace("\"a\"", "\"b\"")
                .replace("\"amount\"", "\"terms\":{\"roomType\":\"套房\",\"quantity\":2},\"amount\""));
        assertThat(result.path("conflicts").size()).isPositive();
        var expired = preview(HOTEL.replace("\"amount\"", "\"terms\":{\"validUntil\":\"2000-01-01\"},\"amount\""));
        assertThat(expired.at("/candidates/0/amount").isNumber()).isFalse();
        resolve(1, "\"quoteId\":\"c1\"", 400);
        assertThat(resolve(1, "\"amount\":240,\"unit\":\"ROOM_NIGHT\"", 200)
                .at("/candidates/0/amount").asInt()).isEqualTo(240);
    }

    @Test
    void editsCannotForgeEvidenceOrBypassRequiredDecisions() throws Exception {
        var result = preview("""
                {"kind":"TEXT","sourceId":"a","authorized":true,"content":"地点：书院，门票30元"}
                """);
        assertThat(result.path("conflicts").size()).isPositive();
        blocked();
        resolve(1, "\"quoteId\":\"c1\"", 400);
        resolve(1, "\"pricePending\":true,\"amount\":0", 400);
        resolve(1, "\"required\":true,\"included\":false", 400);
        var excluded = resolve(1, "\"included\":false", 200);
        assertThat(excluded.path("conflicts").size()).isZero();
        assertThat(excluded.at("/candidates/0/evidence/0/amount").asInt()).isEqualTo(30);
        var edited = resolve(2, "\"included\":true,\"amount\":60,\"unit\":\"PERSON\"", 200);
        assertThat(edited.at("/candidates/0/manualPrice").asBoolean()).isTrue();
        assertThat(edited.at("/candidates/0/originalAmount").asInt()).isEqualTo(30);
        assertThat(edited.path("conflicts").size()).isZero();
    }

    @Test
    void rejectsInapplicableDateAndContradictoryManualMerge() throws Exception {
        preview(HOTEL.replace("\"amount\"", "\"terms\":{\"date\":\"2099-01-01\"},\"amount\""));
        blocked();
        preview(HOTEL.replace("栖湖","栖湖（南店）") + "," + HOTEL.replace("栖湖","栖湖（东店）").replace("\"a\"","\"b\""));
        resolve(1, "\"mergeWith\":\"c2\"", 400);
        assertThat(resolve(1, "\"required\":true", 200).path("conflicts").size()).isZero();
    }

    @Test
    void searchHintsAndForeignCurrenciesNeverSupplyAnAdoptedAmount() throws Exception {
        for (String extra : new String[]{"\"nature\":\"SEARCH\"", "\"terms\":{\"currency\":\"USD\"}"}) {
            var result = preview(HOTEL.replace("\"amount\"", extra + ",\"amount\""));
            assertThat(result.at("/candidates/0/amount").isNumber()).isFalse();
            assertThat(result.at("/candidates/0/evidence/0/amount").asInt()).isEqualTo(300);
            resolve(1, "\"quoteId\":\"c1\"", 400);
        }
    }

    @Test
    void sameCnyAmountAndUnitAgreeButDifferentTermsRequireADecision() throws Exception {
        String second = HOTEL.replace("\"a\"", "\"b\"").replace("300", "300.00");
        var result = preview(HOTEL + "," + second.replace("\"amount\"", "\"terms\":{\"currency\":\"CNY\"},\"amount\""));
        assertThat(result.path("conflicts").size()).isZero();
        for (String dim : new String[]{"\"quantity\":2", "\"audience\":\"儿童\"", "\"taxIncluded\":false",
                "\"scope\":\"含早\"", "\"date\":\"2099-03-01\""}) {
            var different = preview(HOTEL + "," + second.replace("\"amount\"", "\"terms\":{" + dim + "},\"amount\""));
            assertThat(different.path("conflicts").size()).as(dim).isPositive();
        }
    }

    @Test
    void branchDecisionAndOverlappingSlotsAreRecomputedOnEveryEdit() throws Exception {
        preview(HOTEL + "," + HOTEL.replace("\"a\"", "\"b\"").replace("栖湖", "栖湖（南店）"));
        var required = resolve(1, "\"required\":true", 200);
        assertThat(required.path("conflicts").size()).isPositive();
        String time = "\"slot\":{\"day\":1,\"start\":\"09:00\",\"end\":\"10:00\"}";
        var conflict = resolve(2, "\"confirmPlace\":true," + time + "},{\"candidateId\":\"c2\"," + time, 200);
        assertThat(conflict.path("conflicts").size()).isPositive();
        assertThat(resolve(3, "\"clearSlot\":true", 200).path("conflicts").size()).isZero();
    }
}
