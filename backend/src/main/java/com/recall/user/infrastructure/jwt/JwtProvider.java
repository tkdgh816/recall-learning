package com.recall.user.infrastructure.jwt;

import com.recall.global.error.BusinessException;
import com.recall.user.domain.AccessTokenIssuer;
import com.recall.user.domain.UserErrorCode;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Access Token(JWT)을 만들고 검증합니다 (docs/API_SPEC.md "인증").
 *
 * <ul>
 *   <li>서명은 HS256. 키는 {@code jwt.secret}(환경 변수 {@code JWT_SECRET})의 UTF-8 바이트이며 32바이트 이상이어야 합니다.
 *       짧으면 생성자에서 예외가 나 애플리케이션이 뜨지 않습니다.</li>
 *   <li>내용은 {@code sub}(User id), {@code iat}, {@code exp}만 담습니다.</li>
 *   <li>시각은 주입받은 {@link Clock} 기준입니다. 테스트에서 고정된 Clock으로 만료를 확인합니다.</li>
 * </ul>
 */
@Component
public class JwtProvider implements AccessTokenIssuer {

    private final SecretKey key;
    private final Duration accessTokenValidity;
    private final Clock clock;
    private final JwtParser parser;

    public JwtProvider(@Value("${jwt.secret}") String secret,
                       @Value("${jwt.access-token-validity}") Duration accessTokenValidity,
                       Clock clock) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenValidity = accessTokenValidity;
        this.clock = clock;
        this.parser = Jwts.parser()
                .verifyWith(key)
                .clock(() -> Date.from(clock.instant()))
                .build();
    }

    @Override
    public String createAccessToken(Long userId) {
        Instant now = clock.instant();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessTokenValidity)))
                // 키 길이에 따라 HS384·HS512가 자동으로 골라지지 않도록 HS256을 지정한다
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    @Override
    public long accessTokenValiditySeconds() {
        return accessTokenValidity.toSeconds();
    }

    /**
     * 토큰을 검증하고 User id를 돌려줍니다.
     *
     * @throws BusinessException 만료면 {@code TOKEN_EXPIRED}, 서명·형식이 틀리면 {@code INVALID_TOKEN}
     */
    public Long parseUserId(String token) {
        return verified(token).id();
    }

    public record Verified(long id, Instant expiresAt) {}

    public Verified verified(String token) {
        try {
            var claims = parser.parseSignedClaims(token).getPayload();
            if (claims.getExpiration() == null) throw new IllegalArgumentException();
            return new Verified(Long.parseLong(claims.getSubject()), claims.getExpiration().toInstant());
        } catch (ExpiredJwtException e) {
            throw new BusinessException(UserErrorCode.TOKEN_EXPIRED);
        } catch (JwtException | IllegalArgumentException e) {
            // IllegalArgumentException: 빈 토큰, sub가 없거나 숫자가 아님(NumberFormatException)
            throw new BusinessException(UserErrorCode.INVALID_TOKEN);
        }
    }
}
