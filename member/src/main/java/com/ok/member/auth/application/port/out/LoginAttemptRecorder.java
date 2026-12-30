package com.ok.member.auth.application.port.out;

import java.time.Duration;

/**
 * 로그인 아이디별 시도 횟수를 기록하는 출력 포트.
 */
public interface LoginAttemptRecorder {

    /**
     * 시도를 하나 더하고 지금까지의 횟수를 돌려준다.
     *
     * @param limit  허용하는 횟수. 돌려준 값이 이보다 크면 막아야 한다
     * @param window 첫 시도부터 횟수를 세는 시간
     * @param block  한도에 닿은 시도부터 막는 시간
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면
     */
    long increment(String loginId, int limit, Duration window, Duration block);

    /**
     * 센 시도 하나를 되돌린다.
     *
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면
     */
    void cancel(String loginId);

    /**
     * 횟수를 지운다.
     *
     * @throws org.springframework.dao.DataAccessException 저장소에 접근하지 못하면
     */
    void reset(String loginId);

}
