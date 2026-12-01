package com.travel.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 足迹与标签的绑定关系（V39）：单独映射成实体而不是 {@code @ManyToMany}，
 * 因为全仓没有集合关联的先例，且这里只需要两列、批量重建绑定比维护集合更直接。
 *
 * <p>联合主键 {@link FootprintTagId} 同时是唯一约束：同一足迹不会重复挂同一标签。
 * 删足迹 / 删标签 / 注销账号都由 Service 层显式删本表行，不依赖数据库外键。
 */
@Entity
@Table(name = "footprint_tag", indexes = {
        @Index(name = "uk_footprint_tag", columnList = "footprint_id, tag_id", unique = true),
        @Index(name = "idx_footprint_tag_tag", columnList = "tag_id")
})
@IdClass(FootprintTagId.class)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class FootprintTag {

    @Id
    @Column(name = "footprint_id", nullable = false)
    private Long footprintId;

    @Id
    @Column(name = "tag_id", nullable = false)
    private Long tagId;
}