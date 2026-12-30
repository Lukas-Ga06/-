package com.travel.agent.service.guide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.travel.agent.entity.PlanningRequest;
import com.travel.agent.exception.BusinessException;
import com.travel.agent.repository.GuidePreviewRepository;
import com.travel.agent.repository.PlanningRequestRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlanningRequests {
    private final PlanningRequestRepository requests;
    private final GuidePreviewRepository previews;
    private final ObjectMapper mapper;

    public enum Kind { PREVIEW, PLAN }

    public record Claim(Long id, String previewId, String runId, String planId, boolean replay) {}

    public String digest(Object input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(input)));
        } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法生成请求摘要", failure);
        }
    }

    // 唯一键占位先独立提交。解析与规划不占用数据库连接，竞争失败后在新事务读取胜者。
    public Claim begin(Long user, Kind kind, String key, Object input) {
        String hash = digest(input);
        var prior = requests.findByUserIdAndKindAndRequestId(user, kind.name(), key);
        if (prior.isPresent()) return replay(prior.get(), hash);
        var row = new PlanningRequest();
        row.setUserId(user);
        row.setKind(kind.name());
        row.setRequestId(key);
        row.setInputHash(hash);
        row.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC).withNano(0));
        row.setExpiresAt(row.getCreatedAt().plusDays(1));
        row.setStatus("PROCESSING");
        try {
            requests.saveAndFlush(row);
        } catch (DataIntegrityViolationException conflict) {
            return replay(requests.findByUserIdAndKindAndRequestId(user, kind.name(), key)
                    .orElseThrow(() -> conflict), hash);
        }
        return new Claim(row.getId(), null, null, null, false);
    }

    private Claim replay(PlanningRequest row, String hash) {
        if (!hash.equals(row.getInputHash())) throw new BusinessException(409, "该请求编号已用于其他参数");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (!row.getExpiresAt().isAfter(now)) throw new BusinessException(409, "请求已过期，请重新发起");
        if ("PROCESSING".equals(row.getStatus()) && row.getCreatedAt().plusMinutes(5).isAfter(now)) {
            throw new BusinessException(409, "同一请求正在处理，请稍后重试");
        }
        if (!"DONE".equals(row.getStatus())) throw new BusinessException(409, "上次处理未完成，请核对后重新发起");
        return new Claim(row.getId(), row.getPreviewId(), row.getRunId(), row.getPlanId(), true);
    }

    public void complete(Claim claim, String preview, String run, String plan) {
        if (requests.finish(claim.id(), "DONE", preview, run, plan) != 1) {
            throw new BusinessException(409, "原请求已失效，请重新发起");
        }
    }

    public void fail(Claim claim) {
        try {
            requests.finish(claim.id(), "FAILED", null, null, null);
        } catch (RuntimeException failure) {
            // 仍由 PROCESSING 占位阻止重复执行，保留原始错误并让流正常收尾。
            log.error("无法登记规划请求失败状态 id={}", claim.id(), failure);
        }
    }

    @Scheduled(fixedDelay = 60000)
    @Transactional
    public void cleanExpired() {
        var now = LocalDateTime.now(ZoneOffset.UTC);
        previews.deleteAllInBatch(previews.findTop100ByExpiresAtBeforeOrderByExpiresAt(now));
        requests.deleteAllInBatch(requests.findTop100ByExpiresAtBeforeOrderByExpiresAt(now));
    }
}
