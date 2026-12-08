# 목록을 keyset으로 가져오는 이유

전체 글 목록(`GET /posts`)과 채널의 글 목록(`GET /channels/{id}/posts`)은 "마지막으로 본 글의 id보다 작은 글을 id 내림차순으로 21개" 읽는 keyset 방식으로 넘긴다. OFFSET은 쓰지 않는다. 인덱스는 더하지 않았다. 아래의 수치와 출력은 `PostTests`의 두 테스트를 MySQL 8.4(Testcontainers)에서 돌려 나온 것이다.

## 재현한 문제

OFFSET으로 넘기는 사이에 새 글이 올라오면 같은 글이 두 번 나온다.

`offsetRepeatsPostWhenNewPostArrives` 테스트가 이것을 고정해 둔다. 채널 하나에 글 40개를 쓰고, 그 채널의 글로 한정한 아래 SQL을 테스트 코드 안에서 `JdbcTemplate`로 돌린다. 운영 코드에는 OFFSET이 없다.

```sql
select id from post where channel_id = ? and deleted_at is null order by id desc limit 20 offset ?
```

1. `offset 0`으로 첫 20개를 읽는다.
2. 같은 채널에 새 글을 하나 쓴다.
3. `offset 20`으로 다음 20개를 읽는다.

새 글이 맨 위에 끼어들어 모든 글이 한 칸씩 밀렸기 때문에, 첫 페이지의 20번째 글이 두 번째 페이지의 첫 글로 다시 나왔다. 테스트는 두 번째 페이지의 첫 글이 첫 페이지의 마지막 글과 같고, 두 페이지에 겹치는 글이 정확히 1개라는 것을 단언하며 통과한다.

## 돌려 본 대안과 수치

### 같은 시나리오에서 OFFSET과 keyset

같은 테스트에서 같은 채널을 채널의 글 목록 API(keyset)로도 넘겼다. 첫 페이지는 새 글을 쓰기 전에, 두 번째 페이지는 쓴 뒤에 `nextCursor`로 받았다.

| 방식 | 두 페이지에 겹친 글 |
| --- | --- |
| OFFSET | 1개(첫 페이지의 마지막 글) |
| keyset | 0개 |

keyset의 두 번째 페이지는 "첫 페이지의 마지막 글보다 id가 작은 글"이라서 위에 새 글이 생겨도 시작점이 움직이지 않는다. 전체 글 목록에서도 넘기는 사이에 새 글이 올라와 끝까지 넘겼을 때 중복도 누락도 없고 삭제된 글은 빠진다는 것을 `listsAllPostsWithoutDuplicatesWhileNewPostArrives` 테스트가 따로 보인다.

### 두 목록 쿼리의 EXPLAIN

`listQueriesReadInIndexOrder` 테스트가 찍었다. 채널 5개에 글을 1,000줄씩, 모두 5,000줄을 `JdbcTemplate`로 넣었다. 다섯 채널의 글이 한 줄씩 번갈아 들어가고, 채널마다 10줄에 1줄(채널당 100줄, 모두 500줄)은 삭제된 글이다. 이 두 테스트만 따로 돌렸고 EXPLAIN 테스트가 먼저 돌아서, EXPLAIN 때 `post`에는 이 5,000줄만 있었다. `ANALYZE TABLE post`를 돌린 뒤 찍었다. 전체 테스트(`./gradlew build`)에서는 다른 테스트의 글이 섞여 어림값이 조금 달랐다(두 쿼리 `rows=2599`, 채널의 글 목록 `filtered=1.0`). `type`, `key`, `Extra`는 같았다.

EXPLAIN한 SQL은 Hibernate가 실제로 내는 SQL을 로그에서 옮겨 적은 것이다. 커서는 첫 페이지와 같게 `Long.MAX_VALUE`, `limit`은 21로 넣었다.

```sql
-- 전체 글 목록
select p1_0.id,p1_0.body,p1_0.channel_id,p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title
from post p1_0 where p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?

-- 채널의 글 목록
select p1_0.id,p1_0.body,p1_0.channel_id,p1_0.created_at,p1_0.deleted_at,p1_0.price,p1_0.title
from post p1_0 where p1_0.channel_id=? and p1_0.deleted_at is null and p1_0.id<? order by p1_0.id desc limit ?
```

| 쿼리 | type | possible_keys | key | key_len | rows | filtered | Extra |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 전체 글 목록 | range | PRIMARY | PRIMARY | 8 | 2479 | 10.0 | Using where; Backward index scan |
| 채널의 글 목록 | range | PRIMARY,fk_post_channel | PRIMARY | 8 | 2479 | 2.0 | Using where; Backward index scan |

두 쿼리 다 PK 인덱스를 뒤에서부터 읽는다. 인덱스가 이미 id 순서라 따로 정렬하지 않는다(`Using filesort` 없음). `type`은 `ALL`이 아니라 PK의 한 구간을 읽는 `range`지만, 첫 페이지의 구간은 `id < Long.MAX_VALUE`라서 사실상 모든 줄이다. 그 구간을 다 읽지 않고 멈추는 것은 `LIMIT` 덕이다. `deleted_at` 조건은 읽은 줄을 열어서 거른다(`Using where`). 채널의 글 목록은 `channel_id` 조건도 같은 식으로 줄에서 거른다. `rows`는 통계로 낸 어림값이라 실제로 읽은 줄 수가 아니다.

테스트는 두 쿼리의 `Extra`에 `Using filesort`가 없다는 것 하나만 단언한다. 어떤 인덱스를 탔는지는 옵티마이저의 판단이라 단언하지 않는다.

## 고른 것과 이유

목록은 keyset으로 넘긴다.

