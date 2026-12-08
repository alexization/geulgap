# 글 목록의 N+1을 재현하고 고친 기록

전체 글 목록(`GET /posts`)과 채널의 글 목록(`GET /channels/{id}/posts`)의 한 줄에 채널 이름(`channelName`)을 넣으면서, 두 목록 쿼리가 채널을 fetch join으로 같이 읽게 했다. 채널 이름을 넣은 첫 커밋(`feat: 글 목록에 채널 이름 추가`)은 조회를 바꾸지 않아 N+1이 생긴 상태를 테스트로 고정했고, 둘째 커밋(`perf: 글 목록의 채널을 fetch join으로 읽어 N+1 제거`)이 그것을 고쳤다. 아래의 수치와 출력은 `PostTests`를 MySQL 8.4(Testcontainers)에서 돌려 나온 것이다.

쿼리 수는 Hibernate 통계의 `getPrepareStatementCount()`(Hibernate가 SQL 문장을 준비한 횟수)로 셌다. 테스트가 런타임에 통계를 켜고, 요청 직전에 비운 뒤, 실제 포트로 HTTP 요청을 하나 보내고 수를 읽는다. 나간 SQL은 로컬에서 `org.hibernate.SQL` 로그를 잠깐 켜서 옮겨 적었고, 로그 설정은 커밋하지 않았다.

## 재현한 문제

`countsQueriesOfPostsAcrossChannels` 테스트는 회원 20명이 각자 이름이 다른 채널을 열고 글을 하나씩 쓴 뒤, 토큰 없이 `GET /posts`를 부른다. 첫 커밋에서 이 요청 하나에 쿼리가 21번 나갔다. 목록 쿼리 1번 뒤에 채널을 읽는 쿼리가 글마다 1번씩, 20번 나갔다.

목록 쿼리:

```sql
select p1_0.id,p1_0.body,p1_0.channel_id,p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title from post p1_0 where p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?
```

채널 쿼리(채널마다 한 번):

```sql
select c1_0.id,c1_0.access_period,c1_0.creator_id,c1_0.name from channel c1_0 where c1_0.id=?
```

추가 쿼리를 낸 줄은 `PostListResponse.PostListItem.of`의 `post.getChannel().getName()`이다. 글에서 채널은 지연 로딩(`@ManyToOne(fetch = LAZY)`)이라, 목록 쿼리로 읽은 글에는 채널 대신 id만 아는 프록시가 들어 있다. 프록시는 id가 아닌 칸을 처음 읽을 때 채널을 읽으러 간다.

채널 이름을 넣기 전의 코드에 같은 테스트를 한 번 돌렸을 때는 1번이었다. 채널의 글 목록 테스트도 같이 돌려 2번(채널이 있는지 확인 + 목록)이었다. 이 두 수는 테스트로 남기지 않았다. 그때도 한 줄에 `getChannel().getId()`로 채널 id를 넣고 있었으므로, 프록시에서 id를 읽는 것은 쿼리를 내지 않고 추가 쿼리는 `getName()`에서 나온다는 것이 이 차이로 확인된다.

## 돌려 본 대안과 수치

### 쿼리 수

| 경우 | 채널 이름을 넣기 전 | 지연 로딩(첫 커밋) | fetch join(둘째 커밋) |
| --- | --- | --- | --- |
| 전체 글 목록, 서로 다른 채널의 글 20개 | 1 | 21(목록 1 + 채널 20) | 1 |
| 채널의 글 목록, 한 채널의 글 20개 | 2(채널이 있는지 확인 + 목록) | 3(채널이 있는지 확인 + 목록 + 채널) | 2(채널이 있는지 확인 + 목록) |

채널의 글 목록은 지연 로딩이어도 채널 쿼리가 1번만 나갔다. 추가 쿼리의 수는 글의 수가 아니라 그 페이지에 나온 서로 다른 채널의 수이기 때문이다. Hibernate는 한 세션 안에서 같은 채널을 객체 하나로 다루므로, 글 20개의 채널이 전부 같으면 같은 프록시 하나가 20개의 글에 들어간다. 첫 글에서 그 프록시가 채널을 읽어 오면 나머지 19개는 이미 읽힌 같은 객체라 쿼리를 내지 않는다. 채널이 있는지 보는 쿼리(`existsById`, 실제 SQL은 `select count(*) from channel c1_0 where c1_0.id=?`)는 있다/없다만 물어서 채널 객체를 만들지 않으므로, 그 뒤에도 채널을 한 번 읽으러 간다.

그래서 같은 API라도 쿼리 수가 페이지마다 다르다. 여러 채널의 글이 섞인 페이지일수록 많아지고, 한 채널의 글만으로 만든 테스트 데이터에서는 문제가 드러나지 않는다. 전체 글 목록의 테스트를 "서로 다른 채널의" 글 20개로 만든 이유가 이것이다.

