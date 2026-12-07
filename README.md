# geulgap (글값)

창작자가 채널에 유료 글을 올리고, 독자가 포인트를 충전해 글을 사는 서비스의 백엔드다.

## 실행

```sh
cp .env.example .env   # MYSQL_PASSWORD를 바꾼다
docker compose up --build
```

- 상태 확인: http://localhost:8080/actuator/health
- API 문서: http://localhost:8080/swagger-ui.html
- mock-external 상태 확인: http://localhost:8081/actuator/health

## 테스트

```sh
./gradlew build
```

Testcontainers가 MySQL 8.4를 띄우므로 Docker가 떠 있어야 한다.
