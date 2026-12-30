package com.travel.agent.service.guide;

import com.travel.agent.dto.GuideDtos.Kind;
import com.travel.agent.dto.GuideDtos.Nature;
import com.travel.agent.dto.GuideDtos.Platform;
import com.travel.agent.dto.GuideDtos.Source;
import com.travel.agent.dto.GuideDtos.SourceStatus;
import com.travel.agent.dto.GuideDtos.SourceView;

import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class GuideSources {
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");

    private GuideSources() {}

    static String normalize(String value) {
        if (value == null) return "";
        return SPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC)).replaceAll("").toLowerCase(Locale.ROOT);
    }

    static List<SourceView> classify(List<Source> sources, List<SourceStatus> states) {
        var texts = sources.stream().map(s -> normalize(s.content())).toList();
        var roots = new ArrayList<>(sources.stream().map(Source::sourceId).toList());
        // 某一版本可能同时以平台编号和另一篇的相同正文串起三份来源。
        for (int i = 0; i < sources.size(); i++) {
            for (int j = i + 1; j < sources.size(); j++) {
                Source a = sources.get(i);
                Source b = sources.get(j);
                boolean samePost = a.postId() != null && a.postId().equals(b.postId())
                        && a.platform() != null && a.platform() != Platform.OTHER && a.platform() == b.platform()
                        && Objects.equals(GuideExtractionService.origin(a.url()), GuideExtractionService.origin(b.url()));
                if (samePost || (!texts.get(i).isEmpty() && texts.get(i).equals(texts.get(j)))) {
                    String old = roots.get(j);
                    String root = roots.get(i);
                    roots.replaceAll(value -> old.equals(value) ? root : value);
                }
            }
        }
        Instant captured = Instant.now();
        List<SourceView> result = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            Source s = sources.get(i);
            String similar = null;
            for (int j = 0; j < i; j++) {
                if (!roots.get(i).equals(roots.get(j)) && similar(texts.get(i), texts.get(j))) {
                    similar = roots.get(j);
                    break;
                }
            }
            Nature fallback = s.kind() == Kind.QUOTE ? Nature.OFFER : Nature.EXPERIENCE;
            result.add(new SourceView(s.sourceId(), s.kind(), Objects.requireNonNullElse(s.platform(), Platform.OTHER),
                    GuideExtractionService.origin(s.url()), states.get(i), roots.get(i), similar,
                    s.publishedOn(), captured, Objects.requireNonNullElse(s.nature(), fallback)));
        }
        return List.copyOf(result);
    }

    private static boolean similar(String a, String b) {
        if (Math.min(a.length(), b.length()) < 8) return false;
        Set<String> left = pairs(a);
        Set<String> right = pairs(b);
        int total = left.size() + right.size();
        left.retainAll(right);
        return left.size() * 200 >= total * 75;
    }

    private static Set<String> pairs(String text) {
        Set<String> pairs = new HashSet<>();
        for (int i = 1; i < text.length(); i++) pairs.add(text.substring(i - 1, i + 1));
        return pairs;
    }
}
