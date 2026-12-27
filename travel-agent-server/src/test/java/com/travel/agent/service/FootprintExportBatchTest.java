package com.travel.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.User;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.TripRepository;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class FootprintExportBatchTest {

    @Test
    void jsonLoadsPhotosInGroupsOfFiveHundredAndXlsxDoesNotLoadThem() throws Exception {
        long userId = 42L;
        User user = User.builder().id(userId).username("export-fixture").build();
        FootprintRepository footprints = mock(FootprintRepository.class);
        FootprintPhotoRepository photos = mock(FootprintPhotoRepository.class);
        ObjectMapper mapper = new ObjectMapper();
        FootprintTransferService service = new FootprintTransferService(mock(FootprintService.class), footprints,
                photos, mock(FootprintBulkWriter.class), mock(TripRepository.class), mock(JdbcTemplate.class),
                mapper, mock(Validator.class), mock(PlatformTransactionManager.class));
        List<Long> ids = LongStream.rangeClosed(1, 1001).boxed().toList();
        when(footprints.findByUserIdOrderByVisitedAtAscIdAsc(userId)).thenReturn(ids.stream()
                .map(id -> Footprint.builder().id(id).userId(userId).placeName("公园")
                        .visitedAt(LocalDateTime.of(2026, 12, 19, 0, 0)).build())
                .toList());

        var bundle = mapper.readTree(service.exportJson(user));
        assertThat(bundle.path("footprints").size()).isEqualTo(ids.size());
        assertThat(bundle.at("/footprints/1000/photos").isArray()).isTrue();
        verify(photos).findByUserIdAndFootprintIdInOrderByFootprintIdAscSortOrderAscIdAsc(userId, ids.subList(0, 500));
        verify(photos).findByUserIdAndFootprintIdInOrderByFootprintIdAscSortOrderAscIdAsc(userId, ids.subList(500, 1000));
        verify(photos).findByUserIdAndFootprintIdInOrderByFootprintIdAscSortOrderAscIdAsc(userId, ids.subList(1000, 1001));

        assertThat(service.exportXlsx(user)).startsWith((byte) 'P', (byte) 'K');
        verifyNoMoreInteractions(photos);
    }
}
