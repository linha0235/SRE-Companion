package org.example.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/**
 * Linux 日志监控配置
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "linux.log-monitor")
public class LinuxLogMonitorConfig {

    /**
     * 总开关
     */
    private boolean enabled = false;

    /**
     * 扫描间隔（毫秒）
     */
    private long scanIntervalMs = 10000L;

    /**
     * 告警缓存上限
     */
    private int maxAlerts = 200;

    /**
     * 启动时回看行数（避免首次全量扫描）
     */
    private int startupTailLines = 300;

    /**
     * 监控日志文件列表
     */
    private List<String> files = new ArrayList<>(List.of(
            "/var/log/syslog",
            "/var/log/messages",
            "/var/log/auth.log",
            "/var/log/kern.log"
    ));

    /**
     * 关键词规则（不区分大小写）
     */
    private List<String> keywords = new ArrayList<>(List.of(
            "error",
            "failed",
            "panic",
            "oom",
            "out of memory",
            "segfault",
            "denied",
            "critical"
    ));
}

