package com.travel.agent.repository;

import com.travel.agent.entity.Wishlist;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 心愿单（V40）：归属只按 user_id；列表按创建时间倒序（最近记下的在最上面）。
 * 删足迹时用 {@link #clearFootprintId} 置空关联，不删心愿单。
 */
public interface WishlistRepository extends JpaRepository<Wishlist, Long> {

    Optional<Wishlist> findByIdAndUserId(Long id, Long userId);

    List<Wishlist> findByUserIdOrderByCreatedAtDescIdDesc(Long userId);

    List<Wishlist> findByUserIdAndStatusOrderByCreatedAtDescIdDesc(Long userId, String status);

    /** 账号注销：按 user_id 删除全部心愿 */
    void deleteByUserId(Long userId);

    /** 删除生成的手工足迹：只解绑，心愿单保留（状态不回退） */
    @Modifying
    @Query("update Wishlist w set w.footprintId = null where w.footprintId = :footprintId")
    int clearFootprintId(@Param("footprintId") Long footprintId);
}