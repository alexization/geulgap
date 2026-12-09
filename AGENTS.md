# geulgap

포인트를 충전해 유료 글을 사는 서비스의 백엔드다. 모듈은 `app`(서비스 본체)과 `mock-external`(모의 PG와 모의 발송) 둘이다.

## 용어

도메인 용어와 코드 이름은 `GLOSSARY.md`가 정한다. 클래스, 테이블, 칸, API 경로, 문서에 그 이름을 그대로 쓴다. 용어집에 없는 도메인 개념이 필요하면 용어집에 먼저 추가한다.

## 컨벤션

- 엔드포인트마다 Mapping 어노테이션에 전체 경로를 적는다. 컨트롤러 클래스에는 `@RequestMapping`을 붙이지 않는다.
- `app`의 요청과 응답 DTO의 모든 필드에 `@Schema(description = ...)`를 붙인다.
- 조회만 하는 트랜잭션은 `@Transactional(readOnly = true)`로 연다.
- `app`의 패키지는 `com.geulgap` 아래에 도메인별로 나눈다.
- 스키마는 Flyway SQL 파일로만 바꾼다. 테이블은 그 테이블을 처음 쓰는 PR이 추가한다.
- 의존성은 그것을 처음 쓰는 PR이 추가한다.

## 테스트

- DB를 쓰는 테스트는 `TestcontainersConfiguration`의 MySQL로 돌린다. 동시성 테스트도 같다. 메모리 DB는 락 동작이 달라서 결과를 믿을 수 없다.
- 테스트 이름은 `@DisplayName`에 한국어로 적는다. 받은 시나리오 번호가 있으면 앞에 붙인다(`T3 같은 글에 대한 구매 요청 10개가 동시에 옴`).

## 기록

- 문서, PR, 결정 기록은 한국어로 쓴다. 커밋 메시지는 Conventional Commits 형식이고, 타입(`feat`, `fix`, `refactor` 등)만 영어로 두고 제목과 본문은 한국어로 쓴다.
- 수치와 결과는 실제로 돌려서 나온 것만 적는다.
- 커밋과 PR은 레포만 보는 사람이 읽는다. 계획 문서와 티켓은 레포에 없으니, 그 번호(`PR 2-1`, `티켓 03`) 대신 무엇이 왜 바뀌는지를 적는다. 뒤의 작업을 가리킬 때도 내용으로 적는다(`글 목록을 여는 PR`).
- PR 제목은 squash 커밋의 제목이 되므로 커밋 메시지와 같은 형식으로 쓴다(`feat: 회원 가입, 로그인, 토큰 인증 추가`).
- PR 본문은 리뷰어가 읽는 글이다. `.github/pull_request_template.md`의 네 칸을 채우고, 리뷰 포인트에는 먼저 볼 파일과 판단이 갈릴 수 있는 결정을 적는다.

## Agent skills

### Issue tracker

스펙과 티켓은 gitignore된 `.scratch/`에 마크다운 파일로 둔다. `docs/agents/issue-tracker.md`를 본다.

### Triage labels

기본 다섯 라벨을 그대로 쓴다. `docs/agents/triage-labels.md`를 본다.

### Domain docs

single-context다. 용어는 `GLOSSARY.md`, 결정 기록은 `docs/adr/`에 있다. `docs/agents/domain.md`를 본다.
