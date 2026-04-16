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

@Service
public class SessionService {

    private static final Logger logger = LoggerFactory.getLogger(SessionService.class);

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

    public void addMessage(String sessionId, String userQuestion, String aiAnswer) {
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

            int maxMessages = maxWindowSize * 2;
            while (state.messageHistory.size() > maxMessages) {
                state.messageHistory.remove(0);
                if (!state.messageHistory.isEmpty()) {
                    state.messageHistory.remove(0);
                }
            }

            persist(state);
        } finally {
            state.lock.unlock();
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
            persist(state);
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
            if (loaded.isEmpty()) {
                return Optional.empty();
            }
            state = sessions.computeIfAbsent(sessionId, key -> loaded.get());
        }

        state.lock.lock();
        try {
            return Optional.of(new SessionSummary(state.sessionId, state.messageHistory.size() / 2, state.createTime));
        } finally {
            state.lock.unlock();
        }
    }

    private SessionState getOrCreateState(String sessionId) {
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
            return Optional.of(new SessionState(resolvedId, createTime, history));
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

    public record SessionSummary(String sessionId, int messagePairCount, long createTime) {
    }

    private static class SessionState {
        private final String sessionId;
        private final long createTime;
        private final List<Map<String, String>> messageHistory;
        private final ReentrantLock lock;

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
    }
}
