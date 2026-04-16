package org.example.service;

import jakarta.annotation.PreDestroy;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.example.config.RagHybridConfig;
import org.example.dto.DocumentChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Lucene 关键词检索服务
 */
@Service
public class LuceneSearchService {

    private static final Logger logger = LoggerFactory.getLogger(LuceneSearchService.class);

    private final Analyzer analyzer = new StandardAnalyzer();
    private final Directory directory;

    public LuceneSearchService(RagHybridConfig hybridConfig) {
        try {
            Path indexPath = Path.of(hybridConfig.getIndexPath()).normalize();
            Files.createDirectories(indexPath);
            this.directory = FSDirectory.open(indexPath);
            logger.info("Lucene 索引目录初始化完成: {}", indexPath);
        } catch (IOException e) {
            throw new IllegalStateException("初始化 Lucene 索引目录失败", e);
        }
    }

    public synchronized void replaceFileChunks(String source, List<ChunkIndexDoc> docs) {
        try (IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(analyzer))) {
            writer.deleteDocuments(new Term("source", source));

            for (ChunkIndexDoc chunkDoc : docs) {
                Document doc = new Document();
                doc.add(new StringField("id", chunkDoc.id(), Field.Store.YES));
                doc.add(new StringField("source", source, Field.Store.YES));
                doc.add(new StoredField("chunkIndex", chunkDoc.chunkIndex()));
                doc.add(new TextField("content", chunkDoc.content(), Field.Store.YES));
                writer.addDocument(doc);
            }
            writer.commit();
        } catch (Exception e) {
            throw new RuntimeException("更新 Lucene 索引失败: " + source, e);
        }
    }

    public synchronized List<KeywordSearchResult> search(String queryText, int topK) {
        int size = Math.max(1, topK);
        List<KeywordSearchResult> results = new ArrayList<>();

        try {
            if (!DirectoryReader.indexExists(directory)) {
                return results;
            }

            try (DirectoryReader reader = DirectoryReader.open(directory)) {
                IndexSearcher searcher = new IndexSearcher(reader);
                QueryParser parser = new QueryParser("content", analyzer);
                Query query = parser.parse(QueryParser.escape(queryText));

                TopDocs topDocs = searcher.search(query, size);
                for (ScoreDoc scoreDoc : topDocs.scoreDocs) {
                    Document doc = searcher.doc(scoreDoc.doc);
                    results.add(new KeywordSearchResult(
                            doc.get("id"),
                            doc.get("content"),
                            doc.get("source"),
                            readChunkIndex(doc),
                            scoreDoc.score
                    ));
                }
            }
        } catch (Exception e) {
            logger.warn("Lucene 搜索失败，返回空结果: {}", e.getMessage());
        }

        return results;
    }

    private static int readChunkIndex(Document doc) {
        try {
            return doc.getField("chunkIndex").numericValue().intValue();
        } catch (Exception ignored) {
            return 0;
        }
    }

    @PreDestroy
    public void close() {
        try {
            directory.close();
        } catch (IOException e) {
            logger.warn("关闭 Lucene Directory 失败", e);
        }
    }

    public static ChunkIndexDoc fromChunk(String id, DocumentChunk chunk) {
        return new ChunkIndexDoc(id, chunk.getChunkIndex(), chunk.getContent());
    }

    public record ChunkIndexDoc(String id, int chunkIndex, String content) {
    }

    public record KeywordSearchResult(String id, String content, String source, int chunkIndex, float score) {
    }
}
