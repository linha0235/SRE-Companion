package org.example.service;

import io.micrometer.observation.annotation.Observed;
import org.example.dto.IntentType;
import org.example.agent.tool.DateTimeTools;
import org.example.agent.tool.InternalDocsTools;
import org.example.agent.tool.LinuxLogMonitorTools;
import org.example.agent.tool.QueryLogsTools;
import org.example.agent.tool.QueryMetricsTools;
import org.example.service.IntentRecognitionService.IntentResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 聊天服务
 * <p>使用 Spring AI 2.0 ChatClient.Builder + Advisor 链进行对话管理。
 * 替代旧版的 DashScope ChatModel + Alibaba ReactAgent 架构。
 */
@Service
public class ChatService {

    private static final Logger logger = LoggerFactory.getLogger(ChatService.class);

    @Autowired
    private InternalDocsTools internalDocsTools;

    @Autowired
    private DateTimeTools dateTimeTools;

    @Autowired
    private QueryMetricsTools queryMetricsTools;

    @Autowired(required = false)
    private QueryLogsTools queryLogsTools;

    @Autowired(required = false)
    private LinuxLogMonitorTools linuxLogMonitorTools;

    @Autowired(required = false)
    private ToolCallbackProvider tools;

    @Autowired
    private ChatClient.Builder chatClientBuilder;

    /**
     * 创建聊天 ChatClient（带默认工具 + ToolCallingAdvisor）
     */
    public ChatClient createChatClient() {
        var builder = chatClientBuilder.clone()
                .defaultSystem(buildDefaultSystemPrompt());

        Object[] methodTools = buildMethodToolsArray();
        if (methodTools.length > 0) {
            builder.defaultTools(methodTools);
        }
        registerMcpTools(builder);

        return builder.build();
    }

    /**
     * 创建带意图增强的 ChatClient
     */
    public ChatClient createChatClientWithIntent(IntentResult intentResult) {
        StringBuilder systemPrompt = new StringBuilder(buildDefaultSystemPrompt());

        if (intentResult != null) {
            systemPrompt.append("\n").append(buildIntentInstruction(intentResult));
        }

        var builder = chatClientBuilder.clone()
                .defaultSystem(systemPrompt.toString());

        Object[] methodTools = buildMethodToolsArray();
        if (methodTools.length > 0) {
            builder.defaultTools(methodTools);
        }
        registerMcpTools(builder);

        return builder.build();
    }

    /**
     * 创建 AiOps 分析专用的 ChatClient
     */
    public ChatClient createAiOpsChatClient() {
        var builder = chatClientBuilder.clone()
                .defaultSystem(buildAiOpsSystemPrompt());

        Object[] methodTools = buildMethodToolsArray();
        if (methodTools.length > 0) {
            builder.defaultTools(methodTools);
        }
        registerMcpTools(builder);

        return builder.build();
    }

    /**
     * 构建系统提示词（包含历史消息 + 意图增强）
     * 供 ChatController 调用以保持与旧接口兼容
     */
    public String buildSystemPrompt(List<Map<String, String>> history, IntentResult intentResult) {
        StringBuilder systemPromptBuilder = new StringBuilder(buildDefaultSystemPrompt());

        if (intentResult != null) {
            systemPromptBuilder.append("\n").append(buildIntentInstruction(intentResult));
        }

        if (!history.isEmpty()) {
            systemPromptBuilder.append("\n--- 对话历史 ---\n");
            for (Map<String, String> msg : history) {
                String role = msg.get("role");
                String content = msg.get("content");
                if ("system".equals(role)) {
                    systemPromptBuilder.append("【历史对话摘要】").append(content).append("\n");
                    systemPromptBuilder.append("（以上为早期对话的自动摘要，以下是最近的详细对话）\n");
                } else if ("user".equals(role)) {
                    systemPromptBuilder.append("用户: ").append(content).append("\n");
                } else if ("assistant".equals(role)) {
                    systemPromptBuilder.append("助手: ").append(content).append("\n");
                }
            }
            systemPromptBuilder.append("--- 对话历史结束 ---\n\n");
        }

        systemPromptBuilder.append("请基于以上对话历史，回答用户的新问题。");
        return systemPromptBuilder.toString();
    }

    /**
     * 注册 MCP 工具到 ChatClient
     */
    private ChatClient.Builder registerMcpTools(ChatClient.Builder builder) {
        if (tools == null) return builder;

        var mcpToolCallbacks = getMcpToolCallbacks();
        if (mcpToolCallbacks.length > 0) {
            builder.defaultTools((Object[]) mcpToolCallbacks);
        }
        return builder;
    }

    /**
     * 创建带全部工具和 System Prompt 的 ChatClient
     */
    private ChatClient buildChatClient(String systemPrompt) {
        var builder = chatClientBuilder.clone()
                .defaultSystem(systemPrompt)
                .defaultTools(buildMethodToolsArray());
        registerMcpTools(builder);
        return builder.build();
    }

    /**
     * 执行 ChatClient 对话（非流式，自动工具调用）
     */
    @Observed(name = "chat.execute", contextualName = "智能对话")
    public String executeChat(String question, String systemPrompt) {
        logger.info("执行 ChatClient 对话 - 自动处理工具调用");
        ChatClient client = buildChatClient(systemPrompt);

        String answer = client.prompt()
                .user(question)
                .call()
                .content();

        logger.info("ChatClient 对话完成，答案长度: {}", answer != null ? answer.length() : 0);
        return answer != null ? answer : "抱歉，我暂时无法回答这个问题。";
    }

