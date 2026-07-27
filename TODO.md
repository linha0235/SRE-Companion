# TODO

> 基于 Deep Research（2026-06-22）制定的优化规划

---

## 🥇 P0 - Spring AI 2.0.0 GA 升级 + Advisor 链 + Token 优化

> 框架发布 10 天内完成技术调研与迁移规划

- [x] Spring AI 2.0.0 GA 依赖升级（BOM + Jackson 3 迁移）
- [x] 工具调用重构：ChatModel → ChatClient + ToolCallingAdvisor
- [x] AiOpsService 迁移：Alibaba Agent Framework → Advisor 链
- [x] ToolSearchToolCallingAdvisor 集成（渐进式工具发现，34-64% Token 节省）
- [x] MCP 注解迁移（`@McpTool` 替代 `@Tool`）

**参考**：[docs/features/FEATURE_SPRING_AI_2_UPGRADE.md](docs/features/FEATURE_SPRING_AI_2_UPGRADE.md)

---

## 🥈 P1 - Agentic RAG 多跳检索与自检机制

> 从"检索-生成"到"思考-检索-验证-生成"

- [x] 失败重检索（检索评分不足时自动重试 + LLM 查询扩写）
- [x] 查询分解（复杂问题自动拆分为多个子查询，多路检索聚合）
- [x] 工具路由检索（LLM 自主决定数据源）
- [x] 自检草稿（回答生成后自我验证事实性，默认关闭）
- [x] 5 维质量指标：Retrieval Score / AvgScore / Retrieve Count / Duration / Latency

**参考**：[docs/features/FEATURE_AGENTIC_RAG.md](docs/features/FEATURE_AGENTIC_RAG.md)

---

## 🥉 P2 - 全链路 AI Agent 可观测性（OpenTelemetry + Langfuse）

> 让 Agent 每一次决策都有迹可循

- [x] 添加 micrometer-tracing-bridge-otel + opentelemetry-exporter-otlp 依赖
- [x] OTel + Langfuse 配置（application.yml）
- [x] Langfuse + PostgreSQL Docker Compose 部署
- [x] Agent 决策轨迹可视化（Decision Path Tracing / @Observed 注解）
- [x] Token 用量统计 + Prompt 版本管理（Langfuse 自动采集）

**参考**：[docs/features/FEATURE_OBSERVABILITY.md](docs/features/FEATURE_OBSERVABILITY.md)

---

## 📋 相关文档

| 文档 | 说明 |
|------|------|
| [docs/deep-research-report.md](docs/deep-research-report.md) | 完整深度调研报告 |
| [OPTIMIZATION_ROADMAP.md](OPTIMIZATION_ROADMAP.md) | 分阶段优化路线图 |
| [FEATURE_SPRING_AI_2_UPGRADE.md](docs/features/FEATURE_SPRING_AI_2_UPGRADE.md) | Spring AI 2.0.0 升级详解 |
| [FEATURE_MCP_INTEGRATION.md](docs/features/FEATURE_MCP_INTEGRATION.md) | MCP 协议双向集成 |
| [FEATURE_AGENTIC_RAG.md](docs/features/FEATURE_AGENTIC_RAG.md) | Agentic RAG 5 种模式 |
| [FEATURE_OBSERVABILITY.md](docs/features/FEATURE_OBSERVABILITY.md) | Agent 可观测性 |
| [FEATURE_VECTORDB_OPTIMIZATION.md](docs/features/FEATURE_VECTORDB_OPTIMIZATION.md) | Milvus HNSW 索引优化 |
