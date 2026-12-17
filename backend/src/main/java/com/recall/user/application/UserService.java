package com.recall.user.application;

import com.recall.global.error.BusinessException;
import com.recall.global.error.GlobalErrorCode;
import com.recall.study.application.StudyAccessReader;
import com.recall.user.application.dto.MeResponse;
import com.recall.user.domain.OAuthProfile;
import com.recall.user.domain.User;
import com.recall.user.domain.UserRepository;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import java.time.LocalDateTime;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 내 정보와 소셜 로그인 사용자 등록을 다룹니다 (docs/API_SPEC.md "인증", docs/DOMAIN_RULES.md "회원").
 */
@Service
public class UserService {

    private final UserRepository userRepository;
    /** {@code users.nickname} VARCHAR(20) */
    static final int MAX_NICKNAME_LENGTH = 20;

    private final StudyAccessReader studyAccessReader;
    private final Clock clock;

    public UserService(UserRepository userRepository, StudyAccessReader studyAccessReader, @Qualifier("clock") Clock clock) {
        this.userRepository = userRepository;
        this.studyAccessReader = studyAccessReader;
        this.clock = clock;
    }

    /**
     * 소셜 로그인 사용자를 (provider, providerId)로 찾고, 없으면 만듭니다(=가입). 찾은 사용자는 email만 바꾸고 닉네임은 그대로 둡니다.
     *
     * <p>같은 계정이 동시에 처음 로그인하면 둘 중 하나는 고유 제약 위반({@code DataIntegrityViolationException})으로 이
     * 트랜잭션이 롤백됩니다. {@link OAuthLoginService}가 트랜잭션 밖에서 잡아 이 메서드를 한 번 더 부르면 새 트랜잭션에서 먼저
     * 만들어진 사용자를 찾습니다 (docs/ERD.md "고유 제약").
     *
     * @return 사용자 id
     */
    @Transactional
    public Long registerOAuthUser(OAuthProfile profile) {
        return userRepository.findByProviderAndProviderId(profile.provider(), profile.providerId())
                .map(user -> {
                    user.updateEmail(profile.email());
                    return user.getId();
                })
                .orElseGet(() -> userRepository.save(User.create(profile.provider(), profile.providerId(),
                        profile.email(), initialNickname(profile.name()), LocalDateTime.now(clock))).getId());
    }

    /** 제공자 프로필 이름. 없으면 {@code 사용자1234} 형태, 20자가 넘으면 앞 20자 (글자 단위, 이모지도 한 글자). */
    static String initialNickname(String name) {
        if (name == null || name.isBlank()) {
            return "사용자" + String.format("%04d", ThreadLocalRandom.current().nextInt(10_000));
        }
        String stripped = name.strip();
        return stripped.codePoints().limit(MAX_NICKNAME_LENGTH)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    /**
     * 내 정보와 소속 스터디. 소속 스터디는 study의 읽기 계약으로 채웁니다 (docs/CONVENTIONS.md "도메인 간 계약").
     *
     * @throws BusinessException 토큰의 사용자가 DB에 없으면 404 {@code NOT_FOUND}
     */
    @Transactional(readOnly = true)
    public MeResponse me(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(GlobalErrorCode.NOT_FOUND));
        return MeResponse.of(user, studyAccessReader.currentMembership(userId).orElse(null));
    }
}