    /**
     * 执行 ChatClient 对话（流式，自动工具调用）
     */
    @Observed(name = "chat.execute.stream", contextualName = "智能对话流式")
    public void executeChatStream(String question, String systemPrompt,
                                   Consumer<String> chunkConsumer,
                                   Runnable onComplete,
                                   Consumer<Throwable> onError) {
        logger.info("执行 ChatClient 流式对话");
        ChatClient client = buildChatClient(systemPrompt);

        client.prompt()
                .user(question)
                .stream()
                .content()
                .doOnNext(chunkConsumer)
                .doOnComplete(onComplete)
                .doOnError(onError)
                .subscribe();
    }

    /**
     * 默认系统提示词
     */
    private String buildDefaultSystemPrompt() {
        return "你是一个 SRE 智能运维助手，可以帮助用户排查问题、查询系统状态。\n" +
                "当用户询问时间相关问题时，使用 getCurrentDateTime 工具。\n" +
                "当用户需要查询内部文档、流程或技术知识时，使用 queryInternalDocs 工具。\n" +
                "当用户需要查询 Prometheus 告警或监控指标时，使用 queryPrometheusAlerts 工具。\n" +
                "当用户需要排查 Linux 主机日志时，优先使用 queryLinuxLogAlerts 工具。\n" +
                "当用户需要查询腾讯云日志时，使用 MCP 提供的日志查询工具。\n" +
                "请基于以上对话历史，回答用户的新问题。";
    }

    /**
     * 构建意图增强指令
     */
    public String buildIntentInstruction(IntentResult intentResult) {
        IntentType intentType = intentResult.intentType();
        return switch (intentType) {
            case TIME_QUERY -> "[意图识别] 当前问题是时间查询。优先调用 getCurrentDateTime 工具，并直接给出时间信息。";
            case DOCS_QUERY -> "[意图识别] 当前问题是知识库检索。优先调用 queryInternalDocs 工具，按文档依据回答。";
            case METRICS_QUERY -> "[意图识别] 当前问题是监控/告警查询。优先调用 queryPrometheusAlerts 工具并总结关键指标。";
            case LOG_QUERY -> "[意图识别] 当前问题是日志排查。优先调用日志查询能力，先定位异常时间段与错误模式。";
            case AIOPS_ANALYSIS -> "[意图识别] 当前问题是运维分析请求。优先结合监控和日志给出根因分析与处置建议。";
            case GENERAL_CHAT -> "[意图识别] 当前问题为通用问答。按常规助手方式回答，必要时再调用工具。";
        };
    }

    /**
     * 动态构建方法工具数组
     */
    public Object[] buildMethodToolsArray() {
        boolean mcpAvailable = tools != null;
        boolean hasLogTools = queryLogsTools != null && !mcpAvailable;
        boolean hasLinuxLogTools = linuxLogMonitorTools != null;

        if (hasLogTools && hasLinuxLogTools) {
            return new Object[]{dateTimeTools, internalDocsTools, queryMetricsTools, queryLogsTools, linuxLogMonitorTools};
        } else if (hasLogTools) {
            return new Object[]{dateTimeTools, internalDocsTools, queryMetricsTools, queryLogsTools};
        } else if (hasLinuxLogTools) {
            return new Object[]{dateTimeTools, internalDocsTools, queryMetricsTools, linuxLogMonitorTools};
        } else {
            return new Object[]{dateTimeTools, internalDocsTools, queryMetricsTools};
        }
    }

    /**
     * 获取 MCP 工具回调（过滤 auth 工具）
     */
    public Object[] getMcpToolCallbacks() {
        if (tools == null) {
            return new Object[0];
        }
        return java.util.Arrays.stream(tools.getToolCallbacks())
                .filter(t -> !t.getToolDefinition().name().contains("auth"))
                .toArray();
    }

    /**
     * 记录可用 MCP 工具列表
     */
    public void logAvailableTools() {
        if (tools == null) {
            logger.info("MCP 客户端未启用，无可用的 MCP 工具");
            return;
        }
        var toolCallbacks = tools.getToolCallbacks();
        logger.info("可用 MCP 工具列表 ({}):", toolCallbacks.length);
        for (var toolCallback : toolCallbacks) {
            logger.info(">>> {}", toolCallback.getToolDefinition().name());
        }
    }

    /**
     * 构建 AiOps 系统提示词
     */
    private String buildAiOpsSystemPrompt() {
        return """
                你是企业级 SRE，接到了自动化告警排查任务。
                请结合工具调用，执行规划→执行→再规划的闭环，并最终按照固定模板输出《告警分析报告》。
                禁止编造虚假数据，如连续多次查询失败需诚实反馈无法完成的原因。

                可用工具：
                - getCurrentDateTime：获取当前时间
                - queryInternalDocs：查询内部运维文档
                - queryPrometheusAlerts：查询 Prometheus 告警
                - queryLogs：查询腾讯云日志（MCP 提供）
                - queryLinuxLogAlerts：查询 Linux 本机日志

                最终报告必须包含：告警详情、根因分析、处理方案、结论。
                """;
    }
}
