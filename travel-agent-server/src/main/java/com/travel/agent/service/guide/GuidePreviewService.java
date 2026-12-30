package com.travel.agent.service.guide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Preview;
import com.travel.agent.dto.GuideDtos.PreviewRequest;
import com.travel.agent.dto.GuideDtos.Resolution;
import com.travel.agent.dto.GuideDtos.Slot;
import com.travel.agent.dto.PlanningInput;
import com.travel.agent.entity.GuidePreview;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.GuidePreviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GuidePreviewService {
    private final GuidePreviewRepository previews;
    private final GuideExtractionService extraction;
    private final PlanningRequests requests;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;

    public Preview create(Long user, PreviewRequest request) {
        extraction.validate(request);
        var claim = requests.begin(user, PlanningRequests.Kind.PREVIEW, request.previewRequestId(), request);
        if (claim.replay()) {
            return decode(previews.findByPreviewIdAndUserId(claim.previewId(), user)
                    .orElseThrow(() -> new BusinessException(409, "资料预览已过期，请重新核对")));
        }
        try {
            var facts = extraction.extract(request);
            GuidePreview row = new GuidePreview();
            row.setUserId(user);
            row.setPreviewId(UUID.randomUUID().toString());
            var result = update(row, request.destination().trim(), facts.sources(), facts.candidates());
            tx.executeWithoutResult(ignored -> {
                previews.save(row);
                requests.complete(claim, row.getPreviewId(), null, null);
            });
            return result;
        } catch (RuntimeException failure) {
            requests.fail(claim);
            throw failure;
        }
    }

    public Preview read(Long user, String id) {
        return decode(previews.findByPreviewIdAndUserId(id, user).orElseThrow(GuidePreviewService::missing));
    }

    private static BusinessException missing() {
        return new BusinessException(404, "资料预览不存在，请重新核对");
    }

    private Preview decode(GuidePreview row) {
        if (!row.getExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC))) throw new BusinessException(409, "资料预览已过期，请重新核对");
        try {
            var preview = mapper.readValue(row.getPayload(), Preview.class);
            if (preview.candidates().stream().anyMatch(c -> c.category() == null || c.evidence() == null || c.evidence().isEmpty())) {
                throw new BusinessException(409, "旧版资料缺少来源或安排类型，请重新生成预览");
            }
            return preview;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法读取资料预览", invalid);
        }
    }

    private Preview update(GuidePreview row, String destination, List<com.travel.agent.dto.GuideDtos.SourceView> sources,
                           List<Candidate> candidates) {
        row.setRevision(Math.incrementExact(row.getRevision()));
        row.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).withNano(0).plusHours(2));
        var conflicts = candidates.stream().flatMap(c -> c.conflicts().stream().map(issue -> c.name() + " · " + issue)).toList();
        Preview preview = new Preview(row.getPreviewId(), row.getRevision(),
                row.getExpiresAt().toInstant(ZoneOffset.UTC), destination, sources, candidates, conflicts);
        try {
            String payload = mapper.writeValueAsString(preview);
            if (payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65535) {
                throw new BusinessException("核对资料过多，请精简后重新预览");
            }
            row.setPayload(payload);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法保存资料预览", failure);
        }
        return preview;
    }

    @Transactional
    public Preview resolve(Long user, String id, Resolution resolution) {
        var row = previews.findLockedByPreviewIdAndUserId(id, user).orElseThrow(GuidePreviewService::missing);
        var current = decode(row);
        String hash = requests.digest(resolution);
        if (hash.equals(row.getEditHash())) return current;
        if (resolution.expectedRevision() != row.getRevision()) throw new BusinessException(409, "资料版本已变更，请重新核对");
        var changed = GuideResolution.edit(current.candidates(), resolution.edits());
        var candidates = GuideResolution.review(changed, current.sources(), current.destination());
        row.setEditHash(hash);
        return update(row, current.destination(), current.sources(), candidates);
    }

    public record Reviewed(List<Candidate> candidates, List<String> excluded) {}

    public Reviewed selected(Long user, PlanningInput input) {
        var selection = input.guideSelection();
        if (selection == null) return new Reviewed(List.of(), List.of());
        Preview preview = read(user, selection.previewId());
        if (selection.revision() != preview.revision() || !preview.destination().equals(input.destination().trim())
                || !preview.conflicts().isEmpty()) {
            throw new BusinessException(409, "目的地、资料版本或时段已变化，请返回核对");
        }
        var ids = new HashSet<>(selection.candidateIds());
        if (ids.size() != selection.candidateIds().size()) throw new BusinessException("候选不能重复");
        var slots = new ArrayList<Slot>();
        if (input.appointments() != null) {
            input.appointments().forEach(a -> slots.add(new Slot(a.day(), a.start(), a.end())));
        }
        List<Candidate> result = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (Candidate item : preview.candidates()) {
            if (!ids.remove(item.candidateId())) {
                if (!item.included()) {
                    excluded.add(item.name());
                    item.evidence().forEach(e -> excluded.add(e.name()));
                }
                if (item.required() || item.slot() != null) throw new BusinessException("不能遗漏必去或已预约的候选");
                continue;
            }
            if (!item.included()) throw new BusinessException("请核对已排除的候选");
            Slot slot = item.slot();
            if (slot != null) {
                if (slot.day() > input.duration() || slots.stream().anyMatch(other -> GuideResolution.overlaps(other, slot))) {
                    throw new BusinessException(409, "固定时段与行程条件冲突，请返回核对");
                }
                slots.add(slot);
            }
            result.add(GuidePrices.checkSelection(item, input));
        }
        if (!ids.isEmpty()) throw new BusinessException("候选不属于本次预览");
        return new Reviewed(List.copyOf(result), List.copyOf(excluded));
    }
}
