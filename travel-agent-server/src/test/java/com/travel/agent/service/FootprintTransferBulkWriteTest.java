package com.travel.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.dto.FootprintTransferDtos;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.User;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.TripRepository;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FootprintTransferBulkWriteTest {

    private static final long USER_ID = 7L;
    private static final User USER = User.builder().id(USER_ID).username("fixture").build();

    private final FootprintService footprintService = mock(FootprintService.class);
    private final FootprintRepository footprintRepository = mock(FootprintRepository.class);
    private final FootprintBulkWriter bulkWriter = mock(FootprintBulkWriter.class);
    private final TripRepository tripRepository = mock(TripRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final Validator validator = mock(Validator.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final FootprintTransferService service = new FootprintTransferService(
            footprintService, footprintRepository, mock(FootprintPhotoRepository.class), bulkWriter,
            tripRepository, jdbc, new ObjectMapper(), validator, transactionManager);

    FootprintTransferBulkWriteTest() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(validator.validate(any(FootprintDtos.FootprintRequest.class))).thenReturn(Set.of());
        when(tripRepository.findIdsByUserId(USER_ID)).thenReturn(List.of());
        when(footprintService.importValues(eq(USER_ID), isNull(), any(FootprintDtos.FootprintRequest.class),
                anyBoolean())).thenAnswer(invocation -> {
                    FootprintDtos.FootprintRequest request = invocation.getArgument(2);
                    return Footprint.builder()
                            .userId(USER_ID)
                            .cityName(request.getCityName())
                            .placeName(request.getPlaceName())
                            .visitedAt(LocalDateTime.parse(request.getVisitedAt()))
                            .source(Footprint.SOURCE_MANUAL)
                            .build();
                });
    }

    @Test
    void skipFallsBackToRowByRowForNonIntegrityRuntimeFailure() throws Exception {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(List.of(USER_ID));
        when(footprintRepository.findByUserIdOrderByVisitedAtAscIdAsc(USER_ID)).thenReturn(List.of());
        when(bulkWriter.insert(any(Footprint.class))).thenAnswer(invocation -> {
            Footprint row = invocation.getArgument(0);
            if ("锁失败".equals(row.getPlaceName())) {
                throw new CannotAcquireLockException("simulated lock failure");
            }
            return row.getPlaceName().equals("有效地点") ? 101L : 102L;
        });

        FootprintTransferDtos.ImportReport report = importJson("skip", """
                {"formatVersion":1,"username":"fixture","footprints":[
                  {"placeName":"有效地点","visitedAt":"2026-12-01T00:00:00"},
                  {"placeName":"锁失败","visitedAt":"2026-12-02T00:00:00"},
                  {"placeName":"后续地点","visitedAt":"2026-12-03T00:00:00"}
                ]}
                """);

        assertThat(report.getCreated()).isEqualTo(2);
        assertThat(report.getSkipped()).isZero();
        assertThat(report.getErrors()).hasSize(1);
        assertThat(report.getErrors().get(0).getRow()).isEqualTo(2);
        assertThat(report.getErrors().get(0).getMessage()).contains("simulated lock failure");
        verify(bulkWriter, times(5)).insert(any(Footprint.class));
    }

    @Test
    void overwriteFailsAtomicallyWhenExistingTargetDisappearedBeforeLock() throws Exception {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            return sql.contains("FROM users") ? List.of(USER_ID) : List.of();
        });
        Footprint existing = Footprint.builder()
                .id(501L)
                .userId(USER_ID)
                .cityName("成都")
                .placeName("宽窄巷子")
                .visitedAt(LocalDateTime.of(2026, 12, 1, 0, 0))
                .build();
        when(footprintRepository.findByUserIdOrderByVisitedAtAscIdAsc(USER_ID)).thenReturn(List.of(existing));

        assertThatThrownBy(() -> importJson("overwrite", """
                {"formatVersion":1,"username":"fixture","footprints":[
                  {"cityName":"成都","placeName":"宽窄巷子","visitedAt":"2026-12-01T00:00:00","note":"新备注"}
                ]}
                """))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("并发删除")
                .satisfies(error -> assertThat(((BusinessException) error).getCode()).isEqualTo(409));
        verify(bulkWriter, never()).update(any());
        verify(bulkWriter, never()).writeTags(any(), any());
    }

    private FootprintTransferDtos.ImportReport importJson(String mode, String json) throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "footprints.json", "application/json", json.getBytes(StandardCharsets.UTF_8));
        return service.importFile(USER, file, mode);
    }
}
