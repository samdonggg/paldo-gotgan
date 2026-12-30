package com.ok.member.auth.application.service;

import com.ok.common.exception.RestApiException;
import com.ok.member.auth.application.port.out.LoginAttemptRecorder;
import com.ok.member.auth.config.LoginAttemptProperties;
import com.ok.member.auth.exception.AuthErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;

@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class LoginAttemptLimiterTest {

    private static final String LOGIN_ID = "tester01";
    private static final int MAX_FAILURES = 10;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    private static final Duration BLOCK = Duration.ofMinutes(10);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-30T05:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final String BLOCK_STARTED = "로그인 실패가 한도에 닿아";

    @Mock
    LoginAttemptRecorder loginAttemptRecorder;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private LoginAttemptLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new LoginAttemptLimiter(loginAttemptRecorder,
                new LoginAttemptProperties(MAX_FAILURES, WINDOW, BLOCK), CLOCK, meterRegistry);
    }

    @Test
    void 한도를_넘으면_로그인을_실행하지_않고_TOO_MANY_LOGIN_ATTEMPTS를_던진다(CapturedOutput output) {
        // given
        givenCount(MAX_FAILURES + 1);

        // when & then
        assertThatThrownBy(() -> limiter.limit(LOGIN_ID, () -> {
            throw new AssertionError("막힌 요청이 로그인을 실행했다");
        })).isInstanceOfSatisfying(RestApiException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS));
        assertThat(metric("blocked")).isEqualTo(1);
        // 막힌 요청마다 로그를 남기면 공격이 로그 폭주가 된다
        assertThat(output).doesNotContain(BLOCK_STARTED);
    }

    @Test
    void 한도의_마지막_시도도_성공하면_횟수를_지운다() {
        // given
        givenCount(MAX_FAILURES);

        // when
        String sut = limiter.limit(LOGIN_ID, () -> "token");

        // then
        assertThat(sut).isEqualTo("token");
        then(loginAttemptRecorder).should().reset(LOGIN_ID);
    }

    @Test
    void 비밀번호가_맞은_정지_회원은_횟수를_지운다() {
        // given
        givenCount(1);

        // when & then
        assertFailsWith(AuthErrorCode.MEMBER_SUSPENDED);
        then(loginAttemptRecorder).should().reset(LOGIN_ID);
    }

    @ParameterizedTest
    @MethodSource("실패_횟수별_차단_로그")
    void 실패가_한도에_닿을_때만_가린_아이디와_해제_시각을_로그로_남긴다(int count, boolean logged, CapturedOutput output) {
        // given
        givenCount(count);

        // when & then
        assertFailsWith(AuthErrorCode.INVALID_CREDENTIALS);
        then(loginAttemptRecorder).should(never()).reset(any());
        assertThat(output.getOut().contains(BLOCK_STARTED)).isEqualTo(logged);
        assertThat(output.getOut().contains("loginId=te****, releaseAt=2026-12-30T14:10")).isEqualTo(logged);
        assertThat(output).doesNotContain(LOGIN_ID);
    }

    static Stream<Arguments> 실패_횟수별_차단_로그() {
        return Stream.of(
                Arguments.of(MAX_FAILURES - 1, false),
                Arguments.of(MAX_FAILURES, true)
        );
    }

    @Test
    void 서버_오류로_끝난_시도는_되돌리고_원래_예외를_그대로_던진다(CapturedOutput output) {
        // given
        givenCount(MAX_FAILURES);

        // when & then
        assertThatThrownBy(() -> limiter.limit(LOGIN_ID, () -> {
            throw new QueryTimeoutException("DB timeout");
        })).isInstanceOf(QueryTimeoutException.class).hasMessage("DB timeout");
        then(loginAttemptRecorder).should().cancel(LOGIN_ID);
        then(loginAttemptRecorder).should(never()).reset(any());
        assertThat(output).doesNotContain(BLOCK_STARTED);
    }

    @Test
    void 저장소_장애면_검사_없이_통과시키고_경고는_한_번만_남긴다(CapturedOutput output) {
        // given
        given(loginAttemptRecorder.increment(LOGIN_ID, MAX_FAILURES, WINDOW, BLOCK))
                .willThrow(new QueryTimeoutException("timeout"));

        // when
        String sut = limiter.limit(LOGIN_ID, () -> "token");
        limiter.limit(LOGIN_ID, () -> "token");

        // then
        assertThat(sut).isEqualTo("token");
        assertThat(metric("skipped")).isEqualTo(2);
        assertThat(output.getOut().split("시도 제한 없이 처리한다", -1)).hasSize(2);
        // 닿지 못한 저장소를 다시 불러 타임아웃을 두 번 기다리지 않는다
        then(loginAttemptRecorder).should(never()).reset(any());
    }

    @Test
    void 횟수를_지우지_못해도_로그인은_성공한다() {
        // given
        givenCount(1);
        willThrow(new QueryTimeoutException("timeout")).given(loginAttemptRecorder).reset(LOGIN_ID);

        // when & then
        assertThatCode(() -> limiter.limit(LOGIN_ID, () -> "token")).doesNotThrowAnyException();
    }

    private void givenCount(long count) {
        given(loginAttemptRecorder.increment(LOGIN_ID, MAX_FAILURES, WINDOW, BLOCK)).willReturn(count);
    }

    private void assertFailsWith(AuthErrorCode errorCode) {
        Supplier<String> login = () -> {
            throw new RestApiException(errorCode);
        };
        assertThatThrownBy(() -> limiter.limit(LOGIN_ID, login))
                .isInstanceOfSatisfying(RestApiException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(errorCode));
    }

    private double metric(String result) {
        return meterRegistry.get(LoginAttemptLimiter.METRIC).tag("result", result).counter().count();
    }

}
