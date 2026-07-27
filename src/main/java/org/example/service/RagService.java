package org.example.service;

import io.micrometer.observation.annotation.Observed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.example.service.rerank.DocumentReranker;
import reactor.core.publisher.Flux;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * RAG (Retrieval-Augmented Generation) 服务
 * 结合向量检索和 Ollama 大语言模型生成答案
 */
@Service
public class RagService {

    private static final Logger logger = LoggerFactory.getLogger(RagService.class);

    @Autowired
    private VectorSearchService vectorSearchService;

    @Autowired
    private DocumentReranker documentReranker;

    @Value("${rag.top-k:3}")
    private int topK;

    @Value("${rag.agentic.retry.enabled:true}")
    private boolean retryEnabled;

    @Value("${rag.agentic.retry.max-retries:2}")
    private int maxRetries;

    @Value("${rag.agentic.retry.min-score-threshold:0.5}")
    private double minScoreThreshold;

    @Value("${rag.agentic.query-rewriting.enabled:true}")
    private boolean queryRewritingEnabled;

    @Value("${rag.agentic.self-verification.enabled:false}")
    private boolean selfVerificationEnabled;

    @Value("${rag.agentic.decomposition.enabled:true}")
    private boolean decompositionEnabled;

    @Value("${ollama.base-url:http://localhost:11434}")
    private String ollamaBaseUrl;

    @Value("${ollama.chat-model:qwen2.5:7b}")
    private String chatModelName;

    private OllamaChatModel chatModel;

    @PostConstruct
    public void init() {
        OllamaApi ollamaApi = OllamaApi.builder()
                .baseUrl(ollamaBaseUrl)
                .build();
        chatModel = OllamaChatModel.builder()
                .ollamaApi(ollamaApi)
                .options(OllamaChatOptions.builder()
                        .model(chatModelName)
                        .temperature(0.7)
                        .numPredict(2048)
                        .build())
                .build();
        logger.info("RAG 服务初始化完成，model: {}, baseUrl: {}, topK: {}", chatModelName, ollamaBaseUrl, topK);
    }

    /**
     * 流式处理用户问题（不带历史消息）
     */
    public void queryStream(String question, StreamCallback callback) {
        queryStream(question, new ArrayList<>(), callback);
    }

    /**
     * 流式处理用户问题（带历史消息）- Agentic RAG 增强版
     */
    @Observed(name = "rag.query.stream", contextualName = "RAG 流式查询")
    public void queryStream(String question, List<Map<String, String>> history, StreamCallback callback) {
        long startTime = System.currentTimeMillis();
        try {
            logger.info("收到 RAG 流式查询: {}", question);

            List<Double> retrievalScores = new ArrayList<>();

            // 1. Agentic 检索（含重试和查询扩写）
            List<VectorSearchService.SearchResult> searchResults = agenticSearch(question, retrievalScores, callback);

            // 发送检索结果
            callback.onSearchResults(searchResults);

            if (searchResults.isEmpty()) {
                logger.warn("未找到相关文档");
                callback.onComplete("抱歉，我在知识库中没有找到相关信息来回答您的问题。", "");
                return;
            }

            // 2. 构建上下文和提示词
            String context = buildContext(searchResults);
            String prompt = buildPrompt(question, context);

            // 3. 检查是否需要查询分解
            String finalPrompt = prompt;
            if (decompositionEnabled && isComplexQuestion(question, searchResults)) {
                String decomposedPrompt = tryDecomposeAndSearch(question, searchResults, callback);
                if (decomposedPrompt != null) {
                    finalPrompt = decomposedPrompt;
                }
            }

            // 4. 流式调用大语言模型生成答案
            StringBuilder finalContent = new StringBuilder();
            generateAnswerStream(finalPrompt, history, callback, finalContent);

            long duration = System.currentTimeMillis() - startTime;
            logger.info("[RAG Metrics] question='{}' | duration={}ms",
                question.substring(0, Math.min(50, question.length())), duration);

        } catch (Exception e) {
            logger.error("RAG 流式查询失败", e);
            callback.onError(e);
        }
    }

