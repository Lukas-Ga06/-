package com.travel.agent.service;

import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.entity.Footprint;
import com.travel.agent.entity.FootprintPhoto;
import com.travel.agent.entity.FootprintTag;
import com.travel.agent.entity.ItineraryItem;
import com.travel.agent.entity.Tag;
import com.travel.agent.entity.Trip;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.FootprintPhotoRepository;
import com.travel.agent.repository.FootprintRepository;
import com.travel.agent.repository.FootprintTagRepository;
import com.travel.agent.repository.ItineraryItemRepository;
import com.travel.agent.repository.TagRepository;
import com.travel.agent.repository.TravelDiaryRepository;
import com.travel.agent.repository.WishlistRepository;
import com.travel.agent.util.Paging;
import com.travel.agent.util.PhotoImages;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 足迹：手工记录 / 自动同步 / 列表与照片 / 标签（P1-1、V39）。
 *
 * <p>归属只按 {@code user_id}：列表、读写、照片、标签都不依赖行程绑定，删掉行程后足迹仍然可读可改
 * （{@code tripId} 由删行程流程置空）。自动同步的规则在 {@link FootprintItinerarySync}，
 * 这里负责手工 CRUD 与「把一个行程项显式同步成足迹」；两者共用同一份 upsert 实现。
 *
 * <p>标签是用户私有词表（V39）：保存足迹时按名字惰性创建并复用（忽略大小写），
 * 列表一次取回本页绑定避免逐卡查询；删标签只解绑、不删足迹。
 *
 * <p>省份自动补全只在新建与行程同步时发生：只填空值、按 {@link CityProvinceResolver} 的城市白名单，
 * 显式值永远优先；修改接口不补——用户把省份清空就是明确表示「不知道」，不能被悄悄填回去。
 */
@Service
@RequiredArgsConstructor
public class FootprintService {

    private final FootprintRepository footprintRepository;
    private final FootprintPhotoRepository photoRepository;
    private final TagRepository tagRepository;
    private final FootprintTagRepository footprintTagRepository;
    /** 删足迹时解绑日记（正文保留），与删行程的解绑口径对称 */
    private final TravelDiaryRepository travelDiaryRepository;
    /** 删足迹时解绑心愿单（心愿保留、状态不回退） */
    private final WishlistRepository wishlistRepository;
    private final TripService tripService;
    private final ItineraryItemRepository itineraryItemRepository;
    private final FootprintItinerarySync itinerarySync;
    private final CityProvinceResolver cityProvinceResolver;
    private final PhotoStore storage;
    private final PhotoQuotaService photoQuotaService;

    /** 足迹照片 + 原图/缩略图资源（本地文件或对象存储流）；contentType 随变体变化 */
    public record StoredPhoto(FootprintPhoto photo, Resource resource, String contentType) {
    }

    /** 单条足迹的照片张数上限（产品口径：9 张，够一次旅行的精选；超出由用户先删再传） */
    public static final int MAX_PHOTOS = 9;

    /** 单条足迹的标签数上限、单个标签名长度上限：与 DTO 校验、V39 列宽一致 */
    public static final int MAX_TAGS = 10;
    public static final int MAX_TAG_LENGTH = 20;

    /** 联想接口最多返回的候选数（DoD：≤10 条，按使用频次排序） */
    private static final int TAG_SUGGESTION_LIMIT = 10;

    /** 照片读取支持的版本：orig = 原图（默认），thumb = 缩略图 */
    private static final String VARIANT_ORIGINAL = "orig";
    private static final String VARIANT_THUMB = "thumb";

    /** 关键词 LIKE 的转义符：用户输入的 % / _ 按字面匹配，不当通配符 */
    private static final char LIKE_ESCAPE = '\\';

    /** 年份筛选的合理区间；越界按空结果处理（见 {@link #filter}） */
    private static final int MIN_YEAR = 1000;
    private static final int MAX_YEAR = 9999;

