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

모의 PG에 `pg.delayMs`를 5000으로 켜고 충전하면, `app`이 응답을 3초까지 기다리다가 결과를 모르는 충전으로 남기고 `"status":"PENDING"`으로 답한다. 잔액은 늘지 않는다.

한계: PG가 답하지 않아 대기(`PENDING`)로 남은 충전을 PG 조회로 맞추는 복구 작업이 아직 없다. 모의 PG가 그 결제를 승인했더라도 그 충전은 계속 대기이고 포인트가 들어오지 않는다.

## 테스트

```sh
./gradlew build
```

Testcontainers가 MySQL 8.4를 띄우므로 Docker가 떠 있어야 한다.
