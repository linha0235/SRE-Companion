package org.example.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.service.LinuxLogMonitorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Linux 日志监控工具
 * 提供给 Agent 查询本机日志异常摘要
 */
@Component
public class LinuxLogMonitorTools {

    private static final Logger logger = LoggerFactory.getLogger(LinuxLogMonitorTools.class);

    private final LinuxLogMonitorService monitorService;
    private final ObjectMapper objectMapper;

    public LinuxLogMonitorTools(LinuxLogMonitorService monitorService, ObjectMapper objectMapper) {
        this.monitorService = monitorService;
        this.objectMapper = objectMapper;
    }

    @McpTool(description = "Get linux log monitor status, watched files, keyword rules and cache state.")
    public String getLinuxLogMonitorStatus() {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(monitorService.getStatus());
        } catch (Exception e) {
            logger.error("序列化监控状态失败", e);
            return "{\"success\":false,\"message\":\"serialize status failed\"}";
        }
    }

    @McpTool(description = "Query recent linux log alerts by keyword matching. Use this for lightweight incident triage.")
    public String queryLinuxLogAlerts(
            @McpToolParam(description = "Lookback window in minutes. Default 30.") Integer minutes,
            @McpToolParam(description = "Max records. Default 20.") Integer limit) {
        int safeMinutes = minutes == null ? 30 : Math.max(1, minutes);
        int safeLimit = limit == null ? 20 : Math.max(1, limit);

        try {
            var alerts = monitorService.getRecentAlerts(safeMinutes, safeLimit);
            var summary = monitorService.summarize(safeMinutes);
            var response = new LinuxLogAlertsResponse(true, safeMinutes, safeLimit, summary, alerts);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(response);
        } catch (Exception e) {
            logger.error("查询 Linux 日志告警失败", e);
            return "{\"success\":false,\"message\":\"query linux log alerts failed\"}";
        }
    }

    public record LinuxLogAlertsResponse(
            boolean success,
            int minutes,
            int limit,
            LinuxLogMonitorService.AlertSummary summary,
            java.util.List<LinuxLogMonitorService.LogAlert> alerts
    ) {
    }
}

