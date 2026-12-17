package com.recall.learning.application;

import com.recall.learning.domain.ReviewState;
import com.recall.learning.domain.ReviewStateRepository;
import com.recall.study.application.StudyAccessReader;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.LinkedHashMap;
import java.util.Map;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * meeting에 제공하는 learning 계약: 공동 복습 반영.
 *
 * <p>공통 규칙: 권한은 부르는 쪽이 먼저 확인하고, 이 계약은 다시 확인하지 않습니다. 새 트랜잭션을 열지 않고
 * 모임 완료 트랜잭션에 참여합니다. 그래야 일부 구성원에게만 반영되는 일이 없습니다.
 */
@Component
public class ReviewScheduleWriter {

    private final ReviewStateRepository reviewStateRepository;
    private final StudyAccessReader studyAccessReader;

    public ReviewScheduleWriter(ReviewStateRepository reviewStateRepository, StudyAccessReader studyAccessReader) {
        this.reviewStateRepository = reviewStateRepository;
        this.studyAccessReader = studyAccessReader;
    }

    @PersistenceContext
    private EntityManager entityManager;

    // 실험에서만 ReflectionTestUtils로 대안을 선택한다.
    private int chunkSize = Integer.MAX_VALUE;
    private int batchSize = 0;
    private boolean reuseOnly = false;
    private boolean bulkComparison = false;

    /** 문제 순서대로 변경된 회원 수를 반환한다. 모든 변경은 모임 완료 트랜잭션에 참여한다. */
    @Transactional
    public Map<Long, Integer> pullForwardReviews(Long studyId, List<Long> questions, LocalDate latest) {
        Map<Long, Integer> counts = new LinkedHashMap<>();
        questions.forEach(q -> counts.put(q, 0));
        if (questions.isEmpty()) return counts;
        var members = studyAccessReader.activeMemberIds(studyId);
        if (members.isEmpty()) return counts;
        // V5 비교 전용. 엔티티별 이전 버전 비교가 없으므로 기본 경로에 사용하지 않는다.
        if (bulkComparison) {
            var rows = entityManager.createQuery("""
                    select s.questionId, count(s) from ReviewState s
                    where s.questionId in :questions and s.userId in :members and s.nextReviewDate > :latest
                    group by s.questionId
                    """, Object[].class)
                    .setParameter("questions", questions).setParameter("members", members)
                    .setParameter("latest", latest).getResultList();
            rows.forEach(r -> counts.put((Long) r[0], Math.toIntExact((Long) r[1])));
            int updated = entityManager.createQuery("""
                    update ReviewState s set s.nextReviewDate=:latest, s.version=s.version+1,
                    s.updatedAt=local datetime
                    where s.questionId in :questions and s.userId in :members and s.nextReviewDate > :latest
                    """).setParameter("questions", questions).setParameter("members", members)
                    .setParameter("latest", latest).executeUpdate();
            if (updated != counts.values().stream().mapToInt(Integer::intValue).sum()) {
                throw new IllegalStateException("공동 복습 대상 변경");
            }
            return counts;
        }
        if (batchSize > 0) entityManager.unwrap(org.hibernate.Session.class).setJdbcBatchSize(batchSize);

        for (int start = 0; start < questions.size();) {
            int end = start + Math.min(chunkSize, questions.size() - start);
            var chunk = questions.subList(start, end);
            var states = reuseOnly
                    ? reviewStateRepository.findByQuestionIdAndUserIdIn(chunk.getFirst(), members)
                    : reviewStateRepository.findByQuestionIdInAndUserIdIn(chunk, members);
            for (var state : states) {
                if (state.pullForward(latest)) counts.merge(state.getQuestionId(), 1, Integer::sum);
            }
            if (!reuseOnly && end < questions.size()) {
                entityManager.flush();
                states.forEach(entityManager::detach);
            }
            start = end;
        }
        return counts;
    }

    /**
     * 그 문제의 복습 상태가 있는 활동 중인(ACTIVE) 구성원의 다음 복습일을 {@code min(기존, latest)}로 바꿉니다. 단계는 유지합니다.
     *
     * <p>{@code latest}는 부르는 쪽이 이미 "모임 완료일 + 3일"로 계산해 넘기는 날짜입니다.
     * learning은 3일을 더하지 않고 받은 날짜를 그대로 상한으로 씁니다.
     *
     * <p>트랜잭션 없이 불려도 변경이 사라지지 않도록 {@code REQUIRED}로 두며, 이미 열린 트랜잭션이 있으면 그것에 참여합니다.
     * 각 상태를 불러 하나씩 고치므로(벌크 UPDATE 아님) 낙관적 락 version이 올라가고, 같은 시점 채점과 부딪히면
     * 낙관적 락 예외가 부르는 쪽으로 전파됩니다.
     *
     * @return 다음 복습일이 바뀐 인원 수
     */
    @Transactional
    public int pullForwardReview(Long studyId, Long questionId, LocalDate latest) {
        List<Long> memberIds = studyAccessReader.activeMemberIds(studyId);
        if (memberIds.isEmpty()) {
            return 0;
        }
        int changed = 0;
        for (ReviewState state : reviewStateRepository.findByQuestionIdAndUserIdIn(questionId, memberIds)) {
            if (state.pullForward(latest)) {
                changed++;
            }
        }
        return changed;
    }
}
