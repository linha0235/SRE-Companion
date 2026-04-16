package org.example.service.rerank;

import org.example.config.RagRerankConfig;
import org.example.service.VectorSearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 基于向量分数 + 关键词覆盖率的轻量重排器
 */
@Service
public class WeightedScoreReranker implements DocumentReranker {

    private static final Logger logger = LoggerFactory.getLogger(WeightedScoreReranker.class);
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^\\p{L}\\p{N}]+");

    private final RagRerankConfig rerankConfig;

    public WeightedScoreReranker(RagRerankConfig rerankConfig) {
        this.rerankConfig = rerankConfig;
    }

    @Override
    public List<VectorSearchService.SearchResult> rerank(String query, List<VectorSearchService.SearchResult> recalled) {
        if (recalled == null || recalled.isEmpty()) {
            return List.of();
        }

        if (!rerankConfig.isEnabled()) {
            return truncate(recalled, rerankConfig.getTopN());
        }

        double vectorWeight = Math.max(0.0, rerankConfig.getVectorWeight());
        double keywordWeight = Math.max(0.0, rerankConfig.getKeywordWeight());
        double totalWeight = vectorWeight + keywordWeight;
        if (totalWeight <= 0.0) {
            vectorWeight = 1.0;
            keywordWeight = 0.0;
            totalWeight = 1.0;
        }

        Set<String> queryTokens = tokenize(query);
        List<ScoredResult> scored = new ArrayList<>(recalled.size());

        for (VectorSearchService.SearchResult result : recalled) {
            double vectorScore = toSimilarity(result.getScore());
            double keywordScore = keywordCoverage(queryTokens, result.getContent());
            double fusedScore = ((vectorScore * vectorWeight) + (keywordScore * keywordWeight)) / totalWeight;

            if (fusedScore >= rerankConfig.getMinScore()) {
                scored.add(new ScoredResult(result, fusedScore));
            }
        }

        scored.sort(Comparator.comparingDouble(ScoredResult::score).reversed());

        int topN = resolveTopN(scored.size(), rerankConfig.getTopN());
        List<VectorSearchService.SearchResult> finalResults = new ArrayList<>(topN);
        for (int i = 0; i < topN; i++) {
            finalResults.add(scored.get(i).result());
        }

        logger.debug("召回重排完成: recalled={}, reranked={}, topN={}", recalled.size(), finalResults.size(), topN);
        return finalResults;
    }

    private static double toSimilarity(float distanceScore) {
        if (distanceScore >= 0.0f && distanceScore <= 1.0f) {
            // 混合检索场景下 score 已是归一化相似度
            return distanceScore;
        }
        // Milvus L2 距离通常是“越小越相似”，这里转换为 [0,1] 相似度
        return 1.0d / (1.0d + Math.max(0.0d, distanceScore));
    }

    private static double keywordCoverage(Set<String> queryTokens, String content) {
        if (queryTokens.isEmpty() || content == null || content.isBlank()) {
            return 0.0d;
        }

        Set<String> contentTokens = tokenize(content);
        if (contentTokens.isEmpty()) {
            return 0.0d;
        }

        int hit = 0;
        for (String token : queryTokens) {
            if (contentTokens.contains(token)) {
                hit++;
            }
        }
        return (double) hit / queryTokens.size();
    }

    private static Set<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }

        String[] parts = TOKEN_SPLIT.split(text.toLowerCase(Locale.ROOT));
        Set<String> tokens = new HashSet<>();
        for (String part : parts) {
            if (part != null && !part.isBlank() && part.length() > 1) {
                tokens.add(part);
            }
        }
        return tokens;
    }

    private static List<VectorSearchService.SearchResult> truncate(List<VectorSearchService.SearchResult> recalled, int topN) {
        int n = resolveTopN(recalled.size(), topN);
        return new ArrayList<>(recalled.subList(0, n));
    }

    private static int resolveTopN(int size, int topN) {
        if (topN <= 0) {
            return size;
        }
        return Math.min(size, topN);
    }

    private record ScoredResult(VectorSearchService.SearchResult result, double score) {
    }
}
