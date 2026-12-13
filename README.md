# geulgap (글값)

창작자가 채널에 유료 글을 올리고, 독자가 포인트를 충전해 글을 사는 서비스의 백엔드다.

## 실행

```sh
cp .env.example .env   # MYSQL_PASSWORD, JWT_SECRET, MYSQL_EXPORTER_PASSWORD, GRAFANA_ADMIN_PASSWORD를 바꾼다
docker compose up --build
```

`JWT_SECRET`은 토큰 서명 키다. UTF-8로 32바이트 이상이어야 app이 뜨고, `openssl rand -base64 32`로 만들 수 있다.

- 상태 확인: http://localhost:8080/readyz
- API 문서: http://localhost:8080/swagger-ui/index.html
- mock-external 상태 확인: http://localhost:8081/actuator/health
- Prometheus의 수집 대상: http://localhost:9090/targets
- 대시보드: http://localhost:3000/d/geulgap (계정 `admin`)

## mock-external의 동작 설정

`mock-external`은 모의 PG(`/pg/payments`)와 모의 발송(`/notifications/send`)을 띄운다. `PUT /behavior`로 둘을 일부러 느리게 하거나 실패하게 만들 수 있고, 재시작하지 않아도 바로 적용된다. 응답은 바뀐 설정 전체다.

```sh
# PG 지연 켜기: 승인을 기록하고 5초 뒤에 응답한다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"pg": {"delayMs": 5000}}'

# PG 거절 켜기: 새 주문번호를 전부 거절한다(200, status DECLINED)
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"pg": {"declineRate": 1}}'

# 발송 지연 켜기: 발송을 받아 로그를 남기고 0.5초 뒤에 응답한다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"sender": {"delayMs": 500}}'

# 발송 실패 켜기: 발송 요청을 전부 500으로 끝낸다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"sender": {"errorRate": 1}}'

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

### 소장본과 구매본

글 상세는 글의 지금 내용이다. 구매한 독자는 그와 따로 소장본(`GET /posts/{id}/owned-copy`)과 구매본(`GET /posts/{id}/purchased-copy`)을 본다. 소장본은 그 글을 산 독자들이 같이 보는 사본이다. 창작자가 글을 고쳐도 그대로이고, 고친 뒤 누군가 새로 사면 그때 고친 내용으로 바뀐다. 구매본은 그 독자가 산 시점의 내용이고 바뀌지 않는다. 위에 이어서:

```sh
# 산 직후의 소장본
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"첫 유료 글","body":"본문입니다","accessPeriod":"PERMANENT","expiresAt":null}

# 창작자가 글을 고친다. 글 상세는 고친 내용이고, 소장본은 그대로다
curl -X PUT localhost:8080/posts/1 -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"title":"고친 제목","body":"지웠습니다","price":1000}'
# {"id":1,"channelId":1,"title":"고친 제목","price":1000,"body":"지웠습니다","createdAt":"..."}
curl localhost:8080/posts/1 -H "Authorization: Bearer $TOKEN"
# {"id":1,"channelId":1,"title":"고친 제목","price":1000,"body":"지웠습니다","createdAt":"..."}
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"첫 유료 글","body":"본문입니다","accessPeriod":"PERMANENT","expiresAt":null}

# 다른 회원이 고친 글을 산다
curl -X POST localhost:8080/members -H 'Content-Type: application/json' \
  -d '{"email":"reader2@example.com","password":"password1","nickname":"독자2"}'
READER2=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"reader2@example.com","password":"password1"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
curl -X POST localhost:8080/charges -H "Authorization: Bearer $READER2" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: charge-1' -d '{"amount":10000}'
# {"id":2,"amount":10000,"status":"COMPLETED","createdAt":"..."}
curl -X POST localhost:8080/posts/1/purchase -H "Authorization: Bearer $READER2"
# {"id":3,"postId":1,"price":1000,"createdAt":"..."}

# 먼저 산 독자의 소장본이 고친 내용으로 바뀐다. 구매본은 산 시점의 내용 그대로다
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"고친 제목","body":"지웠습니다","accessPeriod":"PERMANENT","expiresAt":null}
curl localhost:8080/posts/1/purchased-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"첫 유료 글","body":"본문입니다","accessPeriod":"PERMANENT","expiresAt":null}
curl localhost:8080/posts/1/purchased-copy -H "Authorization: Bearer $READER2"
# {"postId":1,"title":"고친 제목","body":"지웠습니다","accessPeriod":"PERMANENT","expiresAt":null}

