package com.travel.agent.service.guide;

import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Edit;
import com.travel.agent.dto.GuideDtos.GuideEvidence;
import com.travel.agent.dto.GuideDtos.QuoteTerms;
import com.travel.agent.dto.GuideDtos.Unit;
import com.travel.agent.dto.PlanningInput;
import com.travel.agent.exception.BusinessException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

final class GuidePrices {
    private GuidePrices() {}

    private record Offer(BigDecimal amount, Unit unit, QuoteTerms terms) {
        static Offer from(GuideEvidence e) {
            var t = e.terms();
            // 缺省币种就是人民币。未知的其他字段不能代入人数、房型等默认值。
            var normalized = t == null ? new QuoteTerms(null, null, null, null, "CNY", null, null, null)
                    : new QuoteTerms(t.date(), t.validUntil(), t.audience(), t.quantity(), "CNY", t.taxIncluded(), t.roomType(), t.scope());
            return new Offer(e.amount().stripTrailingZeros(), e.unit(), normalized);
        }
    }

    static void apply(Candidate item, Edit edit, Candidate.CandidateBuilder next) {
        boolean manual = edit.amount() != null || edit.unit() != null;
        boolean pending = Boolean.TRUE.equals(edit.pricePending());
        if ((manual && (pending || edit.quoteId() != null)) || (pending && edit.quoteId() != null)) {
            throw new BusinessException("每次只能选择一种报价处理方式");
        }
        if (manual) {
            BigDecimal amount = edit.amount() != null ? edit.amount() : item.amount();
            Unit unit = edit.unit() != null ? edit.unit() : item.unit();
            if (amount == null || unit == null) throw new BusinessException("请补全估价和计价单位");
            next.edited(true).manualPrice(true).quoteId(null).pricePending(false).amount(amount).unit(unit);
        } else if (edit.quoteId() != null) {
            if (item.evidence().stream().noneMatch(e -> e.id().equals(edit.quoteId()) && usable(e))) {
                throw new BusinessException("请核对报价来源、有效期和单位，或改填人民币估价");
            }
            next.quoteId(edit.quoteId()).manualPrice(false).pricePending(false);
        } else if (edit.pricePending() != null) {
            next.quoteId(null).manualPrice(false).pricePending(pending);
        }
    }

    static Candidate review(Candidate item, List<String> conflicts, List<String> notices) {
        if (item.manualPrice()) return item;
        var next = item.toBuilder().amount(null).unit(null);
        var quotes = item.evidence().stream().filter(e -> !e.searchHint() && e.amount() != null).toList();
        if (quotes.stream().anyMatch(e -> !current(e.terms()))) notices.add("过期或非人民币报价仅供参考");
        if (item.pricePending() || quotes.isEmpty()) {
            notices.add("价格待核实");
            return next.build();
        }
        var valid = quotes.stream().filter(e -> current(e.terms())).toList();
        if (item.quoteId() != null) {
            valid = valid.stream().filter(e -> e.id().equals(item.quoteId())).toList();
        }
        if (valid.isEmpty()) {
            if (item.quoteId() != null) conflicts.add("采用的报价已失效，请重新核对");
            return next.build();
        }
        if (valid.stream().anyMatch(e -> e.unit() == null)
                || valid.stream().map(Offer::from).distinct().count() > 1) {
            conflicts.add("报价、计价单位或适用范围不一致，请选用一条或标记待核实");
            return next.build();
        }
        var chosen = valid.get(0);
        return next.amount(chosen.amount()).unit(chosen.unit()).build();
    }

    private static boolean usable(GuideEvidence e) {
        return !e.searchHint() && e.amount() != null && e.unit() != null && current(e.terms());
    }

    private static boolean current(QuoteTerms terms) {
        if (terms == null) return true;
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        return (terms.currency() == null || "CNY".equals(terms.currency()))
                && (terms.validUntil() == null || !terms.validUntil().isBefore(today))
                && (terms.date() == null || !terms.date().isBefore(today));
    }

    static Candidate checkSelection(Candidate item, PlanningInput input) {
        if (item.amount() == null || item.manualPrice()) return item;
        var quote = item.evidence().stream().filter(e -> item.quoteId() == null || e.id().equals(item.quoteId()))
                .filter(e -> usable(e) && e.amount().compareTo(item.amount()) == 0 && e.unit() == item.unit()).findFirst()
                .orElseThrow(() -> new BusinessException(409, item.name() + "报价已失效，请重新核对"));
        LocalDate date = quote.terms() == null ? null : quote.terms().date();
        if (date != null && (input.startDate() == null || date.isBefore(input.startDate()) || date.isAfter(input.endDate())
                || (item.slot() != null && !input.startDate().plusDays(item.slot().day() - 1L).equals(date)))) {
            throw new BusinessException(409, item.name() + "报价日期与行程不符，请核对或标为待核实");
        }
        return item.toBuilder().quoteId(quote.id()).build();
    }
}
