package com.ok.member.auth.application.service;

import com.ok.common.exception.RestApiException;
import com.ok.member.auth.application.port.out.LoginAttemptRecorder;
import com.ok.member.auth.config.LoginAttemptProperties;
import com.ok.member.auth.exception.AuthErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 같은 로그인 아이디의 실패가 한도에 닿으면 일정 시간 로그인을 막는다.
 * {@link LoginFacade}는 출력 포트를 직접 부르지 않으므로(#425) 횟수 기록은 이 클래스가 맡는다. 같은 이유로 트랜잭션을 두지 않는다.
 * 저장소에 접근하지 못하면 통과시킨다. 막으면 Redis 장애가 전체 로그인 장애가 되기 때문이다.
 */
@Slf4j
@Component
public class LoginAttemptLimiter {

    static final String METRIC = "login.attempt.limit";

    /** 저장소 장애 경고를 남기는 최소 간격. 장애 동안 로그인마다 경고가 쌓이지 않게 한다 */
    static final Duration WARN_INTERVAL = Duration.ofMinutes(1);

    /** 저장소에 닿지 못해 세지 못한 시도 */
    private static final long NOT_COUNTED = 0;

    private final LoginAttemptRecorder loginAttemptRecorder;
    private final LoginAttemptProperties properties;
    private final Clock clock;
    private final Counter blocked;
    private final Counter skipped;
    private final AtomicLong nextWarnAt = new AtomicLong();

    public LoginAttemptLimiter(LoginAttemptRecorder loginAttemptRecorder, LoginAttemptProperties properties,
                               Clock clock, MeterRegistry meterRegistry) {
        this.loginAttemptRecorder = loginAttemptRecorder;
        this.properties = properties;
        this.clock = clock;
        this.blocked = counter(meterRegistry, "blocked");
        this.skipped = counter(meterRegistry, "skipped");
    }

    /**
     * 한도 안이면 로그인을 실행하고, 비밀번호가 맞은 것이 확인되면 횟수를 지운다. 서버 오류로 끝난 시도는 세지 않는다.
     * 실패한 뒤가 아니라 실행하기 전에 센다. 나중에 세면 동시에 보낸 요청이 모두 횟수가 오르기 전에 확인을 통과한다.
     *
     * @throws RestApiException 한도를 넘었으면 {@code TOO_MANY_LOGIN_ATTEMPTS}. 그 밖에는 {@code login}이 던진 예외
     */
    <T> T limit(String loginId, Supplier<T> login) {
        long count = increment(loginId);
        if (count > properties.maxFailures()) {
            blocked.increment();
            throw new RestApiException(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
        }
        try {
            T result = login.get();
            update(count, () -> loginAttemptRecorder.reset(loginId));
            return result;
        } catch (RestApiException e) {
            if (e.getErrorCode() == AuthErrorCode.MEMBER_SUSPENDED) {
                // 정지 응답은 비밀번호가 맞은 본인에게만 나가므로 실패로 세지 않는다
                update(count, () -> loginAttemptRecorder.reset(loginId));
            } else if (count == properties.maxFailures()) {
                // 탈퇴 회원은 비밀번호가 맞아도 실패로 센다. 세지 않으면 끝까지 막히지 않는 것으로 비밀번호가 맞다는 사실이 드러난다
                logBlockStarted(loginId);
            }
            throw e;
        } catch (RuntimeException e) {
            // DB 장애 같은 서버 오류까지 세면, 맞는 비밀번호로 다시 시도한 사용자가 복구된 뒤에도 막힌다
            update(count, () -> loginAttemptRecorder.cancel(loginId));
            throw e;
        }
    }

    private long increment(String loginId) {
        try {
            return loginAttemptRecorder.increment(loginId, properties.maxFailures(),
                    properties.window(), properties.blockDuration());
        } catch (DataAccessException e) {
            skipped.increment();
            warnStoreFailure(e);
            return NOT_COUNTED;
        }
    }

    // 로그인 결과는 이미 정해졌으므로 횟수를 고치지 못해도 결과를 바꾸지 않는다. 남은 횟수는 시간이 지나면 사라진다
    private void update(long count, Runnable change) {
        if (count == NOT_COUNTED) {
            // 방금 닿지 못한 저장소를 다시 불러 타임아웃을 한 번 더 기다리지 않는다
            return;
        }
        try {
            change.run();
        } catch (DataAccessException e) {
            warnStoreFailure(e);
        }
    }

    // 막힌 요청마다 남기면 공격이 로그 폭주가 되므로 막기 시작할 때만 남긴다. 해제 시각은 바뀌지 않아 따로 남기지 않는다
    private void logBlockStarted(String loginId) {
        LocalDateTime releaseAt = LocalDateTime.now(clock).plus(properties.blockDuration()).truncatedTo(ChronoUnit.SECONDS);
        log.warn("로그인 실패가 한도에 닿아 로그인을 막는다. loginId={}, releaseAt={}", mask(loginId), releaseAt);
    }

    private void warnStoreFailure(DataAccessException e) {
        long now = clock.millis();
        long next = nextWarnAt.get();
        if (now >= next && nextWarnAt.compareAndSet(next, now + WARN_INTERVAL.toMillis())) {
            log.warn("로그인 시도 횟수 저장소에 접근하지 못해 시도 제한 없이 처리한다. causeType={}, cause={}",
                    e.getClass().getName(), e.getMessage());
        }
    }

    // 아이디 칸에 비밀번호를 넣는 실수도 있어 앞 두 글자만 남긴다. 가입할 수 없는 글자(줄바꿈 등)는 로그를 깨뜨릴 수 있어 바꾼다
    private static String mask(String loginId) {
        return loginId.substring(0, Math.min(2, loginId.length() / 2)).replaceAll("[^a-z0-9]", "?") + "****";
    }

    private static Counter counter(MeterRegistry meterRegistry, String result) {
        return Counter.builder(METRIC)
                .description("로그인 시도 제한이 막은 횟수(blocked)와 저장소 장애로 검사 없이 통과시킨 횟수(skipped)")
                .tag("result", result)
                .register(meterRegistry);
    }

}
