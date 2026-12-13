#!/bin/sh
# 지금 브랜치의 새 커밋을 받아 다시 빌드해 띄우고, app과 mock-external이 요청을 받을 때까지 기다린다.
set -eu
cd "$(dirname "$0")"

git pull --ff-only
docker compose up -d --build

# up -d는 컨테이너를 시작만 시키고 돌아온다. 마이그레이션 실패처럼 뜨다가 죽는 경우를 여기서 잡는다.
for target in app:8080/readyz mock-external:8081/actuator/health; do
  service=${target%%:*}
  port=${target#*:}
  port=${port%%/*}
  address=$(docker compose port "$service" "$port")
  tries=0
  until curl -fsS "http://$address/${target#*/}" >/dev/null 2>&1; do
    tries=$((tries + 1))
    if [ "$tries" -ge 60 ]; then
      echo "$service: 2분 안에 뜨지 않았다. 로그는 docker compose logs $service" >&2
      exit 1
    fi
    sleep 2
  done
  echo "$service: UP ($address)"
done
