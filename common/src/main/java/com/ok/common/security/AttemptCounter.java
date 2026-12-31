package com.ok.common.security;

import java.time.Duration;

/**
 * 정해진 시간 안의 시도 횟수를 센다. 한도에 닿으면 그때부터 차단 시간 동안 횟수를 유지한다.
 * {@code CacheStore}와 달리 저장소에 접근하지 못하면 예외를 그대로 올린다. 장애 때 통과시킬지 막을지는 호출하는 쪽이 정한다.
 * <p>키는 {@code 모듈:도메인:식별자} 형식으로 호출하는 쪽이 만든다.
 */
public interface AttemptCounter {

    /**
     * 시도를 하나 더하고 지금까지의 횟수를 돌려준다. 더하기와 읽기가 한 동작이라 동시에 불러도 같은 횟수를 두 번 받지 않는다.
     * 이미 한도에 닿았으면 횟수와 차단 시간을 바꾸지 않고 한도보다 큰 값을 돌려준다.
     *
     * @param limit  허용하는 횟수. 돌려준 값이 이보다 크면 막아야 한다
     * @param window 첫 시도부터 횟수를 세는 시간
     * @param block  한도에 닿은 시도부터 막는 시간
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면(장애, 타임아웃)
     * @throws IllegalArgumentException                    한도가 1보다 작거나 시간이 1밀리초 미만이면
     */
    long increment(String key, int limit, Duration window, Duration block);

    /**
     * {@link #increment}로 센 시도 하나를 되돌린다. 기록이 이미 사라졌으면 아무것도 하지 않는다.
     *
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면(장애, 타임아웃)
     */
    void decrement(String key);

    /**
     * 횟수를 지운다. 없는 키여도 오류가 아니다.
     *
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면(장애, 타임아웃)
     */
    void reset(String key);

}