    /**
     * 分页列表：tripId / city / year / province / keyword / tag 都是可选过滤，排序固定为到访时间倒序 + id 倒序。
     *
     * <p>{@code year} 按到访年份筛选；{@code province} 按省级行政区全称等值匹配（与 city 同口径，
     * 空白忽略）；{@code keyword} 对地点名 / 城市 / 备注做包含匹配
     * （大小写不敏感，{@code %} 与 {@code _} 按字面匹配，不当通配符）；{@code tag} 按用户私有标签名
     * 等值匹配（忽略大小写）：标签名在本人词表里找不到时直接返回空页，不把别人的同名标签带进来。
     */
    public Page<FootprintDtos.FootprintResponse> list(Long userId, Long tripId, String city,
                                                      Integer year, String province, String keyword,
                                                      String tag, int offset, int limit) {
        Pageable pageable = Paging.pageable(offset, limit,
                Sort.by(Sort.Order.desc("visitedAt"), Sort.Order.desc("id")));
        String normalizedTag = trimToNull(tag);
        Long tagId = null;
        if (normalizedTag != null) {
            tagId = tagRepository.findFirstByUserIdAndNameIgnoreCase(userId, normalizedTag)
                    .map(Tag::getId)
                    .orElse(null);
            if (tagId == null) {
                return Page.empty(pageable);
            }
        }
        Page<Footprint> page = footprintRepository.findAll(
                filter(userId, tripId, trimToNull(city), year, trimToNull(province), trimToNull(keyword), tagId),
                pageable);
        return withListExtras(page);
    }

    /** 年度足迹计数：只返回有数据的年份、年份倒序（年度回看的轴刻度） */
    public List<FootprintDtos.FootprintYearCount> years(Long userId) {
        return footprintRepository.countByYear(userId).stream()
                .map(row -> FootprintDtos.FootprintYearCount.builder()
                        .year(row.getYear())
                        .count(row.getTotal())
                        .build())
                .toList();
    }

    public FootprintDtos.FootprintResponse get(Long id, Long userId) {
        return toResponse(requireOwned(id, userId));
    }

