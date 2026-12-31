package com.ok.member.auth.adapter.out.attempt;

import com.ok.common.security.AttemptCounter;
import com.ok.member.auth.application.port.out.LoginAttemptRecorder;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * {@link LoginAttemptRecorder}를 common의 {@link AttemptCounter}로 구현한다.
 * Redis에 닿는 코드는 common 한 곳에만 두므로, 여기서는 키만 정한다.
 */
@Component
@RequiredArgsConstructor
public class LoginAttemptCounterAdapter implements LoginAttemptRecorder {

    static final String KEY_PREFIX = "member:login-attempt:";

    private final AttemptCounter attemptCounter;

    @Override
    public long increment(String loginId, int limit, Duration window, Duration block) {
        return attemptCounter.increment(KEY_PREFIX + loginId, limit, window, block);
    }

    @Override
    public void cancel(String loginId) {
        attemptCounter.decrement(KEY_PREFIX + loginId);
    }

    @Override
    public void reset(String loginId) {
        attemptCounter.reset(KEY_PREFIX + loginId);
    }

}
