package com.example.chagok.parking_stream;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.branch.repository.BranchRepository;
import com.example.chagok.config.jwt.LoginUser;

/** 회원에게 공개 가능한 지점 ID와 재조회 신호만 전송합니다. 관리자 알림과 연결을 공유하지 않습니다. */
@Service
public class ParkingStreamService {
    private final BranchRepository branches;
    private final TaskExecutor executor;
    private final long timeoutMs;
    private final Object lock = new Object();
    private final Map<Long, Set<Connection>> connections = new HashMap<>();

    public ParkingStreamService(BranchRepository branches,
            @Qualifier("parkingStreamExecutor") TaskExecutor executor,
            @Value("${app.parking.sse-timeout-ms:1800000}") long timeoutMs) {
        this.branches = branches;
        this.executor = executor;
        this.timeoutMs = timeoutMs;
    }

    // DB 조회는 연결을 만들기 전에 끝냅니다. 열린 SSE 동안 DB 트랜잭션을 유지하지 않습니다.
    public SseEmitter subscribe(LoginUser user, Long branchId) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
        if (!user.isMember()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "회원만 구독할 수 있습니다.");
        if (branchId == null || branchId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "유효한 branchId가 필요합니다.");
        }
        if (!branches.existsById(branchId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "지점을 찾을 수 없습니다.");
        }
        var connection = new Connection(user.id(), branchId, createEmitter());
        synchronized (lock) {
            long count = connections.values().stream().flatMap(Set::stream)
                    .filter(c -> c.memberId == user.id()).count();
            if (count >= 3) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "실시간 연결 수를 초과했습니다.");
            }
            connections.computeIfAbsent(branchId, ignored -> new HashSet<>()).add(connection);
        }
        connection.emitter.onCompletion(() -> remove(connection));
        connection.emitter.onTimeout(() -> close(connection));
        connection.emitter.onError(error -> close(connection));
        schedule(connection);
        return connection.emitter;
    }

    protected SseEmitter createEmitter() {
        return new SseEmitter(timeoutMs);
    }

    public void changed(long branchId) {
        for (var connection : targets(branchId)) {
            connection.changed.set(true);
            schedule(connection);
        }
    }

    @Scheduled(fixedDelay = 15000, scheduler = "parkingHeartbeatScheduler")
    public void heartbeat() {
        for (var connection : targets(null)) {
            connection.ping.set(true);
            schedule(connection);
        }
    }

    private List<Connection> targets(Long branchId) {
        synchronized (lock) {
            return branchId == null
                    ? connections.values().stream().flatMap(Set::stream).toList()
                    : List.copyOf(connections.getOrDefault(branchId, Set.of()));
        }
    }

    private void schedule(Connection connection) {
        if (connection.closed.get() || !connection.sending.compareAndSet(false, true)) return;
        try {
            executor.execute(() -> send(connection));
        } catch (TaskRejectedException failure) {
            connection.sending.set(false);
            // 저장 요청 스레드를 막지 않습니다. 클라이언트는 재연결 후 현재 상태를 조회합니다.
            close(connection);
        }
    }

    private void send(Connection connection) {
        try {
            if (connection.initial.getAndSet(false) && !connection.closed.get()) {
                connection.emitter.send(SseEmitter.event().name("connect").data(new Signal(connection.branchId)));
            }
            while (!connection.closed.get()) {
                boolean changed = connection.changed.getAndSet(false);
                boolean ping = connection.ping.getAndSet(false);
                if (!changed && !ping) return;
                if (changed) {
                    connection.emitter.send(SseEmitter.event().name("parking-changed")
                            .data(new Signal(connection.branchId)));
                } else {
                    connection.emitter.send(SseEmitter.event().comment("ping"));
                }
            }
        } catch (IOException | RuntimeException failure) {
            close(connection);
        } finally {
            connection.sending.set(false);
            if (connection.changed.get() || connection.ping.get()) schedule(connection);
        }
    }

    private void remove(Connection connection) {
        connection.closed.set(true);
        synchronized (lock) {
            var branchConnections = connections.get(connection.branchId);
            if (branchConnections != null) {
                branchConnections.remove(connection);
                if (branchConnections.isEmpty()) connections.remove(connection.branchId);
            }
        }
    }

    private void close(Connection connection) {
        if (connection.closed.getAndSet(true)) return;
        remove(connection);
        connection.emitter.complete();
    }

    @PreDestroy
    public void shutdown() {
        targets(null).forEach(this::close);
    }

    public record Signal(long branchId) {}

    private static final class Connection {
        final long memberId;
        final long branchId;
        final SseEmitter emitter;
        final AtomicBoolean initial = new AtomicBoolean(true);
        final AtomicBoolean changed = new AtomicBoolean();
        final AtomicBoolean ping = new AtomicBoolean();
        final AtomicBoolean sending = new AtomicBoolean();
        final AtomicBoolean closed = new AtomicBoolean();

        Connection(long memberId, long branchId, SseEmitter emitter) {
            this.memberId = memberId;
            this.branchId = branchId;
            this.emitter = emitter;
        }
    }
}
