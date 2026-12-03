package com.travel.agent.repository;

import com.travel.agent.entity.Footprint;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 列表查询走 {@link JpaSpecificationExecutor}：可选过滤条件（tripId / city / year / province / keyword）
 * 逐条按需拼接，避免每种组合各写一个命名方法（5 个条件就会组合爆炸）。
 * 排序由调用方显式传入（到访时间倒序 + id 倒序，保证分页稳定）。
 */
public interface FootprintRepository extends JpaRepository<Footprint, Long>,
        JpaSpecificationExecutor<Footprint> {

    Optional<Footprint> findByIdAndUserId(Long id, Long userId);

    /** 自动同步的幂等入口：同一用户同一行程项至多一条 */
    Optional<Footprint> findFirstByUserIdAndItineraryItemId(Long userId, Long itineraryItemId);

    /** 统计用：按到访时间正序（相同时间按 id）取该用户全部足迹，里程按相邻有效坐标累加 */
    List<Footprint> findByUserIdOrderByVisitedAtAscIdAsc(Long userId);

    List<Footprint> findByUserIdAndItineraryItemId(Long userId, Long itineraryItemId);

    /** 只删自动足迹；手工足迹（source=manual）即使带了 itinerary_item_id 也不动 */
    long deleteByUserIdAndItineraryItemIdAndSource(Long userId, Long itineraryItemId, String source);

    /** 撤销链 reconcile：某行程当前全部自动足迹 */
    List<Footprint> findByTripIdAndSource(Long tripId, String source);

    /** 省份回填：只取还没填省的存量行；回填后不再命中，天然幂等 */
    List<Footprint> findByProvinceIsNull();

    /**
     * 年度足迹计数（GROUP BY 下推，只返回有数据的年份）：年份倒序，供年度回看的轴刻度用。
     *
     * <p>用 HQL 的 {@code year()} 而不是原生 {@code YEAR(visited_at)}：H2(MODE=MySQL) 与 MySQL 8
     * 都由 Hibernate 翻译，不把方言写进仓储层。
     */
    @Query("select year(f.visitedAt) as year, count(f) as total from Footprint f "
            + "where f.userId = :userId group by year(f.visitedAt) order by year(f.visitedAt) desc")
    List<FootprintYearCount> countByYear(@Param("userId") Long userId);

    interface FootprintYearCount {
        Integer getYear();

        long getTotal();
    }

    /** 删除行程时解绑足迹（足迹保留）：trip_id 置空，避免指向已删行程 */
    @Modifying
    @Query("update Footprint f set f.tripId = null where f.tripId = :tripId")
    int clearTripId(@Param("tripId") Long tripId);

    /** 账号注销：按 user_id 删除该用户全部足迹行 */
    void deleteByUserId(Long userId);

    /** demo 种子幂等判断：该用户还没有任何足迹时才写入演示数据 */
    long countByUserId(Long userId);
}