# 창작자가 글을 삭제한다(204). 글 상세는 404이고, 소장본과 구매본은 보인다
curl -X DELETE localhost:8080/posts/1 -H "Authorization: Bearer $WRITER"
curl localhost:8080/posts/1 -H "Authorization: Bearer $TOKEN"
# {"instance":"/posts/1","status":404,"title":"Not Found"}
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"고친 제목","body":"지웠습니다","accessPeriod":"PERMANENT","expiresAt":null}
curl localhost:8080/posts/1/purchased-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"첫 유료 글","body":"본문입니다","accessPeriod":"PERMANENT","expiresAt":null}

# 구매하지 않은 회원과 그 글의 창작자에게 소장본은 404다(구매본도 같다)
curl -X POST localhost:8080/members -H 'Content-Type: application/json' \
  -d '{"email":"stranger@example.com","password":"password1","nickname":"구경꾼"}'
STRANGER=$(curl -s -X POST localhost:8080/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"stranger@example.com","password":"password1"}' | sed 's/.*"accessToken":"\([^"]*\)".*/\1/')
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $STRANGER"
# {"instance":"/posts/1/owned-copy","status":404,"title":"Not Found"}
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $WRITER"
# {"instance":"/posts/1/owned-copy","status":404,"title":"Not Found"}
```

이 채널은 열람 기간이 계속 제공(`PERMANENT`)이라 글이 삭제된 뒤에도 소장본을 계속 본다. 채널이 기간 한정(`LIMITED`)일 때 산 독자는 글이 삭제된 시각부터 14일 동안만 보고, 그동안 응답의 `expiresAt`에 볼 수 있는 기간이 끝나는 시각이 온다. 그 시각부터는 소장본과 구매본이 410이다. 14일은 손으로 기다릴 수 없어서 이 410은 위처럼 따라 해 볼 수 없고, `OwnedCopyTests`가 테스트용 시계로 확인한다. 구매에 적용되는 열람 기간은 산 시점의 채널 설정이라, 산 뒤에 창작자가 채널 설정을 바꿔도 이미 산 독자에게는 바뀌지 않는다. 소장본을 구매마다 복사하지 않고 글의 판으로 저장하는 이유는 `docs/adr/0006-owned-copy-as-post-revision.md`에 있다.

### 보관함

독자는 `GET /library`로 자기가 구매한 글을 최근에 구매한 순서로 20개씩 본다. 항목에는 소장본의 제목, 채널, 구매 시점의 가격과 열람 기간이 있고 본문은 없다. 창작자가 글을 삭제해도 항목이 남아서, 글 목록에서 빠진 글도 보관함의 `postId`로 소장본을 연다. 위에 이어서(글 1은 삭제됐다):

```sh
# 글 목록에는 삭제된 글 1이 없다
curl localhost:8080/posts
# {"posts":[{"id":3,"channelId":1,"channelName":"글쓴이의 채널","title":"무료 글","price":0,"createdAt":"..."},
#           {"id":2,"channelId":1,"channelName":"글쓴이의 채널","title":"비싼 글","price":10000,"createdAt":"..."}],"nextCursor":null}

# 독자의 보관함에는 글 1이 남아 있다. 제목은 소장본의 제목이라, 다른 회원이 고친 글을 산 뒤의 "고친 제목"이다
curl localhost:8080/library -H "Authorization: Bearer $TOKEN"
# {"items":[{"purchaseId":1,"postId":1,"title":"고친 제목","channelId":1,"channelName":"글쓴이의 채널","price":1000,
#            "purchasedAt":"...","accessPeriod":"PERMANENT","expiresAt":null}],"nextCursor":null}

# 항목의 postId로 소장본을 연다
curl localhost:8080/posts/1/owned-copy -H "Authorization: Bearer $TOKEN"
# {"postId":1,"title":"고친 제목","body":"지웠습니다","accessPeriod":"PERMANENT","expiresAt":null}

