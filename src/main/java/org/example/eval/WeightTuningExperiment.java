package org.example.eval;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.Main;
import org.example.config.RagHybridConfig;
import org.example.config.RagRerankConfig;
import org.example.service.VectorSearchService;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 混合检索权重调优实验
 *
 * <p>遍历不同的 vector:keyword 权重组合，用 RagRecallEvaluator 评测 HitRate@K 和 MRR，
 * 找出当前知识库下的最优配比。
 *
 * <p>用法：直接运行 main 方法
 */
public class WeightTuningExperiment {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        // 加载评测数据集
        List<RagRecallEvaluator.QueryCase> cases = loadDataset();
        System.out.println("评测数据集加载完成，共 " + cases.size() + " 条\n");

        // 待测试的权重组合：vectorWeight : keywordWeight
        double[][] ratios = {
            {1.0, 0.0},  // 纯向量
            {0.9, 0.1},
            {0.8, 0.2},
            {0.7, 0.3},  // 当前默认
            {0.6, 0.4},
            {0.5, 0.5},  // 等权
            {0.4, 0.6},
            {0.3, 0.7},
            {0.2, 0.8},
            {0.1, 0.9},
            {0.0, 1.0},  // 纯关键词
        };

        int topK = 5;

        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Main.class)
                .web(WebApplicationType.NONE)
                .run("--spring.devtools.restart.enabled=false",
                     "--spring.autoconfigure.exclude=" +
                     "org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration," +
                     "org.springframework.ai.mcp.server.common.autoconfigure.annotations.McpServerAnnotationScannerAutoConfiguration," +
                     "org.springframework.ai.mcp.server.common.autoconfigure.annotations.McpServerSpecificationFactoryAutoConfiguration")) {

            RagHybridConfig hybridConfig = context.getBean(RagHybridConfig.class);
            RagRerankConfig rerankConfig = context.getBean(RagRerankConfig.class);
            VectorSearchService searchService = context.getBean(VectorSearchService.class);

            System.out.println("===== 混合检索权重调优实验 =====");
            System.out.printf("%-18s %-12s %-12s %-10s%n", "Vector:Keyword", "HitRate@5", "MRR@5", "Failed");
            System.out.println("----------------------------------------------------------");

            double bestHitRate = 0;
            double bestMRR = 0;
            String bestRatio = "";

            for (double[] ratio : ratios) {
                double vw = ratio[0];
                double kw = ratio[1];

                // 更新 hybrid 检索权重
                hybridConfig.setVectorWeight(vw);
                hybridConfig.setKeywordWeight(kw);
                // 同步更新 rerank 权重（保持一致）
                rerankConfig.setVectorWeight(vw);
                rerankConfig.setKeywordWeight(kw);

                // 执行评测
                RagRecallEvaluator evaluator = new RagRecallEvaluator(searchService);
                RagRecallEvaluator.EvalReport report = evaluator.evaluate(cases, topK);

                String label = String.format("%.1f : %.1f", vw, kw);
                int failedCount = report.failedDetails().size();

                System.out.printf("%-18s %-12s %-12s %-10s%n",
                        label,
                        String.format("%.2f%%", report.hitRateAtK() * 100),
                        String.format("%.4f", report.mrrAtK()),
                        failedCount);

                if (report.hitRateAtK() > bestHitRate) {
                    bestHitRate = report.hitRateAtK();
                    bestMRR = report.mrrAtK();
                    bestRatio = label;
                }
            }

            System.out.println("\n======= 结论 =======");
            System.out.printf("最优权重配比: %s%n", bestRatio);
            System.out.printf("最优 HitRate@%d: %.2f%%%n", topK, bestHitRate * 100);
            System.out.printf("最优 MRR@%d: %.4f%n", topK, bestMRR);
        }
    }

    private static List<RagRecallEvaluator.QueryCase> loadDataset() throws Exception {
        try (InputStream is = new ClassPathResource("eval/rag_recall_dataset.json").getInputStream()) {
            List<RagRecallEvaluator.QueryCaseJson> raw = MAPPER.readValue(is, new TypeReference<>() {});
            List<RagRecallEvaluator.QueryCase> result = new ArrayList<>();
            for (RagRecallEvaluator.QueryCaseJson item : raw) {
                if (item.query != null && !item.query.isBlank()) {
                    result.add(new RagRecallEvaluator.QueryCase(
                            item.query,
                            item.expectedSources == null ? List.of() : item.expectedSources));
                }
            }
            return result;
        }
    }
}