    /**
     * 标签联想（GET /api/tags）：只返回本人词表，名称包含 keyword 的候选（忽略大小写），
     * 按绑定足迹次数降序、同频按名称升序，最多 {@value #TAG_SUGGESTION_LIMIT} 条。
     */
    public List<FootprintDtos.TagResponse> suggestTags(Long userId, String keyword) {
        List<Tag> tags = tagRepository.findByUserIdOrderByNameAsc(userId);
        String needle = trimToNull(keyword);
        if (needle != null) {
            String lower = needle.toLowerCase(Locale.ROOT);
            tags = tags.stream()
                    .filter(tag -> tag.getName().toLowerCase(Locale.ROOT).contains(lower))
                    .toList();
        }
        if (tags.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> usage = footprintTagRepository
                .countByTagIds(tags.stream().map(Tag::getId).toList()).stream()
                .collect(Collectors.toMap(FootprintTagRepository.TagUsage::getTagId,
                        FootprintTagRepository.TagUsage::getTotal));
        return tags.stream()
                .map(tag -> FootprintDtos.TagResponse.builder()
                        .id(tag.getId())
                        .name(tag.getName())
                        .usageCount(usage.getOrDefault(tag.getId(), 0L))
                        .build())
                .sorted(Comparator.comparingLong(FootprintDtos.TagResponse::getUsageCount)
                        .reversed()
                        .thenComparing(FootprintDtos.TagResponse::getName))
                .limit(TAG_SUGGESTION_LIMIT)
                .toList();
    }

    /** 删标签只解绑：先删绑定行、再删词表行，足迹本身不动（DoD：删标签不删足迹） */
    @Transactional
    public void deleteTag(Long tagId, Long userId) {
        Tag tag = tagRepository.findByIdAndUserId(tagId, userId)
                .orElseThrow(() -> new BusinessException(404, "标签不存在或无权访问"));
        footprintTagRepository.deleteByTagId(tagId);
        tagRepository.delete(tag);
    }

    /**
     * 手工新增：source 固定 manual；visitedAt 缺省视为现在（前端表单总会带，缺省不落 500）。
     * province 未传或空白时按城市白名单补，显式传入的合法省份永远优先。
     */
    @Transactional
    public FootprintDtos.FootprintResponse create(Long userId, FootprintDtos.FootprintRequest request) {
        String cityName = trimToNull(request.getCityName());
        Footprint footprint = Footprint.builder()
                .userId(userId)
                .tripId(requireOwnedTripId(request.getTripId(), userId))
                .cityName(cityName)
                .placeName(requirePlaceName(request.getPlaceName()))
                .latitude(request.getLatitude())
                .longitude(request.getLongitude())
                .visitedAt(parseVisitedAt(request.getVisitedAt(), LocalDateTime.now()))
                .note(trimToNull(request.getNote()))
                .province(resolveProvince(request.getProvince(), cityName))
                .district(trimToNull(request.getDistrict()))
                .stayDays(request.getStayDays())
                .companions(request.getCompanions())
                .transportMode(requireTransportMode(request.getTransportMode()))
                .perCapitaCost(request.getPerCapitaCost())
                .source(Footprint.SOURCE_MANUAL)
                .build();
        Footprint saved = footprintRepository.save(footprint);
        replaceTags(userId, saved.getId(), request.getTags());
        return toResponse(saved);
    }

    /**
     * 只覆盖非 null 字段；tripId 若要改必须是当前用户自己的行程，placeName 传了就不能是空白。
     *
     * <p>不按城市自动补 province：空串是用户显式「清空」，必须保持未填，不能被重新补回来。
     */
    @Transactional
    public FootprintDtos.FootprintResponse update(Long id, Long userId,
                                                  FootprintDtos.FootprintRequest request) {
        Footprint footprint = requireOwned(id, userId);
        if (request.getTripId() != null) {
            footprint.setTripId(requireOwnedTripId(request.getTripId(), userId));
        }
        if (request.getCityName() != null) {
            footprint.setCityName(trimToNull(request.getCityName()));
        }
        if (request.getPlaceName() != null) {
            footprint.setPlaceName(requirePlaceName(request.getPlaceName()));
        }
        if (request.getLatitude() != null) {
            footprint.setLatitude(request.getLatitude());
        }
        if (request.getLongitude() != null) {
            footprint.setLongitude(request.getLongitude());
        }
        if (request.getVisitedAt() != null && !request.getVisitedAt().isBlank()) {
            footprint.setVisitedAt(parseVisitedAt(request.getVisitedAt(), footprint.getVisitedAt()));
        }
        if (request.getNote() != null) {
            footprint.setNote(trimToNull(request.getNote()));
        }
        // 扩展字段：字符串传空串/空白 = 清空；数值非 null 才覆盖（companions=0 是「独自出行」，必须写入）
        if (request.getProvince() != null) {
            footprint.setProvince(requireProvince(request.getProvince()));
        }
        if (request.getDistrict() != null) {
            footprint.setDistrict(trimToNull(request.getDistrict()));
        }
        if (request.getStayDays() != null) {
            footprint.setStayDays(request.getStayDays());
        }
        if (request.getCompanions() != null) {
            footprint.setCompanions(request.getCompanions());
        }
        if (request.getTransportMode() != null) {
            footprint.setTransportMode(requireTransportMode(request.getTransportMode()));
        }
        if (request.getPerCapitaCost() != null) {
            footprint.setPerCapitaCost(request.getPerCapitaCost());
        }
        Footprint saved = footprintRepository.save(footprint);
        if (request.getTags() != null) {
            replaceTags(userId, saved.getId(), request.getTags());
        }
        return toResponse(saved);
    }

    /**
     * 删除足迹：先删照片元数据再删主体（同一事务），照片文件在提交后删；
     * 挂在该足迹上的日记只解绑、不删除（日记是用户的正文，不能因为删一条足迹就丢）。
     */
    @Transactional
    public void delete(Long id, Long userId) {
        Footprint footprint = requireOwned(id, userId);
        List<String> photoFiles = photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(id).stream()
                .filter(photo -> photo.getStoredName() != null)
                .flatMap(photo -> photoFiles(photo).stream())
                .toList();
        photoRepository.deleteByFootprintId(id);
        footprintTagRepository.deleteByFootprintId(id);
        travelDiaryRepository.clearFootprintId(id);
        wishlistRepository.clearFootprintId(id);
        footprintRepository.delete(footprint);
        PhotoFileDeletion.afterCommit(storage, photoFiles);
    }

    /**
     * 把一个行程项显式同步成足迹（行程页「补记」入口）。
     * 归属校验经 item → trip → getOwned，别人的行程项一律 404；没有 visitedAt 视为「现在到访」。
     * 按 {@code (userId, itineraryItemId)} 幂等：重复调用仍只有一条。
     */
    @Transactional
    public FootprintDtos.FootprintResponse createFromItinerary(Long userId, Long itemId) {
        ItineraryItem item = itineraryItemRepository.findById(itemId)
                .orElseThrow(() -> new BusinessException(404, "行程条目不存在或无权访问"));
        Trip trip = tripService.getOwned(item.getTripId(), userId);
        Footprint footprint = itinerarySync.upsertFromItinerary(trip, item);
        return toResponse(footprint);
    }

    // ==================== 照片 ====================

    /**
     * 上传照片：张数上限 → 类型/大小校验 → 配额 → 压缩 + 缩略图 → 先元数据后落盘。
     *
     * <p>{@code size_bytes} 记落盘后的原图字节数（重编码只会更小），缩略图不计配额；
     * 落盘失败时两份文件一起清掉，避免留下回收不到的孤儿对象。
     */
    @Transactional
    public FootprintPhoto uploadPhoto(Long footprintId, Long userId, MultipartFile file) {
        Footprint footprint = requireOwned(footprintId, userId);
        PhotoUploadPolicy.Prepared prepared = PhotoUploadPolicy.prepare(file);
        if (photoRepository.countByFootprintId(footprint.getId()) >= MAX_PHOTOS) {
            throw new BusinessException(400, "每条足迹最多 " + MAX_PHOTOS + " 张照片，请先删除一些");
        }
        byte[] source;
        try {
            source = file.getBytes();
        } catch (IOException e) {
            throw new BusinessException(400, "无法读取上传文件，请重试");
        }
        // 配额按上传字节判断（生成物只会更小，不会突破配额），缩略图不单独计费
        photoQuotaService.assertCanUpload(userId, file.getSize());
        PhotoImages.Processed processed = PhotoImages.process(source, prepared.contentType());
        String thumbName = PhotoImages.thumbnailName(prepared.storedName());
        // 与行程照片同序：先写元数据、再落盘；落盘失败清理半成品并回滚事务
        FootprintPhoto photo = photoRepository.save(FootprintPhoto.builder()
                .footprintId(footprint.getId())
                .userId(userId)
                .storedName(prepared.storedName())
                .originalName(file.getOriginalFilename())
                .contentType(prepared.contentType())
                .sizeBytes((long) processed.originalBytes().length)
                .sortOrder((int) photoRepository.countByFootprintId(footprint.getId()))
                .build());
        try {
            storage.store(processed.originalBytes(), prepared.storedName(), prepared.contentType());
            if (processed.thumbnailBytes() != null) {
                storage.store(processed.thumbnailBytes(), thumbName, PhotoImages.THUMBNAIL_CONTENT_TYPE);
            }
        } catch (RuntimeException e) {
            storage.deleteQuietly(prepared.storedName());
            storage.deleteQuietly(thumbName);
            throw e;
        }
        return photo;
    }

    public List<FootprintPhoto> listPhotos(Long footprintId, Long userId) {
        requireOwned(footprintId, userId);
        return photoRepository.findByFootprintIdOrderBySortOrderAscIdAsc(footprintId);
    }

    /**
     * 读取照片：先按 user_id 校验归属与文件存在，再按 {@code variant} 取原图或缩略图。
     * 缩略图对象缺失时从原图懒生成并回写（存量照片不需要一次性补偿脚本）；
     * 原图不可解码（HEIC / 损坏文件）时回退原图，不制造 404。
     */
    public StoredPhoto fileFor(Long photoId, Long userId, String variant) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        if (!storage.exists(photo.getStoredName())) {
            throw new BusinessException(404, "照片文件不存在（可能已被清理）");
        }
        String name = resolveVariantName(photo, variant);
        String contentType = PhotoImages.thumbnailName(photo.getStoredName()).equals(name)
                ? PhotoImages.THUMBNAIL_CONTENT_TYPE
                : photo.getContentType();
        return new StoredPhoto(photo, storage.read(name), contentType);
    }

