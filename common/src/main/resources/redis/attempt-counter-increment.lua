-- 시도 횟수를 1 올리고, 한도에 닿으면 차단 시간을 건다. (RedisAttemptCounter, #3)
--
-- 올리기와 만료 설정을 스크립트 하나로 한다. 나누면 그 사이에 앱이 죽었을 때 만료 없는 키가 남아 영영 풀리지 않는다.
-- 이미 한도에 닿았으면 횟수도 만료도 바꾸지 않는다. 만료를 늘리면 공격자가 남의 차단을 계속 이어 갈 수 있고,
-- 막힌 시도까지 세면 허용한 시도를 되돌려도(attempt-counter-decrement.lua) 한도 아래로 내려가지 않는다.
--
-- KEYS[1] 세는 대상의 키
-- ARGV[1] 한도 (1 이상)
-- ARGV[2] 첫 시도부터 세는 시간 (밀리초, 1 이상)
-- ARGV[3] 한도에 닿은 뒤 막는 시간 (밀리초, 1 이상)
-- 반환    이번 시도까지 센 횟수. 이미 한도에 닿아 있었으면 한도 + 1

local limit = tonumber(ARGV[1])
if tonumber(redis.call('GET', KEYS[1]) or '0') >= limit then
    return limit + 1
end
local count = redis.call('INCR', KEYS[1])
if count == limit then
    redis.call('PEXPIRE', KEYS[1], ARGV[3])
elseif count == 1 then
    redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return count
