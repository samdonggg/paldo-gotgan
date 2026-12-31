#!/usr/bin/env bash
# 운영 nginx 설정의 로그인 IP 제한을 로컬 컨테이너로 확인한다 (#3). 제한을 통과했는지만 보므로 member가 없어도 된다
set -euo pipefail
cd "$(dirname "$0")"

export ORIGIN_SECRET="local-secret-0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
WITH_SECRET="http://localhost:8880"
NO_SECRET="http://localhost:8881"
API=/api/v1/auth/login
BFF=/bff/session/login
failed=0

trap 'docker compose down >/dev/null 2>&1' EXIT
docker compose up -d --force-recreate --quiet-pull >/dev/null 2>&1
for url in "$WITH_SECRET" "$NO_SECRET"; do
  curl -s -o /dev/null --retry 20 --retry-delay 1 --retry-all-errors "$url/"
done
docker compose exec -T nginx nginx -t 2>&1 | tail -1

report() {
  if [ "$2" = 0 ]; then
    echo "통과  $1"
  else
    echo "실패  $1"
    failed=1
  fi
}

# 보낼 요청을 모은다: add <주소> <X-Forwarded-For> <비밀값, 비우면 헤더를 보내지 않음>
requests=()
add() {
  [ ${#requests[@]} -eq 0 ] || requests+=(--next)
  # 아이디를 매번 바꿔 member를 붙였을 때 아이디 제한(429)과 섞이지 않게 한다
  requests+=(-s -o /dev/null -w '%{http_code}\n' "$1" -H 'Content-Type: application/json'
    -H "X-Forwarded-For: $2" -H "X-Origin-Secret: $3"
    -d "{\"loginId\":\"nobody$RANDOM\",\"password\":\"wrong-pass1!\"}")
}

# 모은 요청을 보내고 통과한 수를 본다: expect <이름> <바로 통과할 수> <분당 한도>
# 한 프로세스로 보내 빨리 끝내고, 보내는 동안 다시 찬 한도만큼은 더 통과해도 맞는 것으로 본다
expect() {
  local name="$1" min="$2" rate="$3" started=$SECONDS codes passed max
  codes=$(curl "${requests[@]}")
  requests=()
  passed=$(grep -vc '^429$' <<<"$codes" || true)
  max=$((min + (SECONDS - started + 1) * rate / 60 + 1))
  [ "$passed" -ge "$min" ] && [ "$passed" -le "$max" ] && r=0 || r=1
  report "$name (통과한 요청 ${passed}개, 기대 ${min}~${max}개)" $r
}

for i in $(seq 20); do
  [ $((i % 2)) = 0 ] && path=$API || path=$BFF
  add "$WITH_SECRET$path" "203.0.113.1" "$ORIGIN_SECRET"
done
expect "비밀값이 맞으면 사용자 IP로 세고, 두 경로가 한도를 나눠 쓴다" 11 10

for i in $(seq 20); do add "$WITH_SECRET$API" "198.51.100.$i, 203.0.113.2" "$ORIGIN_SECRET"; done
expect "X-Forwarded-For 앞쪽 값을 바꿔도 맨 오른쪽 IP로 센다" 11 10

for i in $(seq 20); do add "$WITH_SECRET$API" "203.0.113.$((i + 10))" "$ORIGIN_SECRET"; done
expect "사용자 IP가 다르면 따로 센다" 20 0

for i in $(seq 20); do add "$WITH_SECRET$API" "203.0.113.50:$((i + 4000))" "$ORIGIN_SECRET"; done
expect "IPv4에 붙은 포트가 달라도 같은 사용자로 센다" 11 10

for i in $(seq 20); do
  [ $((i % 2)) = 0 ] && ip="2001:db8::1" || ip="[2001:db8::1]:$((i + 4000))"
  add "$WITH_SECRET$API" "$ip" "$ORIGIN_SECRET"
done
expect "IPv6도 괄호와 포트를 떼고 센다" 11 10

for i in $(seq 60); do
  [ $((i % 2)) = 0 ] && secret=wrong || secret=""
  add "$WITH_SECRET$API" "192.0.2.$i" "$secret"
done
expect "비밀값이 틀리거나 없으면 X-Forwarded-For를 바꿔도 접속 IP로 센다" 31 60

for i in $(seq 60); do
  [ $((i % 2)) = 0 ] && secret=wrong || secret=""
  add "$NO_SECRET$API" "192.0.2.$i" "$secret"
done
expect "서버에 비밀값이 없으면 IP 제한을 끈다" 60 0

passed_response=$(curl -s -i "$WITH_SECRET$API" -X POST -H "X-Forwarded-For: 203.0.113.3" -H "X-Origin-Secret: $ORIGIN_SECRET")
grep -qi 'X-Leaked-Secret' <<<"$passed_response" && r=1 || r=0
report "비밀값을 BFF로 넘기지 않는다" $r

# 위에서 한도를 다 쓴 IP로 보내 429 본문을 본다
limited_response=$(curl -s -i "$WITH_SECRET$API" -X POST -H "X-Forwarded-For: 203.0.113.1" -H "X-Origin-Secret: $ORIGIN_SECRET")
grep -qi 'content-type: application/problem+json' <<<"$limited_response" \
  && grep -q '"status":429,"detail":"로그인 시도가' <<<"$limited_response" && r=0 || r=1
report "429 본문이 ProblemDetail JSON이다" $r

code=$(curl -s -o /dev/null -w '%{http_code}' "$WITH_SECRET/api/v1/auth%5Clogin")
[ "$code" = 400 ] && r=0 || r=1
report "역슬래시로 바꾼 경로를 막는다" $r

exit $failed
