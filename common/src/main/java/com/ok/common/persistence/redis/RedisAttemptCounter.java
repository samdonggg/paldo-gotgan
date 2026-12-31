package com.ok.common.persistence.redis;

import com.ok.common.security.AttemptCounter;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * {@link AttemptCounter}를 Redis로 구현한다.
 */
@Component
@RequiredArgsConstructor
class RedisAttemptCounter implements AttemptCounter {

    private static final RedisScript<Long> INCREMENT =
            RedisScript.of(new ClassPathResource("redis/attempt-counter-increment.lua"), Long.class);
    private static final RedisScript<Long> DECREMENT =
            RedisScript.of(new ClassPathResource("redis/attempt-counter-decrement.lua"), Long.class);

    static {
        // 경로가 틀리면 첫 요청이 아니라 앱 시작에서 실패하게 미리 읽는다
        INCREMENT.getSha1();
        DECREMENT.getSha1();
    }

    private final StringRedisTemplate redisTemplate;

    @Override
    public long increment(String key, int limit, Duration window, Duration block) {
        if (limit < 1) {
            throw new IllegalArgumentException("한도는 1 이상이어야 합니다.");
        }
        if (window.toMillis() < 1 || block.toMillis() < 1) {
            throw new IllegalArgumentException("시간은 1밀리초 이상이어야 합니다.");
        }
        return translateStopped(() -> redisTemplate.execute(INCREMENT, List.of(key), Integer.toString(limit),
                Long.toString(window.toMillis()), Long.toString(block.toMillis())));
    }

    @Override
    public void decrement(String key) {
        translateStopped(() -> redisTemplate.execute(DECREMENT, List.of(key)));
    }

    @Override
    public void reset(String key) {
        translateStopped(() -> redisTemplate.delete(key));
    }

    // 앱 종료 중 연결 팩토리가 먼저 멈추면 변환되지 않은 IllegalStateException이 나온다. 저장소에 닿지 못한 것이므로
    // 계약대로 DataAccessException으로 올린다(RedisTokenVersionStore와 같은 처리)
    private static <T> T translateStopped(Supplier<T> redisCall) {
        try {
            return redisCall.get();
        } catch (IllegalStateException e) {
            throw new RedisConnectionFailureException("시도 횟수 저장소의 Redis 연결을 쓸 수 없습니다.", e);
        }
    }

}
