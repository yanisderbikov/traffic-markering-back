package ru.trafficmarkering.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.JwtTokenService;

import java.io.IOException;
import java.util.List;

/**
 * Единая точка разбора токенов: JWT пользователя и общий межсервисный секрет.
 * Фильтр только опознаёт, кто пришёл, и кладёт роль в контекст —
 * решение «пускать или нет» принимает WebSecurityConfig.
 * Роль пользователя берётся из базы, а не из токена: токен живёт неделю и не отзывается,
 * а смена роли или переименование учётки должны действовать сразу.
 */
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final String AUTH_HEADER = "Authorization";
    /** Межсервисный токен: так ходит внешний анализатор просмотров */
    private static final String SERVICE_HEADER = "X-Auth-Token";
    private static final String PREFIX = "Bearer ";

    private final JwtTokenService jwtTokenService;
    private final UserRepository userRepository;

    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain) throws ServletException, IOException {

        String bearer = extractBearer(request.getHeader(AUTH_HEADER));

        // Сервисный секрет принимаем и в X-Auth-Token, и в Bearer:
        // внешнему анализатору так проще, чем городить отдельный клиент
        if (jwtTokenService.isServiceToken(request.getHeader(SERVICE_HEADER))
                || jwtTokenService.isServiceToken(bearer)) {
            authenticate("service", Role.SERVICE);
        } else if (StringUtils.hasText(bearer) && jwtTokenService.isValid(bearer)) {
            // Учётки с логином из токена нет (удалена или почта стала логином вместо tg:<id>) —
            // запрос идёт анонимным. Ошибку базы не глушим: 401 разлогинил бы фронт из-за сбоя
            String username = jwtTokenService.getUsername(bearer);
            if (StringUtils.hasText(username)) {
                userRepository.findByUsername(username)
                        .ifPresent(user -> authenticate(user.getUsername(), user.getRole()));
            }
        }

        filterChain.doFilter(request, response);
    }

    private void authenticate(String principal, Role role) {
        List<SimpleGrantedAuthority> authorities = role.implied().stream()
                .map(implied -> new SimpleGrantedAuthority("ROLE_" + implied.name()))
                .toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
    }

    private String extractBearer(String header) {
        if (StringUtils.hasText(header) && header.startsWith(PREFIX)) {
            return header.substring(PREFIX.length());
        }
        return null;
    }
}