### 고친 뒤의 SQL

리포지토리의 목록 메서드 둘을 `@Query`의 JPQL로 바꾸고 `join fetch p.channel`을 적었다. 두 SQL 모두 `limit ?`이 그대로 붙어 있다.

전체 글 목록:

```sql
select p1_0.id,p1_0.body,p1_0.channel_id,c1_0.id,c1_0.access_period,c1_0.creator_id,c1_0.name,p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title from post p1_0 join channel c1_0 on c1_0.id=p1_0.channel_id where p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?
```

채널의 글 목록:

```sql
select p1_0.id,p1_0.body,p1_0.channel_id,c1_0.id,c1_0.access_period,c1_0.creator_id,c1_0.name,p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title from post p1_0 join channel c1_0 on c1_0.id=p1_0.channel_id where c1_0.id=? and p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?
```

목록의 응답은 바뀌지 않았다. 글 목록의 다른 테스트(넘기는 사이에 새 글이 올라오는 경우, 페이지 경계, 삭제된 커서, 없는 채널)는 두 커밋에서 손대지 않고 통과했다.

### 조인이 붙은 뒤의 EXPLAIN

`listQueriesReadInIndexOrder` 테스트가 찍었다. 데이터는 결정 기록 0001과 같은 모양이다. 채널 5개에 글을 1,000줄씩, 모두 5,000줄을 `JdbcTemplate`로 넣었고, 다섯 채널의 글이 한 줄씩 번갈아 들어가며 채널마다 10줄에 1줄은 삭제된 글이다. 이 테스트만 따로 돌려서 `post`에는 이 5,000줄만, `channel`에는 5줄만 있었고, `ANALYZE TABLE post`를 돌린 뒤 찍었다. EXPLAIN한 SQL은 위의 고친 뒤의 SQL이고, 커서는 `Long.MAX_VALUE`, `limit`은 21이다.

| 쿼리 | 줄 | table | type | possible_keys | key | key_len | ref | rows | filtered | Extra |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 전체 글 목록 | 1 | `p1_0`(post) | range | PRIMARY,fk_post_channel | PRIMARY | 8 | | 2492 | 10.0 | Using where; Backward index scan |
| | 2 | `c1_0`(channel) | eq_ref | PRIMARY | PRIMARY | 8 | test.p1_0.channel_id | 1 | 100.0 | |
| 채널의 글 목록 | 1 | `c1_0`(channel) | const | PRIMARY | PRIMARY | 8 | const | 1 | 100.0 | |
| | 2 | `p1_0`(post) | range | PRIMARY,fk_post_channel | PRIMARY | 8 | | 2492 | 2.0 | Using where; Backward index scan |

다른 실행에서는 `rows`가 2491로 조금 달랐고 나머지는 같았다. `rows`는 통계로 낸 어림값이다.

전체 글 목록은 조인 전(0001)과 같이 `post`를 PK 역순으로 읽고, 읽은 글마다 `channel`을 PK로 한 줄씩 찾는다(`eq_ref`). 0001에서는 후보가 PRIMARY뿐이었는데 `fk_post_channel`도 후보에 올랐다. 조인 조건에 `channel_id`가 들어가서인 것으로 보이고(확인하지는 않았다), 고른 인덱스는 PRIMARY 그대로다. 채널의 글 목록은 `channel`이 먼저 나오지만 `type=const`다. 조건이 `c1_0.id=?`라서 채널 한 줄을 미리 읽어 상수로 두는 것으로 보이고, `post`는 여전히 PK 역순으로 읽는다. 두 쿼리 모두 `Using filesort`와 `Using temporary`가 없어서 inner join으로 두었다. 테스트는 0001 때와 같이 `Extra`에 `Using filesort`가 없다는 것만 단언한다.

## 고른 것과 이유

두 목록 쿼리 모두 fetch join으로 채널을 같이 읽는다.

- 글에서 채널은 다대일이다. 글 하나에 채널이 정확히 하나라서 조인해도 줄 수가 늘지 않는다. 글 21개를 조인하면 21줄이고, `LIMIT 21`이 그대로 "글 21개"라서 keyset의 `id < ?`, `ORDER BY id DESC`, `LIMIT`과 부딪히지 않는다. 일대다를 fetch join하면 `LIMIT`이 조인된 줄을 세게 되어 이렇게 할 수 없다.
- 쿼리 1번으로 목록과 채널을 다 읽는다. 위의 수치대로 전체 글 목록은 21번에서 1번이 됐다.
- inner join이다. `post.channel_id`는 NOT NULL인 FK라서 채널이 없는 글이 없고, 조인으로 빠지는 글이 없다.
- `@EntityGraph` 대신 JPQL에 `join fetch`를 적었다. "fetch join으로 읽는다"는 것이 리포지토리 코드에 그대로 보이고, 조인의 종류(inner)를 코드에서 정하기 위해서다.
- 채널의 글 목록에도 같은 조인을 넣었다. 거기서는 N+1이 아니라 추가 쿼리가 1번뿐이었지만, 두 목록이 같은 방법으로 읽고 그 1번도 줄어든다.
- `Post.channel`은 지연 로딩으로 두었다. 글 하나를 id로 찾는 조회는 채널을 한 번만 읽어 N+1이 아니라서 바꾸지 않았다.

