package org.example.service;

import io.micrometer.observation.annotation.Observed;
import org.example.config.TracingConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.function.Consumer;

/**
 * AI Ops 智能运维服务
 * <p>使用 Spring AI 2.0 ChatClient + Advisor 链替代旧版的 SupervisorAgent 架构进行告警分析。
 * 通过 ChatClient 的递归 ToolCallingAdvisor 实现 Planner→Executor→Replanner 的闭环。
 */
@Service
public class AiOpsService {

    private static final Logger logger = LoggerFactory.getLogger(AiOpsService.class);

    @Autowired
    private ChatService chatService;

    @Autowired
    private SessionService sessionService;

    @Autowired(required = false)
    private TracingConfig.AgentTracingHelper tracingHelper;

    /**
     * 执行 AI Ops 告警分析（非流式），自动追踪故障状态
     *
     * @param sessionId   会话 ID
     * @param alertContent 告警内容
     * @return 分析报告 Markdown 文本
     */
    @Observed(name = "aiops.analysis", contextualName = "AIOps 告警分析")
    public String executeAiOpsAnalysis(String sessionId, String alertContent) {
        logger.info("开始执行 AI Ops 分析: {}", alertContent);

        TracingConfig.AgentTracingHelper.AgentSpan span = tracingHelper != null
                ? tracingHelper.startAgentStep("aiops.analysis", "supervisor", alertContent)
                : null;
        try {
            ChatClient aiOpsClient = chatService.createAiOpsChatClient();

            String report = aiOpsClient.prompt()
                    .user(u -> u.text(buildAnalysisPrompt(alertContent)))
                    .call()
                    .content();

            if (report == null || report.isBlank()) {
                logger.warn("AIOps 分析未生成报告");
                if (span != null) span.error("分析未生成报告");
                return "抱歉，AIOps 分析未能生成报告。请检查系统状态后重试。";
            }

            // 根据报告内容判断是否包含未解决的 Critical 告警
            if (isCriticalAlert(alertContent, report)) {
                String traceId = sessionService.currentTraceId();
                sessionService.markFault(sessionId, alertContent, traceId);
                logger.warn("检测到 Critical 告警，会话 {} 已标记为未解决", sessionId);
            } else {
                sessionService.resolveFault(sessionId);
                logger.info("告警已解决，会话 {} 标记为已解决", sessionId);
            }

            if (span != null) span.tag("report.length", String.valueOf(report.length()));
            logger.info("AIOps 分析完成，报告长度: {}", report.length());
            return report;
        } finally {
            if (span != null) span.close();
        }
    }

    /**
     * 判断告警是否需要标记为未解决故障
     */
    private boolean isCriticalAlert(String alertContent, String report) {
        String lower = (alertContent + " " + report).toLowerCase(java.util.Locale.ROOT);
        return lower.contains("critical") || lower.contains("fatal")
                || lower.contains("严重") || lower.contains("告警级别.*critical");
    }

    /**
     * 执行 AI Ops 告警分析（流式输出）
     *
     * @param alertContent  告警内容
     * @param chunkConsumer 内容块消费者
     * @param onComplete    完成回调
     * @param onError       错误回调
     */
    @Observed(name = "aiops.analysis.stream", contextualName = "AIOps 告警分析流式")
    public void executeAiOpsAnalysisStream(String alertContent,
                                            Consumer<String> chunkConsumer,
                                            Runnable onComplete,
                                            Consumer<Throwable> onError) {
        logger.info("开始流式 AI Ops 分析: {}", alertContent);

        try {
            ChatClient aiOpsClient = chatService.createAiOpsChatClient();

            aiOpsClient.prompt()
                    .user(u -> u.text(buildAnalysisPrompt(alertContent)))
                    .stream()
                    .content()
                    .doOnNext(chunkConsumer)
                    .doOnComplete(onComplete)
                    .doOnError(onError)
                    .subscribe();

        } catch (Exception e) {
            logger.error("AIOps 流式分析失败", e);
            onError.accept(e);
        }
    }

    /**
     * 构建分析提示词 —— 引导 LLM 执行规划→执行→再规划的闭环
     */
    private String buildAnalysisPrompt(String alertContent) {
        return """
                你是一个企业级 SRE 专家，请分析以下告警并生成完整的告警分析报告。

                告警内容：%s

                执行步骤：
                1. 使用 getCurrentDateTime 获取当前时间
                2. 使用 queryPrometheusAlerts 查询相关告警和监控指标
                3. 使用 queryInternalDocs 查询运维文档获取处理方案
                4. 使用 queryLinuxLogAlerts（或 queryLogs）查询相关日志
                5. 综合分析所有数据，按报告模板输出

                报告模板：
                # 告警分析报告

                ## 活跃告警清单
                | 告警名称 | 级别 | 目标服务 | 持续时间 | 状态 |

                ## 告警根因分析 — [告警名称]
                - 告警详情、症状描述、日志证据、根因结论

                ## 处理方案 — [告警名称]
                - 排查步骤、处理建议、预期效果

                ## 结论
                - 整体评估、关键发现、后续建议、风险评估

                重要：所有内容必须基于工具返回的真实数据，严禁编造。
                """.formatted(alertContent);
    }
}
