# geulgap (글값)

창작자가 채널에 유료 글을 올리고, 독자가 포인트를 충전해 글을 사는 서비스의 백엔드다.

## 실행

```sh
cp .env.example .env   # MYSQL_PASSWORD와 JWT_SECRET을 바꾼다
docker compose up --build
```

`JWT_SECRET`은 토큰 서명 키다. UTF-8로 32바이트 이상이어야 app이 뜨고, `openssl rand -base64 32`로 만들 수 있다.

- 상태 확인: http://localhost:8080/actuator/health
- API 문서: http://localhost:8080/swagger-ui.html
- mock-external 상태 확인: http://localhost:8081/actuator/health

## mock-external의 동작 설정

`mock-external`은 모의 PG(`/pg/payments`)와 모의 발송(`/notifications/send`)을 띄운다. `PUT /behavior`로 둘을 일부러 느리게 하거나 실패하게 만들 수 있고, 재시작하지 않아도 바로 적용된다. 응답은 바뀐 설정 전체다.

```sh
# PG 지연 켜기: 승인을 기록하고 5초 뒤에 응답한다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"pg": {"delayMs": 5000}}'

# PG 거절 켜기: 새 주문번호를 전부 거절한다(200, status DECLINED)
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"pg": {"declineRate": 1}}'

# 초기화: 전부 0으로 되돌린다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' -d '{}'
```

| 칸 | 뜻 | 범위 |
| --- | --- | --- |
| `pg.delayMs` | 결제를 기록한 뒤 응답하기 전에 기다리는 시간(ms) | 0 이상 |
| `pg.errorRate` | 승인 요청이 500으로 끝날 비율. 결제를 기록하지 않는다 | 0.0~1.0 |
| `pg.declineRate` | 새 결제가 거절로 정해질 비율 | 0.0~1.0 |
| `sender.delayMs` | 발송을 받아 로그를 남긴 뒤 응답하기 전에 기다리는 시간(ms) | 0 이상 |
| `sender.errorRate` | 발송 요청이 500으로 끝날 비율 | 0.0~1.0 |

본문 전체가 새 설정이 된다(전체 교체). 빠진 칸은 0이라서, `{"pg": {"delayMs": 5000}}`을 보내면 앞서 켜 둔 다른 값은 전부 0으로 돌아간다. 범위를 벗어난 값은 400이고 설정은 그대로다.

한계:

- 결제와 설정을 메모리에만 둔다. `mock-external`을 재시작하면 결제가 전부 사라지고 설정은 0으로 돌아간다.
- 설정 API에 인증이 없다. 8081 포트에 닿는 사람은 누구나 설정을 바꿀 수 있다.

## 충전을 손으로 해 보기

`app`은 충전할 때 `PG_BASE_URL`이 가리키는 모의 PG에 승인을 요청한다. `compose.yaml`은 이 값을 `http://mock-external:8081`로 넣는다. 넣지 않으면 기본값 `http://localhost:8081`이다(`app`을 compose 밖에서 띄울 때).

`docker compose up --build`로 띄운 뒤:

```sh
# 가입
curl -X POST localhost:8080/members -H 'Content-Type: application/json' \
  -d '{"email":"reader@example.com","password":"password1","nickname":"독자"}'

# 로그인: 응답의 accessToken을 TOKEN에 담는다
TOKEN=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"reader@example.com","password":"password1"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')

# 충전: 같은 Idempotency-Key로 다시 보내면 새로 충전하지 않고 처음 충전을 그대로 준다
curl -X POST localhost:8080/charges -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: charge-1' -d '{"amount":10000}'
# {"id":1,"amount":10000,"status":"COMPLETED","createdAt":"..."}

# 잔액
curl localhost:8080/points -H "Authorization: Bearer $TOKEN"
# {"balance":10000}
```

포인트 내역은 `GET /points/histories`, 충전 하나는 `GET /charges/{id}`로 본다.

모의 PG에 `pg.delayMs`를 5000으로 켜고 충전하면, `app`이 응답을 3초까지 기다리다가 결과를 모르는 충전으로 남기고 `"status":"PENDING"`으로 답한다. 잔액은 아직 늘지 않는다.

대기(`PENDING`)로 남은 충전은 복구 작업이 맞춘다. 복구 작업은 `app`이 뜰 때 한 번 돌고, 그 뒤로는 앞 바퀴가 끝나고 30초마다 돈다. 만든 지 1분이 지난 대기 충전을 오래된 순으로 모의 PG에 하나씩 조회해서, 승인이면 완료로 바꾸고 포인트를 주고, 거절이거나 모의 PG에 결제가 없으면 실패로 바꾼다. 조회에도 답을 못 받으면 대기 그대로 두고 다음 바퀴에 다시 묻는다.

```sh
# PG 지연을 켜고 충전하면 대기로 답한다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"pg": {"delayMs": 5000}}'
curl -X POST localhost:8080/charges -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: charge-2' -d '{"amount":10000}'
# {"id":2,"amount":10000,"status":"PENDING","createdAt":"..."}

# 1분에서 1분 30초쯤 뒤에 다시 보면 완료다
curl localhost:8080/charges/2 -H "Authorization: Bearer $TOKEN"
# {"id":2,"amount":10000,"status":"COMPLETED","createdAt":"..."}
```

개발용 컴퓨터에서 1초 간격으로 물었을 때, 대기로 답을 받은 뒤 66.5초 만에 완료가 보였고 잔액이 10,000 늘었다. 기준 1분에 바퀴 간격 30초 중 남은 만큼이 더해지므로 걸리는 시간은 충전마다 다르다. 왜 이렇게 나눴는지는 `docs/adr/0003-charge-pg-call-outside-transaction.md`에 있다.

