package org.example.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.Main;
import org.example.service.VectorIndexService;
import org.example.service.VectorSearchService;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * RAG 召回评测 Runner。
 *
 * 用法示例：
 * --dataset=classpath:eval/rag_recall_dataset.json --topK=5 --dryRun=true
 * --dataset=classpath:eval/rag_recall_dataset.json --topK=5 --indexDir=./aiops-docs
 */
public class RagRecallEvalRunner {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static void main(String[] args) {
        Map<String, String> argMap = parseArgs(args);
        String dataset = argMap.getOrDefault("dataset", "classpath:eval/rag_recall_dataset.json");
        int topK = parseInt(argMap.getOrDefault("topK", "5"), 5);
        boolean dryRun = Boolean.parseBoolean(argMap.getOrDefault("dryRun", "false"));
        String indexDir = argMap.get("indexDir");

        try {
            List<RagRecallEvaluator.QueryCase> cases = loadDataset(dataset);
            if (cases.isEmpty()) {
                System.err.println("评测数据为空，请检查: " + dataset);
                System.exit(2);
                return;
            }

            if (dryRun) {
                printDryRun(cases, topK, dataset);
                return;
            }

            runEvaluation(cases, topK, indexDir);
        } catch (Exception e) {
            System.err.println("执行 RAG 召回评测失败: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void runEvaluation(List<RagRecallEvaluator.QueryCase> cases, int topK, String indexDir) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Main.class)
                .web(WebApplicationType.NONE)
                .run()) {

            if (indexDir != null && !indexDir.isBlank()) {
                VectorIndexService indexService = context.getBean(VectorIndexService.class);
                VectorIndexService.IndexingResult indexingResult = indexService.indexDirectory(indexDir);
                System.out.printf(Locale.ROOT,
                        "索引完成: total=%d, success=%d, fail=%d, durationMs=%d%n",
                        indexingResult.getTotalFiles(),
                        indexingResult.getSuccessCount(),
                        indexingResult.getFailCount(),
                        indexingResult.getDurationMs());
            }

            VectorSearchService searchService = context.getBean(VectorSearchService.class);
            RagRecallEvaluator evaluator = new RagRecallEvaluator(searchService);
            RagRecallEvaluator.EvalReport report = evaluator.evaluate(cases, topK);
            printReport(report, topK);
        }
    }

    private static void printDryRun(List<RagRecallEvaluator.QueryCase> cases, int topK, String dataset) {
        System.out.println("RAG 召回评测 DryRun 成功。");
        System.out.println("dataset: " + dataset);
        System.out.println("topK: " + topK);
        System.out.println("caseCount: " + cases.size());
        for (int i = 0; i < Math.min(3, cases.size()); i++) {
            RagRecallEvaluator.QueryCase c = cases.get(i);
            System.out.printf(Locale.ROOT, "- #%d query=%s expected=%s%n", i + 1, c.query(), c.expectedSources());
        }
    }

    private static void printReport(RagRecallEvaluator.EvalReport report, int topK) {
        System.out.println("\n===== RAG Recall Evaluation =====");
        System.out.printf(Locale.ROOT, "TopK: %d%n", topK);
        System.out.printf(Locale.ROOT, "Case Count: %d%n", report.total());
        System.out.printf(Locale.ROOT, "HitRate@%d: %.4f%n", topK, report.hitRateAtK());
        System.out.printf(Locale.ROOT, "MRR@%d: %.4f%n", topK, report.mrrAtK());
        System.out.println("\n-- Failed Cases --");
        if (report.failedDetails().isEmpty()) {
            System.out.println("None");
        } else {
            for (String line : report.failedDetails()) {
                System.out.println(line);
            }
        }
    }

    private static List<RagRecallEvaluator.QueryCase> loadDataset(String dataset) throws IOException {
        try (InputStream inputStream = openDatasetStream(dataset)) {
            List<RagRecallEvaluator.QueryCaseJson> raw = OBJECT_MAPPER.readValue(
                    inputStream,
                    new TypeReference<>() {
                    }
            );

            List<RagRecallEvaluator.QueryCase> result = new ArrayList<>();
            for (RagRecallEvaluator.QueryCaseJson item : raw) {
                if (item.query == null || item.query.isBlank()) {
                    continue;
                }
                List<String> expected = item.expectedSources == null ? List.of() : item.expectedSources;
                result.add(new RagRecallEvaluator.QueryCase(item.query, expected));
            }
            return result;
        }
    }

    private static InputStream openDatasetStream(String dataset) throws IOException {
        if (dataset.startsWith("classpath:")) {
            String path = dataset.substring("classpath:".length());
            return new ClassPathResource(path).getInputStream();
        }

        Path path = Path.of(dataset).normalize();
        if (!Files.exists(path)) {
            throw new IOException("数据集文件不存在: " + path);
        }
        return Files.newInputStream(path);
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new LinkedHashMap<>();
        Arrays.stream(args).forEach(arg -> {
            if (arg == null || arg.isBlank()) {
                return;
            }
            String normalized = arg.startsWith("--") ? arg.substring(2) : arg;
            int idx = normalized.indexOf('=');
            if (idx > 0 && idx < normalized.length() - 1) {
                map.put(normalized.substring(0, idx), normalized.substring(idx + 1));
            }
        });
        return map;
    }

    private static int parseInt(String value, int defaultValue) {
        try {
            return Integer.parseInt(value);
        } catch (Exception e) {
            return defaultValue;
        }
    }
}
