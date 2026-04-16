package org.example.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * RAG 召回重排配置
 */
@Getter
@Configuration
@ConfigurationProperties(prefix = "rag.rerank")
public class RagRerankConfig {

    /**
     * 是否启用召回重排
     */
    private boolean enabled = true;

    /**
     * 重排后保留结果数量，<=0 表示沿用召回数量
     */
    private int topN = 3;

    /**
     * 向量相似度权重
     */
    private double vectorWeight = 0.7;

    /**
     * 关键词覆盖率权重
     */
    private double keywordWeight = 0.3;

    /**
     * 过滤阈值，综合分低于此值的文档会被过滤
     */
    private double minScore = 0.0;

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setTopN(int topN) {
        this.topN = topN;
    }

    public void setVectorWeight(double vectorWeight) {
        this.vectorWeight = vectorWeight;
    }

    public void setKeywordWeight(double keywordWeight) {
        this.keywordWeight = keywordWeight;
    }

    public void setMinScore(double minScore) {
        this.minScore = minScore;
    }
}
