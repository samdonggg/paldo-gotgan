package com.ok.member.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * 로그인 아이디별 시도 제한 설정.
 * 기본값은 측정이 아니라 판단으로 정한 시작값이다. 근거는 {@code docs/decisions/member/3-login-attempt-limit.md}에 있다.
 *
 * @param maxFailures   막기 전까지 허용하는 실패 횟수
 * @param window        첫 시도부터 횟수를 세는 시간
 * @param blockDuration 한도에 닿은 뒤 막는 시간
 */
@ConfigurationProperties(prefix = "auth.login-attempt")
public record LoginAttemptProperties(
        @DefaultValue("10") int maxFailures,
        @DefaultValue("10m") Duration window,
        @DefaultValue("10m") Duration blockDuration
) {

    /**
     * 잘못된 값이면 첫 로그인이 아니라 기동에서 실패하게 한다.
     */
    public LoginAttemptProperties {
        if (maxFailures < 1) {
            throw new IllegalArgumentException("auth.login-attempt.max-failures는 1 이상이어야 합니다.");
        }
        if (window.toMillis() < 1 || blockDuration.toMillis() < 1) {
            throw new IllegalArgumentException("auth.login-attempt의 시간은 1밀리초 이상이어야 합니다.");
        }
    }

}
