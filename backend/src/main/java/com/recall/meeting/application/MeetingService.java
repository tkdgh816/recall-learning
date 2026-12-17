package com.recall.meeting.application;

import com.recall.global.error.BusinessException;
import com.recall.global.error.ErrorResponse.FieldDetail;
import com.recall.global.error.GlobalErrorCode;
import com.recall.learning.application.LearningStatReader;
import com.recall.meeting.application.dto.CreateMeetingRequest;
import com.recall.meeting.application.dto.MeetingProgressResponse;
import com.recall.meeting.application.dto.MeetingResponse;
import com.recall.meeting.application.dto.MeetingResponse.RangeProblemSet;
import com.recall.meeting.application.dto.QuestionIdDetail;
import com.recall.meeting.application.dto.RangeOptionResponse;
import com.recall.meeting.application.dto.UpdateMeetingRequest;
import com.recall.meeting.domain.AgendaItem;
import com.recall.meeting.domain.AgendaItemRepository;
import com.recall.meeting.domain.Meeting;
import com.recall.meeting.domain.MeetingErrorCode;
import com.recall.meeting.domain.MeetingQuestion;
import com.recall.meeting.domain.MeetingQuestionRepository;
import com.recall.meeting.domain.MeetingRepository;
import com.recall.problemset.application.ProblemSetWriter;
import com.recall.problemset.application.QuestionReader;
import com.recall.problemset.application.dto.QuestionInfo;
import com.recall.study.application.StudyAccessReader;
import com.recall.user.application.UserProfileReader;
import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 모임 만들기, 범위로 고를 문제, 진행 중인 모임, 모임 변경, 학습 현황입니다.
 *
 * <p>동시 요청은 DB가 최종으로 막습니다.
 * <ul>
 *   <li>진행 중인 모임 둘: 고유 제약 (study_id, in_progress_flag) → 400 {@code ACTIVE_MEETING_EXISTS}</li>
 *   <li>같은 문제가 두 범위에: 고유 제약 (question_id) → 400 {@code QUESTION_ALREADY_IN_RANGE}</li>
 *   <li>같은 모임의 범위 변경 둘: 모임 버전 → 400 {@code CONCURRENT_MODIFICATION}</li>
 *   <li>범위 지정 중 그 문제집 삭제: 문제집을 먼저 갱신해 삭제와 잠금 순서를 맞춤({@link #markInUseBeforeRange}) → 400
 *       {@code CONCURRENT_MODIFICATION}</li>
 * </ul>
 * 고유 제약 위반이 난 트랜잭션과 영속성 컨텍스트는 더 쓸 수 없어서, 저장 트랜잭션을 {@link TransactionTemplate}으로 감싸고
 * 그 밖에서 예외를 바꿉니다 ({@code StudyService}와 같은 방식).
 */
@Service
public class MeetingService {

    static final String IN_PROGRESS_CONSTRAINT = "uk_meeting_study_id_in_progress_flag";
    static final String QUESTION_CONSTRAINT = "uk_meeting_question_question_id";
    static final String QUESTION_FOREIGN_KEY = "fk_meeting_question_question";

    private final MeetingRepository meetingRepository;
    private final MeetingQuestionRepository meetingQuestionRepository;
    private final AgendaItemRepository agendaItemRepository;
    private final StudyAccessReader studyAccessReader;
    private final QuestionReader questionReader;
    private final ProblemSetWriter problemSetWriter;
    private final LearningStatReader learningStatReader;
    private final UserProfileReader userProfileReader;
    private final EntityManager entityManager;
    private final MeetingVersionLock meetingVersionLock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final TransactionTemplate updateTx;

    public MeetingService(MeetingRepository meetingRepository, MeetingQuestionRepository meetingQuestionRepository,
            AgendaItemRepository agendaItemRepository,
            StudyAccessReader studyAccessReader, QuestionReader questionReader, ProblemSetWriter problemSetWriter,
            LearningStatReader learningStatReader, UserProfileReader userProfileReader, EntityManager entityManager,
            MeetingVersionLock meetingVersionLock, Clock clock, PlatformTransactionManager transactionManager,
            org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
        this.meetingRepository = meetingRepository;
        this.meetingQuestionRepository = meetingQuestionRepository;
        this.agendaItemRepository = agendaItemRepository;
        this.studyAccessReader = studyAccessReader;
        this.questionReader = questionReader;
        this.problemSetWriter = problemSetWriter;
        this.learningStatReader = learningStatReader;
        this.userProfileReader = userProfileReader;
        this.entityManager = entityManager;
        this.meetingVersionLock = meetingVersionLock;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.updateTx = new TransactionTemplate(transactionManager);
        this.updateTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 모임을 만들고 범위를 정합니다. 범위에 든 문제의 문제집은 같은 트랜잭션에서 사용 중으로 표시합니다.
     *
     * @throws BusinessException 스터디장이 아니면 403 {@code NOT_STUDY_LEADER}, 중복 문제·지난 날짜면 400
     *         {@code VALIDATION_ERROR}, 진행 중인 모임이 있으면 400 {@code ACTIVE_MEETING_EXISTS}, 이 스터디의 문제가
     *         아니면 404 {@code NOT_FOUND}, 다른 모임의 범위에 든 문제면 400 {@code QUESTION_ALREADY_IN_RANGE}, 그 사이
     *         문제집이 지워졌으면 400 {@code CONCURRENT_MODIFICATION}
     */
    public MeetingResponse create(Long userId, Long studyId, CreateMeetingRequest request) {
        return translateConstraintViolation(request.questionIds(), () -> tx.execute(status -> {
            studyAccessReader.requireLeader(userId, studyId);
            requireNoDuplicates(request.questionIds());
            requireNotPast(request.meetingDate());
            if (meetingRepository.findInProgressByStudyId(studyId).isPresent()) {
                throw new BusinessException(MeetingErrorCode.ACTIVE_MEETING_EXISTS);
            }
            List<QuestionInfo> questions = requireQuestionsOfStudy(studyId, request.questionIds());
            requireNotInAnyRange(request.questionIds());

            Meeting meeting = meetingRepository.save(Meeting.create(studyId, request.title(), request.meetingDate()));
            markInUseBeforeRange(problemSetIds(questions));
            saveRange(meeting, request.questionIds());
            events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.MEETING_CREATED));
            return toResponse(meeting, questions);
        }));
    }

    /**
     * 고른 문제집마다 아직 어느 범위에도 들지 않은 문제. 요청한 문제집 순서이고, 같은 id는 한 번만 돌려줍니다.
     *
     * @throws BusinessException 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}, 이 스터디의 문제집이 아니면 404
     *         {@code NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public List<RangeOptionResponse> rangeOptions(Long userId, Long studyId, List<Long> problemSetIds) {
        studyAccessReader.requireMember(userId, studyId);
        Map<Long, List<QuestionInfo>> bySet = new LinkedHashMap<>();
        for (Long problemSetId : new LinkedHashSet<>(problemSetIds)) {
            List<QuestionInfo> questions = questionReader.questionsOf(problemSetId);
            // 문제집은 문제가 1개 이상이라 빈 목록은 없는 문제집이다
            if (questions.isEmpty() || !studyId.equals(questions.get(0).studyId())) {
                throw new BusinessException(GlobalErrorCode.NOT_FOUND);
            }
            bySet.put(problemSetId, questions);
        }
        List<Long> allIds = bySet.values().stream().flatMap(List::stream).map(QuestionInfo::questionId).toList();
        Set<Long> inRange = allIds.isEmpty() ? Set.of()
                : new HashSet<>(meetingQuestionRepository.findQuestionIdsInAnyRange(allIds));
        return bySet.entrySet().stream()
                .map(e -> new RangeOptionResponse(e.getKey(), e.getValue().get(0).problemSetTitle(),
                        e.getValue().size(),
                        e.getValue().stream().map(QuestionInfo::questionId).filter(id -> !inRange.contains(id))
                                .toList()))
                .toList();
    }

    /**
     * 진행 중인 모임. 없으면 empty.
     *
     * @throws BusinessException 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}
     */
    @Transactional(readOnly = true)
    public Optional<MeetingResponse> current(Long userId, Long studyId) {
        studyAccessReader.requireMember(userId, studyId);
        return meetingRepository.findInProgressByStudyId(studyId)
                .map(meeting -> toResponse(meeting, questionReader.getQuestions(
                        meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId()))));
    }

    /**
     * 보낸 항목만 바꿉니다. 제목과 날짜는 학습이 시작된 뒤에도 바뀝니다. 범위는 지금 범위와 순서까지 같으면 바꾸지 않은 것으로
     * 보고, 다르면 통째로 바꿉니다.
     *
     * <p>범위를 바꿀 때는 무엇보다 먼저 모임 버전을 올립니다. 같은 모임의 범위 변경이 동시에 오면 늦은 쪽은 이 단계에서 400
     * {@code CONCURRENT_MODIFICATION}이 되고, 그 요청의 범위 변경과 사용 표시도 함께 취소됩니다. 그래서 "빠진 문제의
     * 문제집이 다른 범위에 남았는가"를 확인하고 끄는 동안 다른 요청이 범위를 바꾸지 못합니다. 버전을 커밋 직전에 올리면 두 요청이
     * 범위 줄의 잠금을 서로 다른 순서로 잡아 교착 상태(500)가 날 수 있어 처음에 올립니다.
     *
     * <p>학습 시작 여부는 READ COMMITTED에서 범위 줄을 지운 뒤 확인해, 그 순간까지 커밋된 풀이를 봅니다. 답안 제출의 "열린
     * 문제 확인 → 저장"이 이 확인과 커밋 사이에 정확히 겹치면 지나칠 수 있고, 이 틈은 남는 위험으로 둡니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 스터디장이 아니면 403 {@code NOT_STUDY_LEADER},
     *         완료된 모임이면 400 {@code MEETING_COMPLETED}, 풀이 기록이 있는데 범위를 바꾸면 400
     *         {@code LEARNING_STARTED}, 범위에서 빠지는 안건의 O 기준을 바꿨으면 400 {@code CRITERION_CHANGED_IN_AGENDA}, 그 밖에는
     *         {@link #create}와 같습니다
     */
    public MeetingResponse update(Long userId, Long meetingId, UpdateMeetingRequest request) {
        List<Long> requestedIds = request.questionIds() == null ? List.of() : request.questionIds();
        return translateConstraintViolation(requestedIds, () -> updateTx.execute(status -> {
            Meeting meeting = meetingRepository.findById(meetingId)
                    .orElseThrow(() -> new BusinessException(GlobalErrorCode.NOT_FOUND));
            studyAccessReader.requireLeader(userId, meeting.getStudyId());
            if (!meeting.isInProgress()) {
                throw new BusinessException(MeetingErrorCode.MEETING_COMPLETED);
            }
            if (request.questionIds() != null) {
                requireNoDuplicates(request.questionIds());
            }
            boolean dateChanged = request.meetingDate() != null
                    && !request.meetingDate().equals(meeting.getMeetingDate());
            if (dateChanged) {
                requireNotPast(request.meetingDate());
            }
            List<Long> currentIds = meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId());
            boolean rangeChanged = request.questionIds() != null && !request.questionIds().equals(currentIds);

            if (rangeChanged) {
                meetingVersionLock.forceIncrement(meeting);
            }
            if (dateChanged) {
                meeting.changeMeetingDate(request.meetingDate());
            }
            if (request.title() != null) {
                meeting.changeTitle(request.title());
            }
            if (dateChanged || request.title() != null) events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.MEETING_UPDATED));
            if (rangeChanged) events.publishEvent(MeetingEvent.of(meeting, MeetingEvent.Kind.RANGE_CHANGED));
            if (!rangeChanged) {
                return toResponse(meeting, questionReader.getQuestions(currentIds));
            }
            return toResponse(meeting, changeRange(meeting, currentIds, request.questionIds()));
        }));
    }

    /**
     * 모임의 학습 현황. 완료된 모임도 볼 수 있습니다.
     *
     * @throws BusinessException 없는 모임이면 404 {@code NOT_FOUND}, 구성원이 아니면 403 {@code NOT_STUDY_MEMBER}
     */
    @Transactional(readOnly = true)
    public MeetingProgressResponse progress(Long userId, Long meetingId) {
        Meeting meeting = meetingRepository.findById(meetingId)
                .orElseThrow(() -> new BusinessException(GlobalErrorCode.NOT_FOUND));
        studyAccessReader.requireMember(userId, meeting.getStudyId());

        List<Long> questionIds = meetingQuestionRepository.findQuestionIdsByMeetingId(meeting.getId());
        int total = questionIds.size();
        Map<Long, Integer> completedByMember =
                learningStatReader.completedCountByMember(meeting.getStudyId(), questionIds);
        Map<Long, String> nicknames = userProfileReader.nicknames(completedByMember.keySet());

        int myCompleted = completedByMember.getOrDefault(userId, 0);
        List<MeetingProgressResponse.Member> members = completedByMember.entrySet().stream()
                .map(e -> new MeetingProgressResponse.Member(nicknames.get(e.getKey()), e.getValue(),
                        total == 0 ? 0 : (double) e.getValue() / total))
                .toList();
        long daysLeft = ChronoUnit.DAYS.between(LocalDate.now(clock), meeting.getMeetingDate());
        return new MeetingProgressResponse(meeting.getId(), meeting.getMeetingDate(), daysLeft, total,
                new MeetingProgressResponse.Me(myCompleted, total - myCompleted), members);
    }

    /** 부르기 전에 {@link MeetingVersionLock#forceIncrement}로 모임 버전을 올려 둡니다. */
    private List<QuestionInfo> changeRange(Meeting meeting, List<Long> currentIds, List<Long> newIds) {
        // 지운 뒤에 확인해야 그 사이 커밋된 풀이까지 본다. 예외가 나면 삭제도 함께 롤백된다
        meetingQuestionRepository.deleteByMeetingId(meeting.getId());
        if (learningStatReader.hasAnyAttempt(currentIds)) {
            throw new BusinessException(MeetingErrorCode.LEARNING_STARTED);
        }
        removeAgendaLeavingRange(meeting, currentIds, newIds);
        List<QuestionInfo> newQuestions = requireQuestionsOfStudy(meeting.getStudyId(), newIds);
        Set<Long> current = new HashSet<>(currentIds);
        requireNotInAnyRange(newIds.stream().filter(id -> !current.contains(id)).toList());

        Set<Long> newSetIds = problemSetIds(newQuestions);
        markInUseBeforeRange(newSetIds);
        saveRange(meeting, newIds);

        Set<Long> removedFromSets = problemSetIds(questionReader.getQuestions(currentIds));
        removedFromSets.removeAll(newSetIds);
        List<Long> unused = removedFromSets.stream().filter(this::noQuestionInAnyRange).toList();
        problemSetWriter.unmarkInUse(unused);
        return newQuestions;
    }

    /**
     * 범위에서 빠지는 문제의 안건을 지웁니다. 안건은 학습 시작 전에도 정할 수 있어 범위 변경과 겹칠 수 있습니다. O 기준을 바꾼
     * 안건이 빠지면 막습니다. 기준은 바뀌었는데 바뀐 근거(결론, 바뀌기 전 기준)가 기록에서 사라지기 때문입니다.
     */
    private void removeAgendaLeavingRange(Meeting meeting, List<Long> currentIds, List<Long> newIds) {
        Set<Long> kept = new HashSet<>(newIds);
        List<Long> leaving = currentIds.stream().filter(id -> !kept.contains(id)).toList();
        if (leaving.isEmpty()) {
            return;
        }
        List<AgendaItem> items = agendaItemRepository.findByMeetingIdAndQuestionIdIn(meeting.getId(), leaving);
        List<QuestionIdDetail> criterionChanged = items.stream().filter(AgendaItem::isCriterionChanged)
                .map(item -> new QuestionIdDetail(item.getQuestionId())).toList();
        if (!criterionChanged.isEmpty()) {
            throw new BusinessException(MeetingErrorCode.CRITERION_CHANGED_IN_AGENDA, criterionChanged);
        }
        agendaItemRepository.deleteAll(items);
    }

    /**
     * 문제집 사용 표시를 범위 줄보다 먼저 DB에 반영합니다. 문제집 삭제는 문제집 행을 잠근 뒤 문제를 지우는데, 범위 줄을 먼저
     * 저장하면 외래 키 확인으로 문제 행을 먼저 잡아 두 요청이 같은 행을 반대 순서로 잡고 교착 상태(500)가 됩니다. Hibernate는
     * flush할 때 INSERT를 UPDATE보다 먼저 보내므로 호출 순서만으로는 안 되고 여기서 바로 flush합니다.
     *
     * <p>그 사이 문제집이 지워졌으면 갱신이 0행이라 400 {@code CONCURRENT_MODIFICATION}입니다. 다시 시도하면 문제 확인에서 404가
     * 됩니다. {@code flush}를 직접 부르면 Spring의 예외 변환을 거치지 않으므로 여기서 코드로 바꿉니다.
     */
    private void markInUseBeforeRange(Set<Long> problemSetIds) {
        problemSetWriter.markInUse(problemSetIds);
        try {
            entityManager.flush();
        } catch (OptimisticLockException e) {
            throw new BusinessException(GlobalErrorCode.CONCURRENT_MODIFICATION);
        }
    }

    private boolean noQuestionInAnyRange(Long problemSetId) {
        List<Long> ids = questionReader.questionsOf(problemSetId).stream().map(QuestionInfo::questionId).toList();
        return ids.isEmpty() || meetingQuestionRepository.findQuestionIdsInAnyRange(ids).isEmpty();
    }

    private void saveRange(Meeting meeting, List<Long> questionIds) {
        for (int i = 0; i < questionIds.size(); i++) {
            meetingQuestionRepository.save(MeetingQuestion.create(meeting, questionIds.get(i), i + 1));
        }
    }

    private static void requireNoDuplicates(List<Long> questionIds) {
        if (new HashSet<>(questionIds).size() != questionIds.size()) {
            throw new BusinessException(GlobalErrorCode.VALIDATION_ERROR,
                    List.of(new FieldDetail("questionIds", "중복된 문제가 있습니다.")));
        }
    }

    /** 오늘은 허용합니다. Bean Validation의 {@code @FutureOrPresent}는 시스템 시각을 써서 주입한 {@code Clock}으로 확인합니다. */
    private void requireNotPast(LocalDate meetingDate) {
        if (meetingDate.isBefore(LocalDate.now(clock))) {
            throw new BusinessException(GlobalErrorCode.VALIDATION_ERROR,
                    List.of(new FieldDetail("meetingDate", "오늘이거나 그 뒤여야 합니다.")));
        }
    }

    /** 요청 순서대로 문제 정보. 없는 문제나 다른 스터디의 문제가 섞이면 존재를 드러내지 않도록 같은 404입니다. */
    private List<QuestionInfo> requireQuestionsOfStudy(Long studyId, List<Long> questionIds) {
        List<QuestionInfo> questions = questionReader.getQuestions(questionIds);
        if (questions.size() != questionIds.size()
                || questions.stream().anyMatch(q -> !studyId.equals(q.studyId()))) {
            throw new BusinessException(GlobalErrorCode.NOT_FOUND);
        }
        return questions;
    }

    private void requireNotInAnyRange(List<Long> questionIds) {
        if (questionIds.isEmpty()) {
            return;
        }
        List<Long> taken = meetingQuestionRepository.findQuestionIdsInAnyRange(questionIds);
        if (!taken.isEmpty()) {
            throw alreadyInRange(questionIds, taken);
        }
    }

    /** {@code details}는 요청 순서로 둡니다. */
    private static BusinessException alreadyInRange(List<Long> requested, List<Long> taken) {
        Set<Long> takenSet = new HashSet<>(taken);
        return new BusinessException(MeetingErrorCode.QUESTION_ALREADY_IN_RANGE,
                requested.stream().filter(takenSet::contains).map(QuestionIdDetail::new).toList());
    }

    private static Set<Long> problemSetIds(List<QuestionInfo> questions) {
        Set<Long> ids = new LinkedHashSet<>();
        questions.forEach(q -> ids.add(q.problemSetId()));
        return ids;
    }

    /**
     * 확인과 저장 사이에 다른 요청이 먼저 커밋해 고유 제약이 깨지면 그 규칙의 코드로 바꿉니다. 이미 실패한 트랜잭션 밖이라
     * 새로 조회하면 먼저 커밋한 요청의 범위가 보이므로, 겹친 문제를 {@code details}에 담을 수 있습니다. 문제를 가리키는 외래 키가
     * 깨지면 그 사이 문제집이 지워진 것이라 {@code CONCURRENT_MODIFICATION}입니다.
     */
    private <T> T translateConstraintViolation(List<Long> questionIds, Supplier<T> action) {
        try {
            return action.get();
        } catch (DataIntegrityViolationException e) {
            if (violates(e, IN_PROGRESS_CONSTRAINT)) {
                throw new BusinessException(MeetingErrorCode.ACTIVE_MEETING_EXISTS);
            }
            if (violates(e, QUESTION_CONSTRAINT)) {
                List<Long> taken = questionIds.isEmpty() ? List.of()
                        : meetingQuestionRepository.findQuestionIdsInAnyRange(questionIds);
                throw alreadyInRange(questionIds, taken);
            }
            // 범위 변경(READ COMMITTED)에서 문제 확인 뒤 문제집이 지워지면, 사용 표시가 그 문제집을 건너뛰고 범위 줄 저장에서 걸린다
            if (violates(e, QUESTION_FOREIGN_KEY)) {
                throw new BusinessException(GlobalErrorCode.CONCURRENT_MODIFICATION);
            }
            throw e;
        }
    }

    private MeetingResponse toResponse(Meeting meeting, List<QuestionInfo> rangeQuestions) {
        Map<Long, RangeProblemSetBuilder> bySet = new LinkedHashMap<>();
        for (QuestionInfo q : rangeQuestions) {
            bySet.computeIfAbsent(q.problemSetId(), id -> new RangeProblemSetBuilder(id, q.problemSetTitle())).count++;
        }
        List<RangeProblemSet> problemSets = new ArrayList<>();
        bySet.values().forEach(b -> problemSets.add(new RangeProblemSet(b.id, b.title, b.count)));
        return new MeetingResponse(meeting.getId(), meeting.getTitle(), meeting.getMeetingDate(), meeting.getStatus(),
                problemSets, rangeQuestions.size());
    }

    private static final class RangeProblemSetBuilder {
        private final Long id;
        private final String title;
        private int count;

        private RangeProblemSetBuilder(Long id, String title) {
            this.id = id;
            this.title = title;
        }
    }

    /** 원인 예외 어디에든 그 고유 제약 이름이 있으면 true. MySQL은 "meeting.uk_..."처럼 테이블 이름을 붙이기도 합니다. */
    private static boolean violates(DataIntegrityViolationException e, String constraintName) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.contains(constraintName)) {
                return true;
            }
        }
        return false;
    }
}
