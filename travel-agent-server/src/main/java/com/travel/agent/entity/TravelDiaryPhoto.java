package com.travel.agent.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** 日记照片：文件落在磁盘（travel.photos.dir），库里只存元数据（V36） */
@Entity
@Table(name = "travel_diary_photo", indexes = {
        @Index(name = "idx_travel_diary_photo_diary", columnList = "diary_id"),
        @Index(name = "idx_travel_diary_photo_user", columnList = "user_id")
})
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TravelDiaryPhoto {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "diary_id", nullable = false)
    private Long diaryId;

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

    /** 同一日记内的展示顺序，从 0 开始 */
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