# 산 글이 없는 회원의 보관함은 빈 목록이다
curl localhost:8080/library -H "Authorization: Bearer $WRITER"
# {"items":[],"nextCursor":null}
```

다음 페이지는 응답의 `nextCursor`를 `cursor`로 보내 받는다(`GET /library?cursor=41`). `nextCursor`가 null이면 마지막 페이지다. 기간 한정으로 산 글이 삭제되면 그 항목의 `expiresAt`에 볼 수 있는 기간이 끝나는 시각이 오고, 그 시각이 지나도 항목은 보관함에 남는다(소장본은 410). 기간이 지났는지는 클라이언트가 `expiresAt`과 지금 시각을 견줘 판단한다.

### 판매 알림과 판매 통계

글이 팔리면 그 글의 창작자에게 판매 알림이 하나 생기고, 글별, 창작자별 판매 통계가 올라간다. 창작자는 `GET /notifications`로 받은 판매 알림을 최근 순서로 20개씩 보고, `GET /stats/sales`로 누적 판매 건수와 금액을 전체와 글별로 본다. 알림의 문장은 산 시점의 제목과 가격으로 만들어 저장한 것이라 글을 고쳐도 그대로이고, 통계의 제목은 글의 지금 제목이다. 삭제된 글의 통계도 남는다. 위에 이어서:

```sh
# 창작자가 받은 판매 알림: 글 1이 두 번 팔렸다. 두 번째는 제목을 고친 뒤에 팔렸다
curl localhost:8080/notifications -H "Authorization: Bearer $WRITER"
# {"notifications":[{"id":2,"message":"'고친 제목' 글이 1000포인트에 구매됐습니다","purchaseId":3,"createdAt":"..."},
#                   {"id":1,"message":"'첫 유료 글' 글이 1000포인트에 구매됐습니다","purchaseId":1,"createdAt":"..."}],"nextCursor":null}

# 창작자의 판매 통계: 삭제된 글 1도 남아 있다
curl localhost:8080/stats/sales -H "Authorization: Bearer $WRITER"
# {"count":2,"amount":2000,"posts":[{"postId":1,"title":"고친 제목","count":2,"amount":2000}],"nextCursor":null}

# 창작자가 1,000원짜리 글을 하나 더 쓴다
curl -X POST localhost:8080/posts -H "Authorization: Bearer $WRITER" \
  -H 'Content-Type: application/json' -d '{"title":"새 글","body":"본문입니다","price":1000}'
# {"id":4,"channelId":1,"title":"새 글","price":1000,"body":"본문입니다","createdAt":"..."}

# 발송 실패를 켜고 사면 502다. 잔액과 보관함은 그대로다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"sender": {"errorRate": 1}}'
curl -X POST localhost:8080/posts/4/purchase -H "Authorization: Bearer $TOKEN"
# {"instance":"/posts/4/purchase","status":502,"title":"Bad Gateway"}
curl localhost:8080/points -H "Authorization: Bearer $TOKEN"
# {"balance":9000}
curl localhost:8080/library -H "Authorization: Bearer $TOKEN"
# {"items":[{"purchaseId":1,"postId":1,"title":"고친 제목","channelId":1,"channelName":"글쓴이의 채널","price":1000,
#            "purchasedAt":"...","accessPeriod":"PERMANENT","expiresAt":null}],"nextCursor":null}

# 발송 지연 0.5초를 켜고 사면(발송 실패는 꺼진다) 산다. 끝 줄의 걸린 시간(초)이 0.5보다 크다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' \
  -d '{"sender": {"delayMs": 500}}'
curl -X POST localhost:8080/posts/4/purchase -H "Authorization: Bearer $TOKEN" -w '\n%{time_total}\n'
# {"id":5,"postId":4,"price":1000,"createdAt":"..."}
# (걸린 시간)

# 알림과 통계에 새 글이 더해졌다
curl localhost:8080/notifications -H "Authorization: Bearer $WRITER"
# {"notifications":[{"id":4,"message":"'새 글' 글이 1000포인트에 구매됐습니다","purchaseId":5,"createdAt":"..."},
#                   {"id":2,"message":"'고친 제목' 글이 1000포인트에 구매됐습니다","purchaseId":3,"createdAt":"..."},
#                   {"id":1,"message":"'첫 유료 글' 글이 1000포인트에 구매됐습니다","purchaseId":1,"createdAt":"..."}],"nextCursor":null}
curl localhost:8080/stats/sales -H "Authorization: Bearer $WRITER"
# {"count":3,"amount":3000,"posts":[{"postId":4,"title":"새 글","count":1,"amount":1000},
#                                   {"postId":1,"title":"고친 제목","count":2,"amount":2000}],"nextCursor":null}

