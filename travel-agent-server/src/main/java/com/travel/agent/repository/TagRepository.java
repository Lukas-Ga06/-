package com.travel.agent.repository;

import com.travel.agent.entity.Tag;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 用户私有标签词表（V39）。
 *
 * <p>联想接口按使用频次排序：先取本用户全部标签，再用 {@link FootprintTagRepository#countByTagIds}
 * 一次聚合绑定数，在服务层排序取前 10——单用户标签量级很小（几十个），比为这条查询写
 * 跨表 HQL 更直白，也避免 H2/MySQL 对相关子查询与排序规则的差异。
 */
public interface TagRepository extends JpaRepository<Tag, Long> {

    /** 归属校验 + 删除标签的唯一入口 */
    Optional<Tag> findByIdAndUserId(Long id, Long userId);

    /**
     * 按名字复用现有标签（忽略大小写）：MySQL 默认排序规则大小写不敏感、H2 敏感，
     * 写入前统一走这里，避免两库出现「仅大小写不同的两条标签」。
     */
    Optional<Tag> findFirstByUserIdAndNameIgnoreCase(Long userId, String name);

    List<Tag> findByUserIdOrderByNameAsc(Long userId);

    /** 账号注销：按 user_id 删除标签词表（绑定关系由 AccountDeletionService 先行清理） */
    void deleteByUserId(Long userId);
}