    /**
     * Agentic 检索 —— 带失败重试和查询扩写
     */
    private List<VectorSearchService.SearchResult> agenticSearch(
            String question,
            List<Double> retrievalScores,
            StreamCallback callback) {

        List<VectorSearchService.SearchResult> results = doSearch(question);

        if (!retryEnabled || maxRetries <= 0) {
            return results;
        }

        int retryCount = 0;
        while (retryCount < maxRetries && !isGoodEnough(results)) {
            retryCount++;
            logger.info("检索质量不足，第 {} 次重试（查询扩写）...", retryCount);
            if (callback != null) {
                callback.onReasoningChunk("【检索不足，尝试重新检索... (第" + retryCount + "次)】\n");
            }

            String rewrittenQuery = rewriteQuery(question, results);
            if (rewrittenQuery.equals(question)) {
                logger.info("查询扩写无变化，停止重试");
                break;
            }
            logger.info("查询扩写: '{}' → '{}'", question, rewrittenQuery);
            results = doSearch(rewrittenQuery);
        }

        for (VectorSearchService.SearchResult r : results) {
            retrievalScores.add((double) r.getScore());
        }

        return results;
    }

    private List<VectorSearchService.SearchResult> doSearch(String query) {
        List<VectorSearchService.SearchResult> recalledResults =
                vectorSearchService.searchSimilarDocuments(query, topK);
        return documentReranker.rerank(query, recalledResults);
    }

    private boolean isGoodEnough(List<VectorSearchService.SearchResult> results) {
        if (results.isEmpty()) return false;
        double avgScore = results.stream()
                .mapToDouble(VectorSearchService.SearchResult::getScore)
                .average()
                .orElse(0);
        return avgScore >= minScoreThreshold;
    }

    private String rewriteQuery(String originalQuery, List<VectorSearchService.SearchResult> previousResults) {
        if (!queryRewritingEnabled) return originalQuery;

        String contextSnippet = previousResults.isEmpty() ? "无相关结果" :
                previousResults.stream()
                        .map(VectorSearchService.SearchResult::getContent)
                        .collect(Collectors.joining("\n"))
                        .substring(0, Math.min(500,
                                previousResults.stream().mapToInt(r -> r.getContent().length()).sum()));

        String rewritePrompt = String.format("""
                原始查询：%s

                初步检索到的内容（质量不足）：
                %s

                请扩写或改写查询词，使其更精准、更可能检索到相关信息。
                只返回改写后的查询文本，不要解释。
                """, originalQuery, contextSnippet);

        try {
            String rewritten = chatModel.call(rewritePrompt);
            return rewritten.strip();
        } catch (Exception e) {
            logger.warn("查询扩写失败，使用原始查询", e);
            return originalQuery;
        }
    }

    private boolean isComplexQuestion(String question, List<VectorSearchService.SearchResult> initialResults) {
        boolean hasConjunction = question.matches(".*[和与及、同时分别以及].*");
        boolean isLong = question.length() > 30;
        boolean resultsTooFew = initialResults.size() < topK;
        return (hasConjunction && isLong) || (isLong && resultsTooFew);
    }

    private String tryDecomposeAndSearch(
            String question,
            List<VectorSearchService.SearchResult> aggregatedResults,
            StreamCallback callback) {

        String decomposePrompt = String.format("""
                将以下运维问题拆解为2-3个独立的子问题，每个子问题只关注一个方面。
                用 | 分隔返回，不要解释，不要编号。

                问题：%s
                """, question);

        try {
            String decomposed = chatModel.call(decomposePrompt).strip();
            String[] subQueries = decomposed.split("\\|");

            if (subQueries.length < 2) return null;

            if (callback != null) {
                callback.onReasoningChunk("【检测到复杂问题，拆分为 " + subQueries.length + " 个子查询】\n");
            }

            List<VectorSearchService.SearchResult> allResults = new ArrayList<>(aggregatedResults);
            for (String subQuery : subQueries) {
                subQuery = subQuery.strip();
                if (subQuery.isEmpty() || subQuery.equals(question)) continue;
                logger.info("子查询: {}", subQuery);
                List<VectorSearchService.SearchResult> subResults = doSearch(subQuery);
                allResults.addAll(subResults);
            }

            aggregatedResults.clear();
            aggregatedResults.addAll(mergeResults(allResults));

            if (!aggregatedResults.isEmpty()) {
                return buildPrompt(question, buildContext(aggregatedResults));
            }
        } catch (Exception e) {
            logger.warn("查询分解失败，使用原始检索结果", e);
        }
        return null;
    }

