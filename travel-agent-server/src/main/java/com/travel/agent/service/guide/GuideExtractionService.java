package com.travel.agent.service.guide;

import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Kind;
import com.travel.agent.dto.GuideDtos.Platform;
import com.travel.agent.dto.GuideDtos.PreviewRequest;
import com.travel.agent.dto.GuideDtos.Source;
import com.travel.agent.dto.GuideDtos.SourceStatus;
import com.travel.agent.dto.GuideDtos.SourceView;
import com.travel.agent.dto.GuideDtos.Unit;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.service.TravelCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class GuideExtractionService {
    private final TravelCatalogService catalog;
    private static final Pattern PLACE = Pattern.compile("^(?:地点|景点|酒店|餐厅)[:：]\\s*([^，,。；;、\\s]{1,60})(?=$|[，,。；;、\\s])");
    private static final Pattern PRICE = Pattern.compile("(?:门票|报价|房价|价格)[:： ]?([0-9]{1,7}(?:\\.[0-9]{1,2})?)元(/人|/间夜|每间每晚|整单)?");
    private static final Pattern LINK = Pattern.compile("(?i)(?:https?://|www\\.)\\S*+");
    private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{N}·（）() -]{1,60}");
    private static final Pattern PRIVATE_NUMBER = Pattern.compile("[0-9]{6}");

    public record Facts(List<SourceView> sources, List<Candidate> candidates) {}

    public void validate(PreviewRequest request) {
        name(request.destination());
        Set<String> ids = new HashSet<>();
        int total = 0;
        for (Source source : request.sources()) {
            if (!Boolean.TRUE.equals(source.authorized())) throw new BusinessException(403, "请确认有权使用这份资料");
            if (!ids.add(source.sourceId())) throw new BusinessException("资料编号不能重复");
            if (present(source.url())) origin(source.url());
            if (source.kind() == Kind.TEXT) {
                if (!present(source.content())) throw new BusinessException("请填写正文或改用链接");
                total += source.content().length();
            } else if (present(source.content())) {
                throw new BusinessException("只有文字资料可以填写正文");
            }
            if (source.kind() == Kind.LINK && !present(source.url())) throw new BusinessException("请填写来源链接");
            if (source.kind() == Kind.PLACE || source.kind() == Kind.QUOTE) name(source.name());
            if (source.kind() == Kind.QUOTE && (source.amount() == null || source.unit() == null)) {
                throw new BusinessException("请补全人民币报价和计价单位");
            }
            if (source.kind() != Kind.QUOTE && (source.amount() != null || source.unit() != null)) {
                throw new BusinessException("请使用商家报价录入价格");
            }
        }
        if (total > 15000) throw new BusinessException("资料合计超出 " + (total - 15000) + " 字");
    }

    public Facts extract(PreviewRequest request) {
        List<SourceView> sources = new ArrayList<>();
        List<Candidate> candidates = new ArrayList<>();
        Set<String> known = new LinkedHashSet<>();
        catalog.cities().stream().filter(city -> city.name().equals(request.destination().trim())).findFirst().ifPresent(city -> {
            city.attractions().forEach(item -> known.add(item.name()));
            city.hotels().forEach(item -> known.add(item.name()));
            city.restaurants().forEach(item -> known.add(item.name()));
        });
        for (Source source : request.sources()) {
            SourceStatus status = switch (source.kind()) {
                case LINK -> SourceStatus.LINK_ONLY;
                case PLACE, QUOTE -> {
                    add(candidates, source, null, name(source.name()), source.amount(), source.unit());
                    yield SourceStatus.PARSED;
                }
                case TEXT -> text(source, candidates, known);
            };
            sources.add(new SourceView(source.sourceId(), source.kind(),
                    source.platform() == null ? Platform.OTHER : source.platform(), origin(source.url()), status));
        }
        return new Facts(List.copyOf(sources), List.copyOf(candidates));
    }

    private SourceStatus text(Source source, List<Candidate> result, Set<String> known) {
        String content = source.content();
        if (LINK.matcher(content).replaceAll("").isBlank()) return SourceStatus.LINK_ONLY;
        int before = result.size();
        String[] lines = content.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = LINK.matcher(lines[i]).replaceAll(" ").trim();
            if (line.isEmpty()) continue;
            Set<String> places = new LinkedHashSet<>();
            var explicit = PLACE.matcher(line);
            if (explicit.find() && safeName(explicit.group(1))) places.add(explicit.group(1));
            known.stream().filter(line::contains).forEach(places::add);
            // 多个地点或多个金额同处一行，不能猜一笔价格属于哪家店。
            BigDecimal amount = null;
            Unit unit = null;
            var price = PRICE.matcher(line);
            if (places.size() == 1 && price.find()) {
                var value = new BigDecimal(price.group(1));
                String basis = price.group(2);
                if (!price.find() && value.compareTo(BigDecimal.valueOf(1000000)) <= 0) {
                    amount = value;
                    if (basis != null) unit = switch (basis) {
                        case "/人" -> Unit.PERSON;
                        case "整单" -> Unit.TOTAL;
                        default -> Unit.ROOM_NIGHT;
                    };
                }
            }
            for (String place : places) add(result, source, i + 1, place, amount, unit);
        }
        return result.size() == before ? SourceStatus.NEEDS_INPUT : SourceStatus.PARSED;
    }

    private static void add(List<Candidate> list, Source source, Integer line, String name, BigDecimal amount, Unit unit) {
        if (list.size() >= 30) throw new BusinessException("候选超过 30 条，请精简资料");
        list.add(new Candidate("c" + (list.size() + 1), source.sourceId(), line, name, amount, unit,
                name, amount, unit, false, true, false, null, missing(amount, unit)));
    }

    static List<String> missing(BigDecimal amount, Unit unit) {
        if (amount == null) return List.of("PRICE");
        return unit == null ? List.of("UNIT") : List.of();
    }

    static String name(String value) {
        if (!present(value) || !safeName(value.trim())) throw new BusinessException("请填写地点名称，不要包含链接、联系方式或订单号");
        return value.trim();
    }

    private static boolean safeName(String value) {
        return LABEL.matcher(value).matches() && !PRIVATE_NUMBER.matcher(value).find()
                && !value.contains("订单") && !value.contains("记账") && !value.contains("清空");
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    private static String origin(String url) {
        if (!present(url)) return null;
        URI uri;
        try {
            uri = new URI(url.trim());
        } catch (URISyntaxException invalid) {
            throw new BusinessException("来源链接格式不正确");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getHost().length() > 253) {
            throw new BusinessException("仅支持不含登录信息的 HTTP 或 HTTPS 链接");
        }
        return uri.getScheme() + "://" + uri.getHost();
    }
}
