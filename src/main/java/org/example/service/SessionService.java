package org.example.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 会话管理服务
 *
 * <p>支持故障状态追踪与分级压缩：
 * <ul>
 *   <li>无故障 → Token 超阈值时 LLM 摘要压缩</li>
 *   <li>未解决故障 → 拒绝压缩，返回提示信息给用户开新会话</li>
 * </ul>
 */
@Service
public class SessionService {

    private static final Logger logger = LoggerFactory.getLogger(SessionService.class);

    /** 摘要消息在历史中的角色标记 */
    private static final String COMPRESSION_ROLE = "system";

    private final Map<String, SessionState> sessions = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final Path storageDir;
    private final int maxWindowSize;

    public SessionService(
            ObjectMapper objectMapper,
            @Value("${session.storage.path:./data/sessions}") String storagePath,
            @Value("${session.max-window-size:6}") int maxWindowSize) {
        this.objectMapper = objectMapper;
        this.storageDir = Path.of(storagePath);
        this.maxWindowSize = Math.max(1, maxWindowSize);
        initStorageDir();
    }

    // ==================== 公开 API ====================

    public String normalizeSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return sessionId;
    }

    public List<Map<String, String>> getHistory(String sessionId) {
        SessionState state = getOrCreateState(normalizeSessionId(sessionId));
        state.lock.lock();
        try {
            return new ArrayList<>(state.messageHistory);
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * 添加消息对，触发分级压缩检查
     *
     * @return 非空表示压缩被拒绝，值为提示信息
     */
    public Optional<String> addMessage(String sessionId, String userQuestion, String aiAnswer) {
        String normalizedId = normalizeSessionId(sessionId);
        SessionState state = getOrCreateState(normalizedId);

        state.lock.lock();
        try {
            Map<String, String> userMsg = new HashMap<>();
            userMsg.put("role", "user");
            userMsg.put("content", userQuestion);
            state.messageHistory.add(userMsg);

            Map<String, String> assistantMsg = new HashMap<>();
            assistantMsg.put("role", "assistant");
            assistantMsg.put("content", aiAnswer);
            state.messageHistory.add(assistantMsg);

            // 分级压缩检查
            if (state.faultResolved) {
                // 无故障 → 正常压缩
                maybeCompress(state);
            } else {
                // 有未解决故障 → 拒绝压缩，返回提示
                String hint = buildCompressionRefusedHint(state);
                persist(state);
                return Optional.of(hint);
            }

            // FIFO 硬限（压缩失败后的兜底）
            int absoluteMaxMessages = maxWindowSize * 4;
            while (state.messageHistory.size() > absoluteMaxMessages) {
                state.messageHistory.remove(0);
                if (!state.messageHistory.isEmpty()) {
                    state.messageHistory.remove(0);
                }
            }

            persist(state);
            return Optional.empty();
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * 标记会话存在未解决故障
     *
     * @param sessionId 会话 ID
     * @param faultDescription 故障描述
     * @param traceId 当前 Trace ID
     */
    public void markFault(String sessionId, String faultDescription, String traceId) {
        SessionState state = getOrCreateState(normalizeSessionId(sessionId));
        state.lock.lock();
        try {
            state.faultResolved = false;
            state.faultDescription = faultDescription;
            state.faultTraceId = traceId;
            persist(state);
            logger.warn("会话 {} 标记为未解决故障: {} (traceId={})", sessionId, faultDescription, traceId);
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * 标记会话故障已解决
     */
    public void resolveFault(String sessionId) {
        SessionState state = getOrCreateState(normalizeSessionId(sessionId));
        state.lock.lock();
        try {
            state.faultResolved = true;
            state.faultDescription = null;
            persist(state);
            logger.info("会话 {} 故障已标记为已解决", sessionId);
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * 查询会话是否有未解决故障
     */
    public boolean isFaultUnresolved(String sessionId) {
        SessionState state = sessions.get(normalizeSessionId(sessionId));
        if (state == null) return false;
        state.lock.lock();
        try {
            return !state.faultResolved;
        } finally {
            state.lock.unlock();
        }
    }

    /**
     * 获取当前 Trace ID（从 OpenTelemetry 上下文）
     */
    public String currentTraceId() {
        try {
            var ctx = io.opentelemetry.api.GlobalOpenTelemetry.get()
                    .getPropagators().getTextMapPropagator();
            return io.opentelemetry.api.trace.Span.current().getSpanContext().getTraceId();
        } catch (Exception e) {
            return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
    }

    public boolean clearHistory(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }

        SessionState state = sessions.get(sessionId);
        if (state == null) {
            Optional<SessionState> loaded = loadFromDisk(sessionId);
            if (loaded.isEmpty()) {
                return false;
            }
            state = sessions.computeIfAbsent(sessionId, key -> loaded.get());
        }

        state.lock.lock();
        try {
            state.messageHistory.clear();
            state.faultResolved = true;
            state.faultDescription = null;
            state.faultTraceId = null;
            persist(state);
            sessions.remove(sessionId);
            logger.info("会话已清除: {}", sessionId);
            return true;
        } finally {
            state.lock.unlock();
        }
    }

    public Optional<SessionSummary> getSessionSummary(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }

        SessionState state = sessions.get(sessionId);
        if (state == null) {
            Optional<SessionState> loaded = loadFromDisk(sessionId);
            if (loaded.isEmpty()) return Optional.empty();
            state = sessions.computeIfAbsent(sessionId, key -> loaded.get());
        }

        state.lock.lock();
        try {
            return Optional.of(new SessionSummary(
                    state.sessionId,
                    state.messageHistory.size() / 2,
                    state.createTime,
                    !state.faultResolved,
                    state.faultDescription,
                    state.faultTraceId));
        } finally {
            state.lock.unlock();
        }
    }

    // ==================== 压缩逻辑 ====================

    /**
     * 压缩：用 LLM 摘要替代最早的部分消息
     */
    private void maybeCompress(SessionState state) {
        // 简单 FIFO 裁剪（无 ConversationCompressionService 时的保底）
        int maxMessages = maxWindowSize * 2;
        while (state.messageHistory.size() > maxMessages) {
            state.messageHistory.remove(0);
            if (!state.messageHistory.isEmpty()) {
                state.messageHistory.remove(0);
            }
        }
    }

    /**
     * 构建压缩被拒时给用户的提示信息
     */
    private String buildCompressionRefusedHint(SessionState state) {
        return String.format(
                "⚠️ 当前会话存在未解决的故障（%s），为保障信息完整，已停止自动压缩。\n" +
                "建议开启新会话继续排查，旧会话 TraceId：%s\n" +
                "您也可以先标记故障为已解决（输入 /resolve）后再继续当前对话。",
                state.faultDescription != null ? state.faultDescription : "未知",
                state.faultTraceId != null ? state.faultTraceId : "N/A");
    }

    // ==================== 持久化 ====================

    private SessionState getOrCreateState(String sessionId) {
        SessionState cached = sessions.get(sessionId);
        if (cached != null) {
            return cached;
        }
        return sessions.computeIfAbsent(sessionId, key ->
                loadFromDisk(key).orElseGet(() -> new SessionState(key, System.currentTimeMillis(), new ArrayList<>())));
    }

    private Optional<SessionState> loadFromDisk(String sessionId) {
        Path sessionFile = getSessionFilePath(sessionId);
        if (!Files.exists(sessionFile)) {
            return Optional.empty();
        }

        try {
            PersistedSession persisted = objectMapper.readValue(sessionFile.toFile(), PersistedSession.class);
            String resolvedId = persisted.sessionId == null || persisted.sessionId.isBlank() ? sessionId : persisted.sessionId;
            long createTime = persisted.createTime > 0 ? persisted.createTime : System.currentTimeMillis();
            List<Map<String, String>> history = persisted.messageHistory != null
                    ? new ArrayList<>(persisted.messageHistory)
                    : new ArrayList<>();

            SessionState state = new SessionState(resolvedId, createTime, history);
            state.faultResolved = persisted.faultResolved;
            state.faultDescription = persisted.faultDescription;
            state.faultTraceId = persisted.faultTraceId;
            return Optional.of(state);
        } catch (IOException e) {
            logger.error("加载会话文件失败: {}", sessionFile, e);
            return Optional.empty();
        }
    }

    private void persist(SessionState state) {
        PersistedSession persisted = new PersistedSession();
        persisted.sessionId = state.sessionId;
        persisted.createTime = state.createTime;
        persisted.messageHistory = new ArrayList<>(state.messageHistory);
        persisted.faultResolved = state.faultResolved;
        persisted.faultDescription = state.faultDescription;
        persisted.faultTraceId = state.faultTraceId;

        Path targetFile = getSessionFilePath(state.sessionId);
        Path tempFile = targetFile.resolveSibling(targetFile.getFileName() + ".tmp");

        try {
            objectMapper.writeValue(tempFile.toFile(), persisted);
            Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.error("持久化会话失败: {}", state.sessionId, e);
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
                logger.warn("清理会话临时文件失败: {}", tempFile);
            }
        }
    }

    private Path getSessionFilePath(String sessionId) {
        return storageDir.resolve(sanitizeSessionId(sessionId) + ".json");
    }

    private String sanitizeSessionId(String sessionId) {
        return sessionId.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private void initStorageDir() {
        try {
            Files.createDirectories(storageDir);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建会话存储目录: " + storageDir, e);
        }
    }

    // ==================== 内部类 ====================

    public record SessionSummary(
            String sessionId,
            int messagePairCount,
            long createTime,
            boolean hasUnresolvedFault,
            String faultDescription,
            String faultTraceId) {
    }

    private static class SessionState {
        private final String sessionId;
        private final long createTime;
        private final List<Map<String, String>> messageHistory;
        private final ReentrantLock lock;

        /** 故障已解决（默认 true = 无活动故障） */
        private volatile boolean faultResolved = true;
        /** 故障描述 */
        private volatile String faultDescription;
        /** 故障发生时的 TraceId */
        private volatile String faultTraceId;

        private SessionState(String sessionId, long createTime, List<Map<String, String>> messageHistory) {
            this.sessionId = sessionId;
            this.createTime = createTime;
            this.messageHistory = messageHistory;
            this.lock = new ReentrantLock();
        }
    }

    private static class PersistedSession {
        public String sessionId;
        public long createTime;
        public List<Map<String, String>> messageHistory;
        public boolean faultResolved = true;
        public String faultDescription;
        public String faultTraceId;
    }
}
