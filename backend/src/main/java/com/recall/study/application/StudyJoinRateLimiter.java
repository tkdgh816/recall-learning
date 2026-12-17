package com.recall.study.application;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.TimeMeter;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class StudyJoinRateLimiter {
    public enum Policy { NONE, FIXED, GREEDY, EXPIRING }
    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);
    private final ConcurrentHashMap<Long, State> users = new ConcurrentHashMap<>();
    private final Policy policy;
    private final TimeMeter timer;
    private final Bandwidth limit;
    private final int capacity;

    @Autowired
    public StudyJoinRateLimiter(@Value("${join.policy:EXPIRING}") Policy policy, @Value("${join.per-minute:5}") int capacity) {
        this(policy, capacity, TimeMeter.SYSTEM_NANOTIME);
    }

    public StudyJoinRateLimiter(Policy policy, int capacity, TimeMeter timer) {
        this.policy = policy;
        this.capacity = capacity;
        this.timer = timer;
        this.limit = Bandwidth.builder().capacity(capacity).refillGreedy(capacity, Duration.ofMinutes(1)).build();
    }

    /** 허용하면 0, 거절하면 올림한 대기 초를 반환한다. 같은 사용자의 검사와 제거는 원자적으로 수행한다. */
    public long retryAfterSeconds(long user) {
        if (policy == Policy.NONE) return 0;
        long[] wait = {0};
        users.compute(user, (key, existing) -> {
            var state = existing == null ? new State() : existing;
            long now = timer.currentTimeNanos();
            state.last = now;
            if (policy == Policy.FIXED) {
                long window = Math.floorDiv(now, MINUTE);
                if (window != state.window) {
                    state.window = window;
                    state.used = 0;
                }
                if (state.used < capacity) state.used++;
                else wait[0] = MINUTE - Math.floorMod(now, MINUTE);
            } else {
                var probe = state.bucket.tryConsumeAndReturnRemaining(1);
                if (!probe.isConsumed()) wait[0] = probe.getNanosToWaitForRefill();
            }
            return state;
        });
        return Math.ceilDiv(wait[0], 1_000_000_000L);
    }

    @Scheduled(fixedDelay = 60000)
    public void sweep() {
        if (policy == Policy.EXPIRING) {
            users.forEach((id, ignored) -> users.computeIfPresent(id, (key, state) ->
                    timer.currentTimeNanos() - state.last >= 2 * MINUTE ? null : state));
        }
    }

    public int retained() { return users.size(); }

    private class State {
        long window, last;
        int used;
        final Bucket bucket = policy == Policy.FIXED ? null
                : Bucket.builder().withCustomTimePrecision(timer).addLimit(limit).build();
    }

    @Configuration
    @EnableScheduling
    static class Scheduling {}
}
