package com.travel.agent.service.guide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Edit;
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
import java.util.HashMap;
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
            return mapper.readValue(row.getPayload(), Preview.class);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法读取资料预览", invalid);
        }
    }

    private Preview update(GuidePreview row, String destination, List<com.travel.agent.dto.GuideDtos.SourceView> sources,
                           List<Candidate> candidates) {
        row.setRevision(Math.incrementExact(row.getRevision()));
        row.setExpiresAt(LocalDateTime.now(ZoneOffset.UTC).withNano(0).plusHours(2));
        var conflicts = new ArrayList<String>();
        List<Slot> slots = new ArrayList<>();
        for (Candidate item : candidates) {
            if (!item.included() || item.slot() == null) continue;
            if (overlaps(slots, item.slot())) conflicts.add("第 " + item.slot().day() + " 天的固定时段重叠");
            slots.add(item.slot());
        }
        Preview preview = new Preview(row.getPreviewId(), row.getRevision(),
                row.getExpiresAt().toInstant(ZoneOffset.UTC), destination, sources, candidates, conflicts);
        try {
            row.setPayload(mapper.writeValueAsString(preview));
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
        var edits = new HashMap<String, Edit>();
        for (Edit edit : resolution.edits()) {
            if (edits.put(edit.candidateId(), edit) != null) throw new BusinessException("同一候选不能重复修改");
        }
        var candidates = new ArrayList<Candidate>();
        for (Candidate item : current.candidates()) {
            Edit edit = edits.remove(item.candidateId());
            candidates.add(edit == null ? item : revise(item, edit));
        }
        if (!edits.isEmpty()) throw new BusinessException("候选不属于本次预览");
        row.setEditHash(hash);
        return update(row, current.destination(), current.sources(), candidates);
    }

    private static Candidate revise(Candidate item, Edit edit) {
        var name = edit.name() == null ? item.name() : GuideExtractionService.name(edit.name());
        var amount = edit.amount() == null ? item.amount() : edit.amount();
        var unit = edit.unit() == null ? item.unit() : edit.unit();
        if (amount == null && unit != null) throw new BusinessException("请填写对应报价");
        boolean included = edit.included() == null ? item.included() : edit.included();
        boolean required = edit.required() == null ? item.required() : edit.required();
        Slot slot = edit.slot() == null ? item.slot() : edit.slot();
        if (Boolean.TRUE.equals(edit.clearSlot())) slot = null;
        if (slot != null && slot.start().compareTo(slot.end()) >= 0) throw new BusinessException("请核对固定时段");
        if (!included && (required || slot != null)) throw new BusinessException("请先取消必去和固定时段");
        boolean manual = item.edited() || edit.name() != null || edit.amount() != null || edit.unit() != null;
        return new Candidate(item.candidateId(), item.sourceId(), item.line(), name, amount, unit, item.originalName(),
                item.originalAmount(), item.originalUnit(), manual, included, required, slot,
                GuideExtractionService.missing(amount, unit));
    }

    private static boolean overlaps(List<Slot> slots, Slot slot) {
        return slots.stream().anyMatch(other -> other.day().equals(slot.day())
                && other.start().compareTo(slot.end()) < 0 && slot.start().compareTo(other.end()) < 0);
    }

    public List<Candidate> selected(Long user, PlanningInput input) {
        var selection = input.guideSelection();
        if (selection == null) return List.of();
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
        for (Candidate item : preview.candidates()) {
            if (!ids.remove(item.candidateId())) {
                if (item.required() || item.slot() != null) throw new BusinessException("不能遗漏必去或已预约的候选");
                continue;
            }
            if (!item.included()) throw new BusinessException("请核对已排除的候选");
            Slot slot = item.slot();
            if (slot != null) {
                if (slot.day() > input.duration() || overlaps(slots, slot)) {
                    throw new BusinessException(409, "固定时段与行程条件冲突，请返回核对");
                }
                slots.add(slot);
            }
            result.add(item);
        }
        if (!ids.isEmpty()) throw new BusinessException("候选不属于本次预览");
        return List.copyOf(result);
    }
}