# 설정을 초기화한다
curl -X PUT localhost:8081/behavior -H 'Content-Type: application/json' -d '{}'
```

`mock-external`의 로그에는 성공한 발송마다 `판매 알림 recipientId=1 message='새 글' 글이 1000포인트에 구매됐습니다`처럼 찍힌다. 알림 목록은 알림 id 내림차순, 글별 통계는 글 id 내림차순이고, 둘 다 보관함처럼 응답의 `nextCursor`를 `cursor`로 보내 다음 페이지를 받는다.

구매는 같은 트랜잭션 안에서 판매 알림을 저장하고 모의 발송을 부른 뒤 통계를 올리고, 그다음에 커밋한다. 그래서 지금은 두 가지가 이렇게 동작한다.

- 발송이 실패하면 구매가 되돌아간다. 발송이 4xx나 5xx로 끝나거나, 연결이 안 되거나, 3초 안에 답하지 않으면 구매, 포인트 차감, 열람 권한, 알림이 전부 되돌려지고 502로 답한다. 다시 시도하지 않는다. 502를 받은 독자는 포인트가 빠지지 않았으니 다시 사면 된다.
- 발송이 걸리는 만큼 구매가 느려진다. 구매는 발송의 응답을 기다린 뒤에 답하고, 그동안 독자의 포인트 줄을 잠근 채로 있다.

둘 다 일부러 이렇게 두었다. 알림과 통계를 구매와 같은 트랜잭션에 넣었을 때 무슨 일이 생기는지를 테스트로 고정해 두고, 구매 뒤 처리를 구매에서 떼어 낼 때 무엇이 달라지는지를 같은 테스트와 측정으로 보이기 위해서다.

## 지표 보기

Prometheus가 5초마다 app(관리 포트 8090의 `/actuator/prometheus`)과 mysqld_exporter(MySQL의 상태 값을 지표로 바꿔 주는 것)에서 지표를 가져가 30일 보관한다. 설정은 `monitoring/prometheus/prometheus.yml`에 있다.

http://localhost:9090 에서 지표를 조회한다. 수집 대상 둘(`app`, `mysql`)이 `UP`인지는 http://localhost:9090/targets 에서 본다.

대시보드는 http://localhost:3000/d/geulgap 에서 본다. 계정은 `admin`이고 비밀번호는 `.env`의 `GRAFANA_ADMIN_PASSWORD`다. Grafana가 뜰 때 `monitoring/grafana/` 아래의 파일을 읽어 Prometheus 데이터 소스와 이 대시보드를 만든다.

위에서 아래로 읽는다. 위쪽 "증상" 줄에서 독자가 겪는 것(얼마나 오는가, 얼마나 기다리는가, 실패하는가)을 먼저 보고, 나빠진 시각을 아래쪽 "원인" 줄에서 짚는다. 한 패널 위에 마우스를 올리면 모든 패널에 같은 시각의 세로선이 뜬다.

- "증상" 줄: app이 떠 있는가, MySQL에 붙는가, 엔드포인트별 초당 요청 수와 5xx 비율, P50·P95·P99다. P95에는 조회 합격선(200ms, 1s)이 가로선으로 그어져 있다.
- "원인" 줄: CPU, 힙, GC가 멈춘 시간, 요청 스레드, 커넥션 풀과 커넥션을 기다리고 쥔 시간, PG와 발송을 부른 시간, 그리고 MySQL의 슬로우 쿼리, 실행 중인 쿼리 수, 읽은 줄 수, 버퍼 풀 적중률이다.

증상 패널은 엔드포인트마다 선이 하나이고 선의 이름은 `GET /posts`처럼 메서드와 경로다. 범례에서 이름을 누르면 그 선만 남는다.

대시보드 파일은 `monitoring/grafana/dashboards/geulgap.json`이다. 화면에서 고친 것은 저장되지 않는다(저장을 누르면 파일에서 만든 대시보드라 저장할 수 없다는 안내가 뜬다). 화면에서 고쳐 본 뒤 오른쪽의 Export에서 "Export as code"를 열고, "Advanced options"의 Model을 Classic으로 바꿔 받은 JSON으로 파일을 덮어쓴다. Model의 기본값은 V2 Resource라서 바꾸지 않고 받으면 파일과 모양이 다르다. Grafana가 이 폴더를 10초마다 다시 읽어서, 파일을 고치면 다시 띄우지 않아도 반영된다.

app은 응답 시간을 경계 14개(5ms, 10ms, 25ms, 50ms, 100ms, 200ms, 300ms, 500ms, 1s, 2s, 3s, 5s, 10s, 30s)로 나눠 칸마다 건수를 센다. 조회 합격선(200ms, 1s), 외부 호출을 기다리는 한도(3s), 커넥션을 기다리는 한도(30s)를 경계에 넣어서, 그 시간 안에 끝난 요청의 비율은 어림하지 않고 센 값 그대로 나온다. 경계는 `app/src/main/resources/application.properties`에 있다.

MySQL은 0.1초 넘게 걸린 쿼리를 데이터 폴더의 `slow.log`에 남긴다. 다른 트랜잭션의 줄 잠금을 기다린 시간도 0.1초에 들어간다.

```sh
docker compose exec mysql tail -n 50 /var/lib/mysql/slow.log
```

한계:

- 지표와 Prometheus 화면에는 인증이 없다. 그래서 app의 관리 포트와 mysqld_exporter는 호스트에 열지 않고, Prometheus는 그 컴퓨터 안(`127.0.0.1`)에만 연다. Grafana는 로그인이 있지만 HTTPS가 아니라서 Prometheus와 같이 그 컴퓨터 안에만 연다.
- 이 설정을 넣기 전에 만든 DB 볼륨에는 mysqld_exporter가 쓰는 `exporter` 계정이 없다. 그러면 `mysql` 대상은 `UP`이어도 `mysql_up`이 0이다. `docker compose down -v`로 볼륨을 지우고 다시 띄운다. DB 데이터가 전부 지워진다.
- `MYSQL_EXPORTER_PASSWORD`는 DB를 처음 만들 때만 적용된다. 띄운 뒤에 `.env`의 값을 바꾸면 mysqld_exporter가 MySQL에 붙지 못한다.
- `slow.log`는 스스로 줄어들지 않는다.
- MySQL이 쓰는 CPU는 대시보드에 없다. CPU 패널의 호스트 전체에서 app을 뺀 값에는 MySQL 말고도 그 컴퓨터의 다른 프로세스가 전부 들어 있다. 정확한 값은 `docker stats`로 본다.
- 요청이 없는 동안에는 P50·P95·P99, 5xx 비율, 평균 시간 패널에 선이 없다.
- `GRAFANA_ADMIN_PASSWORD`는 Grafana를 처음 띄울 때만 적용된다. 바꾸려면 Grafana의 볼륨만 지우고 다시 띄운다(`docker compose rm -sf grafana && docker volume rm geulgap_grafana-data && docker compose up -d grafana`). 대시보드와 데이터 소스는 파일에서 다시 생긴다.

## 부하용 데이터 채우기

부하를 걸기 전에 빈 DB에 회원 100만 명, 글 100만 개, 구매 300만 건과 거기 딸린 줄을 채운다. app을 거치지 않고 SQL로 직접 넣고, app의 규칙(잔액은 포인트 내역의 합, 구매마다 열람 권한 하나 등)을 어기지 않았는지는 검증 쿼리로 센다. 채운 직후의 DB를 묶어 두었다가 부하를 건 뒤 되돌리는 스크립트도 있다.

무엇이 채워지는지와 실행 방법은 [loadtest/data/README.md](loadtest/data/README.md)에 있다.

## 미니PC에 띄우기

개발용 컴퓨터가 아닌 서버(미니PC 같은)에 띄워 두고 쓰는 절차다.

준비: 서버에 Docker(Compose 포함), git, curl이 깔려 있어야 한다.

받기:

```sh
git clone https://github.com/alexization/geulgap.git ~/geulgap
cd ~/geulgap
```

폴더 이름이 Compose의 프로젝트 이름이 되고 DB 볼륨 이름(`geulgap_mysql-data`)에 들어간다. 나중에 폴더 이름을 바꾸면 다른 볼륨을 보게 되어 빈 DB로 뜬다.

`.env` 두기:

```sh
cp .env.example .env
chmod 600 .env   # 다른 계정이 읽지 못하게 한다
```

`MYSQL_PASSWORD`와 `JWT_SECRET`은 서버에서 새로 만들어 넣는다(`openssl rand -base64 32`). `MYSQL_EXPORTER_PASSWORD`와 `GRAFANA_ADMIN_PASSWORD`도 새로 만든다(`openssl rand -hex 24`). 개발용 컴퓨터의 `.env`를 복사해 오지 않는다. 서버의 다른 서비스와 포트가 겹치거나 서버가 밖에서 닿는 곳이면 `APP_BIND`, `MOCK_EXTERNAL_BIND`, `PROMETHEUS_BIND`, `GRAFANA_BIND`의 주석을 풀어 `127.0.0.1:포트`로 넣는다. 모의 PG의 설정 API와 Prometheus에는 인증이 없고 app은 HTTPS가 아니라서, 서버 안에서만 닿게 여는 것이 안전하다.

띄우기:

```sh
./deploy.sh
```

지금 브랜치의 새 커밋을 받고(`git pull --ff-only`), 백그라운드로 빌드해 띄운 뒤, app과 mock-external의 상태 확인이 통과할 때까지 기다린다. 둘 다 통과하면 `app: UP (...)`과 `mock-external: UP (...)`을 찍고 끝나고, 2분 안에 통과하지 않으면 볼 로그를 알려 주고 실패로 끝난다. 새 버전을 올릴 때도, 서버를 재부팅한 뒤에도 같은 명령이다.

개발용 컴퓨터에서 확인하기: SSH 터널을 열면 개발용 컴퓨터의 8080, 8081, 9090, 3000이 서버의 app, mock-external, Prometheus, Grafana로 이어진다. 그러면 위의 "손으로 해 보기" 절들과 "지표 보기"를 그대로 따라 할 수 있다. 터널을 여는 동안 개발용 컴퓨터의 로컬 Compose는 내려 둔다(같은 포트를 쓴다). 아래는 `.env.example`의 예처럼 18080, 18081, 19090, 13000으로 열었을 때다.

```sh
ssh -N -o ExitOnForwardFailure=yes -L 8080:127.0.0.1:18080 -L 8081:127.0.0.1:18081 -L 9090:127.0.0.1:19090 -L 3000:127.0.0.1:13000 <미니PC>
```

ssh는 개발용 컴퓨터의 포트를 잡지 못해도(앞서 연 터널이 아직 떠 있을 때처럼) 경고만 찍고 연결을 유지한다. 그러면 `localhost:8080`으로 보낸 요청이 이 터널이 아니라 그 포트를 먼저 잡은 쪽으로 간다. `ExitOnForwardFailure=yes`를 주면 그때 ssh가 바로 끝난다.

같은 내부망의 다른 컴퓨터에서 app에 바로 요청을 보내려면(SSH 터널을 거치지 않고) `APP_BIND`를 서버의 내부망 주소로 연다(`APP_BIND=<서버의 내부망 주소>:18080`). 열기 전에 공유기 관리 화면에서 그 포트가 인터넷에서 서버로 넘어오지 않는지 확인한다. 포트포워드 목록에 그 포트가 없고, DMZ처럼 모든 포트를 한 기기로 넘기는 설정이 서버를 가리키지 않아야 한다. app은 HTTPS가 아니라서 요청과 토큰이 내부망에 암호화되지 않은 채로 오간다. mock-external과 Prometheus는 인증이 없고 Grafana는 HTTPS가 아니니, 셋은 내부망에도 열지 않고 `127.0.0.1`에 둔다.

내리기:

```sh
docker compose down      # 컨테이너만 지운다. DB 데이터는 남는다
docker compose down -v   # DB 데이터와 모아 둔 지표까지 지운다
docker compose logs -f app   # 로그 보기
```

한계:

- 재시작 정책이 없다. 서버가 재부팅되면 `./deploy.sh`를 다시 실행한다.
- `MYSQL_PASSWORD`는 DB를 처음 만들 때만 적용된다. 띄운 뒤에 `.env`의 값을 바꾸면 app이 DB에 붙지 못한다.
- 새 버전을 올리는 동안 app이 잠깐 내려간다. 그동안의 요청은 실패한다.
- 새 버전을 올리면서 `mock-external`이 다시 만들어지면 "충전을 손으로 해 보기"의 한계에 적은 대로 대기 충전이 실패로 바뀐다.

## 테스트

```sh
./gradlew build
```

Testcontainers가 MySQL 8.4를 띄우므로 Docker가 떠 있어야 한다.
