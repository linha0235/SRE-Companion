# Linux Log Monitor (Lightweight MVP)

## Goal

Provide a low-cost Linux log monitoring capability based on local log files.

## What It Does

- Incremental scan of configured Linux log files
- Keyword-based anomaly detection
- In-memory alert cache and summary
- REST APIs for status, manual scan, and alert query
- Agent tool integration for AIOps diagnosis

## Config

```yaml
linux:
  log-monitor:
    enabled: false
    scan-interval-ms: 10000
    max-alerts: 200
    startup-tail-lines: 300
    files:
      - /var/log/syslog
      - /var/log/messages
      - /var/log/auth.log
      - /var/log/kern.log
    keywords:
      - error
      - failed
      - panic
      - oom
      - out of memory
      - segfault
      - denied
      - critical
```

## API

- `GET /api/log-monitor/status`
- `POST /api/log-monitor/scan`
- `GET /api/log-monitor/alerts?minutes=30&limit=50`

## Quick Validation

1. Set `linux.log-monitor.enabled=true`.
2. Point `files` to real Linux log files.
3. Trigger or append a line containing `error`/`failed`.
4. Call `/api/log-monitor/alerts` and verify alerts are returned.

## Notes

- This is an MVP for single-node/local file logs.
- For production at scale, consider log pipeline backends (Loki/ELK/CLS) and use this as fallback.

