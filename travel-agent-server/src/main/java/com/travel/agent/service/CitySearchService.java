package com.travel.agent.service;

import com.travel.agent.config.AmapProperties;
import com.travel.agent.dto.CityDtos;
import com.travel.agent.model.CityCatalog;
import com.travel.agent.util.CityNames;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 目的地自由搜索：内置城市目录精确补全，内置未命中时用在线地理编码补一条。
 *
 * <p>规则：
 * <ul>
 *   <li>查询先按 {@link CityNames#normalize(String)} 归一（去「市/地区/特别行政区」等后缀）；
 *       归一后不足 2 个字符直接返回空列表，不查目录也不联网；</li>
 *   <li>内置候选 = TravelCatalogService 城市目录 + {@link CityAtlas#knownNames()}，
 *       按归一化名去重；前缀命中排在包含命中之前，同档按名字长度、字典序稳定排序；</li>
 *   <li>内置已经能满足 limit 时不联网；否则仅当 {@link AmapProperties#usable()} 为 true 时，
 *       用现有高德地理编码解析查询坐标并追加一条 {@code source=amap}；</li>
 *   <li>在线定位走独立的 2 线程守护池并有 2 秒等待预算：补全是读接口，高德慢或失败都只降级为
 *       内置结果，绝不把请求拖过 ~2 秒，也不抛 500；</li>
 *   <li>结果按「归一化查询 + limit」缓存 10 分钟，避免每次按键都重复外呼。</li>
 * </ul>
 *
 * <p>只在高德地理编码这一条链路上兜底，刻意不调用 Nominatim：补全的调用频率高于
 * 行程生成，外部降级必须是一次快速失败，而不是再挂一条慢路径。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CitySearchService {

    /** 补全候选默认条数 */
    public static final int DEFAULT_LIMIT = 8;

    /** 补全候选上限（防止前端一次拿太多） */
    public static final int MAX_LIMIT = 20;

    /** 归一化后的查询至少 2 个字符：单字会命中半个中国，也没有补全价值 */
    private static final int MIN_QUERY_LENGTH = 2;

    /** 结果缓存有效期 */
    private static final Duration CACHE_TTL = Duration.ofMinutes(10);

    /** 缓存条目上限：key 来自用户输入，必须封顶 */
    private static final int CACHE_MAX_ENTRIES = 512;

    /** 在线定位等待预算（毫秒）：整次补全请求不允许超过约 2 秒 */
    private static final long AMAP_BUDGET_MS = 2_000L;

    private final TravelCatalogService catalogService;
    private final CityGeoLocator geoLocator;
    private final AmapProperties amapProperties;

    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    /**
     * 在线补全专用小池：core=2、守护线程、命名 city-search-。
     * 不复用 agentTaskExecutor（慢外呼不该占用对话线程）也不复用 TripMapService 的池
     * （两个读接口的预算互不相干）；无界队列 + 每请求独立预算，池满只是多排一会儿。
     */
    private final ExecutorService amapPool = Executors.newFixedThreadPool(2, new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger();

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "city-search-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    private record CacheEntry(Instant expiresAt, List<CityDtos.CitySuggestion> suggestions) {
    }

    @PreDestroy
    void shutdownAmapPool() {
        amapPool.shutdownNow();
    }

    /**
     * 目的地补全查询。
     *
     * @param query 用户输入（任意文本，内部会 trim 并归一化）；null / 空白 / 不足 2 字符返回空列表
     * @param limit 期望条数，越界自动收敛到 1..{@value #MAX_LIMIT}
     * @return 不可变候选列表（可能为空），不会返回 null
     */
    public List<CityDtos.CitySuggestion> search(String query, int limit) {
        String q = CityNames.normalize(query);
        if (q.length() < MIN_QUERY_LENGTH) {
            return List.of();
        }
        int size = normalizeLimit(limit);
        String cacheKey = q + "|" + size;
        Instant now = Instant.now();
        CacheEntry cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.suggestions();
        }
        List<CityDtos.CitySuggestion> suggestions = withOnlineSuggestion(q, builtinMatches(q, size), size);
        if (cache.size() >= CACHE_MAX_ENTRIES) {
            cache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
            if (cache.size() >= CACHE_MAX_ENTRIES) {
                // 仍然是满的：宁可清空多查一次，也不让按用户输入建 key 的缓存无限增长
                cache.clear();
            }
        }
        cache.put(cacheKey, new CacheEntry(now.plus(CACHE_TTL), suggestions));
        return suggestions;
    }

    /** limit 收敛：0 / 负数按 1 条，超过上限按 {@value #MAX_LIMIT} */
    static int normalizeLimit(int limit) {
        return Math.max(1, Math.min(MAX_LIMIT, limit));
    }

    /** 内置目录匹配：归一去重 → 前缀优先、其次包含 → 同档按长度、字典序稳定排序 → 截断 */
    private List<CityDtos.CitySuggestion> builtinMatches(String q, int limit) {
        List<String> prefix = new ArrayList<>();
        List<String> contains = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String raw : candidateNames()) {
            String name = CityNames.normalize(raw);
            if (name.length() < MIN_QUERY_LENGTH || !seen.add(name)) {
                continue;
            }
            if (name.startsWith(q)) {
                prefix.add(name);
            } else if (CityNames.matches(q, name)) {
                contains.add(name);
            }
        }
        Comparator<String> stable = Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder());
        prefix.sort(stable);
        contains.sort(stable);
        List<String> ordered = new ArrayList<>(prefix.size() + contains.size());
        ordered.addAll(prefix);
        ordered.addAll(contains);
        // 内置候选不带坐标：图集坐标是「大致中心」，当作目的地经纬度返回会让调用方误以为是精确点
        return ordered.stream()
                .limit(limit)
                .map(name -> new CityDtos.CitySuggestion(name, null, null, CityDtos.SOURCE_BUILTIN))
                .toList();
    }

    /** 内置候选名：旅行目录城市 + 城市图集（后者是静态常量表，直接取名字即可） */
    private List<String> candidateNames() {
        List<String> names = new ArrayList<>();
        for (CityCatalog city : catalogService.cities()) {
            names.add(city.name());
        }
        names.addAll(CityAtlas.knownNames());
        return names;
    }

    /**
     * 内置未命中时在线补一条。
     *
     * <p>内置已经够 limit、或内置里已有同名候选、或未配置高德 Key 时都跳过外呼；
     * 在线失败（超时/异常/没定位到）只记日志并返回内置结果。
     */
    private List<CityDtos.CitySuggestion> withOnlineSuggestion(String q, List<CityDtos.CitySuggestion> builtin,
                                                              int limit) {
        if (builtin.size() >= limit || !amapProperties.usable()) {
            return builtin;
        }
        if (builtin.stream().anyMatch(suggestion -> suggestion.name().equals(q))) {
            return builtin;
        }
        double[] location = locateOnline(q);
        if (location == null || location.length < 2) {
            return builtin;
        }
        List<CityDtos.CitySuggestion> result = new ArrayList<>(builtin);
        result.add(new CityDtos.CitySuggestion(q, location[0], location[1], CityDtos.SOURCE_AMAP));
        return List.copyOf(result);
    }

    /** 高德地理编码（不落 Nominatim）：在独立池里跑，主线程最多等 {@value #AMAP_BUDGET_MS} 毫秒 */
    private double[] locateOnline(String q) {
        String safeQ = q.replace("\r", "_").replace("\n", "_");
        Future<double[]> future;
        try {
            future = amapPool.submit(() -> geoLocator.locateCityViaAmap(q));
        } catch (RejectedExecutionException e) {
            // 池已关闭/拒绝任务：降级为内置结果，补全接口不允许因为定位线程池打满而 500
            log.warn("城市在线补全线程池拒绝任务，本次只返回内置候选: {}", safeQ);
            return null;
        }
        try {
            return future.get(AMAP_BUDGET_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            log.warn("城市在线补全超时（>{} ms），本次只返回内置候选: {}", AMAP_BUDGET_MS, safeQ);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            log.warn("城市在线补全被中断，本次只返回内置候选: {}", safeQ);
            return null;
        } catch (ExecutionException e) {
            log.warn("城市在线补全失败，本次只返回内置候选: {} - {}", safeQ, e.getCause() == null ? e.toString() : e.getCause().toString());
            return null;
        }
    }
}