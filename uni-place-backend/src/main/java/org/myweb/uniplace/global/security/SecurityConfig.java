package org.myweb.uniplace.global.security;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.security.oauth.CustomOAuth2UserService;
import org.myweb.uniplace.global.security.oauth.CustomAuthorizationRequestResolver;
import org.myweb.uniplace.global.security.oauth.HttpCookieOAuth2AuthorizationRequestRepository;
import org.myweb.uniplace.global.security.oauth.OAuth2FailureHandler;
import org.myweb.uniplace.global.security.oauth.OAuth2SuccessHandler;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtProvider jwtProvider;
    private final UserRepository userRepository;
    private final CurrentAdministrator currentAdministrator;
    private final CustomOAuth2UserService customOAuth2UserService;
    private final OAuth2SuccessHandler oAuth2SuccessHandler;
    private final OAuth2FailureHandler oAuth2FailureHandler;
    private final RestAuthenticationEntryPoint restAuthenticationEntryPoint;
    private final RestAccessDeniedHandler restAccessDeniedHandler;
    private final ClientRegistrationRepository clientRegistrationRepository;
    @Value("${APP_CORS_ALLOWED_ORIGINS:*}")
    private String corsAllowedOrigins;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        JwtAuthFilter jwtAuthFilter = new JwtAuthFilter(jwtProvider, userRepository);

        http
            .csrf(csrf -> csrf.disable())
            .cors(Customizer.withDefaults())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(eh -> eh
                .authenticationEntryPoint(restAuthenticationEntryPoint)
                .accessDeniedHandler(restAccessDeniedHandler)
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/auth/signup").permitAll()
                .requestMatchers("/auth/login").permitAll()
                .requestMatchers("/auth/guest-token").permitAll()
                .requestMatchers("/auth/refresh").permitAll()
                .requestMatchers("/auth/logout").permitAll()
                .requestMatchers("/auth/check-nickname").permitAll()
                .requestMatchers("/auth/oauth2/kakao/complete").permitAll()
                .requestMatchers("/auth/oauth2/google/complete").permitAll()
                .requestMatchers("/ai/chat/admin-chatbot", "/ai/admin/stock-alerts")
                        .access((authentication, context) ->
                                new AuthorizationDecision(currentAdministrator.matches(authentication.get().getPrincipal())))
                .requestMatchers(HttpMethod.GET, "/ai/payment/order-form/download/**").authenticated()
                .requestMatchers("/ai/payment/order-form",
                        "/ai/payment/order-form/requests/**",
                        "/ai/payment/order-suggestion").hasRole("ADMIN")
                .requestMatchers("/ai/**").authenticated()
                .requestMatchers("/error").permitAll()
                .requestMatchers("/member/login").permitAll()
                .requestMatchers("/login/**").permitAll()
                .requestMatchers("/oauth2/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/swagger-ui/**", "/v4/api-docs/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/payments/callback/*/approval").permitAll()
                .requestMatchers(HttpMethod.GET, "/payments/callback/*/cancel").permitAll()
                .requestMatchers(HttpMethod.GET, "/payments/callback/*/fail").permitAll()
                .requestMatchers("/payments/webhook/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/tour-reservations/rooms").permitAll()
                .requestMatchers(HttpMethod.GET, "/tour-reservations/slots").permitAll()
                .requestMatchers(HttpMethod.POST, "/tour-reservations").permitAll()
                .requestMatchers(HttpMethod.POST, "/tour-reservations/lookup", "/tour-reservations/recover").permitAll()
                .requestMatchers(HttpMethod.PUT, "/tour-reservations/cancel/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/buildings/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/buildings").permitAll()
                .requestMatchers(HttpMethod.GET, "/rooms/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/rooms").permitAll()
                .requestMatchers(HttpMethod.GET, "/spaces/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/spaces").permitAll()
                .requestMatchers(HttpMethod.GET, "/products").permitAll()
                .requestMatchers(HttpMethod.GET, "/products/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/banners").permitAll()
                .requestMatchers(HttpMethod.GET, "/banners/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/reviews").permitAll()
                .requestMatchers(HttpMethod.GET, "/reviews/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/boards").permitAll()
                .requestMatchers(HttpMethod.GET, "/boards/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/reviews/*/likes").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/reviews/*/likes").authenticated()
                .requestMatchers(HttpMethod.POST, "/reviews").authenticated()
                .requestMatchers(HttpMethod.PUT, "/reviews/**").authenticated()
                .requestMatchers(HttpMethod.DELETE, "/reviews/**").authenticated()
                .requestMatchers(HttpMethod.GET, "/notices").permitAll()
                .requestMatchers(HttpMethod.GET, "/notices/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/notices").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PUT, "/notices/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/notices/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/faqs").permitAll()
                .requestMatchers(HttpMethod.GET, "/faqs/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/faqs").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PUT, "/faqs/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/faqs/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/complains/me").authenticated()
                .requestMatchers(HttpMethod.GET, "/complains").authenticated()
                .requestMatchers(HttpMethod.GET, "/complains/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/complains").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.PUT, "/complains/**").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.PATCH, "/complains/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/complains/**").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.GET, "/qna/all").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/qna").authenticated()
                .requestMatchers(HttpMethod.GET, "/qna/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/qna").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.POST, "/qna/**").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.PUT, "/qna/**").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers(HttpMethod.PATCH, "/qna/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/qna/**").hasAnyRole("ADMIN", "TENANT")
                .requestMatchers("/static-files/AI_DOCUMENT/**", "/static-files/CONTRACT/**",
                        "/static-files/INSPECTION/**").denyAll()
                .requestMatchers(HttpMethod.GET, "/files/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/files").permitAll()            
                .requestMatchers(HttpMethod.POST, "/files").permitAll()
                .requestMatchers("/auth/find-email").permitAll()
                .requestMatchers("/auth/reset-password/request").permitAll()
                .requestMatchers("/auth/reset-password/verify").permitAll()
                .requestMatchers("/auth/reset-password/confirm").permitAll()
                .requestMatchers("/auth/face/login").permitAll()     // 얼굴 로그인 (하위호환)
                .requestMatchers("/auth/face/match").permitAll()     // 1단계: 얼굴 매칭
                .requestMatchers("/auth/face/select").permitAll()    // 2단계: 계정 선택
                .requestMatchers("/auth/face/register").authenticated()
                .requestMatchers("/auth/face/count").authenticated()
                .requestMatchers("/auth/face").authenticated()
                .requestMatchers("/v1/ai/tools/execute").permitAll()
                .requestMatchers(HttpMethod.POST, "/v1/ai/files/upload").permitAll()
                .requestMatchers(HttpMethod.POST, "/v1/ai/order-notifications").permitAll()
                .requestMatchers("/auth/email/send-code").permitAll()
                .requestMatchers("/auth/email/verify-code").permitAll()
                .requestMatchers(HttpMethod.DELETE, "/files").permitAll()
                .requestMatchers(HttpMethod.GET, "/admin/common-codes/PRODUCT_CATEGORY").permitAll()
                .requestMatchers("/contracts/**", "/building-access/**").hasAnyRole("USER", "TENANT", "ADMIN")
                .requestMatchers("/admin/inspections/**", "/admin/contracts/**", "/admin/residents/**",
                        "/admin/monthly-charges/**", "/admin/payments/**", "/admin/refunds/**",
                        "/admin/boards/**", "/admin/replies/**",
                        "/admin/room-services/**", "/admin/orders/**", "/admin/products/**",
                        "/admin/buildings/**", "/admin/rooms/**", "/admin/spaces/**", "/admin/property/**")
                        .access((authentication, context) ->
                                new AuthorizationDecision(currentAdministrator.matches(authentication.get().getPrincipal())))
                .requestMatchers("/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated()
            )
            .oauth2Login(oauth2 -> oauth2
                .loginPage("/login")
                .authorizationEndpoint(authorization -> authorization
                    .authorizationRequestResolver(new CustomAuthorizationRequestResolver(clientRegistrationRepository))
                    .authorizationRequestRepository(new HttpCookieOAuth2AuthorizationRequestRepository())
                )
                .successHandler(oAuth2SuccessHandler)
                .failureHandler(oAuth2FailureHandler)
                .userInfoEndpoint(userInfo -> userInfo.userService(customOAuth2UserService))
                .permitAll()
            )
            .logout(logout -> logout
                .logoutUrl("/member/logout")
                .logoutSuccessUrl("/")
                .permitAll()
            );

        http.addFilterBefore(new JwtExceptionFilter(), UsernamePasswordAuthenticationFilter.class);
        http.addFilterAfter(jwtAuthFilter, JwtExceptionFilter.class);

        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(
            Arrays.stream(corsAllowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList()
        );
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.addExposedHeader(RequestIdFilter.HEADER);
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
