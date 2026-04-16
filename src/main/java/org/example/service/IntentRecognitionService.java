package org.example.service;

import org.example.config.IntentConfig;
import org.example.dto.IntentType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * 规则优先的意图识别服务
 */
@Service
public class IntentRecognitionService {

    private static final Logger logger = LoggerFactory.getLogger(IntentRecognitionService.class);

    private final IntentConfig intentConfig;

    public IntentRecognitionService(IntentConfig intentConfig) {
        this.intentConfig = intentConfig;
    }

    public IntentResult recognize(String question) {
        if (question == null || question.isBlank()) {
            return new IntentResult(IntentType.GENERAL_CHAT, 0.2, "empty-question");
        }

        if (!intentConfig.isEnabled()) {
            return new IntentResult(IntentType.GENERAL_CHAT, 0.5, "disabled");
        }

        String text = question.toLowerCase(Locale.ROOT);

        IntentResult result = firstHit(text,
                new Rule(IntentType.AIOPS_ANALYSIS, intentConfig.getAiOpsKeywords(), 0.95, "aiops-keyword"),
                new Rule(IntentType.LOG_QUERY, intentConfig.getLogKeywords(), 0.90, "log-keyword"),
                new Rule(IntentType.METRICS_QUERY, intentConfig.getMetricsKeywords(), 0.88, "metrics-keyword"),
                new Rule(IntentType.DOCS_QUERY, intentConfig.getDocsKeywords(), 0.85, "docs-keyword"),
                new Rule(IntentType.TIME_QUERY, intentConfig.getTimeKeywords(), 0.80, "time-keyword")
        );

        if (intentConfig.isLogRecognition()) {
            logger.info("意图识别结果 - intent: {}, confidence: {}, strategy: {}, question: {}",
                    result.intentType(), result.confidence(), result.strategy(), question);
        }

        return result;
    }

    @SafeVarargs
    private static IntentResult firstHit(String text, Rule... rules) {
        for (Rule rule : rules) {
            if (containsAny(text, rule.keywords())) {
                return new IntentResult(rule.intentType(), rule.confidence(), rule.strategy());
            }
        }
        return new IntentResult(IntentType.GENERAL_CHAT, 0.60, "fallback");
    }

    private static boolean containsAny(String text, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return false;
        }
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isBlank() && text.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    public record IntentResult(IntentType intentType, double confidence, String strategy) {
    }

    private record Rule(IntentType intentType, List<String> keywords, double confidence, String strategy) {
    }
}
