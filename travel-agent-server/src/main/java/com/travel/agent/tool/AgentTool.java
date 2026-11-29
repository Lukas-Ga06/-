package com.travel.agent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Agent 工具统一接口：所有工具经 ToolRegistry 注册、经 SafetyInterceptor 调用 */
public interface AgentTool {

    String getName();

    String getDescription();

    RiskLevel getRiskLevel();

    /**
     * 结构化参数声明（P0-B）：内置工具据此把参数名/必填/类型/说明渲染进研究循环提示词，
     * 并由 {@link ToolInvoker} 在 execute 前拒绝未知参数与缺失必填参数。
     *
     * <p>默认空列表 = 不做严格校验（MCP 工具沿用上游 inputSchema，避免误伤未声明但可用的字段）。
     */
    default List<ToolParameter> getParameters() {
        return List.of();
    }

    /**
     * 示例参数（P0-B）：值必须是**真实可用**的示例（真实城市/景点名，不要占位符），只放关键参数，
     * 经 {@link ExampleArgs#line} 渲染成研究循环提示词里的一行「示例: {...}」，让模型照抄参数名而不是猜。
     *
     * <p>默认空 Map = 无示例（该工具不渲染示例行）；零参数工具也返回空 Map。
     */
    default Map<String, Object> exampleArgs() {
        return Map.of();
    }

    /**
     * 一个工具参数的结构化声明。
     *
     * @param name        参数名（必须与 execute 真实读取的键一致）
     * @param required    是否必填
     * @param type        机器类型（string / number / boolean / string-list），供说明与排查使用
     * @param description 给模型看的中文说明（渲染在参数名后的括号里）
     */
    record ToolParameter(String name, boolean required, String type, String description) {
    }

    /**
     * 是否只读。
     *
     * 架构约定：会改变数据的操作**不允许**做成 AgentTool，必须表达为 AgentPlan 的操作项，
     * 经「preview → Diff → 用户确认 → ExecutorAgent.commit」落地，并写操作历史（可撤销）。
     * 因此这里默认 true；若某个工具返回 false，ToolRegistry 会拒绝注册它。
     */
    default boolean readOnly() {
        return true;
    }

    /**
     * 示例行的统一渲染入口：内置工具（{@link AgentTool#exampleArgs()}）与 MCP 工具（上游 inputSchema 的
     * {@code examples[0]} / {@code default}）共用这一份格式化代码，格式与截断口径不会跑偏。
     *
     * <p>空示例、序列化失败、超过 {@value #MAX_LENGTH} 字符都返回空串——调用方据此**不渲染**该行：
     * 截断 JSON 会让模型拿到非法参数，比没有示例更容易猜错。
     */
    final class ExampleArgs {

        /** 提示词里的示例行前缀：一行形如 {@code 示例: {"city":"杭州"}} */
        public static final String PREFIX = "示例: ";

        /** 单条示例序列化后的字符上限（示例只放关键参数，超过就不渲染） */
        public static final int MAX_LENGTH = 120;

        private static final ObjectMapper MAPPER = new ObjectMapper();

        private ExampleArgs() {
        }

        /**
         * 渲染示例行；键按字典序输出，同一份示例每次渲染的字节序一致（提示词缓存与测试断言才稳定）。
         */
        public static String line(Map<String, Object> args) {
            if (args == null || args.isEmpty()) {
                return "";
            }
            try {
                String json = MAPPER.writeValueAsString(new TreeMap<>(args));
                return json.length() > MAX_LENGTH ? "" : PREFIX + json;
            } catch (JsonProcessingException e) {
                // 示例只是提示词增强：序列化不了就不渲染，绝不影响工具调用主流程
                return "";
            }
        }
    }

    Object execute(Map<String, Object> args);
}
