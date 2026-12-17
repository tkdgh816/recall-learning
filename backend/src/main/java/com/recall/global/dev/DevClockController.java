package com.recall.global.dev;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("local")
@RequestMapping("/dev/clock")
public class DevClockController {
    private final Clock real;
    private final DemoClock demo;

    public DevClockController(@Qualifier("clock") Clock real, DemoClock demo) {
        this.real = real;
        this.demo = demo;
    }

    public record Move(@NotNull @Min(-365) @Max(365) Integer offsetDays) {}
    public record Times(OffsetDateTime systemTime, OffsetDateTime businessTime, int offsetDays) {}

    @GetMapping
    public Times read() {
        var now = OffsetDateTime.now(real);
        int offset = demo.offsetDays();
        return new Times(now, now.plusDays(offset), offset);
    }

    @PutMapping
    public Times move(@Valid @RequestBody Move move) {
        demo.move(move.offsetDays());
        return read();
    }

    @DeleteMapping
    public Times reset() {
        demo.move(0);
        return read();
    }
}
