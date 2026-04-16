package org.example.service;

import org.example.config.LinuxLogMonitorConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 轻量 Linux 日志监控服务
 * 基于本地日志文件增量扫描 + 关键词规则触发告警
 */
@Service
public class LinuxLogMonitorService {

    private static final Logger logger = LoggerFactory.getLogger(LinuxLogMonitorService.class);

    private final LinuxLogMonitorConfig config;

    private final Map<String, Long> fileOffsets = new HashMap<>();
    private final Deque<LogAlert> recentAlerts = new ArrayDeque<>();

    public LinuxLogMonitorService(LinuxLogMonitorConfig config) {
        this.config = config;
    }

    @PostConstruct
    public void init() {
        if (!config.isEnabled()) {
            logger.info("Linux 日志监控未启用");
            return;
        }
        logger.info("Linux 日志监控已启用, files={}, interval={}ms", config.getFiles().size(), config.getScanIntervalMs());
    }

    @Scheduled(fixedDelayString = "#{@linuxLogMonitorConfig.scanIntervalMs}")
    public synchronized void scheduledScan() {
        if (!config.isEnabled()) {
            return;
        }
        for (String file : config.getFiles()) {
            scanFile(file);
        }
    }

    public synchronized MonitorStatus getStatus() {
        return new MonitorStatus(
                config.isEnabled(),
                List.copyOf(config.getFiles()),
                List.copyOf(config.getKeywords()),
                config.getScanIntervalMs(),
                recentAlerts.size(),
                Map.copyOf(fileOffsets)
        );
    }

    public synchronized ScanResult manualScan() {
        int before = recentAlerts.size();
        int scannedFiles = 0;
        for (String file : config.getFiles()) {
            if (scanFile(file)) {
                scannedFiles++;
            }
        }
        int created = recentAlerts.size() - before;
        return new ScanResult(scannedFiles, created, Instant.now().toEpochMilli());
    }

    public synchronized List<LogAlert> getRecentAlerts(int minutes, int limit) {
        long now = Instant.now().toEpochMilli();
        long cutoff = now - Math.max(1, minutes) * 60_000L;
        int safeLimit = Math.max(1, limit);

        return recentAlerts.stream()
                .filter(alert -> alert.timestamp() >= cutoff)
                .sorted(Comparator.comparingLong(LogAlert::timestamp).reversed())
                .limit(safeLimit)
                .toList();
    }

    public synchronized AlertSummary summarize(int minutes) {
        List<LogAlert> alerts = getRecentAlerts(minutes, Integer.MAX_VALUE);
        Map<String, Integer> byKeyword = new HashMap<>();
        Map<String, Integer> byFile = new HashMap<>();

        for (LogAlert alert : alerts) {
            byKeyword.merge(alert.keyword(), 1, Integer::sum);
            byFile.merge(alert.sourceFile(), 1, Integer::sum);
        }

        return new AlertSummary(alerts.size(), byKeyword, byFile, Instant.now().toEpochMilli());
    }

    private boolean scanFile(String file) {
        Path path = Path.of(file);
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return false;
        }

        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long fileLength = raf.length();
            long offset = fileOffsets.getOrDefault(file, -1L);

            if (offset < 0) {
                offset = estimateStartupOffset(path, config.getStartupTailLines());
            }
            if (offset > fileLength) {
                offset = 0L;
            }

            raf.seek(offset);

            String line;
            while ((line = raf.readLine()) != null) {
                processLine(file, line);
            }

            fileOffsets.put(file, raf.getFilePointer());
            return true;
        } catch (Exception e) {
            logger.warn("扫描日志文件失败: {}, err={}", file, e.getMessage());
            return false;
        }
    }

    private long estimateStartupOffset(Path path, int tailLines) {
        if (tailLines <= 0) {
            return 0L;
        }

        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long pointer = raf.length() - 1;
            int lines = 0;
            while (pointer > 0 && lines < tailLines) {
                raf.seek(pointer);
                if (raf.readByte() == '\n') {
                    lines++;
                }
                pointer--;
            }
            return Math.max(0, pointer);
        } catch (IOException e) {
            return 0L;
        }
    }

    private void processLine(String sourceFile, String line) {
        if (line == null || line.isBlank()) {
            return;
        }

        String lower = line.toLowerCase(Locale.ROOT);
        for (String keyword : config.getKeywords()) {
            if (keyword == null || keyword.isBlank()) {
                continue;
            }
            String normalized = keyword.toLowerCase(Locale.ROOT);
            if (lower.contains(normalized)) {
                LogAlert alert = new LogAlert(Instant.now().toEpochMilli(), sourceFile, normalized, line.trim());
                addAlert(alert);
            }
        }
    }

    private void addAlert(LogAlert alert) {
        recentAlerts.addLast(alert);
        while (recentAlerts.size() > Math.max(10, config.getMaxAlerts())) {
            recentAlerts.removeFirst();
        }
    }

    public record LogAlert(long timestamp, String sourceFile, String keyword, String line) {
    }

    public record MonitorStatus(
            boolean enabled,
            List<String> files,
            List<String> keywords,
            long scanIntervalMs,
            int cachedAlerts,
            Map<String, Long> fileOffsets
    ) {
    }

    public record ScanResult(int scannedFiles, int newAlerts, long scanAt) {
    }

    public record AlertSummary(int total, Map<String, Integer> byKeyword, Map<String, Integer> byFile, long generatedAt) {
    }
}
