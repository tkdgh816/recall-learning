package com.recall.learning.domain;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReviewStateRepository {

    List<ReviewState> findByQuestionIdInAndUserIdIn(Collection<Long> questionIds, Collection<Long> userIds);

    ReviewState save(ReviewState reviewState);

    Optional<ReviewState> findByUserIdAndQuestionId(Long userId, Long questionId);

    /**
     * 채점하려고 읽습니다. 낙관적 락 {@code OPTIMISTIC_FORCE_INCREMENT}로 읽어, 값이 안 바뀌는 채점(같은 날 X를 또 채점 등)도
     * 커밋할 때 {@code version}이 올라갑니다. 같은 풀이를 동시에 채점하면 한쪽은 낙관적 락 충돌로 실패합니다.
     * 트랜잭션 안에서 불러야 합니다. {@link #findByUserIdAndQuestionId}의 동작은 그대로입니다.
     */
    Optional<ReviewState> findForGrading(Long userId, Long questionId);

    /** 그 문제에 대해 {@code userIds}가 가진 복습 상태. 상태가 없는 사용자는 결과에 없습니다. */
    List<ReviewState> findByQuestionIdAndUserIdIn(Long questionId, Collection<Long> userIds);

    /**
     * 오늘의 학습 복습 대상 수: 예정일이 {@code today}이거나 지났고, 채점하지 않은 풀이가 없는 문제.
     * 채점 전 풀이가 있는 문제는 "이어서 채점할 풀이"로 따로 보여 주므로 뺍니다.
     */
    long countDue(Long userId, LocalDate today);

    /** {@link #countDue}와 같은 대상을 확신 오답 → 예정일이 오래된 순 → 문제 id 순으로 최대 {@code limit}개. */
    List<ReviewState> findDue(Long userId, LocalDate today, int limit);
}
