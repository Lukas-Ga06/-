package com.travel.agent.service.guide;

import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Category;
import com.travel.agent.dto.GuideDtos.CoordinateSystem;
import com.travel.agent.dto.GuideDtos.Edit;
import com.travel.agent.dto.GuideDtos.GuideEvidence;
import com.travel.agent.dto.GuideDtos.GuidePlace;
import com.travel.agent.dto.GuideDtos.Slot;
import com.travel.agent.dto.GuideDtos.SourceView;
import com.travel.agent.exception.BusinessException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static com.travel.agent.service.guide.GuideSources.normalize;

final class GuideResolution {
    private GuideResolution() {}

    private static Category classify(GuideEvidence e) {
        Category category = e.category();
        if (category != null) return category;
        if (e.unit() == com.travel.agent.dto.GuideDtos.Unit.ROOM_NIGHT || e.name().matches(".*(酒店|宾馆|客栈|民宿|旅馆).*")) {
            return Category.HOTEL;
        }
        return e.name().matches(".*(餐厅|餐馆|饭馆|小吃|面馆|火锅|茶楼|咖啡).*") ? Category.RESTAURANT : Category.ATTRACTION;
    }

    static Candidate single(GuideEvidence e) {
        return Candidate.builder().category(classify(e)).candidateId(e.id()).sourceId(e.sourceId()).line(e.line()).name(e.name())
                .originalName(e.name()).originalAmount(e.amount()).originalUnit(e.unit())
                .included(true).evidence(List.of(e)).build();
    }

    static List<Candidate> group(List<Candidate> raw, List<SourceView> sources, String destination) {
        List<Candidate> result = new ArrayList<>();
        for (Candidate item : raw) {
            GuideEvidence next = first(item);
            // 逐项一致才允许归组，避免 A≈B、B≈C 将相互矛盾的 A 和 C 串在一起。
            var matches = result.stream().filter(c -> c.evidence().stream().allMatch(e -> same(e, next))).toList();
            if (matches.size() == 1) {
                Candidate target = matches.get(0);
                result.set(result.indexOf(target), combine(target, item));
            } else {
                result.add(item);
            }
        }
        return review(result, sources, destination);
    }

    static List<Candidate> edit(List<Candidate> current, List<Edit> edits) {
        List<Candidate> result = new ArrayList<>(current);
        var seen = new HashSet<String>();
        for (Edit edit : edits) {
            if (!seen.add(edit.candidateId())) throw new BusinessException("同一候选不能重复修改");
            Candidate item = find(result, edit.candidateId());
            int index = result.indexOf(item);
            if (edit.mergeWith() != null || Boolean.TRUE.equals(edit.split())) {
                if (edits.size() != 1 || edit.category() != null || edit.durationMinutes() != null
                        || edit.name() != null || edit.amount() != null || edit.unit() != null
                        || edit.quoteId() != null || edit.included() != null || edit.required() != null || edit.slot() != null
                        || edit.clearSlot() != null || edit.confirmPlace() != null || edit.pricePending() != null) {
                    throw new BusinessException("合并或拆分必须单独提交");
                }
                if (Boolean.TRUE.equals(edit.split())) {
                    if (item.evidence().size() < 2 || edit.mergeWith() != null) throw new BusinessException("该候选无法拆分");
                    result.remove(index);
                    var parts = item.evidence().stream().map(e -> single(e).toBuilder().included(item.included()).build()).toList();
                    result.addAll(index, parts);
                    // 必去、用户改价和预约归属于主候选，拆分不将一个决定复制到多个安排。
                    boolean keep = item.manualPrice() || Objects.equals(item.quoteId(), first(item).id());
                    result.set(index, item.toBuilder().evidence(List.of(first(item))).quoteId(keep ? item.quoteId() : null)
                            .placeConfirmed(false).reviewedAt(Instant.now()).build());
                } else {
                    Candidate other = find(result, edit.mergeWith());
                    if (item == other || !item.included() || !other.included()) throw new BusinessException("请选择两个不同的纳入项");
                    if (other.required() || other.slot() != null || other.edited() || other.pricePending() || other.quoteId() != null) {
                        throw new BusinessException("请将已修订、必去或已预约项作为主候选");
                    }
                    if (item.evidence().stream().anyMatch(a -> other.evidence().stream().anyMatch(b -> contradict(a.place(), b.place())))) {
                        throw new BusinessException("城市、分店或地点证据不同，请分别核对");
                    }
                    result.set(index, combine(item, other).toBuilder().placeConfirmed(true).reviewedAt(Instant.now()).build());
                    result.remove(other);
                }
            } else {
                result.set(index, revise(item, edit));
            }
        }
        return result;
    }

    private static Candidate find(List<Candidate> items, String id) {
        return items.stream().filter(c -> c.candidateId().equals(id)).findFirst()
                .orElseThrow(() -> new BusinessException("候选不属于本次预览"));
    }

    private static Candidate combine(Candidate a, Candidate b) {
        var evidence = new ArrayList<>(a.evidence());
        evidence.addAll(b.evidence());
        Category category = a.category();
        if (!a.edited() && first(a).category() == null && b.category() != Category.ATTRACTION) category = b.category();
        return a.toBuilder().category(category).evidence(List.copyOf(evidence)).quoteId(null).build();
    }

