-- 센 시도 하나를 되돌린다. (RedisAttemptCounter, #3)
--
-- 키가 이미 만료됐으면 아무것도 하지 않는다. 그냥 DECR를 부르면 만료 없는 음수 키가 새로 생긴다.
--
-- KEYS[1] 세는 대상의 키
-- 반환    남은 횟수

local count = tonumber(redis.call('GET', KEYS[1]) or '0')
if count <= 1 then
    redis.call('DEL', KEYS[1])
    return 0
end
return redis.call('DECR', KEYS[1])
