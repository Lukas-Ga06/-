package com.travel.agent.repository;

import com.travel.agent.entity.FootprintPhoto;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface FootprintPhotoRepository extends JpaRepository<FootprintPhoto, Long> {

    /** 同一足迹的照片按写入顺序展示（sort_order 相同的历史行按 id 兜底） */
    List<FootprintPhoto> findByFootprintIdOrderBySortOrderAscIdAsc(Long footprintId);

    Optional<FootprintPhoto> findByIdAndUserId(Long id, Long userId);

    long countByFootprintId(Long footprintId);

    void deleteByFootprintId(Long footprintId);

    /** 账号注销：按 user_id 删除全部照片元数据 */
    void deleteByUserId(Long userId);

    /** 单个用户已占用的照片字节数（配额统计用；三张照片表由 PhotoQuotaService 汇总） */
    @Query("select coalesce(sum(p.sizeBytes), 0) from FootprintPhoto p where p.userId = :userId")
    long totalBytesOfUser(@Param("userId") Long userId);

    /** 列表页一次取回本页全部足迹的张数，避免逐条 count（N+1） */
    @Query("select p.footprintId as footprintId, count(p) as total from FootprintPhoto p "
            + "where p.footprintId in :footprintIds group by p.footprintId")
    List<FootprintPhotoCount> countByFootprintIds(@Param("footprintIds") Collection<Long> footprintIds);

    interface FootprintPhotoCount {
        Long getFootprintId();

        long getTotal();
    }
}