package com.recall.meeting.application;

import com.recall.global.config.ClockConfig;
import com.recall.global.error.BusinessException;
import com.recall.global.error.ErrorResponse.FieldDetail;
import com.recall.global.error.GlobalErrorCode;
import com.recall.learning.application.LearningStatReader;
import com.recall.learning.application.ReviewScheduleWriter;
import com.recall.learning.application.dto.FirstAttemptStatInfo;
import com.recall.meeting.application.dto.AgendaItemResponse;
import com.recall.meeting.application.dto.AgendaRequest;
import com.recall.meeting.application.dto.AgendaResultRequest;
import com.recall.meeting.application.dto.AgendaResultResponse;
import com.recall.meeting.application.dto.CandidateResponse;
import com.recall.meeting.application.dto.CompleteMeetingResponse;
import com.recall.meeting.application.dto.QuestionIdDetail;
import com.recall.meeting.application.dto.QuestionStatResponse;
import com.recall.meeting.domain.AgendaItem;
import com.recall.meeting.domain.AgendaItemRepository;
import com.recall.meeting.domain.CandidateReason;
import com.recall.meeting.domain.DiscussionRule;
import com.recall.meeting.domain.Meeting;
import com.recall.meeting.domain.MeetingErrorCode;
import com.recall.meeting.domain.MeetingQuestionRepository;
import com.recall.meeting.domain.MeetingRepository;
import com.recall.problemset.application.QuestionReader;
import com.recall.problemset.application.QuestionWriter;
import com.recall.problemset.application.dto.QuestionInfo;
import com.recall.study.application.StudyAccessReader;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 첫 풀이 통계, 토론 후보, 안건 확정, 토론 결과, 모임 완료입니다 (docs/DOMAIN_RULES.md "토론과 모임 완료").
 *
 * <p>조회는 구성원 누구나, 완료된 모임에도 됩니다. 바꾸는 요청(안건 확정, 결과 저장, 완료)은 스터디장만 하고, 모임을 읽은 직후
 * 모임 버전을 올려({@link MeetingVersionLock}) 같은 모임의 요청이 겹치면 늦은 쪽이 400 {@code CONCURRENT_MODIFICATION}이 됩니다.
 * 그래서 완료가 바뀌기 전 안건으로 복습을 당기거나, 완료된 모임에 결과가 저장되는 일이 없습니다.
 */
@Service
public class DiscussionService {

    /** 모임 완료일에서 이 날수 뒤가 안건 문제 복습일의 상한입니다. */
    static final int REVIEW_PULL_FORWARD_DAYS = 3;

    private final MeetingRepository meetingRepository;
    private final MeetingQuestionRepository meetingQuestionRepository;
    private final AgendaItemRepository agendaItemRepository;
    private final StudyAccessReader studyAccessReader;
    private final QuestionReader questionReader;
    private final QuestionWriter questionWriter;
    private final LearningStatReader learningStatReader;
    private final ReviewScheduleWriter reviewScheduleWriter;
    private final MeetingVersionLock meetingVersionLock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Clock clock;

    public DiscussionService(MeetingRepository meetingRepository, MeetingQuestionRepository meetingQuestionRepository,
            AgendaItemRepository agendaItemRepository, StudyAccessReader studyAccessReader,
            QuestionReader questionReader, QuestionWriter questionWriter, LearningStatReader learningStatReader,
            ReviewScheduleWriter reviewScheduleWriter, MeetingVersionLock meetingVersionLock, Clock clock,
            org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.meetingRepository = meetingRepository;
        this.meetingQuestionRepository = meetingQuestionRepository;
        this.agendaItemRepository = agendaItemRepository;
        this.studyAccessReader = studyAccessReader;
        this.questionReader = questionReader;
        this.questionWriter = questionWriter;
        this.learningStatReader = learningStatReader;
        this.reviewScheduleWriter = reviewScheduleWriter;
        this.meetingVersionLock = meetingVersionLock;
        this.clock = clock;
    }

