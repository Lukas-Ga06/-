package com.travel.agent.repository;

import com.travel.agent.entity.TravelDiaryPhoto;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TravelDiaryPhotoRepository extends JpaRepository<TravelDiaryPhoto, Long> {

    /** 同一日记的照片按写入顺序展示（sort_order 相同的历史行按 id 兜底） */
    List<TravelDiaryPhoto> findByDiaryIdOrderBySortOrderAscIdAsc(Long diaryId);

    Optional<TravelDiaryPhoto> findByIdAndUserId(Long id, Long userId);

    long countByDiaryId(Long diaryId);

    void deleteByDiaryId(Long diaryId);

    /** 账号注销：按 user_id 删除全部照片元数据 */
    void deleteByUserId(Long userId);

    /** 单个用户已占用的照片字节数（配额统计用；三张照片表由 PhotoQuotaService 汇总） */
    @Query("select coalesce(sum(p.sizeBytes), 0) from TravelDiaryPhoto p where p.userId = :userId")
    long totalBytesOfUser(@Param("userId") Long userId);

    /** 列表页一次取回本页全部日记的张数，避免逐条 count（N+1） */
    @Query("select p.diaryId as diaryId, count(p) as total from TravelDiaryPhoto p "
            + "where p.diaryId in :diaryIds group by p.diaryId")
    List<TravelDiaryPhotoCount> countByDiaryIds(@Param("diaryIds") Collection<Long> diaryIds);

    interface TravelDiaryPhotoCount {
        Long getDiaryId();

        long getTotal();
    }
}