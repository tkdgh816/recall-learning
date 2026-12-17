package com.recall.meeting.application;

import com.recall.study.application.StudyAccessReader;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
@EnableScheduling
public class StudyEventRegistry {
    private record Client(long userId, Instant until, SseEmitter out) {}
    private final Map<Long, Set<Client>> rooms = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final StudyAccessReader access;
    private final Clock clock;
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(512), Thread.ofPlatform().name("meeting-notifications").factory());

    public StudyEventRegistry(StudyAccessReader access, Clock clock) {
        this.access = access;
        this.clock = clock;
    }

    // 구독을 열기 전 회원 조회의 DB 연결을 짧은 트랜잭션 안에서 반환한다.
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public SseEmitter subscribe(long study, long user, Instant until) throws IOException {
        access.requireMember(user, study);
        long ttl = Math.max(1, Duration.between(clock.instant(), until).toMillis());
        var out = new SseEmitter(ttl);
        var client = new Client(user, until, out);
        Runnable cleanup = () -> remove(study, client);
        out.onCompletion(cleanup);
        out.onTimeout(cleanup);
        out.onError(error -> cleanup.run());
        rooms.compute(study, (key, value) -> {
            if (value == null) value = ConcurrentHashMap.newKeySet();
            value.add(client);
            return value;
        });
        try {
            out.send(SseEmitter.event().name("ready").data("connected"));
        } catch (IOException | RuntimeException e) {
            cleanup.run();
            throw e;
        }
        return out;
    }

    private void remove(long study, Client client) {
        rooms.computeIfPresent(study, (key, clients) -> {
            clients.remove(client);
            return clients.isEmpty() ? null : clients;
        });
    }

    public int connected() {
        return rooms.values().stream().mapToInt(Set::size).sum();
    }

    @TransactionalEventListener
    public void committed(MeetingEvent event) {
        if (!rooms.containsKey(event.studyId())) return;
        try {
            sender.execute(() -> broadcast(event.studyId(), event));
        } catch (RejectedExecutionException overload) {
            // 느린 연결 때문에 대기열이 찬 경우 재연결 시 전체 상태를 다시 읽게 한다.
            disconnect(event.studyId());
        }
    }

    @Scheduled(fixedDelayString = "${events.pulse-ms:15000}")
    public void heartbeat() {
        rooms.keySet().forEach(study -> broadcast(study, null));
    }

    private void broadcast(long study, MeetingEvent event) {
        var clients = rooms.get(study);
        if (clients == null) return;
        Set<Long> members;
        try {
            members = new HashSet<>(access.activeMemberIds(study));
        } catch (RuntimeException unavailable) {
            disconnect(study);
            return;
        }
        String id = Long.toString(sequence.incrementAndGet());
        for (var c : clients) {
            if (!clock.instant().isBefore(c.until) || !members.contains(c.userId)) {
                remove(study, c);
                c.out.complete();
                continue;
            }
            try {
                if (event == null) c.out.send(SseEmitter.event().comment("ping"));
                else c.out.send(SseEmitter.event().id(id).name("meeting").data(event));
            } catch (IOException | RuntimeException error) {
                remove(study,c);
            }
        }
    }

    public void disconnect(long study) {
        var clients = rooms.remove(study);
        if (clients != null) clients.forEach(c -> c.out.complete());
    }

    @PreDestroy
    public void stop() {
        sender.shutdownNow();
        rooms.keySet().forEach(this::disconnect);
    }
}
