package com.recall.meeting.presentation;

import com.recall.meeting.application.StudyEventRegistry;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class StudyEventController {
    private final StudyEventRegistry events;

    public StudyEventController(StudyEventRegistry events) {
        this.events = events;
    }

    @GetMapping(value="/api/studies/{studyId}/events", produces="text/event-stream")
    public SseEmitter subscribe(@PathVariable long studyId, @AuthenticationPrincipal Long user,
            @RequestAttribute Instant accessExpiresAt, HttpServletResponse response) throws IOException {
        response.setHeader("X-Accel-Buffering","no");
        response.setHeader("Cache-Control","no-store");
        return events.subscribe(studyId,user,accessExpiresAt);
    }
}