한계: 모의 PG는 결제를 메모리에만 둔다. 대기 충전이 남은 상태에서 `mock-external`을 재시작하면 그 결제가 사라지므로, 모의 PG가 승인했던 충전이라도 복구 작업이 결제가 없다고 보고 실패로 바꾼다.

## 구매를 손으로 해 보기

창작자가 채널을 열고 유료 글을 쓴 뒤, 다른 회원이 충전해서 그 글을 산다. 빈 DB에서 `docker compose up --build`로 띄운 뒤:

```sh
# 창작자: 가입, 로그인, 채널 열기, 1,000원짜리 글, 10,000원짜리 글, 무료 글 쓰기
curl -X POST localhost:8080/members -H 'Content-Type: application/json' \
  -d '{"email":"writer@example.com","password":"password1","nickname":"글쓴이"}'
WRITER=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"writer@example.com","password":"password1"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
curl -X POST localhost:8080/channels -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"name":"글쓴이의 채널"}'
# {"id":1,"name":"글쓴이의 채널","accessPeriod":"PERMANENT"}
curl -X POST localhost:8080/posts -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"title":"첫 유료 글","body":"본문입니다","price":1000}'
# {"id":1,"channelId":1,"title":"첫 유료 글","price":1000,"body":"본문입니다","createdAt":"..."}
curl -X POST localhost:8080/posts -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"title":"비싼 글","body":"본문입니다","price":10000}'
# {"id":2,"channelId":1,"title":"비싼 글","price":10000,"body":"본문입니다","createdAt":"..."}
curl -X POST localhost:8080/posts -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"title":"무료 글","body":"본문입니다","price":0}'
# {"id":3,"channelId":1,"title":"무료 글","price":0,"body":"본문입니다","createdAt":"..."}

# 독자: 가입, 로그인, 10,000 충전
curl -X POST localhost:8080/members -H 'Content-Type: application/json' \
  -d '{"email":"reader@example.com","password":"password1","nickname":"독자"}'
TOKEN=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"reader@example.com","password":"password1"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
curl -X POST localhost:8080/charges -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: charge-1' -d '{"amount":10000}'
# {"id":1,"amount":10000,"status":"COMPLETED","createdAt":"..."}

# 사기 전의 글 상세: 유료 글이라 body가 null이다
curl localhost:8080/posts/1 -H "Authorization: Bearer $TOKEN"
# {"id":1,"channelId":1,"title":"첫 유료 글","price":1000,"body":null,"createdAt":"..."}

# 구매: 요청 본문이 없다
curl -X POST localhost:8080/posts/1/purchase -H "Authorization: Bearer $TOKEN"
# {"id":1,"postId":1,"price":1000,"createdAt":"2026-12-10T12:03:46.700568Z"}

# 같은 구매 요청을 한 번 더 보내면 같은 응답이 온다(id와 createdAt까지 같다). 포인트는 다시 빠지지 않는다
curl -X POST localhost:8080/posts/1/purchase -H "Authorization: Bearer $TOKEN"
# {"id":1,"postId":1,"price":1000,"createdAt":"2026-12-10T12:03:46.700568Z"}

# 잔액과 포인트 내역
curl localhost:8080/points -H "Authorization: Bearer $TOKEN"
# {"balance":9000}
curl localhost:8080/points/histories -H "Authorization: Bearer $TOKEN"
# {"histories":[{"id":2,"type":"PURCHASE","amount":-1000,"balanceAfter":9000,"createdAt":"..."},
#               {"id":1,"type":"CHARGE","amount":10000,"balanceAfter":10000,"createdAt":"..."}],"nextCursor":null}

# 산 뒤의 글 상세: 본문이 온다
curl localhost:8080/posts/1 -H "Authorization: Bearer $TOKEN"
# {"id":1,"channelId":1,"title":"첫 유료 글","price":1000,"body":"본문입니다","createdAt":"..."}

# 잔액 9,000으로 10,000원짜리 글을 사면 409이고 잔액은 그대로다
curl -X POST localhost:8080/posts/2/purchase -H "Authorization: Bearer $TOKEN"
# {"instance":"/posts/2/purchase","status":409,"title":"Conflict"}

# 무료 글을 사면 409다. 무료 글은 사지 않고 본다
curl -X POST localhost:8080/posts/3/purchase -H "Authorization: Bearer $TOKEN"
# {"instance":"/posts/3/purchase","status":409,"title":"Conflict"}

# 창작자가 자기 글을 사면 403이다. 창작자는 자기 글을 사지 않고 본다
curl -X POST localhost:8080/posts/1/purchase -H "Authorization: Bearer $WRITER"
# {"instance":"/posts/1/purchase","status":403,"title":"Forbidden"}
```

같은 독자의 구매가 동시에 여러 개 와도 잔액이 맞도록 구매는 포인트 줄을 잠그고 차감한다. 왜 이 방법을 골랐는지는 `docs/adr/0004-concurrent-purchase-balance.md`에 있다. 같은 글의 구매 요청이 두 번 오면 두 번째에는 처음 구매를 그대로 돌려준다. 이유와 실험 결과는 `docs/adr/0005-duplicate-requests.md`에 있다.

한계: 구매한 독자가 보는 것은 글의 지금 본문이고, 글이 삭제되면 구매한 독자도 볼 수 없다(글 상세가 404다).

## 테스트

```sh
./gradlew build
```

Testcontainers가 MySQL 8.4를 띄우므로 Docker가 떠 있어야 한다.