아래 세 대안은 돌려 보지 않았다. 고르지 않은 이유만 적는다.

- 배치 크기 설정(`@BatchSize`, `hibernate.default_batch_fetch_size`): 채널을 `in (...)`으로 모아 읽어 추가 쿼리를 줄이는 방법이다. 채널을 읽는 쿼리가 목록 쿼리와 따로 남고, 다대일이라 조인 한 번으로 끝나는 경우에는 필요가 없다. 일대다 컬렉션을 페이지로 읽을 때 쓸 방법이다.
- 필요한 칸만 읽는 조회(엔티티 대신 응답 모양으로 바로 읽기): 본문을 읽지 않게 되는 이점은 있지만, 지금 고칠 문제는 쿼리 수이고 fetch join으로 풀린다. 목록이 느리다는 수치가 나오면 그때 본다.
- EAGER: "글을 읽으면 채널도 반드시 읽는다"는 뜻이지 "한 쿼리로 읽는다"는 뜻이 아니다. JPQL로 글을 읽으면 Hibernate가 글을 읽은 뒤 채널을 따로 읽으러 가서, 추가 쿼리가 나가는 시점만 앞당겨질 것으로 안다. 채널이 필요 없는 조회에서도 항상 채널을 읽게 된다.

## 예상과 달랐던 점

쿼리 수는 여섯 개 모두 예상과 같았다.

- 채널의 글 목록의 SQL 조건이 고치기 전의 `p1_0.channel_id=?`가 아니라 `c1_0.id=?`로 나갔다. JPQL의 `p.channel.id`를 Hibernate가 fetch join한 채널 쪽의 id로 옮긴 것이다. 조인 조건이 `c1_0.id=p1_0.channel_id`인 inner join이라 고르는 글은 같다. EXPLAIN 테스트의 SQL도 이 SQL 그대로 맞췄다.
- 채널의 글 목록의 EXPLAIN은 `post`가 먼저 나올 것으로 예상했는데 `channel`이 먼저 나왔다. inner join이라 옵티마이저가 읽는 순서를 바꿀 수 있고, `channel`을 먼저 읽으면 `post`의 id 순서를 쓸 수 없어 정렬 작업이 생길까 걱정했다. 실제로는 `channel`이 `type=const`로 한 줄만 미리 읽히고 `post`는 PK 역순으로 읽혀서 정렬 작업이 생기지 않았다.

## 재지 않은 것과 포기한 것

- 쿼리 수는 셌지만 응답 시간은 재지 않았다. 쿼리가 21번에서 1번으로 줄어 얼마나 빨라졌는지는 모른다.
- 수천 줄에서 본 실행 계획이 큰 데이터에서도 같다는 보장이 없다. 조인이 붙으면서 옵티마이저가 고를 수 있는 길이 하나 늘었다. EXPLAIN 테스트는 "지금 모양의 쿼리에 정렬이 끼어들지 않는다"까지만 지킨다.
- 채널의 글 목록은 같은 채널의 칸을 줄마다 20번 읽는다. 채널의 칸은 넷뿐이고 짧아서 그대로 두었다.
- 본문은 여전히 읽고 버린다. 엔티티로 읽기 때문이고, 0001 때의 한계 그대로다.
- 쿼리 수 테스트는 `SessionFactory` 전체의 통계를 읽는다. 주기적으로 쿼리를 내는 작업이 생기면 수가 흔들릴 수 있어서, 그때는 테스트에서 그 작업을 끄거나 세는 방법을 바꿔야 한다.
- 준비한 문장 수는 DB에 다녀온 횟수와 정확히 같은 말은 아니다. 한 번 준비한 문장을 여러 번 실행하는 JDBC 배치에서는 다르다. 이 목록 조회는 쿼리마다 문장을 하나씩 준비하므로 같다.
- EXPLAIN 테스트의 SQL은 Hibernate가 내는 SQL을 손으로 옮긴 것이라, 리포지토리의 목록 쿼리를 바꾸면 테스트의 SQL도 손으로 맞춰야 한다.
