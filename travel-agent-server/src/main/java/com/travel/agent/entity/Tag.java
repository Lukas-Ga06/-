package com.travel.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 足迹标签：用户私有词表里的一行（V39）。
 *
 * <p>归属只按 {@code userId}：同一用户同名标签唯一（{@code uk_tag_user_name}），不同用户可以
 * 各用各的。标签由足迹保存时按名字惰性创建（见 {@code FootprintService}），没有独立的「建标签」
 * 入口；删除标签只解绑足迹、不删足迹（{@code footprint_tag} 行级联清理）。
 *
 * <p>名称在服务层 trim 并做忽略大小写的复用查找：MySQL 默认排序规则大小写不敏感、
 * H2 敏感，两库都靠服务层先查后建保持同一语义，唯一索引兜底并发写入。
 */
@Entity
@Table(name = "tag", indexes = {
        @Index(name = "uk_tag_user_name", columnList = "user_id, name", unique = true)
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Tag {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 标签名（trim 后 1–20 字符；不区分大小写地复用） */
    @Column(nullable = false, length = 20)
    private String name;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}