package com.travel.agent.service;

import com.travel.agent.dto.FootprintDtos;
import com.travel.agent.dto.WishlistDtos;
import com.travel.agent.entity.Wishlist;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.WishlistRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 心愿单（V40）：行前的「想去哪里」，成行后一键转成手工足迹。
 *
 * <p>状态机只有一步：{@code pending → fulfilled | archived}。{@code fulfill} 在同一个事务里
 * 调 {@link FootprintService#create}（source=manual）并回写 {@code footprintId}；不经
 * {@code ExecutorAgent}，也不改行程数据，因此不触发 R2。重复 fulfill 一律 409，不会生成
 * 第二条足迹；删除生成的那条足迹只把关联置空（见 {@link FootprintService#delete}）。
 */
@Service
@RequiredArgsConstructor
public class WishlistService {

    /** 对外暴露的三种状态（列表过滤参数只收这几个值） */
    public static final Set<String> STATUSES =
            Set.of(Wishlist.STATUS_PENDING, Wishlist.STATUS_FULFILLED, Wishlist.STATUS_ARCHIVED);

    private final WishlistRepository wishlistRepository;
    private final FootprintService footprintService;

    /** 列表：默认全部、创建时间倒序；status 传了就必须是三种状态之一（400，不静默忽略） */
    public List<WishlistDtos.WishlistResponse> list(Long userId, String status) {
        String normalized = trimToNull(status);
        if (normalized != null && !STATUSES.contains(normalized)) {
            throw new BusinessException(400, "状态必须是 pending / fulfilled / archived 之一");
        }
        List<Wishlist> rows = normalized == null
                ? wishlistRepository.findByUserIdOrderByCreatedAtDescIdDesc(userId)
                : wishlistRepository.findByUserIdAndStatusOrderByCreatedAtDescIdDesc(userId, normalized);
        return rows.stream().map(WishlistDtos.WishlistResponse::from).toList();
    }

    /** 新建心愿：状态恒为 pending，标题 trim 后不能为空 */
    @Transactional
    public WishlistDtos.WishlistResponse create(Long userId, WishlistDtos.WishlistRequest request) {
        Wishlist wishlist = Wishlist.builder()
                .userId(userId)
                .title(requireTitle(request.getTitle()))
                .destination(trimToNull(request.getDestination()))
                .note(trimToNull(request.getNote()))
                .targetYear(request.getTargetYear())
                .status(Wishlist.STATUS_PENDING)
                .build();
        return WishlistDtos.WishlistResponse.from(wishlistRepository.save(wishlist));
    }

    /** 只覆盖非 null 字段；标题传了就不能是空白，目的地/备注传空串 = 清空 */
    @Transactional
    public WishlistDtos.WishlistResponse update(Long id, Long userId, WishlistDtos.WishlistRequest request) {
        Wishlist wishlist = requireOwned(id, userId);
        if (request.getTitle() != null) {
            wishlist.setTitle(requireTitle(request.getTitle()));
        }
        if (request.getDestination() != null) {
            wishlist.setDestination(trimToNull(request.getDestination()));
        }
        if (request.getNote() != null) {
            wishlist.setNote(trimToNull(request.getNote()));
        }
        if (request.getTargetYear() != null) {
            wishlist.setTargetYear(request.getTargetYear());
        }
        return WishlistDtos.WishlistResponse.from(wishlistRepository.save(wishlist));
    }

    @Transactional
    public void delete(Long id, Long userId) {
        wishlistRepository.delete(requireOwned(id, userId));
    }

    /** 归档：只有 pending 能归档（fulfilled 是「已实现」的事实，不允许再改状态） */
    @Transactional
    public WishlistDtos.WishlistResponse archive(Long id, Long userId) {
        Wishlist wishlist = requireOwned(id, userId);
        if (!Wishlist.STATUS_PENDING.equals(wishlist.getStatus())) {
            throw new BusinessException(409, "只有待实现的心愿可以归档");
        }
        wishlist.setStatus(Wishlist.STATUS_ARCHIVED);
        return WishlistDtos.WishlistResponse.from(wishlistRepository.save(wishlist));
    }

    /**
     * 实现心愿：用请求里的足迹字段（可空）生成一条手工足迹，同一事务回写 footprintId + 状态 + 完成时间。
     *
     * <p>缺省映射：地点名 → 心愿标题、城市 → 目的地、备注 → 心愿备注、到访时间 → 现在；
     * 请求里显式给的空串仍按足迹语义清空，不拿心愿值回填。重复 fulfill / 已归档一律 409。
     */
    @Transactional
    public WishlistDtos.WishlistResponse fulfill(Long id, Long userId,
                                                 FootprintDtos.FootprintRequest request) {
        Wishlist wishlist = requireOwned(id, userId);
        if (!Wishlist.STATUS_PENDING.equals(wishlist.getStatus())) {
            throw new BusinessException(409, "该心愿已实现或已归档，不能重复生成足迹");
        }
        FootprintDtos.FootprintRequest effective = request == null
                ? new FootprintDtos.FootprintRequest() : request;
        if (trimToNull(effective.getPlaceName()) == null) {
            effective.setPlaceName(wishlist.getTitle());
        }
        if (effective.getCityName() == null) {
            effective.setCityName(wishlist.getDestination());
        }
        if (effective.getNote() == null) {
            effective.setNote(wishlist.getNote());
        }
        FootprintDtos.FootprintResponse footprint = footprintService.create(userId, effective);
        wishlist.setFootprintId(footprint.getId());
        wishlist.setStatus(Wishlist.STATUS_FULFILLED);
        wishlist.setFulfilledAt(LocalDateTime.now());
        return WishlistDtos.WishlistResponse.from(wishlistRepository.save(wishlist));
    }

    private Wishlist requireOwned(Long id, Long userId) {
        return wishlistRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404, "心愿不存在或无权访问"));
    }

    private static String requireTitle(String raw) {
        String title = trimToNull(raw);
        if (title == null) {
            throw new BusinessException(400, "心愿标题不能为空");
        }
        return title;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}