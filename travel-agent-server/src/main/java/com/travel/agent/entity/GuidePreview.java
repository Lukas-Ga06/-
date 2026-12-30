package com.travel.agent.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "guide_preview")
@Getter
@Setter
public class GuidePreview {
    @Id
    @Column(name = "preview_id", length = 36)
    private String previewId;
    @Column(name = "user_id", nullable = false)
    private Long userId;
    private int revision;
    @Column(columnDefinition = "TEXT", nullable = false)
    private String payload;
    @Column(name = "edit_hash", length = 64)
    private String editHash;
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;
}
