package org.example.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 混合检索配置
 */
@Getter
@Configuration
@ConfigurationProperties(prefix = "rag.hybrid")
public class RagHybridConfig {

    /**
     * 是否启用混合检索
     */
    private boolean enabled = true;

    /**
     * 向量语义分权重
     */
    private double vectorWeight = 0.7;

    /**
     * Lucene 关键词分权重
     */
    private double keywordWeight = 0.3;

    /**
     * Lucene 检索召回数量，<=0 时沿用 topK
     */
    private int luceneTopK = 10;

    /**
     * Lucene 索引路径
     */
    private String indexPath = "./data/lucene-index";

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setVectorWeight(double vectorWeight) {
        this.vectorWeight = vectorWeight;
    }

    public void setKeywordWeight(double keywordWeight) {
        this.keywordWeight = keywordWeight;
    }

    public void setLuceneTopK(int luceneTopK) {
        this.luceneTopK = luceneTopK;
    }

    public void setIndexPath(String indexPath) {
        this.indexPath = indexPath;
    }
}
