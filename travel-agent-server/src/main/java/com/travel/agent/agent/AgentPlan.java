package com.travel.agent.agent;

import com.travel.agent.dto.AgentDtos;
import com.travel.agent.model.CityCatalog;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Planner Agent 输出的完整计划 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class AgentPlan {

    private String planId;
    private String intent;
    private String target;
    private Long tripId;
    /**
     * 产生本计划的 Agent 运行标识（V2.2 追踪）：确认提交发生在 REST 线程、
     * 与规划运行分离，靠它把 COMMIT 任务与执行记录挂回同一 run。
     * 历史序列化的旧计划该字段为 null（兼容）。
     */
    private String runId;
    private CityCatalog city;
    private TripDraft tripDraft;
    @Builder.Default
    private List<PlanOperation> operations = new ArrayList<>();
    private List<PlanningCandidate.Reference> commitments;
    private Integer guideRevision;
    private List<String> pendingCosts;
    private String reasoning;
    private AgentDtos.AgentFocus focus;
    @Builder.Default
    private Map<String, Object> extras = new HashMap<>();

    /** 对外只读视图：改内容必须走 {@link #removeOperation}，避免外部直接改写方案结构 */
    public List<PlanOperation> getOperations() {
        return operations == null ? List.of() : Collections.unmodifiableList(operations);
    }

    /** 对外只读视图：改内容必须走 {@link #putExtra} */
    public Map<String, Object> getExtras() {
        return extras == null ? Map.of() : Collections.unmodifiableMap(extras);
    }

    /** 写入扩展信息（extras 唯一的变更入口） */
    public void putExtra(String key, Object value) {
        if (extras == null) {
            extras = new HashMap<>();
        }
        extras.put(key, value);
    }

    /** 移除一个操作项（修复/重规划路径的 operations 唯一删除入口） */
    public void removeOperation(PlanOperation op) {
        if (operations != null) {
            operations.remove(op);
        }
    }
}
