-- 只保留结构化预览和请求摘要，不保存原文、完整链接或外部响应。
CREATE TABLE guide_preview (
    preview_id VARCHAR(36) NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    revision INT NOT NULL,
    payload TEXT NOT NULL,
    edit_hash VARCHAR(64),
    expires_at DATETIME NOT NULL
);
CREATE INDEX idx_guide_preview_owner ON guide_preview(user_id);
CREATE INDEX idx_guide_preview_expiry ON guide_preview(expires_at);

CREATE TABLE planning_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    kind VARCHAR(16) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    input_hash VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    preview_id VARCHAR(36),
    run_id VARCHAR(64),
    plan_id VARCHAR(64),
    created_at DATETIME NOT NULL,
    expires_at DATETIME NOT NULL,
    CONSTRAINT uk_planning_request UNIQUE(user_id, kind, request_id)
);
CREATE INDEX idx_planning_request_expiry ON planning_request(expires_at);
