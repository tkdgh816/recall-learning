package com.recall.global.dev;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** local에서 학습과 생성 시각을 함께 이동한다. 인증은 원본 clock을 지정해 사용한다. */
@Component
@Profile("local")
@Primary
public class DemoClock extends Clock {
    private final Clock real;
    private final AtomicInteger days;

    @Autowired
    public DemoClock(@Qualifier("clock") Clock real) {
        this(real, new AtomicInteger());
    }

    private DemoClock(Clock real, AtomicInteger days) {
        this.real = real;
        this.days = days;
    }

    public void move(int offset) {
        if (offset < -365 || offset > 365) throw new IllegalArgumentException("날짜 이동 범위 초과");
        days.set(offset);
    }

    public int offsetDays() { return days.get(); }
    @Override public ZoneId getZone() { return real.getZone(); }
    @Override public Clock withZone(ZoneId zone) { return new DemoClock(real.withZone(zone), days); }
    @Override public Instant instant() { return real.instant().plus(offsetDays(), ChronoUnit.DAYS); }
}
