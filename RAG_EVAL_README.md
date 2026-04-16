# RAG 召回评测说明

本项目新增了一个轻量级召回评测 Runner，用于验证 `VectorSearchService` 的召回质量（含混合检索）。

## 数据集
- 默认数据集：`src/main/resources/eval/rag_recall_dataset.json`
- 字段说明：
  - `query`: 查询问题
  - `expectedSources`: 期望命中的文档文件名列表（支持多个）

## 真实文档样例
已新增 5 份运维文档（位于 `aiops-docs/`）：
- `k8s_pod_crashloop_troubleshooting.md`
- `mysql_replication_delay_playbook.md`
- `nginx_502_root_cause.md`
- `redis_memory_fragmentation_guide.md`
- `prometheus_alert_tuning_practice.md`

## 运行方式
1. DryRun（仅检查数据集格式）
2. 执行评测（可选先索引目录）

```powershell
Set-Location "D:\develop\IdeaProjects\itheima_web_project\sre-companion"
$env:JAVA_HOME="C:\Users\HP\.jdks\corretto-17.0.15"
$env:Path="$env:JAVA_HOME\bin;" + $env:Path

mvn -DskipTests compile
mvn org.codehaus.mojo:exec-maven-plugin:3.3.0:java "-Dexec.mainClass=org.example.eval.RagRecallEvalRunner" "-Dexec.args=--dataset=classpath:eval/rag_recall_dataset.json --topK=5 --dryRun=true"
mvn org.codehaus.mojo:exec-maven-plugin:3.3.0:java "-Dexec.mainClass=org.example.eval.RagRecallEvalRunner" "-Dexec.args=--dataset=classpath:eval/rag_recall_dataset.json --topK=5 --indexDir=./aiops-docs"
```

## 输出指标
- `HitRate@K`: 期望文档在 TopK 中被召回的比例
- `MRR@K`: 首次命中排名倒数的平均值

## 注意事项
- 评测依赖 Milvus 和向量化模型可用。
- `expectedSources` 建议填写文件名，评测会在返回 `metadata/content` 中做包含匹配。

