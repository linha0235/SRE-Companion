package org.example.controller;

import org.example.service.LinuxLogMonitorService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Linux 日志监控接口
 */
@RestController
@RequestMapping("/api/log-monitor")
public class LinuxLogMonitorController {

    private final LinuxLogMonitorService monitorService;

    public LinuxLogMonitorController(LinuxLogMonitorService monitorService) {
        this.monitorService = monitorService;
    }

    @GetMapping("/status")
    public ResponseEntity<?> status() {
        return ResponseEntity.ok(monitorService.getStatus());
    }

    @PostMapping("/scan")
    public ResponseEntity<?> scanNow() {
        return ResponseEntity.ok(monitorService.manualScan());
    }

    @GetMapping("/alerts")
    public ResponseEntity<?> alerts(
            @RequestParam(defaultValue = "30") int minutes,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(Map.of(
                "summary", monitorService.summarize(minutes),
                "alerts", monitorService.getRecentAlerts(minutes, limit)
        ));
    }
}

