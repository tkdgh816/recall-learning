package com.recall.meeting.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

import com.recall.TestcontainersConfiguration;
import com.recall.global.error.BusinessException;
import com.recall.global.error.GlobalErrorCode;
import com.recall.learning.application.ReviewScheduleWriter;
import com.recall.meeting.MeetingTestClock;
import com.recall.meeting.application.dto.AgendaRequest;
import com.recall.meeting.application.dto.AgendaResultRequest;
import com.recall.meeting.application.dto.UpdateMeetingRequest;
import com.recall.meeting.domain.Meeting;
import com.recall.meeting.domain.MeetingErrorCode;
import com.recall.meeting.domain.MeetingQuestionRepository;
import com.recall.meeting.domain.MeetingRepository;
import com.recall.meeting.infrastructure.MeetingTestData;
import com.recall.study.application.StudyAccessReader;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 토론·안건·완료의 동시 요청을 실제 스레드 2개와 별도 트랜잭션으로 확인합니다. 테스트 트랜잭션 없이 커밋하고, 만든 데이터는 지웁니다.
 *
 * <p>겹침 보장: 스터디장 확인({@code requireLeader})에서 두 스레드가 서로를 기다립니다. 이 확인은 모임을 읽은 뒤, 모임 버전을
 * 올리기 전에 있으므로 어느 쪽도 상대의 커밋을 보지 못한 채 쓰기를 시작합니다.
 */
@Import({TestcontainersConfiguration.class, DiscussionConcurrencyTest.TestClockConfig.class})
@SpringBootTest
// 이 클래스만 쓰는 컨텍스트라 끝나면 닫아 MySQL 컨테이너를 내린다 (MeetingConcurrencyTest와 같은 이유)
@DirtiesContext
class DiscussionConcurrencyTest {

    private static final long TIMEOUT_SECONDS = 40;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {
        @Bean
        @Primary
        MeetingTestClock meetingTestClock() {
            return new MeetingTestClock();
        }
    }

    @Autowired
    private DiscussionService discussionService;
    @Autowired
    private MeetingService meetingService;
    @Autowired
    private MeetingRepository meetingRepository;
    @Autowired
    private MeetingQuestionRepository meetingQuestionRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private MeetingTestClock clock;
    @MockitoSpyBean
    private StudyAccessReader studyAccessReader;
    @MockitoSpyBean
    private ReviewScheduleWriter reviewScheduleWriter;

    private volatile CyclicBarrier leaderCheckGate;
    private MeetingTestData data;
    private long studyId;
    private long leaderId;
    private long memberId;
    private List<Long> q;
    private long meetingId;

    private record Outcome(Object value, Throwable error) {
        boolean succeeded() {
            return error == null;
        }
    }