    /**
     * 범위 문제별 첫 풀이 통계(범위 순서).
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}
     */
    @Transactional(readOnly = true)
    public List<QuestionStatResponse> questionStats(Long userId, Long meetingId) {
        Meeting meeting = findMeeting(meetingId);
        studyAccessReader.requireMember(userId, meeting.getStudyId());
        return rangeStats(meeting).stream()
                .map(s -> new QuestionStatResponse(s.questionId(), s.question(), s.firstAttempts(), s.oCount(),
                        s.xCount(), s.correctRate(), s.confidentWrong()))
                .toList();
    }

    /**
     * 토론 후보. 확신 오답이 많은 순, 정답률이 낮은 순이고, 같으면 범위 순서입니다. 요청할 때의 기록으로 계산합니다.
     *
     * <p>참여 조건의 기준 인원은 구성원 전체가 아니라 이번 범위의 첫 풀이를 하나 이상 채점까지 마친 사람입니다. 범위를 풀지 않은
     * 구성원 때문에 후보가 비지 않게 하려는 것입니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}
     */
    @Transactional(readOnly = true)
    public List<CandidateResponse> candidates(Long userId, Long meetingId) {
        Meeting meeting = findMeeting(meetingId);
        studyAccessReader.requireMember(userId, meeting.getStudyId());
        List<Long> rangeIds = meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId());
        int participants = (int) learningStatReader.completedCountByMember(meeting.getStudyId(), rangeIds).values()
                .stream().filter(completed -> completed > 0).count();
        // 사유가 없는 후보는 확신 오답이 0이고 정답률이 갈림 상한보다 높아 이 정렬에서 저절로 뒤로 간다
        return rangeStats(meeting, rangeIds).stream()
                .filter(s -> DiscussionRule.isCandidate(s.firstAttempts(), participants))
                .sorted(Comparator.comparingInt(Stat::confidentWrong).reversed()
                        .thenComparingDouble(Stat::correctRate))
                .map(s -> new CandidateResponse(s.questionId(), s.question(), s.firstAttempts(), s.oCount(),
                        s.xCount(), s.correctRate(), s.confidentWrong(),
                        DiscussionRule.reasons(s.firstAttempts(), s.correctRate(), s.confidentWrong())))
                .toList();
    }

    /**
     * 안건을 이 목록으로 바꿉니다. 후보가 아니어도 현재 범위의 문제면 되고, 학습 시작 전에도 됩니다.
     *
     * <p>새로 든 문제와 결과가 없는 남는 문제는 지금 통계로 스냅샷을 만들고, 결과가 있는 남는 문제는 스냅샷과 결과를 그대로 두고,
     * 빠진 문제는 지웁니다. 학습 전에 확정한 안건도 다시 확정하면 숫자가 채워지고, 토론한 안건은 회의에서 본 숫자와 결과가 기록으로
     * 남습니다. 빠지는 문제에 O 기준을 바꾼 결과가 있으면 막습니다. 기준은 바뀌었는데
     * 바뀐 근거(결론, 바뀌기 전 기준)가 기록에서 사라지기 때문입니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 스터디장이 아니면 403 {@code NOT_STUDY_LEADER}, 완료된
     *         모임이면 400 {@code MEETING_COMPLETED}, 겹치는 요청이 먼저 처리됐으면 400 {@code CONCURRENT_MODIFICATION},
     *         중복이면 400 {@code VALIDATION_ERROR}, 다른 스터디의 문제면 404 {@code NOT_FOUND}, 범위 밖의 문제면 400
     *         {@code QUESTION_NOT_IN_RANGE}, 기준을 바꾼 안건을 빼면 400 {@code CRITERION_CHANGED_IN_AGENDA}
     */
    @Transactional
    public List<AgendaItemResponse> confirmAgenda(Long userId, Long meetingId, AgendaRequest request) {
        Meeting meeting = findMeetingToChange(userId, meetingId);
        List<Long> questionIds = request.questionIds();
        if (new HashSet<>(questionIds).size() != questionIds.size()) {
            throw new BusinessException(GlobalErrorCode.VALIDATION_ERROR,
                    List.of(new FieldDetail("questionIds", "중복된 문제가 있습니다.")));
        }
        List<Long> rangeIds = meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId());
        requireInRange(meeting.getStudyId(), new HashSet<>(rangeIds), questionIds);

        Set<Long> requested = new HashSet<>(questionIds);
        List<AgendaItem> current = agendaItemRepository.findByMeetingId(meeting.getId());
        List<AgendaItem> removed = current.stream().filter(item -> !requested.contains(item.getQuestionId())).toList();
        List<Long> criterionChanged = removed.stream().filter(AgendaItem::isCriterionChanged)
                .map(AgendaItem::getQuestionId).toList();
        if (!criterionChanged.isEmpty()) {
            throw new BusinessException(MeetingErrorCode.CRITERION_CHANGED_IN_AGENDA,
                    criterionChanged.stream().map(QuestionIdDetail::new).toList());
        }
        agendaItemRepository.deleteAll(removed);

        Map<Long, AgendaItem> kept = current.stream().filter(item -> requested.contains(item.getQuestionId()))
                .collect(Collectors.toMap(AgendaItem::getQuestionId, Function.identity()));
        List<Long> toSnapshot = questionIds.stream()
                .filter(id -> !kept.containsKey(id) || !kept.get(id).hasResult()).toList();
        for (FirstAttemptStatInfo info : learningStatReader.firstAttemptStats(meeting.getStudyId(), toSnapshot)) {
            double rate = DiscussionRule.correctRate(info.firstAttempts(), info.oCount());
            List<CandidateReason> reasons = DiscussionRule.reasons(info.firstAttempts(), rate, info.confidentWrong());
            AgendaItem item = kept.get(info.questionId());
            if (item == null) {
                agendaItemRepository.save(AgendaItem.create(meeting, info.questionId(), info.firstAttempts(), rate,
                        info.confidentWrong(), reasons));
            } else {
                item.refreshSnapshot(info.firstAttempts(), rate, info.confidentWrong(), reasons);
            }
        }
        events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.AGENDA_CONFIRMED));
        return agendaResponses(meeting, rangeIds);
    }

    /**
     * 안건(범위 순서). 결과를 저장한 안건은 {@code result}가 채워집니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}
     */
    @Transactional(readOnly = true)
    public List<AgendaItemResponse> agenda(Long userId, Long meetingId) {
        Meeting meeting = findMeeting(meetingId);
        studyAccessReader.requireMember(userId, meeting.getStudyId());
        return agendaResponses(meeting, meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId()));
    }

    /**
     * 토론 결과를 통째로 바꿉니다. {@code newCriterion}이 이 안건에서 바꾸기 전 기준과 다르면 바로 문제의 O 기준을 바꿉니다.
     * 모임 완료를 기다리지 않는 것은 회의에서 합의한 기준이므로 그 뒤 제출하는 풀이부터 쓰게 하려는 것입니다. 이미 낸 풀이는
     * 제출할 때 복사한 기준을 그대로 씁니다. {@code newCriterion} 없이 다시 저장하면 바꿨던 기준을 처음 기준으로 되돌립니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 스터디장이 아니면 403 {@code NOT_STUDY_LEADER}, 완료된
     *         모임이면 400 {@code MEETING_COMPLETED}, 겹치는 요청이 먼저 처리됐으면 400 {@code CONCURRENT_MODIFICATION},
     *         다른 스터디의 문제면 404 {@code NOT_FOUND}, 안건에 없는 문제면 400 {@code QUESTION_NOT_IN_AGENDA}
     */
    @Transactional
    public AgendaResultResponse saveResult(Long userId, Long meetingId, Long questionId, AgendaResultRequest request) {
        Meeting meeting = findMeetingToChange(userId, meetingId);
        QuestionInfo question = questionReader.getQuestion(questionId)
                .filter(q -> meeting.getStudyId().equals(q.studyId()))
                .orElseThrow(() -> new BusinessException(GlobalErrorCode.NOT_FOUND));
        AgendaItem item = agendaItemRepository.findByMeetingIdAndQuestionIdIn(meeting.getId(), List.of(questionId))
                .stream().findFirst()
                .orElseThrow(() -> new BusinessException(MeetingErrorCode.QUESTION_NOT_IN_AGENDA));

        String original = item.originalCriterion(question.criterion());
        boolean changed = request.newCriterion() != null && !request.newCriterion().equals(original);
        String target = changed ? request.newCriterion() : original;
        if (!target.equals(question.criterion())) {
            questionWriter.changeCriterion(questionId, target);
        }
        item.recordResult(request.conclusion(), original, changed ? target : null);
        events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.DISCUSSION_RESULT_SAVED));
        return new AgendaResultResponse(questionId, request.conclusion(), changed, target);
    }

    /**
     * 모임을 완료하고, 안건 문제마다 복습 상태가 있는 활동 중인 구성원의 다음 복습일을 {@code min(기존, 완료일 + 3일)}로
     * 당깁니다. 완료와 복습 반영은 한 트랜잭션입니다.
     *
     * <p>복습을 당기는 동안 같은 상태가 채점되면 커밋할 때 낙관적 락 충돌로 완료 전체가 되돌아가고 400
     * {@code CONCURRENT_MODIFICATION}이 됩니다. 드물고 다시 하면 되므로 따로 다시 시도하지 않습니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 스터디장이 아니면 403 {@code NOT_STUDY_LEADER}, 완료된
     *         모임이면 400 {@code MEETING_COMPLETED}, 모임 날짜 전이면 400 {@code MEETING_DATE_NOT_REACHED}, 겹치는 요청이 먼저
     *         처리됐으면 400 {@code CONCURRENT_MODIFICATION}, 안건이 없으면 400 {@code AGENDA_EMPTY}, 결과가 없는 안건이 있으면
     *         400 {@code AGENDA_RESULT_MISSING}
     */
    @Transactional
    public CompleteMeetingResponse complete(Long userId, Long meetingId) {
        Meeting meeting = findMeeting(meetingId);
        studyAccessReader.requireLeader(userId, meeting.getStudyId());
        requireInProgress(meeting);
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (now.toLocalDate().isBefore(meeting.getMeetingDate())) {
            throw new BusinessException(MeetingErrorCode.MEETING_DATE_NOT_REACHED);
        }
        meetingVersionLock.forceIncrement(meeting);

        List<Long> rangeIds = meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId());
        List<AgendaItem> items = inRangeOrder(agendaItemRepository.findByMeetingId(meeting.getId()), rangeIds);
        if (items.isEmpty()) {
            throw new BusinessException(MeetingErrorCode.AGENDA_EMPTY);
        }
        List<QuestionIdDetail> missing = items.stream().filter(item -> !item.hasResult())
                .map(item -> new QuestionIdDetail(item.getQuestionId())).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(MeetingErrorCode.AGENDA_RESULT_MISSING, missing);
        }

        meeting.complete(now);
        LocalDate latest = now.toLocalDate().plusDays(REVIEW_PULL_FORWARD_DAYS);
        List<CompleteMeetingResponse.Rescheduled> rescheduled = new ArrayList<>();
        for (AgendaItem item : items) {
            int affected = reviewScheduleWriter.pullForwardReview(meeting.getStudyId(), item.getQuestionId(), latest);
            rescheduled.add(new CompleteMeetingResponse.Rescheduled(item.getQuestionId(), affected));
        }
        events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.MEETING_COMPLETED));
        return new CompleteMeetingResponse(meeting.getId(), meeting.getStatus(),
                now.atZone(ClockConfig.SERVICE_ZONE).toOffsetDateTime(), rescheduled);
    }

    private Meeting findMeeting(Long meetingId) {
        return meetingRepository.findById(meetingId)
                .orElseThrow(() -> new BusinessException(GlobalErrorCode.NOT_FOUND));
    }

    /** 바꾸는 요청의 공통 확인: 모임, 스터디장, 진행 중. 그다음 모임 버전을 올립니다. */
    private Meeting findMeetingToChange(Long userId, Long meetingId) {
        Meeting meeting = findMeeting(meetingId);
        studyAccessReader.requireLeader(userId, meeting.getStudyId());
        requireInProgress(meeting);
        meetingVersionLock.forceIncrement(meeting);
        return meeting;
    }

    private static void requireInProgress(Meeting meeting) {
        if (!meeting.isInProgress()) {
            throw new BusinessException(MeetingErrorCode.MEETING_COMPLETED);
        }
    }

    /** 범위 밖의 문제가 있으면, 없는 문제나 다른 스터디의 문제는 존재를 드러내지 않도록 404이고 그 밖은 400입니다. */
    private void requireInRange(Long studyId, Set<Long> rangeIds, List<Long> questionIds) {
        List<Long> outside = questionIds.stream().filter(id -> !rangeIds.contains(id)).toList();
        if (outside.isEmpty()) {
            return;
        }
        List<QuestionInfo> found = questionReader.getQuestions(outside);
        if (found.size() != outside.size() || found.stream().anyMatch(q -> !studyId.equals(q.studyId()))) {
            throw new BusinessException(GlobalErrorCode.NOT_FOUND);
        }
        throw new BusinessException(MeetingErrorCode.QUESTION_NOT_IN_RANGE,
                outside.stream().map(QuestionIdDetail::new).toList());
    }

    private List<AgendaItemResponse> agendaResponses(Meeting meeting, List<Long> rangeIds) {
        List<AgendaItem> items = inRangeOrder(agendaItemRepository.findByMeetingId(meeting.getId()), rangeIds);
        return items.stream()
                .map(item -> new AgendaItemResponse(item.getQuestionId(),
                        new AgendaItemResponse.Snapshot(item.getSnapshotFirstAttempts(), item.getSnapshotCorrectRate(),
                                item.getSnapshotConfidentWrong(), item.getSnapshotReasons()),
                        item.hasResult() ? new AgendaItemResponse.Result(item.getConclusion(),
                                item.isCriterionChanged()) : null))
                .toList();
    }

    /** 안건은 순서 열이 없어 범위 순서로 맞춥니다. 안건은 모두 범위 안의 문제입니다. */
    private static List<AgendaItem> inRangeOrder(List<AgendaItem> items, List<Long> rangeIds) {
        Map<Long, AgendaItem> byQuestion = items.stream()
                .collect(Collectors.toMap(AgendaItem::getQuestionId, Function.identity()));
        return rangeIds.stream().map(byQuestion::get).filter(item -> item != null).toList();
    }

    private List<Stat> rangeStats(Meeting meeting) {
        return rangeStats(meeting, meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId()));
    }

    private List<Stat> rangeStats(Meeting meeting, List<Long> rangeIds) {
        Map<Long, String> contents = new LinkedHashMap<>();
        questionReader.getQuestions(rangeIds).forEach(q -> contents.put(q.questionId(), q.content()));
        return learningStatReader.firstAttemptStats(meeting.getStudyId(), rangeIds).stream()
                .map(info -> new Stat(info.questionId(), contents.get(info.questionId()), info.firstAttempts(),
                        info.oCount(), info.xCount(),
                        DiscussionRule.correctRate(info.firstAttempts(), info.oCount()), info.confidentWrong()))
                .toList();
    }

    private record Stat(Long questionId, String question, int firstAttempts, int oCount, int xCount,
                        double correctRate, int confidentWrong) {
    }
}
