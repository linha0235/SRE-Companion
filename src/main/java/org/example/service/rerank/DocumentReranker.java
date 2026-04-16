package org.example.service.rerank;

import org.example.service.VectorSearchService;

import java.util.List;

/**
 * 文档重排接口
 */
public interface DocumentReranker {

    /**
     * 对召回结果进行重排并返回最终结果
     *
     * @param query 用户查询
     * @param recalled 召回结果
     * @return 重排后的结果
     */
    List<VectorSearchService.SearchResult> rerank(String query, List<VectorSearchService.SearchResult> recalled);
}
