package com.miniwms;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Security {
    static final String LOGIN_CHANNEL = "wms.login.channel";
    static final String MINI_PROGRAM = "MINI_PROGRAM";
    static final String WEB = "WEB";
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    CookieCsrfTokenRepository csrfRepository() { return CookieCsrfTokenRepository.withHttpOnlyFalse(); }

    @Bean
    SecurityContextRepository securityContextRepository() { return new HttpSessionSecurityContextRepository(); }

    @Bean
    SecurityFilterChain securityChain(HttpSecurity http, Accounts accounts, CookieCsrfTokenRepository csrfRepository,
                                      SecurityContextRepository contextRepository) throws Exception {
        return http
                .securityContext(context -> context.securityContextRepository(contextRepository))
                .csrf(csrf -> csrf.csrfTokenRepository(csrfRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/auth/login", "/api/auth/password").denyAll()
                        .requestMatchers(HttpMethod.GET, "/api/branding", "/api/branding/logo.png").permitAll()
                        .requestMatchers("/api/auth/csrf", "/api/auth/wechat/login", "/error").permitAll()
                        .requestMatchers("/api/auth/wechat/web/start", "/api/auth/wechat/web/status", "/api/auth/wechat/web/complete").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/wechat/demo-warehouse").authenticated()
                        .requestMatchers("/api/auth/me", "/api/auth/profile").authenticated()
                        .requestMatchers("/api/admin/**", "/api/products", "/api/products/**", "/api/shelves", "/api/shelves/**", "/api/reports/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/slots", "/api/slots/*/qrcode").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.PUT, "/api/slots/*", "/api/slots/*/piece-count").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/slots/*/unbind", "/api/slots/*/qrcode").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/slots/*").hasRole("ADMIN")
                        .requestMatchers("/api/**").hasAnyRole("ADMIN", "OPERATOR")
                        .anyRequest().permitAll())
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) -> reply(res, 401, "请先登录"))
                        .accessDeniedHandler((req, res, ex) -> {
                            var auth = SecurityContextHolder.getContext().getAuthentication();
                            if (auth != null && auth.getPrincipal() instanceof Accounts.Principal user && !user.approved()) {
                                res.setStatus(403); res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                                res.setContentType("application/json");
                                res.getWriter().write("{\"code\":\"ACCOUNT_PENDING\",\"message\":\"账号尚未授权，请联系管理员\"}");
                            } else reply(res, 403, "权限不足或登录凭据已过期");
                        }))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .logoutSuccessHandler((req, res, auth) -> res.setStatus(204)))
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                            throws ServletException, IOException {
                        var auth = SecurityContextHolder.getContext().getAuthentication();
                        if (auth != null && !(auth instanceof AnonymousAuthenticationToken)
                                && auth.getPrincipal() instanceof Accounts.Principal principal
                                && req.getRequestURI().startsWith(req.getContextPath() + "/api/")) {
                            var current = accounts.find(principal.id());
                            var session = req.getSession(false);
                            var channel = session == null ? null : session.getAttribute(LOGIN_CHANNEL);
                            if (!current.active() || !current.wechatBound()
                                    || (!MINI_PROGRAM.equals(channel) && !WEB.equals(channel))
                                    || !current.getPassword().equals(principal.getPassword())
                                    || !current.username().equals(principal.username())) {
                                if (session != null) session.invalidate();
                                SecurityContextHolder.clearContext();
                            } else {
                                SecurityContextHolder.getContext().setAuthentication(
                                        UsernamePasswordAuthenticationToken.authenticated(current, null, current.getAuthorities()));
                                String path = req.getRequestURI().substring(req.getContextPath().length());
                                if (WEB.equals(channel) && !current.employeeNameSet()
                                        && !java.util.Set.of("/api/auth/me", "/api/auth/profile", "/api/auth/csrf",
                                                "/api/branding", "/api/branding/logo.png").contains(path)) {
                                    res.setStatus(403); res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                                    res.setContentType("application/json");
                                    res.getWriter().write("{\"code\":\"EMPLOYEE_NAME_REQUIRED\",\"message\":\"请先设置员工姓名\"}");
                                    return;
                                }
                            }
                        }
                        chain.doFilter(req, res);
                    }
                }, AuthorizationFilter.class)
                .build();
    }

    private static void reply(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
