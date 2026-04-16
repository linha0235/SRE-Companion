package org.example.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * 意图识别配置
 */
@Getter
@Configuration
@ConfigurationProperties(prefix = "intent")
public class IntentConfig {

    /**
     * 是否启用意图识别
     */
    private boolean enabled = true;

    /**
     * 是否记录识别日志
     */
    private boolean logRecognition = true;

    private List<String> aiOpsKeywords = new ArrayList<>(List.of(
            "告警分析", "根因", "故障分析", "运维报告", "排障", "故障定位"
    ));

    private List<String> logKeywords = new ArrayList<>(List.of(
            "日志", "log", "cls", "错误堆栈", "异常日志"
    ));

    private List<String> metricsKeywords = new ArrayList<>(List.of(
            "prometheus", "指标", "监控", "告警", "cpu", "内存", "磁盘", "响应时间"
    ));

    private List<String> docsKeywords = new ArrayList<>(List.of(
            "文档", "知识库", "流程", "最佳实践", "sop", "手册", "规范"
    ));

    private List<String> timeKeywords = new ArrayList<>(List.of(
            "几点", "时间", "日期", "今天几号", "当前时间"
    ));

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void setLogRecognition(boolean logRecognition) {
        this.logRecognition = logRecognition;
    }

    public void setAiOpsKeywords(List<String> aiOpsKeywords) {
        this.aiOpsKeywords = aiOpsKeywords;
    }

    public void setLogKeywords(List<String> logKeywords) {
        this.logKeywords = logKeywords;
    }

    public void setMetricsKeywords(List<String> metricsKeywords) {
        this.metricsKeywords = metricsKeywords;
    }

    public void setDocsKeywords(List<String> docsKeywords) {
        this.docsKeywords = docsKeywords;
    }

    public void setTimeKeywords(List<String> timeKeywords) {
        this.timeKeywords = timeKeywords;
    }
}
