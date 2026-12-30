package com.ok.member.auth;

import com.ok.member.auth.adapter.out.persistence.RefreshTokenJpaRepository;
import com.ok.member.member.adapter.out.persistence.MemberJpaRepository;
import com.ok.member.member.domain.Member;
import com.ok.member.member.domain.MemberStatus;
import com.ok.testsupport.AbstractIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 같은 로그인 아이디의 시도 제한(#3)을 HTTP부터 Redis까지 확인한다.
 */
class AuthLoginAttemptLimitIntegrationTest extends AbstractIntegrationTest {

    private static final int MAX_FAILURES = 10;
    private static final String LOGIN_ID = "limited01";
    private static final String UNKNOWN_LOGIN_ID = "nobody01";
    private static final String PASSWORD = "password1!";
    private static final String WRONG_PASSWORD = "wrong-pass1!";
    private static final String KEY_PREFIX = "member:login-attempt:";

    @Autowired
    WebApplicationContext context;

    @Autowired
    MemberJpaRepository memberRepository;

    @Autowired
    RefreshTokenJpaRepository refreshTokenRepository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    JsonMapper jsonMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void tearDown() {
        redisTemplate.delete(List.of(KEY_PREFIX + LOGIN_ID, KEY_PREFIX + UNKNOWN_LOGIN_ID));
        refreshTokenRepository.deleteAllInBatch();
        memberRepository.deleteAllInBatch();
    }

    @Test
    void 한도만큼_실패하면_맞는_비밀번호도_429로_막고_차단_시간이_지나면_풀린다() throws Exception {
        // given
        saveMember(MemberStatus.ACTIVE);
        failLogin(LOGIN_ID, MAX_FAILURES);

        // when
        ResultActions blocked = login(LOGIN_ID, PASSWORD);

        // then
        blocked.andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.type").value("https://api.example.com/problems/auth/too-many-login-attempts"));
        assertThat(redisTemplate.getExpire(KEY_PREFIX + LOGIN_ID, TimeUnit.SECONDS)).isBetween(1L, 600L);

        // 10분을 기다리지 않도록 남은 시간만 줄여 Redis가 스스로 만료시키게 한다
        redisTemplate.expire(KEY_PREFIX + LOGIN_ID, Duration.ofMillis(1));
        Thread.sleep(50);
        login(LOGIN_ID, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void 로그인에_성공하면_횟수를_처음부터_다시_센다() throws Exception {
        // given
        saveMember(MemberStatus.ACTIVE);
        failLogin(LOGIN_ID, MAX_FAILURES - 1);
        login(LOGIN_ID, PASSWORD).andExpect(status().isOk());

        // when & then
        failLogin(LOGIN_ID, MAX_FAILURES - 1);
        login(LOGIN_ID, PASSWORD).andExpect(status().isOk());
    }

    // 막히는 시점이나 응답이 다르면 가입 여부나 비밀번호가 맞다는 사실이 드러난다
    @ParameterizedTest
    @MethodSource("로그인할_수_없는_계정")
    void 없는_아이디와_탈퇴_회원도_같은_횟수에서_막는다(String loginId, String password) throws Exception {
        // given
        saveMember(MemberStatus.WITHDRAWN);
        for (int i = 0; i < MAX_FAILURES; i++) {
            login(loginId, password).andExpect(status().isUnauthorized());
        }

        // when
        ResultActions result = login(loginId, password);

        // then
        result.andExpect(status().isTooManyRequests());
    }

    static Stream<Arguments> 로그인할_수_없는_계정() {
        return Stream.of(
                Arguments.of(UNKNOWN_LOGIN_ID, PASSWORD),
                Arguments.of(LOGIN_ID, PASSWORD)
        );
    }

    // DB 정렬 규칙은 두 아이디를 같게 보지만 횟수는 따로 세므로, 로그인되면 글자를 바꿔 가며 한도를 피할 수 있다
    @Test
    void 악센트만_다른_아이디로는_로그인할_수_없다() throws Exception {
        // given
        saveMember(MemberStatus.ACTIVE);
        String accented = "lïmited01";
        assertThat(memberRepository.findByLoginId(accented)).isPresent();

        // when
        ResultActions result = login(accented, PASSWORD);

        // then
        result.andExpect(status().isUnauthorized());
        redisTemplate.delete(KEY_PREFIX + accented);
    }

    @Test
    void 동시에_보내도_한도까지만_비밀번호를_확인한다() throws Exception {
        // given
        saveMember(MemberStatus.ACTIVE);
        int requestCount = MAX_FAILURES * 3;
        CountDownLatch start = new CountDownLatch(1);

        // when
        List<Integer> sut = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(requestCount)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < requestCount; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return login(LOGIN_ID, WRONG_PASSWORD).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> future : futures) {
                sut.add(future.get(30, TimeUnit.SECONDS));
            }
        }

        // then
        assertThat(sut).containsOnly(401, 429);
        assertThat(sut.stream().filter(status -> status == 401)).hasSize(MAX_FAILURES);
    }

    private void failLogin(String loginId, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            login(loginId, WRONG_PASSWORD).andExpect(status().isUnauthorized());
        }
    }

    private void saveMember(MemberStatus status) {
        Member member = Member.createUser(LOGIN_ID, passwordEncoder.encode(PASSWORD), "limited@example.com",
                "홍길동", "길동이", LocalDateTime.of(2026, 10, 1, 12, 0));
        // 정지·탈퇴로 바꾸는 도메인 메서드가 아직 없어 상태를 직접 설정한다
        ReflectionTestUtils.setField(member, "status", status);
        memberRepository.saveAndFlush(member);
    }

    private ResultActions login(String loginId, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of("loginId", loginId, "password", password))));
    }

}