    @BeforeEach
    void setUp() {
        clock.reset();
        doAnswer(invocation -> {
            CyclicBarrier gate = leaderCheckGate;
            if (gate != null) {
                gate.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            return invocation.callRealMethod();
        }).when(studyAccessReader).requireLeader(anyLong(), anyLong());

        data = new MeetingTestData(jdbcTemplate, meetingRepository, meetingQuestionRepository);
        studyId = data.insertStudy();
        leaderId = data.insertUser("하은");
        memberId = data.insertUser("지우");
        data.insertMember(studyId, leaderId, "LEADER");
        data.insertMember(studyId, memberId, "MEMBER");
        q = data.insertQuestions(studyId, 3);
        // 오늘이 모임 날짜라 바로 완료할 수 있다
        Meeting meeting = data.saveMeeting(studyId, "모임", MeetingTestClock.TODAY);
        data.saveRange(meeting, q);
        meetingId = meeting.getId();

        discussionService.confirmAgenda(leaderId, meetingId, new AgendaRequest(List.of(q.get(0), q.get(1))));
        discussionService.saveResult(leaderId, meetingId, q.get(0), new AgendaResultRequest("결론", null));
        discussionService.saveResult(leaderId, meetingId, q.get(1), new AgendaResultRequest("결론", null));
        data.insertReviewState(memberId, q.get(0), LocalDate.of(2026, 12, 30));
    }

    @AfterEach
    void tearDown() {
        leaderCheckGate = null;
        clock.reset();
        data.cleanUp();
    }

    @Test
    void concurrentCompletesCompleteOnceAndRejectOtherWithConcurrentModification() throws Exception {
        List<Outcome> outcomes = runTogether(List.of(
                () -> discussionService.complete(leaderId, meetingId),
                () -> discussionService.complete(leaderId, meetingId)));

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertConcurrentModification(outcomes.stream().filter(o -> !o.succeeded()).findFirst().orElseThrow());
        assertThat(meetingRepository.findById(meetingId).orElseThrow().isInProgress()).isFalse();
        assertThat(data.nextReviewDate(memberId, q.get(0))).isEqualTo(LocalDate.of(2026, 12, 16));
    }

    /** 안건이 바뀌는 사이 완료가 옛 안건으로 복습을 당기지 않습니다. 어느 쪽이 이기든 저장된 안건과 실제 반영이 맞습니다. */
    @Test
    void agendaChangeAndCompleteDoNotBothSucceed() throws Exception {
        List<Outcome> outcomes = runTogether(List.of(
                () -> discussionService.complete(leaderId, meetingId),
                () -> discussionService.confirmAgenda(leaderId, meetingId,
                        new AgendaRequest(List.of(q.get(1), q.get(2))))));

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertConcurrentModification(outcomes.stream().filter(o -> !o.succeeded()).findFirst().orElseThrow());
        boolean completed = outcomes.get(0).succeeded();
        assertThat(meetingRepository.findById(meetingId).orElseThrow().isInProgress()).isEqualTo(!completed);
        assertThat(agendaQuestionIds()).containsExactlyInAnyOrderElementsOf(
                completed ? List.of(q.get(0), q.get(1)) : List.of(q.get(1), q.get(2)));
        assertThat(data.nextReviewDate(memberId, q.get(0)))
                .isEqualTo(completed ? LocalDate.of(2026, 12, 16) : LocalDate.of(2026, 12, 30));
    }

    @Test
    void resultSaveAndCompleteDoNotBothSucceed() throws Exception {
        List<Outcome> outcomes = runTogether(List.of(
                () -> discussionService.complete(leaderId, meetingId),
                () -> discussionService.saveResult(leaderId, meetingId, q.get(1),
                        new AgendaResultRequest("늦은 결론", "새 기준"))));

        assertThat(outcomes).filteredOn(Outcome::succeeded).hasSize(1);
        assertConcurrentModification(outcomes.stream().filter(o -> !o.succeeded()).findFirst().orElseThrow());
        // 완료가 이기면 완료된 모임의 기준은 바뀌지 않는다
        if (outcomes.get(0).succeeded()) {
            assertThat(data.criterionOf(q.get(1))).isEqualTo("기준");
        }
    }

    /**
     * 완료가 복습일을 당기는 사이 같은 복습 상태가 채점으로 바뀌면, 커밋할 때 낙관적 락 충돌로 완료 전체가 되돌아갑니다. 이 예외는
     * 전역 처리기가 400 {@code CONCURRENT_MODIFICATION}으로 바꿉니다({@code GlobalExceptionHandlerTest}).
     */
    @Test
    void reviewStateChangedDuringCompleteRollsBackWholeCompletion() throws Exception {
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            // 다른 스레드(다른 연결)에서 채점처럼 버전을 올리고 커밋한다. 이 트랜잭션은 아직 읽기만 해서 잠금이 없다
            Long questionId = invocation.<java.util.List<Long>>getArgument(1).getFirst();
            ExecutorService grader = Executors.newSingleThreadExecutor();
            try {
                grader.submit(() -> jdbcTemplate.update("UPDATE review_state SET version = version + 1 "
                        + "WHERE question_id = ?", questionId)).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } finally {
                grader.shutdownNow();
            }
            return result;
        }).when(reviewScheduleWriter).pullForwardReviews(anyLong(), org.mockito.ArgumentMatchers.anyList(), any(LocalDate.class));

        Throwable error = catchThrowable(() -> discussionService.complete(leaderId, meetingId));

        assertThat(error).isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(meetingRepository.findById(meetingId).orElseThrow().isInProgress()).isTrue();
        assertThat(data.nextReviewDate(memberId, q.get(0))).isEqualTo(LocalDate.of(2026, 12, 30));
    }

    /** 기준을 바꾼 안건이 범위에서 빠지는 변경은 거절되고, 지운 범위 줄과 안건이 실제 트랜잭션에서 함께 되돌아갑니다. */
    @Test
    void rejectedRangeChangeKeepsRangeAndAgenda() {
        discussionService.saveResult(leaderId, meetingId, q.get(0), new AgendaResultRequest("결론", "새 기준"));

        Throwable error = catchThrowable(() -> meetingService.update(leaderId, meetingId,
                new UpdateMeetingRequest(null, null, List.of(q.get(1), q.get(2)))));

        assertThat(error).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) error).getErrorCode())
                .isEqualTo(MeetingErrorCode.CRITERION_CHANGED_IN_AGENDA);
        assertThat(meetingQuestionRepository.findQuestionIdsByMeetingId(meetingId)).containsExactlyElementsOf(q);
        assertThat(agendaQuestionIds()).containsExactlyInAnyOrder(q.get(0), q.get(1));
    }

    private static void assertConcurrentModification(Outcome failed) {
        assertThat(failed.error()).isInstanceOf(BusinessException.class);
        assertThat(((BusinessException) failed.error()).getErrorCode())
                .isEqualTo(GlobalErrorCode.CONCURRENT_MODIFICATION);
    }

    private List<Long> agendaQuestionIds() {
        return jdbcTemplate.queryForList("SELECT question_id FROM agenda_item WHERE meeting_id = ?", Long.class,
                meetingId);
    }

    private List<Outcome> runTogether(List<Callable<Object>> tasks) throws Exception {
        leaderCheckGate = new CyclicBarrier(tasks.size());
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (Callable<Object> task : tasks) {
                futures.add(pool.submit(() -> {
                    try {
                        return new Outcome(task.call(), null);
                    } catch (Throwable t) {
                        return new Outcome(null, t);
                    }
                }));
            }
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> f : futures) {
                outcomes.add(f.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
            leaderCheckGate = null;
        }
    }
}
