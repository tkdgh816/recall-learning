package com.recall.user.infrastructure.jwt;

import com.recall.global.error.BusinessException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code Authorization: Bearer} 헤더의 Access Token을 검증해 User id(Long)를 인증 정보로 넣습니다.
 * 컨트롤러는 {@code @AuthenticationPrincipal Long userId}로 받습니다 (docs/CONVENTIONS.md "공통 규칙").
 *
 * <p>토큰이 만료됐거나 잘못됐으면 응답을 직접 쓰지 않고, 오류 코드를 요청 속성 {@link #ERROR_CODE_ATTRIBUTE}에 적은 뒤
 * 인증 없이 다음으로 넘깁니다. 인증이 필요한 경로면 {@link JwtAuthenticationEntryPoint}가 그 코드로 401을 응답하고,
 * 허용 경로({@code /api/auth/refresh} 등)는 만료된 헤더가 붙어 와도 그대로 처리됩니다.
 *
 * <p>Spring 빈으로 등록하지 않습니다. 빈으로 두면 Spring Boot가 서블릿 필터로도 등록해 Security 체인 밖에서 한 번 더 실행됩니다.
 * {@code SecurityConfig}가 직접 만들어 Security 체인에만 넣습니다.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String ERROR_CODE_ATTRIBUTE = JwtAuthenticationFilter.class.getName() + ".ERROR_CODE";

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtProvider jwtProvider;

    public JwtAuthenticationFilter(JwtProvider jwtProvider) {
        this.jwtProvider = jwtProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            authenticate(request, header.substring(BEARER_PREFIX.length()).trim());
        }
        filterChain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, String token) {
        try {
            var verified = jwtProvider.verified(token);
            request.setAttribute("accessExpiresAt", verified.expiresAt());
            Long userId = verified.id();
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
            SecurityContextHolder.setContext(context);
        } catch (BusinessException e) {
            request.setAttribute(ERROR_CODE_ATTRIBUTE, e.getErrorCode());
        }
    }
}
