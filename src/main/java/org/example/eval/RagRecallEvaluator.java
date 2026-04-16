package org.example.eval;

import org.example.service.VectorSearchService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RAG 召回评测器。
 */
public class RagRecallEvaluator {

    private final VectorSearchService vectorSearchService;

    public RagRecallEvaluator(VectorSearchService vectorSearchService) {
        this.vectorSearchService = vectorSearchService;
    }

    public EvalReport evaluate(List<QueryCase> cases, int topK) {
        int total = cases.size();
        int hit = 0;
        double mrrSum = 0.0d;
        List<String> failed = new ArrayList<>();

        for (QueryCase queryCase : cases) {
            List<VectorSearchService.SearchResult> results = vectorSearchService.searchSimilarDocuments(queryCase.query(), topK);
            int rank = firstMatchedRank(results, queryCase.expectedSources());

            if (rank > 0) {
                hit++;
                mrrSum += 1.0d / rank;
            } else {
                failed.add(String.format(Locale.ROOT,
                        "query=%s | expected=%s | top1=%s",
                        queryCase.query(),
                        queryCase.expectedSources(),
                        results.isEmpty() ? "<empty>" : safeBrief(results.get(0))));
            }
        }

        double hitRate = total == 0 ? 0.0d : ((double) hit / total);
        double mrr = total == 0 ? 0.0d : (mrrSum / total);
        return new EvalReport(total, hitRate, mrr, failed);
    }

    private static int firstMatchedRank(List<VectorSearchService.SearchResult> results, List<String> expectedSources) {
        if (results == null || results.isEmpty() || expectedSources == null || expectedSources.isEmpty()) {
            return 0;
        }

        for (int i = 0; i < results.size(); i++) {
            VectorSearchService.SearchResult result = results.get(i);
            String metadata = normalize(result.getMetadata());
            String content = normalize(result.getContent());
            for (String expected : expectedSources) {
                String key = normalize(expected);
                if (!key.isBlank() && (metadata.contains(key) || content.contains(key))) {
                    return i + 1;
                }
            }
        }
        return 0;
    }

    private static String safeBrief(VectorSearchService.SearchResult result) {
        String metadata = result.getMetadata();
        if (metadata != null && !metadata.isBlank()) {
            return metadata;
        }
        String content = result.getContent();
        if (content == null) {
            return "<null>";
        }
        return content.length() > 80 ? content.substring(0, 80) + "..." : content;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    public record QueryCase(String query, List<String> expectedSources) {
    }

    public static class QueryCaseJson {
        public String query;
        public List<String> expectedSources;
    }

    public record EvalReport(int total, double hitRateAtK, double mrrAtK, List<String> failedDetails) {
    }
}
