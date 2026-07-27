package org.example.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 向量嵌入服务
 * 使用 Ollama 本地 Embedding 模型（bge-m3）
 */
@Service
public class VectorEmbeddingService {

    private static final Logger logger = LoggerFactory.getLogger(VectorEmbeddingService.class);

    @Value("${ollama.base-url:http://localhost:11434}")
    private String ollamaBaseUrl;

    @Value("${ollama.embedding-model:bge-m3:latest}")
    private String embeddingModelName;

    private OllamaEmbeddingModel embeddingModel;

    @PostConstruct
    public void init() {
        OllamaApi ollamaApi = OllamaApi.builder()
                .baseUrl(ollamaBaseUrl)
                .build();
        embeddingModel = OllamaEmbeddingModel.builder()
                .ollamaApi(ollamaApi)
                .options(OllamaEmbeddingOptions.builder()
                        .model(embeddingModelName)
                        .build())
                .build();
        logger.info("Ollama Embedding 服务初始化完成，baseUrl: {}, model: {}", ollamaBaseUrl, embeddingModelName);
    }

    /**
     * 生成向量嵌入
     */
    public List<Float> generateEmbedding(String content) {
        try {
            if (content == null || content.trim().isEmpty()) {
                logger.warn("内容为空，无法生成向量");
                throw new IllegalArgumentException("内容不能为空");
            }

            logger.debug("开始生成向量嵌入, 内容长度: {} 字符", content.length());

            EmbeddingRequest request = new EmbeddingRequest(
                    Collections.singletonList(content),
                    OllamaEmbeddingOptions.builder().model(embeddingModelName).build());

            EmbeddingResponse response = embeddingModel.call(request);
            List<Embedding> embeddings = response.getResults();

            if (embeddings.isEmpty()) {
                throw new RuntimeException("Ollama Embedding API 返回空结果");
            }

            float[] vector = embeddings.get(0).getOutput();
            List<Float> floatEmbedding = new ArrayList<>(vector.length);
            for (float v : vector) {
                floatEmbedding.add(v);
            }

            logger.info("成功生成向量嵌入, 内容长度: {} 字符, 向量维度: {}",
                    content.length(), floatEmbedding.size());

            return floatEmbedding;

        } catch (Exception e) {
            logger.error("生成向量嵌入失败, 内容长度: {}", content != null ? content.length() : 0, e);
            throw new RuntimeException("生成向量嵌入失败: " + e.getMessage(), e);
        }
    }

    /**
     * 批量生成向量嵌入
     */
    public List<List<Float>> generateEmbeddings(List<String> contents) {
        try {
            if (contents == null || contents.isEmpty()) {
                logger.warn("内容列表为空，无法生成向量");
                return Collections.emptyList();
            }

            logger.info("开始批量生成向量嵌入, 数量: {}", contents.size());

            EmbeddingRequest request = new EmbeddingRequest(
                    contents,
                    OllamaEmbeddingOptions.builder().model(embeddingModelName).build());

            EmbeddingResponse response = embeddingModel.call(request);
            List<Embedding> results = response.getResults();

            if (results.isEmpty()) {
                throw new RuntimeException("Ollama Embedding API 返回空结果");
            }

            List<List<Float>> embeddings = new ArrayList<>();
            for (Embedding item : results) {
                float[] vector = item.getOutput();
                List<Float> embedding = new ArrayList<>(vector.length);
                for (float v : vector) {
                    embedding.add(v);
                }
                embeddings.add(embedding);
            }

            logger.info("成功批量生成向量嵌入, 数量: {}, 维度: {}",
                    embeddings.size(),
                    embeddings.isEmpty() ? 0 : embeddings.get(0).size());

            return embeddings;

        } catch (Exception e) {
            logger.error("批量生成向量嵌入失败", e);
            throw new RuntimeException("批量生成向量嵌入失败: " + e.getMessage(), e);
        }
    }

    /**
     * 生成查询向量
     */
    public List<Float> generateQueryVector(String query) {
        return generateEmbedding(query);
    }

    /**
     * 计算两个向量的余弦相似度
     */
    public float calculateCosineSimilarity(List<Float> vector1, List<Float> vector2) {
        if (vector1.size() != vector2.size()) {
            throw new IllegalArgumentException("向量维度不匹配");
        }

        float dotProduct = 0.0f;
        float norm1 = 0.0f;
        float norm2 = 0.0f;

        for (int i = 0; i < vector1.size(); i++) {
            dotProduct += vector1.get(i) * vector2.get(i);
            norm1 += vector1.get(i) * vector1.get(i);
            norm2 += vector2.get(i) * vector2.get(i);
        }

        return dotProduct / (float) (Math.sqrt(norm1) * Math.sqrt(norm2));
    }
}
