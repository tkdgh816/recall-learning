package com.recall.study.presentation;

import com.recall.study.application.StudyService;
import com.recall.study.application.StudyJoinRateLimiter;
import com.recall.global.error.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import com.recall.study.application.dto.CreateStudyRequest;
import com.recall.study.application.dto.JoinStudyRequest;
import com.recall.study.application.dto.StudyDetailResponse;
import com.recall.study.application.dto.StudyResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 스터디 만들기, 초대 코드로 가입, 스터디 정보 조회입니다 (docs/API_SPEC.md "스터디"). 모두 로그인이 필요합니다. */
@RestController
@RequestMapping("/api/studies")
public class StudyController {

    private final StudyService studyService;

    private final StudyJoinRateLimiter limiter;

    public StudyController(StudyService studyService, StudyJoinRateLimiter limiter) {
        this.limiter = limiter;
        this.studyService = studyService;
    }

    @PostMapping
    public ResponseEntity<StudyResponse> create(@AuthenticationPrincipal Long userId,
            @Valid @RequestBody CreateStudyRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(studyService.create(userId, request));
    }

    private static final class TooManyJoins extends RuntimeException {
        final long seconds;
        TooManyJoins(long seconds) { this.seconds = seconds; }
    }

    @ExceptionHandler(TooManyJoins.class)
    ResponseEntity<ErrorResponse> limited(TooManyJoins error) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", Long.toString(error.seconds))
                .body(new ErrorResponse("JOIN_RATE_LIMITED", "잠시 후 다시 시도해 주세요.", java.util.List.of()));
    }

    @PostMapping("/join")
    public StudyDetailResponse join(@AuthenticationPrincipal Long userId,
            @Valid @RequestBody JoinStudyRequest request) {
        long wait = limiter.retryAfterSeconds(userId);
        if (wait > 0) throw new TooManyJoins(wait);
        return studyService.join(userId, request);
    }

    @GetMapping("/{studyId}")
    public StudyDetailResponse get(@AuthenticationPrincipal Long userId, @PathVariable Long studyId) {
        return studyService.getDetail(userId, studyId);
    }
}
