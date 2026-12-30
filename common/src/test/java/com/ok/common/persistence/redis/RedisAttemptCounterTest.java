package com.ok.common.persistence.redis;

import com.ok.common.security.AttemptCounter;
import com.ok.testsupport.RedisTestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.data.redis.test.autoconfigure.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// common에는 @SpringBootApplication이 없어 Redis 리포지터리를 켜 두면 스캔할 패키지를 찾지 못한다
@DataRedisTest(properties = "spring.data.redis.repositories.enabled=false")
@Import({RedisTestcontainersConfiguration.class, RedisAttemptCounter.class})
class RedisAttemptCounterTest {

    @SpringBootConfiguration
    static class TestApplication {
    }

    private static final String KEY = "common:attempt-counter-test:1";
    private static final int LIMIT = 3;
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final Duration BLOCK = Duration.ofMinutes(10);

    @Autowired
    AttemptCounter sut;

    @Autowired
    StringRedisTemplate redisTemplate;

    // 컨테이너를 JVM 안의 다른 Redis 테스트와 공유하므로, 이 테스트가 넣은 키를 남기지 않는다
    @AfterEach
    void tearDown() {
        redisTemplate.delete(KEY);
    }

    @Test
    void 첫_시도부터_세는_시간을_걸고_다음_시도는_늘리지_않는다() {
        // given
        increment();
        redisTemplate.expire(KEY, Duration.ofSeconds(20));

        // when
        long count = increment();

        // then
        assertThat(count).isEqualTo(2);
        assertThat(ttlSeconds()).isBetween(1L, 20L);
    }

    @Test
    void 한도에_닿으면_차단_시간을_걸고_넘은_시도는_늘리지_않는다() {
        // given
        increment();
        increment();
        increment();
        assertThat(ttlSeconds()).isGreaterThan(WINDOW.toSeconds());
        redisTemplate.expire(KEY, Duration.ofSeconds(20));

        // when
        long count = increment();

        // then
        assertThat(count).isEqualTo(4);
        assertThat(ttlSeconds()).isBetween(1L, 20L);
    }

    @Test
    void 한도가_1이면_첫_시도부터_차단_시간을_건다() {
        // when
        long count = sut.increment(KEY, 1, WINDOW, BLOCK);

        // then
        assertThat(count).isEqualTo(1);
        assertThat(ttlSeconds()).isGreaterThan(WINDOW.toSeconds());
    }

    // 막힌 시도까지 세면 허용한 시도를 되돌려도 차단이 풀리지 않는다
    @Test
    void 한도에_닿은_뒤에_온_시도는_세지_않아_하나를_되돌리면_다시_허용한다() {
        // given
        for (int i = 0; i < LIMIT + 5; i++) {
            increment();
        }

        // when
        sut.decrement(KEY);

        // then
        assertThat(increment()).isEqualTo(LIMIT);
        assertThat(increment()).isGreaterThan(LIMIT);
    }

    // DECR만 부르면 만료 없는 음수 키가 남아 그만큼 더 시도할 수 있게 된다
    @Test
    void 기록이_없거나_하나뿐이면_되돌린_뒤_키를_남기지_않는다() {
        // when & then
        sut.decrement(KEY);
        assertThat(redisTemplate.hasKey(KEY)).isFalse();

        increment();
        sut.decrement(KEY);
        assertThat(redisTemplate.hasKey(KEY)).isFalse();
    }

    @Test
    void 지우면_처음부터_다시_센다() {
        // given
        increment();
        increment();

        // when
        sut.reset(KEY);

        // then
        assertThat(increment()).isEqualTo(1);
    }

    @Test
    void 한도나_시간이_1보다_작으면_세지_않는다() {
        // when & then
        assertThatThrownBy(() -> sut.increment(KEY, 0, WINDOW, BLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("한도는 1 이상이어야 합니다.");
        assertThatThrownBy(() -> sut.increment(KEY, LIMIT, Duration.ZERO, BLOCK))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("시간은 1밀리초 이상이어야 합니다.");
        assertThat(redisTemplate.hasKey(KEY)).isFalse();
    }

    // 호출하는 쪽은 DataAccessException만 장애로 본다. 앱 종료 중 멈춘 연결 팩토리도 같은 예외로 올라와야 로그인이 500이 되지 않는다
    @Test
    void 저장소에_닿지_못하면_DataAccessException을_올린다() {
        // given
        LettuceConnectionFactory unreachable = connectionFactoryToClosedPort();
        LettuceConnectionFactory stopped = connectionFactoryToClosedPort();
        stopped.stop();

        // when & then
        try {
            for (LettuceConnectionFactory factory : new LettuceConnectionFactory[]{unreachable, stopped}) {
                AttemptCounter broken = new RedisAttemptCounter(new StringRedisTemplate(factory));
                assertThatThrownBy(() -> broken.increment(KEY, LIMIT, WINDOW, BLOCK))
                        .isInstanceOf(DataAccessException.class);
                assertThatThrownBy(() -> broken.decrement(KEY)).isInstanceOf(DataAccessException.class);
                assertThatThrownBy(() -> broken.reset(KEY)).isInstanceOf(DataAccessException.class);
            }
        } finally {
            unreachable.destroy();
            stopped.destroy();
        }
    }

    private long increment() {
        return sut.increment(KEY, LIMIT, WINDOW, BLOCK);
    }

    private long ttlSeconds() {
        return redisTemplate.getExpire(KEY, TimeUnit.SECONDS);
    }

    private static LettuceConnectionFactory connectionFactoryToClosedPort() {
        LettuceConnectionFactory factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("localhost", 1));
        factory.afterPropertiesSet();
        return factory;
    }

}
