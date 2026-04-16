package org.example.service;

import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.SearchResults;
import io.milvus.param.R;
import io.milvus.param.dml.SearchParam;
import io.milvus.response.SearchResultsWrapper;
import lombok.Getter;
import lombok.Setter;
import org.example.config.RagHybridConfig;
import org.example.constant.MilvusConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 向量搜索服务
 * 负责从 Milvus 中搜索相似向量
 */
@Service
public class VectorSearchService {

    private static final Logger logger = LoggerFactory.getLogger(VectorSearchService.class);

    @Autowired
    private MilvusServiceClient milvusClient;

    @Autowired
    private VectorEmbeddingService embeddingService;

    @Autowired
    private LuceneSearchService luceneSearchService;

    @Autowired
    private RagHybridConfig hybridConfig;

    /**
     * 搜索相似文档
     * 
     * @param query 查询文本
     * @param topK 返回最相似的K个结果
     * @return 搜索结果列表
     */
    public List<SearchResult> searchSimilarDocuments(String query, int topK) {
        try {
            logger.info("开始搜索相似文档, 查询: {}, topK: {}", query, topK);

            List<SearchResult> vectorResults = doVectorSearch(query, topK);
            if (!hybridConfig.isEnabled()) {
                logger.info("混合检索已关闭，返回向量检索结果: {} 条", vectorResults.size());
                return vectorResults;
            }

            int luceneTopK = hybridConfig.getLuceneTopK() > 0 ? hybridConfig.getLuceneTopK() : topK;
            List<LuceneSearchService.KeywordSearchResult> keywordResults = luceneSearchService.search(query, luceneTopK);
            List<SearchResult> hybridResults = mergeHybrid(vectorResults, keywordResults, topK);

            logger.info("混合检索完成, vector={}, keyword={}, final={}",
                    vectorResults.size(), keywordResults.size(), hybridResults.size());
            return hybridResults;

        } catch (Exception e) {
            logger.error("搜索相似文档失败", e);
            throw new RuntimeException("搜索失败: " + e.getMessage(), e);
        }
    }

    private List<SearchResult> doVectorSearch(String query, int topK) {
        // 1. 将查询文本向量化
        List<Float> queryVector = embeddingService.generateQueryVector(query);
        logger.debug("查询向量生成成功, 维度: {}", queryVector.size());

        // 2. 构建搜索参数
        SearchParam searchParam = SearchParam.newBuilder()
                .withCollectionName(MilvusConstants.MILVUS_COLLECTION_NAME)
                .withVectorFieldName("vector")
                .withVectors(Collections.singletonList(queryVector))
                .withTopK(topK)
                .withMetricType(io.milvus.param.MetricType.L2)
                .withOutFields(List.of("id", "content", "metadata"))
                .withParams("{\"nprobe\":10}")
                .build();

        // 3. 执行搜索
        R<SearchResults> searchResponse = milvusClient.search(searchParam);

        if (searchResponse.getStatus() != 0) {
            throw new RuntimeException("向量搜索失败: " + searchResponse.getMessage());
        }

        // 4. 解析搜索结果
        SearchResultsWrapper wrapper = new SearchResultsWrapper(searchResponse.getData().getResults());
        List<SearchResult> results = new ArrayList<>();

        for (int i = 0; i < wrapper.getRowRecords(0).size(); i++) {
            SearchResult result = new SearchResult();
            result.setId((String) wrapper.getIDScore(0).get(i).get("id"));
            result.setContent((String) wrapper.getFieldData("content", 0).get(i));
            result.setScore(wrapper.getIDScore(0).get(i).getScore());

            Object metadataObj = wrapper.getFieldData("metadata", 0).get(i);
            if (metadataObj != null) {
                result.setMetadata(metadataObj.toString());
            }

            results.add(result);
        }
        return results;
    }

    private List<SearchResult> mergeHybrid(List<SearchResult> vectorResults,
                                           List<LuceneSearchService.KeywordSearchResult> keywordResults,
                                           int finalTopK) {
        Map<String, HybridCandidate> candidates = new HashMap<>();

        for (SearchResult vectorResult : vectorResults) {
            HybridCandidate candidate = candidates.computeIfAbsent(vectorResult.getId(), key -> new HybridCandidate());
            candidate.id = vectorResult.getId();
            candidate.content = vectorResult.getContent();
            candidate.metadata = vectorResult.getMetadata();
            candidate.vectorSimilarity = toSimilarity(vectorResult.getScore());
        }

        float maxKeywordScore = 0.0f;
        for (LuceneSearchService.KeywordSearchResult keywordResult : keywordResults) {
            if (keywordResult.score() > maxKeywordScore) {
                maxKeywordScore = keywordResult.score();
            }
        }

        for (LuceneSearchService.KeywordSearchResult keywordResult : keywordResults) {
            HybridCandidate candidate = candidates.computeIfAbsent(keywordResult.id(), key -> new HybridCandidate());
            candidate.id = keywordResult.id();
            if (candidate.content == null || candidate.content.isBlank()) {
                candidate.content = keywordResult.content();
            }
            if (candidate.metadata == null || candidate.metadata.isBlank()) {
                candidate.metadata = String.format("{\"_source\":\"%s\",\"chunkIndex\":%d}",
                        safeJsonValue(keywordResult.source()), keywordResult.chunkIndex());
            }
            candidate.keywordScore = maxKeywordScore > 0 ? keywordResult.score() / maxKeywordScore : 0.0f;
        }

        double vectorWeight = Math.max(0.0d, hybridConfig.getVectorWeight());
        double keywordWeight = Math.max(0.0d, hybridConfig.getKeywordWeight());
        double total = vectorWeight + keywordWeight;
        if (total <= 0.0d) {
            vectorWeight = 1.0d;
            keywordWeight = 0.0d;
            total = 1.0d;
        }

        List<SearchResult> merged = new ArrayList<>();
        for (HybridCandidate candidate : candidates.values()) {
            float fusedScore = (float) ((candidate.vectorSimilarity * vectorWeight + candidate.keywordScore * keywordWeight) / total);

            SearchResult result = new SearchResult();
            result.setId(candidate.id);
            result.setContent(candidate.content);
            result.setMetadata(candidate.metadata);
            result.setScore(fusedScore);
            merged.add(result);
        }

        merged.sort(Comparator.comparingDouble(SearchResult::getScore).reversed());
        if (merged.size() > finalTopK) {
            return new ArrayList<>(merged.subList(0, finalTopK));
        }
        return merged;
    }

    private static float toSimilarity(float vectorDistance) {
        return (float) (1.0d / (1.0d + Math.max(0.0d, vectorDistance)));
    }

    private static String safeJsonValue(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static class HybridCandidate {
        private String id;
        private String content;
        private String metadata;
        private float vectorSimilarity;
        private float keywordScore;
    }

    /**
     * 搜索结果类
     */
    @Setter
    @Getter
    public static class SearchResult {
        private String id;
        private String content;
        private float score;
        private String metadata;

    }
}
