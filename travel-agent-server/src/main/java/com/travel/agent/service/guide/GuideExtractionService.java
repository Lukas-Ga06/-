package com.travel.agent.service.guide;

import com.travel.agent.dto.GuideDtos.Candidate;
import com.travel.agent.dto.GuideDtos.Category;
import com.travel.agent.dto.GuideDtos.Kind;
import com.travel.agent.dto.GuideDtos.GuideEvidence;
import com.travel.agent.dto.GuideDtos.GuidePlace;
import com.travel.agent.dto.GuideDtos.Nature;
import com.travel.agent.dto.GuideDtos.Platform;
import com.travel.agent.dto.GuideDtos.QuoteTerms;
import com.travel.agent.dto.GuideDtos.Slot;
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
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class GuideExtractionService {
    private final TravelCatalogService catalog;
    private static final Pattern CITY = Pattern.compile("(?:^|[，,\\s])城市[:：]\\s*([\\p{L}]{1,40})");
    private static final Pattern ADDRESS = Pattern.compile("(?:^|[，,\\s])地址[:：]\\s*([^，,\\s]{1,80})");
    private static final Pattern BRANCH = Pattern.compile("[（(]([^()（）]{1,39}店)[）)]$");
    // 连同超长字段一起识别，避免错误日期被当成没有日期的报价。
    private static final Pattern DATE = Pattern.compile("(?<!\\d)(\\d{4,}+)[-/.年](\\d++)[-/.月](\\d++)");
    private static final Pattern HOURS = Pattern.compile("第([1-9]|[12]\\d|30)天\\s*([01]\\d:[0-5]\\d|2[0-3]:[0-5]\\d)\\s*[-至]\\s*"
            + "([01]\\d:[0-5]\\d|2[0-3]:[0-5]\\d)");
    private static final Pattern PLACE = Pattern.compile("(?:^|[，,\\s])(地点|景点|酒店|餐厅)[:：]\\s*([^，,。；;、\\s]{1,60})(?=$|[，,。；;、\\s])");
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
            if (source.kind() != Kind.QUOTE && source.terms() != null) throw new BusinessException("请在商家报价中填写适用范围");
            if (source.postId() != null && (source.platform() == null || source.platform() == Platform.OTHER)) {
                throw new BusinessException("请为原文编号指定来源平台");
            }
            if (source.place() != null) {
                if (source.kind() == Kind.TEXT || source.kind() == Kind.LINK) throw new BusinessException("地点信息仅用于手填地点或报价");
                GuidePlace place = source.place();
                if ((place.lat() == null) != (place.lng() == null) || (place.provider() == null) != (place.poiId() == null)) {
                    throw new BusinessException("请同时填写经纬度或供应商及地点编号");
                }
                if (place.city() != null) name(place.city());
                if (place.branch() != null) name(place.branch());
                safeField(place.address());
            }
            if (source.terms() != null) {
                safeField(source.terms().audience());
                safeField(source.terms().roomType());
                safeField(source.terms().scope());
            }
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
        List<SourceStatus> states = new ArrayList<>();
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
                    add(candidates, source, null, null, name(source.name()), source.amount(), source.unit(), source.terms(),
                            null, source.place(), request.destination().trim(), null);
                    yield SourceStatus.PARSED;
                }
                case TEXT -> text(source, candidates, known, request.destination().trim());
            };
            states.add(status);
        }
        var sources = GuideSources.classify(request.sources(), states);
        return new Facts(sources, GuideResolution.group(candidates, sources, request.destination().trim()));
    }

    private SourceStatus text(Source source, List<Candidate> result, Set<String> known, String destination) {
        String content = source.content();
        if (LINK.matcher(content).replaceAll("").isBlank()) return SourceStatus.LINK_ONLY;
        int before = result.size();
        String[] lines = content.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String[] parts = LINK.matcher(lines[i]).replaceAll(" ").split("[；;。•]");
            for (int j = 0; j < parts.length; j++) {
                String part = parts[j].strip().replaceFirst("^(?:[-*]|\\d{1,2}[、.)）])\\s*", "");
                if (part.isEmpty()) continue;
                Set<String> places = new LinkedHashSet<>();
                var explicit = PLACE.matcher(part);
                var labels = new java.util.HashMap<String, Category>();
                while (explicit.find()) {
                    if (!safeName(explicit.group(2))) continue;
                    String label = explicit.group(2);
                    places.add(label);
                    switch (explicit.group(1)) {
                        case "酒店" -> labels.put(label, Category.HOTEL);
                        case "餐厅" -> labels.put(label, Category.RESTAURANT);
                        case "景点" -> labels.put(label, Category.ATTRACTION);
                        default -> { /* 通用地点依据计价单位与名称推断 */ }
                    }
                }
                if (places.isEmpty()) known.stream().filter(part::contains).forEach(places::add);
                if (places.isEmpty()) continue;
                var city = CITY.matcher(part);
                var address = ADDRESS.matcher(part);
                GuidePlace location = new GuidePlace(city.find() ? city.group(1) : destination, null,
                        address.find() && safeName(address.group(1)) ? address.group(1) : null, null, null, null, null, null);
                var terms = terms(part);
                // 无法确定适用日期时，不能把有期限的价格变成无期限报价。
                boolean unclearDate = terms == null && (DATE.matcher(part).find() || expiry(part));
                BigDecimal amount = null;
                Unit unit = null;
                var price = PRICE.matcher(part);
                if (!unclearDate && places.size() == 1 && price.find()) {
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
                Slot slot = places.size() == 1 ? hours(part) : null;
                for (String place : places) {
                    add(result, source, i + 1, j + 1, place, amount, unit, terms, slot, location, destination, labels.get(place));
                }
            }
        }
        return result.size() == before ? SourceStatus.NEEDS_INPUT : SourceStatus.PARSED;
    }

    private static boolean expiry(String text) {
        return text.contains("有效期") || text.contains("截至") || text.contains("截止") || text.contains("有效至");
    }

    private static QuoteTerms terms(String text) {
        var match = DATE.matcher(text);
        if (!match.find()) return null;
        String year = match.group(1);
        String month = match.group(2);
        String day = match.group(3);
        if (year.length() != 4 || month.length() > 2 || day.length() > 2) return null;
        LocalDate date;
        try {
            date = LocalDate.of(Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day));
        } catch (NumberFormatException | DateTimeException ignored) {
            // 日期证据不足，保留原文片段供核对。
            return null;
        }
        if (match.find()) return null;
        boolean expiry = expiry(text);
        return new QuoteTerms(expiry ? null : date, expiry ? date : null, null, null, "CNY", null, null, null);
    }

    private static Slot hours(String text) {
        var match = HOURS.matcher(text);
        if (!match.find()) return null;
        int day;
        try {
            day = Integer.parseInt(match.group(1));
        } catch (NumberFormatException invalidDay) {
            return null;
        }
        var slot = new Slot(day, match.group(2), match.group(3));
        return match.find() || slot.start().compareTo(slot.end()) >= 0 ? null : slot;
    }

    private static void add(List<Candidate> list, Source source, Integer line, Integer segment, String name,
                            BigDecimal amount, Unit unit, QuoteTerms terms, Slot slot, GuidePlace place, String destination, Category category) {
        if (list.size() >= 30) throw new BusinessException("候选超过 30 条，请精简资料");
        var branch = BRANCH.matcher(name);
        String label = branch.find() ? branch.group(1) : null;
        if (label != null && place != null && place.branch() != null
                && !GuideSources.normalize(label).equals(GuideSources.normalize(place.branch()))) {
            throw new BusinessException("地点名称与所填分店不一致，请核对");
        }
        GuidePlace location = place == null ? new GuidePlace(destination, label, null, null, null, null, null, null)
                : new GuidePlace(place.city() == null ? destination : place.city(), place.branch() == null ? label : place.branch(),
                        place.address(), place.provider(), place.poiId(), place.lat(), place.lng(), place.system());
        String id = "c" + (list.size() + 1);
        list.add(GuideResolution.single(new GuideEvidence(id, source.sourceId(), line, segment, name, location,
                amount, unit, terms, slot, source.nature() == Nature.SEARCH, category)));
    }

    private static void safeField(String value) {
        if (value != null && (!safeName(value) || value.contains("电话"))) throw new BusinessException("请核对来源字段，勿填写敏感信息");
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

    static String origin(String url) {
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
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT);
    }
}
