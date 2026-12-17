package com.recall.user.application;

import com.recall.user.domain.Provider;
import com.recall.user.domain.User;
import com.recall.user.domain.UserRepository;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * local 프로필에서 {@code /dev/login}으로 로그인할 가상 구성원을 만듭니다 (docs/DOMAIN_RULES.md "회원").
 *
 * <p>앱이 뜰 때 {@code provider = DEV}, {@code providerId = seed-1}~{@code seed-4} 사용자가 없으면 만들고, 있으면 그대로 둡니다.
 * 그래서 서버를 다시 띄워도 중복으로 생기지 않습니다. id는 자동 증가라 로컬 DB마다 다를 수 있어 로그로 알려 줍니다.
 *
 * <p>4명인 이유: 토론 후보는 "구성원 절반 이상이면서 2명 이상"이 푼 문제라(docs/DOMAIN_RULES.md "토론과 모임 완료") 혼자서도 여러 명의 풀이를 만들어 봐야 합니다.
 * Flyway 마이그레이션이 아니라 이 클래스로 넣는 이유: 배포 DB에 들어가지 않고, 마이그레이션(C 담당)을 건드리지 않습니다.
 */
@Component
@Profile("local")
public class DevUserSeeder implements ApplicationRunner {

    static final int SEED_USER_COUNT = 4;

    private static final Logger log = LoggerFactory.getLogger(DevUserSeeder.class);

    private final UserRepository userRepository;
    private final Clock clock;

    public DevUserSeeder(UserRepository userRepository, @Qualifier("clock") Clock clock) {
        this.userRepository = userRepository;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> lines = new ArrayList<>();
        for (int n = 1; n <= SEED_USER_COUNT; n++) {
            User user = findOrCreate(n);
            lines.add("seed-%d(%s) → userId %d".formatted(n, user.getNickname(), user.getId()));
        }
        log.info("/dev/login용 DEV 사용자: {}", String.join(", ", lines));
    }

    private User findOrCreate(int n) {
        String providerId = "seed-" + n;
        return userRepository.findByProviderAndProviderId(Provider.DEV, providerId)
                .orElseGet(() -> userRepository.save(
                        User.create(Provider.DEV, providerId, null, "개발용" + n, LocalDateTime.now(clock))));
    }
}
