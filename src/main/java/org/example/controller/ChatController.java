package org.example.controller;

import lombok.Getter;
import lombok.Setter;
import org.example.service.AiOpsService;
import org.example.service.ChatService;
import org.example.service.IntentRecognitionService;
import org.example.service.SessionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 统一 API 控制器
 * <p>使用 Spring AI 2.0 ChatClient + Advisor 链替代旧版的 ReactAgent 架构。
 * Controller 层职责：参数校验、意图识别、会话管理、响应组装。
 */
@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger logger = LoggerFactory.getLogger(ChatController.class);

    @Autowired
    private AiOpsService aiOpsService;

    @Autowired
    private ChatService chatService;

    @Autowired
    private IntentRecognitionService intentRecognitionService;

    @Autowired
    private SessionService sessionService;

    private final ExecutorService executor = Executors.newCachedThreadPool();

    /**
     * 普通对话接口（支持工具调用）
     * 使用 Spring AI 2.0 ChatClient + ToolCallingAdvisor 自动处理工具调用
     */
    @PostMapping("/chat")
    public ResponseEntity<ApiResponse<ChatResponse>> chat(@RequestBody ChatRequest request) {
        try {
            logger.info("收到对话请求 - SessionId: {}, Question: {}", request.getId(), request.getQuestion());

            if (request.getQuestion() == null || request.getQuestion().trim().isEmpty()) {
                logger.warn("问题内容为空");
                return ResponseEntity.ok(ApiResponse.success(ChatResponse.error("问题内容不能为空")));
            }

            String sessionId = sessionService.normalizeSessionId(request.getId());

            IntentRecognitionService.IntentResult intentResult = intentRecognitionService.recognize(request.getQuestion());
            logger.info("对话意图 - SessionId: {}, intent: {}, confidence: {}",
                sessionId, intentResult.intentType(), intentResult.confidence());

            List<Map<String, String>> history = sessionService.getHistory(sessionId);
            logger.info("会话历史消息对数: {}", history.size() / 2);

            chatService.logAvailableTools();

            // 构建系统提示词（包含历史消息 + 意图增强）
            String systemPrompt = chatService.buildSystemPrompt(history, intentResult);

            // 使用 ChatClient 执行对话（自动工具调用）
            String fullAnswer = chatService.executeChat(request.getQuestion(), systemPrompt);

            // 更新会话历史（可能返回压缩被拒提示）
            Optional<String> compressionRefused = sessionService.addMessage(sessionId, request.getQuestion(), fullAnswer);
            if (compressionRefused.isPresent()) {
                // 有未解决故障，压缩被拒，附加提示
                fullAnswer += "\n\n---\n" + compressionRefused.get();
            }

            SessionService.SessionSummary summary = sessionService.getSessionSummary(sessionId).orElse(null);
            logger.info("已更新会话历史 - SessionId: {}, 消息对数: {}, 未解决故障: {}",
                sessionId,
                summary != null ? summary.messagePairCount() : 0,
                summary != null ? summary.hasUnresolvedFault() : false);

            return ResponseEntity.ok(ApiResponse.success(ChatResponse.success(fullAnswer)));

        } catch (Exception e) {
            logger.error("对话失败", e);
            return ResponseEntity.ok(ApiResponse.success(ChatResponse.error(e.getMessage())));
        }
    }

    /**
     * 清空会话历史
     */
    @PostMapping("/chat/clear")
    public ResponseEntity<ApiResponse<String>> clearChatHistory(@RequestBody ClearRequest request) {
        try {
            logger.info("收到清空会话历史请求 - SessionId: {}", request.getId());

            if (request.getId() == null || request.getId().isEmpty()) {
                return ResponseEntity.ok(ApiResponse.error("会话ID不能为空"));
            }

            if (sessionService.clearHistory(request.getId())) {
                return ResponseEntity.ok(ApiResponse.success("会话历史已清空"));
            } else {
                return ResponseEntity.ok(ApiResponse.error("会话不存在"));
            }

        } catch (Exception e) {
            logger.error("清空会话历史失败", e);
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    /**
     * 流式对话接口（SSE 流式模式，支持多轮对话，自动工具调用）
     */
    @PostMapping(value = "/chat_stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter chatStream(@RequestBody ChatRequest request) {
        SseEmitter emitter = new SseEmitter(300000L);

        if (request.getQuestion() == null || request.getQuestion().trim().isEmpty()) {
            logger.warn("问题内容为空");
            try {
                emitter.send(SseEmitter.event().name("message").data(SseMessage.error("问题内容不能为空"), MediaType.APPLICATION_JSON));
                emitter.complete();
            } catch (IOException e) {
                emitter.completeWithError(e);
            }
            return emitter;
        }

        executor.execute(() -> {
            try {
                logger.info("收到流式对话请求 - SessionId: {}, Question: {}", request.getId(), request.getQuestion());

                String sessionId = sessionService.normalizeSessionId(request.getId());

                IntentRecognitionService.IntentResult intentResult = intentRecognitionService.recognize(request.getQuestion());
                logger.info("流式对话意图 - SessionId: {}, intent: {}, confidence: {}",
                    sessionId, intentResult.intentType(), intentResult.confidence());

                List<Map<String, String>> history = sessionService.getHistory(sessionId);
                logger.info("会话历史消息对数: {}", history.size() / 2);

                chatService.logAvailableTools();

                String systemPrompt = chatService.buildSystemPrompt(history, intentResult);

                StringBuilder fullAnswerBuilder = new StringBuilder();

                chatService.executeChatStream(
                    request.getQuestion(),
                    systemPrompt,
                    chunk -> {
                        fullAnswerBuilder.append(chunk);
                        try {
                            emitter.send(SseEmitter.event()
                                    .name("message")
                                    .data(SseMessage.content(chunk), MediaType.APPLICATION_JSON));
                        } catch (IOException e) {
                            logger.error("发送流式消息失败", e);
                            throw new RuntimeException(e);
                        }
                    },
                    () -> {
                        try {
                            String fullAnswer = fullAnswerBuilder.toString();
                            Optional<String> compressionRefused = sessionService.addMessage(sessionId, request.getQuestion(), fullAnswer);
                            if (compressionRefused.isPresent()) {
                                // 发送压缩被拒提示
                                emitter.send(SseEmitter.event()
                                        .name("message")
                                        .data(SseMessage.content("\n\n---\n" + compressionRefused.get()), MediaType.APPLICATION_JSON));
                            }
                            logger.info("流式对话完成 - SessionId: {}, 答案长度: {}", sessionId, fullAnswer.length());

                            emitter.send(SseEmitter.event()
                                    .name("message")
                                    .data(SseMessage.done(), MediaType.APPLICATION_JSON));
                            emitter.complete();
                        } catch (IOException e) {
                            emitter.completeWithError(e);
                        }
                    },
                    error -> {
                        logger.error("流式对话失败", error);
                        try {
                            emitter.send(SseEmitter.event()
                                    .name("message")
                                    .data(SseMessage.error(error.getMessage()), MediaType.APPLICATION_JSON));
                        } catch (IOException ex) {
                            logger.error("发送错误消息失败", ex);
                        }
                        emitter.completeWithError(error);
                    }
                );

            } catch (Exception e) {
                logger.error("流式对话初始化失败", e);
                try {
                    emitter.send(SseEmitter.event()
                            .name("message")
                            .data(SseMessage.error(e.getMessage()), MediaType.APPLICATION_JSON));
                } catch (IOException ex) {
                    logger.error("发送错误消息失败", ex);
                }
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }

    /**
     * AI 智能运维接口（SSE 流式模式）- 自动分析告警并生成运维报告
     * 使用 Spring AI 2.0 ChatClient + Advisor 链替代旧版 SupervisorAgent
     */
    @PostMapping(value = "/ai_ops", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter aiOps() {
        SseEmitter emitter = new SseEmitter(600000L);

        executor.execute(() -> {
            try {
                logger.info("收到 AI 智能运维请求 - 启动分析流程");

                emitter.send(SseEmitter.event().name("message")
                        .data(SseMessage.content("正在读取告警并执行分析...\n")));

                // 使用新 AiOpsService（基于 ChatClient + Advisor 链）
                String sessionId = sessionService.normalizeSessionId("aiops-" + java.util.UUID.randomUUID());
                String alertContent = "请分析当前系统告警状态，查询 Prometheus 告警和系统日志，生成完整的告警分析报告。";
                String report = aiOpsService.executeAiOpsAnalysis(sessionId, alertContent);

                if (report == null || report.isBlank()) {
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.error("分析未生成报告"), MediaType.APPLICATION_JSON));
                    emitter.complete();
                    return;
                }

                logger.info("AI Ops 分析完成，报告长度: {}", report.length());

                emitter.send(SseEmitter.event().name("message")
                        .data(SseMessage.content("\n\n" + "=".repeat(60) + "\n"), MediaType.APPLICATION_JSON));

                emitter.send(SseEmitter.event().name("message")
                        .data(SseMessage.content("📋 **告警分析报告**\n\n"), MediaType.APPLICATION_JSON));

                int chunkSize = 50;
                for (int i = 0; i < report.length(); i += chunkSize) {
                    int end = Math.min(i + chunkSize, report.length());
                    String chunk = report.substring(i, end);
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.content(chunk), MediaType.APPLICATION_JSON));
                }

                emitter.send(SseEmitter.event().name("message")
                        .data(SseMessage.content("\n" + "=".repeat(60) + "\n\n"), MediaType.APPLICATION_JSON));

                logger.info("最终报告已完整输出");

                emitter.send(SseEmitter.event().name("message").data(SseMessage.done(), MediaType.APPLICATION_JSON));
                emitter.complete();
                logger.info("AI Ops 分析完成");

            } catch (Exception e) {
                logger.error("AI Ops 分析失败", e);
                try {
                    emitter.send(SseEmitter.event().name("message")
                            .data(SseMessage.error("AI Ops 流程失败: " + e.getMessage()), MediaType.APPLICATION_JSON));
                } catch (IOException ex) {
                    logger.error("发送错误消息失败", ex);
                }
                emitter.completeWithError(e);
            }
        });

        return emitter;
    }

    /**
     * 标记会话故障为已解决
     */
    @PostMapping("/chat/resolve")
    public ResponseEntity<ApiResponse<String>> resolveFault(@RequestBody ChatRequest request) {
        try {
            String sessionId = sessionService.normalizeSessionId(request.getId());
            sessionService.resolveFault(sessionId);
            logger.info("会话故障已手动解决: {}", sessionId);
            return ResponseEntity.ok(ApiResponse.success("故障已标记为已解决，对话压缩已恢复"));
        } catch (Exception e) {
            logger.error("标记故障解决失败", e);
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    /**
     * 获取会话信息
     */
    @GetMapping("/chat/session/{sessionId}")
    public ResponseEntity<ApiResponse<SessionInfoResponse>> getSessionInfo(@PathVariable String sessionId) {
        try {
            logger.info("收到获取会话信息请求 - SessionId: {}", sessionId);

            Optional<SessionService.SessionSummary> sessionSummary = sessionService.getSessionSummary(sessionId);
            if (sessionSummary.isPresent()) {
                SessionService.SessionSummary summary = sessionSummary.get();
                SessionInfoResponse response = new SessionInfoResponse();
                response.setSessionId(summary.sessionId());
                response.setMessagePairCount(summary.messagePairCount());
                response.setCreateTime(summary.createTime());
                response.setHasUnresolvedFault(summary.hasUnresolvedFault());
                response.setFaultDescription(summary.faultDescription());
                response.setFaultTraceId(summary.faultTraceId());
                return ResponseEntity.ok(ApiResponse.success(response));
            } else {
                return ResponseEntity.ok(ApiResponse.error("会话不存在"));
            }

        } catch (Exception e) {
            logger.error("获取会话信息失败", e);
            return ResponseEntity.ok(ApiResponse.error(e.getMessage()));
        }
    }

    // ==================== 请求/响应 DTO ====================

    @Setter
    @Getter
    public static class ChatRequest {
        @com.fasterxml.jackson.annotation.JsonProperty(value = "Id")
        @com.fasterxml.jackson.annotation.JsonAlias({"id", "ID"})
        private String Id;

        @com.fasterxml.jackson.annotation.JsonProperty(value = "Question")
        @com.fasterxml.jackson.annotation.JsonAlias({"question", "QUESTION"})
        private String Question;
    }

    @Setter
    @Getter
    public static class ClearRequest {
        @com.fasterxml.jackson.annotation.JsonProperty(value = "Id")
        @com.fasterxml.jackson.annotation.JsonAlias({"id", "ID"})
        private String Id;
    }

    @Setter
    @Getter
    public static class SessionInfoResponse {
        private String sessionId;
        private int messagePairCount;
        private long createTime;
        private boolean hasUnresolvedFault;
        private String faultDescription;
        private String faultTraceId;
    }

    @Setter
    @Getter
    public static class ChatResponse {
        private boolean success;
        private String answer;
        private String errorMessage;

        public static ChatResponse success(String answer) {
            ChatResponse response = new ChatResponse();
            response.setSuccess(true);
            response.setAnswer(answer);
            return response;
        }

        public static ChatResponse error(String errorMessage) {
            ChatResponse response = new ChatResponse();
            response.setSuccess(false);
            response.setErrorMessage(errorMessage);
            return response;
        }
    }

    @Setter
    @Getter
    public static class SseMessage {
        private String type;
        private String data;

        public static SseMessage content(String data) {
            SseMessage message = new SseMessage();
            message.setType("content");
            message.setData(data);
            return message;
        }

        public static SseMessage error(String errorMessage) {
            SseMessage message = new SseMessage();
            message.setType("error");
            message.setData(errorMessage);
            return message;
        }

        public static SseMessage done() {
            SseMessage message = new SseMessage();
            message.setType("done");
            message.setData(null);
            return message;
        }
    }

    @Getter
    @Setter
    public static class ApiResponse<T> {
        private int code;
        private String message;
        private T data;

        public static <T> ApiResponse<T> success(T data) {
            ApiResponse<T> response = new ApiResponse<>();
            response.setCode(200);
            response.setMessage("success");
            response.setData(data);
            return response;
        }

        public static <T> ApiResponse<T> error(String message) {
            ApiResponse<T> response = new ApiResponse<>();
            response.setCode(500);
            response.setMessage(message);
            return response;
        }
    }
}