- OFFSET은 "지금 위에서 몇 번째"로 자리를 정해서, 넘기는 사이에 위쪽 글이 늘거나 줄면 글이 다시 나오거나 빠진다. 위에서 재현했다. keyset은 "마지막으로 본 글보다 오래된 것"으로 자리를 정해서 위쪽의 변화에 영향을 받지 않는다.
- OFFSET은 앞의 줄을 다 읽고 버린 뒤에 원하는 줄을 준다. keyset은 인덱스에서 커서의 자리를 바로 찾아 거기서부터 읽으므로 몇 번째 페이지든 하는 일이 같다(이 차이는 재지 않았다. 아래 "재지 않은 것"을 본다).

인덱스는 더하지 않았다. 기준은 아래 표다.

| EXPLAIN에 나온 것 | 하는 일 |
| --- | --- |
| `Extra`에 `Using filesort`가 있거나 `type`이 `ALL` | 그 쿼리에 맞는 인덱스를 Flyway 파일로 더하고, 더한 뒤의 EXPLAIN도 적는다 |
| 정렬 없이 인덱스 순서대로 읽고, `deleted_at` 조건만 줄을 열어 거른다(`Using where`) | 인덱스를 더하지 않는다. 데이터를 수백만 줄 채운 뒤 다시 잰다 |

전체 글 목록은 아래 줄에 그대로 해당한다. 채널의 글 목록은 어느 줄에도 딱 맞지 않는다. 정렬도 전체 읽기도 없어서 위 줄은 아니지만, `deleted_at`만이 아니라 `channel_id`까지 줄을 열어 거르기 때문이다. 이 경우는 판단으로 인덱스를 더하지 않았다. `channel_id`로 찾는 인덱스(`fk_post_channel`)는 이미 있고 옵티마이저가 그것을 두고 PK를 골랐으므로, 같은 모양의 인덱스를 더해도 계획이 바뀐다는 근거가 없다. 계획을 바꾸려면 `(channel_id, deleted_at)` 인덱스나 인덱스 힌트가 후보인데, 지금 데이터로는 어느 쪽이 나은지 잴 수 없다. 이 판단의 위험은 아래 "예상과 달랐던 점"에 적었다.

더하지 않은 이유는 셋이다. 삭제된 글이 드물면 줄을 열어 거르는 헛걸음도 드물다. 인덱스는 글을 쓰고 지울 때마다 함께 고쳐야 하고 공간을 쓴다. 지금 데이터 양으로는 인덱스를 더한 효과를 잴 수 없어서, 더하면 수치로 이유를 댈 수 없는 인덱스가 된다.

## 예상과 달랐던 점

채널의 글 목록이 `channel_id` 인덱스(`fk_post_channel`)를 탈 것으로 예상했다. InnoDB의 보조 인덱스는 끝에 PK를 달고 있어서 사실상 `(channel_id, id)`이고, 채널 안에서 id 내림차순으로 바로 읽을 수 있기 때문이다. 실제로는 `fk_post_channel`을 후보(`possible_keys`)로만 올리고, 전체 글 목록과 같이 PK를 뒤에서부터 읽으며 `channel_id`를 줄에서 걸렀다(`filtered=2.0`).

이 데이터에서는 채널 5개의 글이 한 줄씩 번갈아 들어가 있어서, PK를 뒤에서 읽어도 한 채널의 살아 있는 글 21개를 찾는 데 100줄 남짓이면 된다(데이터 모양으로 계산한 값이고 재지는 않았다). 옵티마이저가 `ORDER BY ... LIMIT`이 있을 때 정렬 순서를 주는 인덱스를 고르는 쪽으로 기운 것으로 보인다(이유를 확인하지는 않았다). 정렬이 끼어들지는 않았고, 인덱스를 더하지 않은 판단은 위 "고른 것과 이유"에 적었다.

다만 이 계획은 글이 적은 채널에서 불리하다. 전체 글 수백만 개 가운데 오래전에 몇 개만 쓴 채널이라면, PK를 뒤에서 읽어 그 채널의 글에 닿을 때까지 다른 채널의 글을 전부 열어 본다. 데이터를 수백만 줄 채운 뒤에는 글이 많은 채널과 적은 채널을 나눠서 다시 EXPLAIN한다.

## 재지 않은 것과 포기한 것

- 뒤쪽 페이지에서 OFFSET이 얼마나 느린지는 재지 않았다. 수천 줄에서는 차이가 드러나지 않는다. 데이터를 수백만 줄 채운 뒤에 잰다.
- 수천 줄에서 본 실행 계획이 수백만 줄에서도 같다는 보장이 없다. 옵티마이저는 통계를 보고 고른다. EXPLAIN 테스트는 "지금 모양의 쿼리에 정렬이 끼어들지 않는다"까지만 지킨다.
- 글이 적은 채널이나 다른 커서 값으로는 EXPLAIN하지 않았다. 찍은 것은 채널 5개가 고르게 섞인 데이터의 첫 페이지 쿼리 하나씩이다.
- keyset은 특정 페이지로 바로 가기를 포기한다. 37번째 페이지의 커서는 36번째 페이지를 받아야 안다. 전체 개수도 주지 않는다.
- 삭제된 글이 길게 이어지면 그만큼 더 읽는다. `deleted_at`은 인덱스에 없어서 살아 있는 글 21개를 찾을 때까지 삭제된 줄을 열어 보고 버린다. 인덱스에 `deleted_at`을 넣으면 풀리고, 넣을지는 수백만 줄의 수치로 정한다.
- EXPLAIN 테스트의 SQL은 Hibernate가 내는 SQL을 손으로 옮긴 것이라, 리포지토리의 목록 쿼리를 바꾸면 테스트의 SQL도 손으로 맞춰야 한다.
