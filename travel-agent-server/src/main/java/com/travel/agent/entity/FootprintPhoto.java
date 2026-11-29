package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** 足迹照片：文件落在磁盘（travel.photos.dir），库里只存元数据（V35） */
@Entity
@Table(name = "footprint_photo", indexes = {
        @Index(name = "idx_footprint_photo_footprint", columnList = "footprint_id"),
        @Index(name = "idx_footprint_photo_user", columnList = "user_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class FootprintPhoto {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "footprint_id", nullable = false)
    private Long footprintId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 磁盘上的文件名（UUID + 扩展名），不暴露原始文件名 */
    @Column(name = "stored_name", length = 120, nullable = false)
    private String storedName;

    @Column(name = "original_name", length = 200)
    private String originalName;

    @Column(name = "content_type", length = 80)
    private String contentType;

    @Column(name = "size_bytes")
    private Long sizeBytes;

    /** 同一足迹内的展示顺序，从 0 开始；写入时取当前张数，删除后不回填 */
    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 0;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
        if (sortOrder == null) {
            sortOrder = 0;
        }
    }
}