    @Transactional
    public void deletePhoto(Long photoId, Long userId) {
        FootprintPhoto photo = photoRepository.findByIdAndUserId(photoId, userId)
                .orElseThrow(() -> new BusinessException(404, "照片不存在或无权访问"));
        photoRepository.delete(photo);
        PhotoFileDeletion.afterCommit(storage, photoFiles(photo));
    }

    // ==================== 内部 ====================

    private Footprint requireOwned(Long id, Long userId) {
        return footprintRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404, "足迹不存在或无权访问"));
    }

    /** 变体归一：空/缺省按原图；只接受 orig / thumb，其它值 400 */
    private String resolveVariantName(FootprintPhoto photo, String variant) {
        String normalized = variant == null || variant.isBlank() ? VARIANT_ORIGINAL : variant.trim();
        return switch (normalized) {
            case VARIANT_ORIGINAL -> photo.getStoredName();
            case VARIANT_THUMB -> ensureThumbnail(photo);
            default -> throw new BusinessException(400, "不支持的图片版本，仅支持 orig 或 thumb");
        };
    }

    /** 缩略图懒生成：对象在就直接用；原图不可解码则退回原图（浏览降级，不是错误） */
    private String ensureThumbnail(FootprintPhoto photo) {
        String thumbName = PhotoImages.thumbnailName(photo.getStoredName());
        if (storage.exists(thumbName)) {
            return thumbName;
        }
        byte[] generated = PhotoImages.thumbnail(readBytes(photo.getStoredName()));
        if (generated == null) {
            return photo.getStoredName();
        }
        storage.store(generated, thumbName, PhotoImages.THUMBNAIL_CONTENT_TYPE);
        return thumbName;
    }

    private byte[] readBytes(String storedName) {
        try (InputStream in = storage.read(storedName).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new BusinessException(500, "照片读取失败，请重试");
        }
    }

    /** 一张照片对应的全部存储对象：原图 + 缩略图（删除时两份都要清） */
    private static List<String> photoFiles(FootprintPhoto photo) {
        return List.of(photo.getStoredName(), PhotoImages.thumbnailName(photo.getStoredName()));
    }

    /** tripId 可空；非空时必须属于当前用户（与删行程后 tripId 置空的口径一致） */
    private Long requireOwnedTripId(Long tripId, Long userId) {
        return tripId == null ? null : tripService.getOwned(tripId, userId).getId();
    }

    /** 单条响应：照片张数、封面、标签各自一次查询，供详情 / 创建 / 更新 / 同步共用 */
    private FootprintDtos.FootprintResponse toResponse(Footprint footprint) {
        Long id = footprint.getId();
        return FootprintDtos.FootprintResponse.from(footprint,
                photoRepository.countByFootprintId(id), tagNamesOf(id), coverThumbUrlOf(id));
    }

    /** 列表页一次性取回本页照片张数、封面与标签，避免逐条查询（N+1） */
    private Page<FootprintDtos.FootprintResponse> withListExtras(Page<Footprint> page) {
        List<Long> ids = page.getContent().stream().map(Footprint::getId).toList();
        if (ids.isEmpty()) {
            return page.map(footprint -> FootprintDtos.FootprintResponse.from(footprint, 0, List.of(), null));
        }
        Map<Long, Long> counts = photoRepository.countByFootprintIds(ids).stream()
                .collect(Collectors.toMap(FootprintPhotoRepository.FootprintPhotoCount::getFootprintId,
                        FootprintPhotoRepository.FootprintPhotoCount::getTotal));
        Map<Long, Long> covers = coverPhotoIds(ids);
        Map<Long, List<String>> tags = tagNamesByFootprintIds(ids);
        return page.map(footprint -> FootprintDtos.FootprintResponse.from(footprint,
                counts.getOrDefault(footprint.getId(), 0L),
                tags.getOrDefault(footprint.getId(), List.of()),
                coverThumbUrl(covers.get(footprint.getId()))));
    }

    /** 本页封面：每个足迹按 sort_order/id 排序后的第一张照片（查询已按足迹分组排序） */
    private Map<Long, Long> coverPhotoIds(Collection<Long> footprintIds) {
        Map<Long, Long> covers = new LinkedHashMap<>();
        for (FootprintPhotoRepository.FootprintPhotoCover row : photoRepository.findCovers(footprintIds)) {
            covers.putIfAbsent(row.getFootprintId(), row.getPhotoId());
        }
        return covers;
    }

    private String coverThumbUrlOf(Long footprintId) {
        return coverThumbUrl(coverPhotoIds(List.of(footprintId)).get(footprintId));
    }

    private static String coverThumbUrl(Long photoId) {
        return photoId == null ? null : "/api/footprint-photos/" + photoId + "/raw?variant=thumb";
    }

    /** 单个足迹的标签名（按名称升序） */
    private List<String> tagNamesOf(Long footprintId) {
        return tagNamesByFootprintIds(List.of(footprintId)).getOrDefault(footprintId, List.of());
    }

    /** 一批足迹的标签名：一次取绑定、一次取词表；按名称升序，前端无需再排序 */
    /** 导入前校验：不写库，只跑与手工写入同一套业务校验（地点/省份/交通/行程归属/时间） */
    void validateForImport(Long userId, FootprintDtos.FootprintRequest request) {
        requirePlaceName(request.getPlaceName());
        requireOwnedTripId(request.getTripId(), userId);
        requireProvince(request.getProvince());
        requireTransportMode(request.getTransportMode());
        parseVisitedAt(request.getVisitedAt(), null);
    }

    /** 导入覆盖：与手工 update 不同，这里把整行字段**全量替换**（含清空），供 M5 overwrite 复用 */
    @Transactional
    public FootprintDtos.FootprintResponse replaceForImport(Long id, Long userId,
                                                            FootprintDtos.FootprintRequest request) {
        Footprint footprint = requireOwned(id, userId);
        footprint.setTripId(requireOwnedTripId(request.getTripId(), userId));
        footprint.setCityName(trimToNull(request.getCityName()));
        footprint.setPlaceName(requirePlaceName(request.getPlaceName()));
        footprint.setLatitude(request.getLatitude());
        footprint.setLongitude(request.getLongitude());
        footprint.setVisitedAt(parseVisitedAt(request.getVisitedAt(), footprint.getVisitedAt()));
        footprint.setNote(trimToNull(request.getNote()));
        footprint.setProvince(requireProvince(request.getProvince()));
        footprint.setDistrict(trimToNull(request.getDistrict()));
        footprint.setStayDays(request.getStayDays());
        footprint.setCompanions(request.getCompanions());
        footprint.setTransportMode(requireTransportMode(request.getTransportMode()));
        footprint.setPerCapitaCost(request.getPerCapitaCost());
        Footprint saved = footprintRepository.save(footprint);
        replaceTags(userId, saved.getId(), request.getTags());
        return toResponse(saved);
    }

    /** 标签名按足迹批量取回（导出用）：一次查询取 tag_id，再取名字 */
    Map<Long, List<String>> tagNamesByFootprintIds(Collection<Long> footprintIds) {
        List<FootprintTag> links = footprintTagRepository.findByFootprintIdIn(footprintIds);
        if (links.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> namesById = tagRepository.findAllById(
                        links.stream().map(FootprintTag::getTagId).distinct().toList()).stream()
                .collect(Collectors.toMap(Tag::getId, Tag::getName));
        Map<Long, List<String>> names = new LinkedHashMap<>();
        for (FootprintTag link : links) {
            String name = namesById.get(link.getTagId());
            if (name != null) {
                names.computeIfAbsent(link.getFootprintId(), key -> new ArrayList<>()).add(name);
            }
        }
        names.values().forEach(list -> list.sort(String::compareTo));
        return names;
    }

    /** 重建一个足迹的标签绑定：先删旧绑定，再按名字复用/创建标签；返回最终名称（升序） */
    private List<String> replaceTags(Long userId, Long footprintId, List<String> rawTags) {
        footprintTagRepository.deleteByFootprintId(footprintId);
        List<String> names = normalizeTagNames(rawTags);
        if (names.isEmpty()) {
            return List.of();
        }
        List<Tag> resolved = new ArrayList<>(names.size());
        for (String name : names) {
            resolved.add(tagRepository.findFirstByUserIdAndNameIgnoreCase(userId, name)
                    .orElseGet(() -> tagRepository.save(Tag.builder().userId(userId).name(name).build())));
        }
        footprintTagRepository.saveAll(resolved.stream()
                .map(tag -> new FootprintTag(footprintId, tag.getId()))
                .toList());
        // 返回词表里的规范名（大小写可能被已有标签改写），而不是本次请求的原始拼写
        return resolved.stream().map(Tag::getName).sorted().toList();
    }

    /** 标签名归一：trim、丢弃空串、忽略大小写去重，并校验条数 / 单名长度（DTO 已校验，服务层兜底） */
    private static List<String> normalizeTagNames(List<String> rawTags) {
        if (rawTags == null) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<String> names = new ArrayList<>();
        for (String raw : rawTags) {
            String name = raw == null ? "" : raw.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.length() > MAX_TAG_LENGTH) {
                throw new BusinessException(400, "标签名不能超过 " + MAX_TAG_LENGTH + " 个字符");
            }
            if (seen.add(name.toLowerCase(Locale.ROOT))) {
                names.add(name);
            }
        }
        if (names.size() > MAX_TAGS) {
            throw new BusinessException(400, "每条足迹最多 " + MAX_TAGS + " 个标签");
        }
        return names;
    }

    /**
     * 列表过滤条件：只拼调用方真正传了的条件，全部 AND；userId 恒定。
     *
     * <p>关键词匹配用小写比较（跨 H2/MySQL 行为一致；中文不受影响），并转义 {@code %} / {@code _}，
     * 否则用户搜「100%」会变成全表匹配。年份越界（&lt;1000 或 &gt;9999）视为没有任何命中，
     * 不抛错——筛选参数错写不该把列表打成 500，也不新增错误码。province 是等值匹配（34 个全称之一
     * 才可能有命中），空白串在调用方已归成 null，与 city 同口径。tag 用 EXISTS 子查询筛绑定行，
     * 与其它条件同层 AND，可自由组合。
     */
    private static Specification<Footprint> filter(Long userId, Long tripId, String city,
                                                   Integer year, String province, String keyword,
                                                   Long tagId) {
        String like = keyword == null ? null
                : "%" + escapeLike(keyword.toLowerCase(Locale.ROOT)) + "%";
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("userId"), userId));
            if (tripId != null) {
                predicates.add(cb.equal(root.get("tripId"), tripId));
            }
            if (city != null) {
                predicates.add(cb.equal(root.get("cityName"), city));
            }
            if (province != null) {
                predicates.add(cb.equal(root.get("province"), province));
            }
            if (tagId != null) {
                Subquery<Long> linked = query.subquery(Long.class);
                Root<FootprintTag> link = linked.from(FootprintTag.class);
                linked.select(link.get("footprintId")).where(cb.equal(link.get("tagId"), tagId));
                predicates.add(root.get("id").in(linked));
            }
            if (year != null) {
                if (year < MIN_YEAR || year > MAX_YEAR) {
                    predicates.add(cb.disjunction());
                } else {
                    Path<LocalDateTime> visitedAt = root.get("visitedAt");
                    predicates.add(cb.greaterThanOrEqualTo(visitedAt, LocalDateTime.of(year, 1, 1, 0, 0)));
                    predicates.add(cb.lessThan(visitedAt, LocalDateTime.of(year + 1, 1, 1, 0, 0)));
                }
            }
            if (like != null) {
                predicates.add(cb.or(
                        cb.like(cb.lower(root.<String>get("placeName")), like, LIKE_ESCAPE),
                        cb.like(cb.lower(root.<String>get("cityName")), like, LIKE_ESCAPE),
                        cb.like(cb.lower(root.<String>get("note")), like, LIKE_ESCAPE)));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String requirePlaceName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new BusinessException(400, "地点名称不能为空");
        }
        return name;
    }

    /** 省份：显式合法值优先（非法值照旧 400）；没填才按城市白名单补，补不出就保持未填 */
    private String resolveProvince(String requestedProvince, String cityName) {
        String province = requireProvince(requestedProvince);
        return province != null ? province : cityProvinceResolver.resolve(cityName);
    }

    /** province 只收 34 个省级行政区全称；空白串视为未填（清空），不做模糊匹配 */
    private static String requireProvince(String raw) {
        String province = trimToNull(raw);
        if (province == null) {
            return null;
        }
        if (!Footprint.PROVINCES.contains(province)) {
            throw new BusinessException(400, "省份必须是 34 个省级行政区全称之一");
        }
        return province;
    }

    /** transportMode 只收 {@link Footprint#TRANSPORT_MODES} 里的英文 key；空白串视为未填 */
    private static String requireTransportMode(String raw) {
        String mode = trimToNull(raw);
        if (mode == null) {
            return null;
        }
        if (!Footprint.TRANSPORT_MODES.contains(mode)) {
            throw new BusinessException(400, "交通方式必须是 flight/train/drive/bus/ship/walk/other 之一");
        }
        return mode;
    }

    /**
     * 到访时间解析：{@code yyyy-MM-ddTHH:mm:ss} / {@code yyyy-MM-ddTHH:mm} / {@code yyyy-MM-dd}。
     * 只给日期时按当天 00:00（「那天去过」，不猜具体时刻）；解析失败 400，缺省用 fallback。
     */
    static LocalDateTime parseVisitedAt(String raw, LocalDateTime fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String text = raw.trim().replace(' ', 'T');
        try {
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException ignored) {
            // 不是「日期+时刻」，继续尝试纯日期；两种都失败才报 400
        }
        try {
            return LocalDate.parse(text).atStartOfDay();
        } catch (DateTimeParseException e) {
            throw new BusinessException(400, "到访时间格式需为 yyyy-MM-ddTHH:mm:ss 或 yyyy-MM-dd");
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}