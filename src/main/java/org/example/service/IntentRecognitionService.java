package org.example.service;

import jakarta.annotation.PostConstruct;
import org.example.dto.IntentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 BERT embedding（bge-m3）的语义意图识别
 *
 * <p>为每类意图定义若干条代表性示例句子，启动时生成全部示例的 embedding
 * 并计算类别质心。运行时将用户问题 embedding 与各类别质心做余弦相似度，
 * 取最相似类别作为识别结果。
 *
 * <p>相比关键词首次匹配，可正确处理近义表达（如"查一下报错"→ LOG_QUERY
 * 而非因不含"日志"二字而走 METRICS_QUERY）。
 */
@Service
public class IntentRecognitionService {

    private static final Logger logger = LoggerFactory.getLogger(IntentRecognitionService.class);

    /** 相似度低于此阈值时视为"不确定"，走 GENERAL_CHAT 兜底 */
    private static final double CONFIDENCE_THRESHOLD = 0.65;

    @Autowired
    private VectorEmbeddingService embeddingService;

    /** 各类别示例句子 */
    private static final Map<IntentType, List<String>> EXAMPLES = new LinkedHashMap<>();
    static {
        EXAMPLES.put(IntentType.TIME_QUERY, List.of(
                "现在几点了", "今天几月几号", "当前时间是什么",
                "现在几点钟", "告诉我今天的日期", "北京时间"
        ));
        EXAMPLES.put(IntentType.DOCS_QUERY, List.of(
                "怎么排查CPU高负载", "处理内存泄漏的步骤", "找一下nginx配置文档",
                "K8s Pod CrashLoopBackOff 怎么处理", "MySQL主从延迟排查方法",
                "磁盘满了怎么办", "502错误原因分析", "如何优化Redis内存碎片"
        ));
        EXAMPLES.put(IntentType.METRICS_QUERY, List.of(
                "看看有哪些告警", "查询Prometheus指标", "当前CPU使用率是多少",
                "有没有正在触发的告警", "检查一下监控状态", "最近有哪些报警"
        ));
        EXAMPLES.put(IntentType.LOG_QUERY, List.of(
                "查一下最近日志", "看看错误堆栈", "查询应用日志",
                "搜索一下报错信息", "查看异常日志", "查一查错误记录"
        ));
        EXAMPLES.put(IntentType.AIOPS_ANALYSIS, List.of(
                "分析一下这个告警", "做根因分析", "生成运维报告",
                "排查一下故障原因", "自动诊断一下", "分析系统异常原因"
        ));
        EXAMPLES.put(IntentType.GENERAL_CHAT, List.of(
                "你好", "你是谁", "介绍一下自己", "你能做什么",
                "谢谢", "再见", "帮我查一下资料"
        ));
    }

    /** 各类别质心 embedding（启动时计算） */
    private final Map<IntentType, List<Float>> centroids = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        logger.info("开始计算意图识别类别质心...");
        for (var entry : EXAMPLES.entrySet()) {
            IntentType type = entry.getKey();
            List<String> examples = entry.getValue();
            try {
                centroids.put(type, computeCentroid(examples));
                logger.info("  类别 {} 质心计算完成（{} 条样本）", type, examples.size());
            } catch (Exception e) {
                logger.warn("  类别 {} 质心计算失败: {}", type, e.getMessage());
            }
        }
        logger.info("意图识别初始化完成，共 {} 个类别", centroids.size());
    }

    /**
     * 识别意图
     *
     * @param question 用户问题
     * @return 识别结果（含意图类型 + 置信度）
     */
    public IntentResult recognize(String question) {
        if (question == null || question.isBlank()) {
            return new IntentResult(IntentType.GENERAL_CHAT, 0.2, "empty-input");
        }

        if (centroids.isEmpty()) {
            logger.warn("质心未初始化，降级为 GENERAL_CHAT");
            return new IntentResult(IntentType.GENERAL_CHAT, 0.3, "centroid-unavailable");
        }

        try {
            // 生成用户问题的 embedding
            List<Float> queryVector = embeddingService.generateEmbedding(question);

            // 计算与每个类别质心的余弦相似度
            IntentType bestType = IntentType.GENERAL_CHAT;
            double bestSimilarity = -1;
            String bestDebug = "";

            for (var entry : centroids.entrySet()) {
                IntentType type = entry.getKey();
                List<Float> centroid = entry.getValue();
                double similarity = cosineSimilarity(queryVector, centroid);

                if (similarity > bestSimilarity) {
                    bestSimilarity = similarity;
                    bestType = type;
                    bestDebug = String.format("%s(%.4f)", type, similarity);
                }
            }

            // 置信度过低 → 兜底
            if (bestSimilarity < CONFIDENCE_THRESHOLD) {
                logger.info("意图置信度 {:.4f} 低于阈值 {}，降级为 GENERAL_CHAT",
                        bestSimilarity, CONFIDENCE_THRESHOLD);
                return new IntentResult(IntentType.GENERAL_CHAT, bestSimilarity, "low-confidence:" + bestDebug);
            }

            double confidence = Math.min(0.99, bestSimilarity);
            logger.info("意图识别结果 - intent: {}, confidence: {:.4f}, question: {}",
                    bestType, confidence, question);

            return new IntentResult(bestType, confidence, "embedding-sim");

        } catch (Exception e) {
            logger.error("意图识别失败，降级为 GENERAL_CHAT", e);
            return new IntentResult(IntentType.GENERAL_CHAT, 0.3, "error:" + e.getMessage());
        }
    }

    /**
     * 计算一组句子的平均 embedding（质心）
     */
    private List<Float> computeCentroid(List<String> sentences) {
        List<List<Float>> vectors = embeddingService.generateEmbeddings(sentences);
        if (vectors.isEmpty()) return Collections.emptyList();

        int dim = vectors.get(0).size();
        List<Float> centroid = new ArrayList<>(Collections.nCopies(dim, 0.0f));

        for (List<Float> vec : vectors) {
            for (int i = 0; i < dim; i++) {
                centroid.set(i, centroid.get(i) + vec.get(i));
            }
        }
        // 平均
        for (int i = 0; i < dim; i++) {
            centroid.set(i, centroid.get(i) / vectors.size());
        }
        return centroid;
    }

    /**
     * 余弦相似度
     */
    private double cosineSimilarity(List<Float> a, List<Float> b) {
        if (a == null || b == null || a.size() != b.size()) return 0;
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.size(); i++) {
            dot += a.get(i) * b.get(i);
            normA += a.get(i) * a.get(i);
            normB += b.get(i) * b.get(i);
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0 ? 0 : dot / denom;
    }

    public record IntentResult(IntentType intentType, double confidence, String strategy) {
    }
}
