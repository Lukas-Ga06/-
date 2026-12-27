package com.travel.agent.service;

import com.travel.agent.entity.FootprintTag;
import com.travel.agent.entity.Tag;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.FootprintTagRepository;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.TagRepository;
import com.travel.agent.repository.TravelDiaryRepository;
import com.travel.agent.repository.WishlistRepository;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class FootprintTagBatchTest {

    @Test
    void tagNamesAreFetchedInGroupsOfFiveHundredForBothQueries() {
        FootprintTagRepository links = mock(FootprintTagRepository.class);
        TagRepository tags = mock(TagRepository.class);
        FootprintService service = new FootprintService(
                mock(FootprintRepository.class), mock(FootprintPhotoRepository.class), tags, links,
                mock(TravelDiaryRepository.class), mock(WishlistRepository.class), mock(TripService.class),
                mock(ItineraryItemRepository.class), mock(FootprintItinerarySync.class),
                mock(CityProvinceResolver.class), mock(PhotoStore.class), mock(PhotoQuotaService.class));
        List<Long> ids = LongStream.rangeClosed(1, 1001).boxed().toList();
        when(links.findByFootprintIdIn(anyCollection())).thenAnswer(invocation -> {
            Iterable<Long> batch = invocation.getArgument(0);
            List<FootprintTag> result = new ArrayList<>();
            for (Long id : batch) {
                result.add(new FootprintTag(id, id));
            }
            return result;
        });
        when(tags.findAllById(anyIterable())).thenAnswer(invocation -> {
            Iterable<Long> batch = invocation.getArgument(0);
            List<Tag> result = new ArrayList<>();
            for (Long id : batch) {
                result.add(Tag.builder().id(id).name(String.format("标签-%04d", id)).build());
            }
            return result;
        });

        var names = service.tagNamesByFootprintIds(ids);

        assertThat(names).hasSize(1001);
        assertThat(names.get(1L)).containsExactly("标签-0001");
        assertThat(names.get(1001L)).containsExactly("标签-1001");
        verify(links).findByFootprintIdIn(ids.subList(0, 500));
        verify(links).findByFootprintIdIn(ids.subList(500, 1000));
        verify(links).findByFootprintIdIn(ids.subList(1000, 1001));
        verify(tags).findAllById(ids.subList(0, 500));
        verify(tags).findAllById(ids.subList(500, 1000));
        verify(tags).findAllById(ids.subList(1000, 1001));
        verifyNoMoreInteractions(links, tags);
    }
}