    private List<VectorSearchService.SearchResult> mergeResults(
            List<VectorSearchService.SearchResult> results) {
        return results.stream()
                .collect(Collectors.toMap(
                        VectorSearchService.SearchResult::getId,
                        r -> r,
                        (a, b) -> a.getScore() >= b.getScore() ? a : b))
                .values().stream()
                .sorted((a, b) -> Float.compare(b.getScore(), a.getScore()))
                .limit(topK * 2)
                .collect(Collectors.toList());
    }

    private String buildContext(List<VectorSearchService.SearchResult> searchResults) {
        StringBuilder context = new StringBuilder();
        for (int i = 0; i < searchResults.size(); i++) {
            VectorSearchService.SearchResult result = searchResults.get(i);
            context.append("【参考资料 ").append(i + 1).append("】\n");
            context.append(result.getContent()).append("\n\n");
        }
        return context.toString();
    }

    private String buildPrompt(String question, String context) {
        return String.format(
                "你是 SRE 运维专家。请严格根据以下参考资料回答用户问题，不要编造信息。\n\n" +
                        "参考资料：\n%s\n" +
                        "用户问题：%s\n\n" +
                        "要求：\n" +
                        "1. 提取参考资料中的关键步骤、原因分析和处理方案\n" +
                        "2. 用清晰的列表或分步骤格式呈现\n" +
                        "3. 如果参考资料中有相关信息，请完整呈现；如果没有，请明确说'未找到相关信息'",
                context, question
        );
    }

    /**
     * 生成答案（流式）- 使用 Ollama 本地模型
     */
    private void generateAnswerStream(String prompt, List<Map<String, String>> history,
                                       StreamCallback callback, StringBuilder contentSink) {
        List<Message> messages = new ArrayList<>();

        for (Map<String, String> historyMsg : history) {
            String role = historyMsg.get("role");
            String content = historyMsg.get("content");
            if ("system".equals(role)) {
                messages.add(new SystemMessage(content));
            } else if ("assistant".equals(role)) {
                messages.add(new AssistantMessage(content));
            } else {
                messages.add(new UserMessage(content));
            }
        }

        messages.add(new UserMessage(prompt));

        logger.debug("发送给 Ollama 模型的消息数量: {}（包含 {} 条历史消息）",
                messages.size(), history.size());
        logger.info("开始调用 Ollama 模型流式接口...");

        StringBuilder finalContent = contentSink != null ? contentSink : new StringBuilder();

        chatModel.stream(new Prompt(messages))
                .doOnNext(response -> {
                    if (response.getResults() != null && !response.getResults().isEmpty()) {
                        var output = response.getResults().get(0).getOutput();
                        if (output != null) {
                            String content = output.getText();
                            if (content != null && !content.isEmpty()) {
                                finalContent.append(content);
                                callback.onContentChunk(content);
                            }
                        }
                    }
                })
                .doOnError(error -> {
                    logger.error("Ollama 流式调用失败", error);
                    callback.onError(new RuntimeException("Ollama 模型调用失败: " + error.getMessage(), error));
                })
                .doOnComplete(() -> {
                    logger.info("Ollama 模型流式响应完成，总内容长度: {}", finalContent.length());
                    callback.onComplete(finalContent.toString(), "");
                })
                .blockLast();
    }

    /**
     * 流式回调接口
     */
    public interface StreamCallback {
        void onSearchResults(List<VectorSearchService.SearchResult> results);
        void onReasoningChunk(String chunk);
        void onContentChunk(String chunk);
        void onComplete(String fullContent, String fullReasoning);
        void onError(Exception e);
    }
}
