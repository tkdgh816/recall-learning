package com.recall.experiment;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.recall.global.dev.DemoClock;
import com.recall.global.error.BusinessException;
import com.recall.learning.application.TodayLearningService;
import com.recall.learning.application.dto.GradeRequest;
import com.recall.learning.domain.GradeResult;
import com.recall.user.application.AuthService;
import com.recall.user.domain.RefreshTokenRepository;
import com.recall.user.domain.UserRepository;
import com.recall.user.infrastructure.jwt.JwtProvider;
import java.time.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("local")
@AutoConfigureMockMvc
@DirtiesContext
class ClockExperimentTest extends ExperimentFixture {
    @Autowired MockMvc mvc;
    @Autowired DemoClock clock;
    @Autowired AuthService auth;
    @Autowired UserRepository accounts;
    @Autowired RefreshTokenRepository tokens;
    @Autowired JwtProvider jwt;
    @Autowired TodayLearningService learning;
    @Autowired TransactionTemplate tx;
    @Value("${jwt.secret}") String key;

    @AfterEach void resetTime() { clock.move(0); }

    @Test
    void separatesAuthenticationFromStudyTime() throws Exception {
        prepare(2, 1, LocalDate.now(clock));
        var issued = auth.devLogin(leader);
        // 같은 토큰을 전역 이동 방식과 분리 방식 양쪽에서 검증한다.
        var oldJwt = new JwtProvider(key, Duration.ofMinutes(30), clock);
        var oldAuth = new AuthService(accounts, tokens, oldJwt, clock, Duration.ofDays(14));
        var rows = new StringBuilder("days,sharedJWT,sharedRefresh,splitJWT,splitRefresh\n");
        for (int days : new int[]{0, 3, 14, 30, 60}) {
            mvc.perform(put("/dev/clock").contentType("application/json").content("{\"offsetDays\":" + days + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.offsetDays").value(days));
            boolean access = valid(() -> oldJwt.parseUserId(issued.accessToken()));
            boolean refresh = valid(() -> tx.execute(s -> oldAuth.refresh(issued.refreshToken())));
            assertThat(access).isEqualTo(days == 0);
            assertThat(refresh).isEqualTo(days < 14);
            assertThat(jwt.parseUserId(issued.accessToken())).isEqualTo(leader);
            assertThat(jwt.parseUserId(auth.refresh(issued.refreshToken()).accessToken())).isEqualTo(leader);
            rows.append(days + "," + access + "," + refresh + ",true,true\n");
        }
        mvc.perform(put("/dev/clock").contentType("application/json").content("{\"offsetDays\":-2147483648}"))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/dev/clock")).andExpect(status().isOk()).andExpect(jsonPath("$.offsetDays").value(0));
        save("auth", rows);
    }

    private boolean valid(Runnable check) {
        try { check.run(); return true; }
        catch (BusinessException e) {
            assertThat(e.getErrorCode().code()).isIn("TOKEN_EXPIRED", "INVALID_REFRESH_TOKEN");
            return false;
        }
    }

    @Test
    void replayLongScheduleAndResetAfterWrongAnswer() throws Exception {
        LocalDate start = LocalDate.now(clock);
        prepare(2, 2, start.plusDays(150));
        var csv = new StringBuilder("day,step,nextDay,elapsedMs\n");
        int[] schedule = {0, 3, 10, 24, 54, 114, 174};
        long before = System.nanoTime();
        for (int i = 0; i < schedule.length - 1; i++) {
            clock.move(schedule[i]);
            if (i > 0) assertThat(learning.today(leader, null, null).review().dueCount()).isOne();
            var g = attempts.grade(leader, submit(0, 0), new GradeRequest(GradeResult.O));
            assertThat(g.step()).isEqualTo(Math.min(i + 1, 5));
            assertThat(g.nextReviewDate()).isEqualTo(start.plusDays(schedule[i + 1]));
            csv.append(schedule[i] + "," + g.step() + "," + schedule[i + 1] + "," + (System.nanoTime()-before)/1000000 + "\n");
        }
        save("schedule", csv);
        for (int d : new int[]{0,3,10,11}) {
            clock.move(d);
            var g = attempts.grade(users.get(1), submit(1, 1), new GradeRequest(d == 10 ? GradeResult.X : GradeResult.O));
            assertThat(g.nextReviewDate()).isEqualTo(start.plusDays(switch(d) {
                case 0 -> 3; case 3 -> 10; case 10 -> 11; default -> 14;
            }));
            if (d == 10) assertThat(g.step()).isZero();
        }
    }

    @Test
    void auditingAndMeetingUseSameBusinessDay() throws Exception {
        LocalDate start = LocalDate.now(clock);
        prepare(2, 2, start.plusDays(4));
        grade(0, submit(0, 0));
        clock.move(3);
        grade(0, submit(0, 0));
        grade(0, submit(0, 1));
        assertThat(learning.today(leader, null, null).newLearning().doneToday()).isOne();
        confirm();
        result(0, null);
        result(1, null);
        assertThatThrownBy(() -> discussion.complete(leader, meeting)).isInstanceOf(BusinessException.class);
        clock.move(4);
        assertThat(learning.today(leader, null, null).newLearning().doneToday()).isZero();
        var before = data.nextReviewDate(leader, questions.getFirst());
        var done = discussion.complete(leader, meeting);
        var after = data.nextReviewDate(leader, questions.getFirst());
        assertThat(before).isEqualTo(start.plusDays(10));
        assertThat(after).isEqualTo(start.plusDays(7));
        assertThat(done.rescheduled().getFirst().affectedMembers()).isOne();
        clock.move(6);
        assertThat(learning.today(leader, null, null).review().items()).noneMatch(i -> i.questionId().equals(questions.getFirst()));
        clock.move(7);
        assertThat(learning.today(leader, null, null).review().items()).anyMatch(i -> i.questionId().equals(questions.getFirst()));
        save("meeting", new StringBuilder("start,before,after,affected\n" + start + "," + before + "," + after + "," + done.rescheduled().getFirst().affectedMembers()+"\n"));
    }

    @Test
    void seoulDayBoundary() {
        var seoul = ZoneId.of("Asia/Seoul");
        for (int sec : new int[]{-1,0,1}) {
            var instant = Instant.parse("2026-12-31T15:00:00Z").plusSeconds(sec);
            var fixed = new DemoClock(Clock.fixed(instant, seoul));
            var utc = fixed.withZone(ZoneOffset.UTC);
            fixed.move(1);
            assertThat(LocalDate.now(fixed)).isEqualTo(LocalDate.of(2027, 1, sec < 0 ? 1 : 2));
            assertThat(utc.instant()).isEqualTo(fixed.instant());
        }
    }
}