    private static Candidate revise(Candidate item, Edit edit) {
        var next = item.toBuilder().reviewedAt(Instant.now());
        if (edit.category() != null) next.category(edit.category()).edited(true);
        if (edit.durationMinutes() != null) next.durationMinutes(edit.durationMinutes()).edited(true);
        if (edit.name() != null) next.name(GuideExtractionService.name(edit.name())).edited(true).placeConfirmed(false);
        if (edit.confirmPlace() != null) next.placeConfirmed(edit.confirmPlace());
        if (edit.included() != null) next.included(edit.included());
        if (edit.required() != null) next.required(edit.required());
        if (edit.slot() != null) {
            if (Boolean.TRUE.equals(edit.clearSlot()) || edit.slot().start().compareTo(edit.slot().end()) >= 0) {
                throw new BusinessException("请核对固定时段");
            }
            next.slot(edit.slot());
        }
        if (Boolean.TRUE.equals(edit.clearSlot())) next.slot(null);
        GuidePrices.apply(item, edit, next);
        Candidate result = next.build();
        if (!result.included() && (result.required() || result.slot() != null)) {
            throw new BusinessException("请先取消必去和固定时段");
        }
        return result;
    }

    static List<Candidate> review(List<Candidate> items, List<SourceView> sources, String destination) {
        List<Candidate> result = new ArrayList<>();
        var groups = new java.util.HashMap<String, String>();
        sources.forEach(s -> groups.put(s.sourceId(), s.groupId()));
        for (Candidate item : items) {
            var conflicts = new ArrayList<String>();
            var notices = new ArrayList<String>();
            var e = first(item);
            boolean ambiguous = items.stream().anyMatch(c -> c != item && c.included()
                    && baseName(first(c)).equals(baseName(e))
                    && (e.place().branch() == null || normalize(e.place().branch()).equals(normalize(first(c).place().branch()))));
            boolean differentCity = !normalize(destination).equals(normalize(e.place().city()));
            if (ambiguous || differentCity) {
                notices.add(differentCity ? "城市与目的地不同" : "存在同名或不同分店，请核对");
                if ((item.required() || item.slot() != null) && !item.placeConfirmed()) conflicts.add("请确认具体地点或分店");
            }
            if (item.slot() != null && items.stream().anyMatch(c -> c != item && c.included()
                    && c.slot() != null && overlaps(item.slot(), c.slot()))) {
                conflicts.add("第 " + item.slot().day() + " 天的固定时段重叠");
            }
            int count = (int) item.evidence().stream().map(k -> groups.get(k.sourceId())).distinct().count();
            var priced = GuidePrices.review(item, conflicts, notices);
            result.add(priced.toBuilder().independentSources(count)
                    .missing(GuideExtractionService.missing(priced.amount(), priced.unit()))
                    .conflicts(item.included() ? List.copyOf(conflicts) : List.of()).notices(List.copyOf(notices)).build());
        }
        return List.copyOf(result);
    }

    static boolean overlaps(Slot a, Slot b) {
        return a.day().equals(b.day()) && a.start().compareTo(b.end()) < 0 && b.start().compareTo(a.end()) < 0;
    }

    private static GuideEvidence first(Candidate item) {
        return item.evidence().get(0);
    }

    private static String baseName(GuideEvidence e) {
        return normalize(e.name()).replaceFirst("\\([^()]{1,39}店\\)$", "");
    }

    private static boolean same(GuideEvidence a, GuideEvidence b) {
        GuidePlace x = a.place();
        GuidePlace y = b.place();
        if (contradict(x, y) || (a.category() != null && b.category() != null && a.category() != b.category())) return false;
        if (x.provider() != null && x.provider().equals(y.provider()) && x.poiId().equals(y.poiId())) return true;
        if (!baseName(a).equals(baseName(b)) || !normalize(x.branch()).equals(normalize(y.branch()))) return false;
        if (x.lat() != null || y.lat() != null) return comparable(x, y) && distance(x, y) <= 60;
        return normalize(x.address()).equals(normalize(y.address()));
    }

    private static boolean contradict(GuidePlace a, GuidePlace b) {
        return different(a.city(), b.city()) || different(a.branch(), b.branch()) || different(a.address(), b.address())
                || (a.provider() != null && a.provider().equals(b.provider()) && !a.poiId().equals(b.poiId()))
                || (comparable(a, b) && distance(a, b) > 60);
    }

    private static boolean different(String x, String y) {
        return x != null && y != null && !normalize(x).equals(normalize(y));
    }

    private static boolean comparable(GuidePlace a, GuidePlace b) {
        return a.lat() != null && b.lat() != null && a.system() != null && a.system() != CoordinateSystem.UNKNOWN
                && a.system() == b.system();
    }

    private static double distance(GuidePlace a, GuidePlace b) {
        double mid = (a.lat().doubleValue() + b.lat().doubleValue()) / 2;
        double dx = (a.lng().doubleValue() - b.lng().doubleValue()) * Math.cos(Math.toRadians(mid));
        return 111_195 * Math.hypot(dx, a.lat().doubleValue() - b.lat().doubleValue());
    }
}
