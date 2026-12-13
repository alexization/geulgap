#!/bin/sh
# backup.sh로 묶은 tar 파일로 DB 볼륨을 바꿔치기하고, app이 요청을 받을 때까지 기다린다.
set -eu

if [ $# -ne 1 ]; then
  echo "쓰는 법: $0 <tar 파일 경로>  예) $0 ~/geulgap-backup/mysql-data.tar" >&2
  exit 1
fi
if [ ! -f "$1" ]; then
  echo "$1: 없다. 아무것도 바꾸지 않았다" >&2
  exit 1
fi
dir=$(cd "$(dirname "$1")" && pwd)
file=$(basename "$1")
cd "$(dirname "$0")/../.."

# Prometheus, Grafana, mock-external은 멈추지 않는다. 되돌리는 동안에도 지표를 모은다.
docker compose stop -t 300 app mysqld-exporter mysql
docker compose run --rm --no-deps -T --entrypoint sh -v "$dir":/backup:ro mysql \
  -c 'find /var/lib/mysql -mindepth 1 -delete && tar -xf "/backup/$1" -C /var/lib/mysql' sh "$file"
docker compose up -d

# up -d는 컨테이너를 시작만 시키고 돌아온다. app이 되돌린 DB에 붙어 마이그레이션까지 끝냈는지 여기서 본다.
address=$(docker compose port app 8080)
tries=0
until curl -fsS "http://$address/readyz" >/dev/null 2>&1; do
  tries=$((tries + 1))
  if [ "$tries" -ge 60 ]; then
    echo "app: 2분 안에 뜨지 않았다. 로그는 docker compose logs app" >&2
    exit 1
  fi
  sleep 2
done
echo "app: UP ($address)"
