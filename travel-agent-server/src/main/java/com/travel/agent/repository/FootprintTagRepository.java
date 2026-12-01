package com.travel.agent.repository;

import com.travel.agent.entity.FootprintTag;
import com.travel.agent.entity.FootprintTagId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

/**
 * 足迹–标签绑定（V39）。删足迹 / 删标签都显式删本表行（全仓不建外键）。
 * 列表页按 {@code footprintIdIn} 一次取回本页绑定，避免逐卡查标签。
 */
public interface FootprintTagRepository extends JpaRepository<FootprintTag, FootprintTagId> {

    List<FootprintTag> findByFootprintId(Long footprintId);

    List<FootprintTag> findByFootprintIdIn(Collection<Long> footprintIds);

    void deleteByFootprintId(Long footprintId);

    /** 删标签只解绑：足迹本身保留（DoD：删标签不删足迹） */
    void deleteByTagId(Long tagId);

    /** 联想排序用的使用频次：一次聚合同一批标签的绑定数 */
    @Query("select ft.tagId as tagId, count(ft) as total from FootprintTag ft "
            + "where ft.tagId in :tagIds group by ft.tagId")
    List<TagUsage> countByTagIds(@Param("tagIds") Collection<Long> tagIds);

    interface TagUsage {
        Long getTagId();

        long getTotal();
    }
}