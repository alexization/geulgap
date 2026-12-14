#!/bin/sh
# MySQL을 멈추고 DB 볼륨 전체를 tar 파일 하나로 묶은 뒤 다시 띄운다.
set -eu

if [ $# -ne 1 ]; then
  echo "쓰는 법: $0 <tar 파일 경로>  예) $0 ~/geulgap-backup/mysql-data.tar" >&2
  exit 1
fi
# 채운 직후의 상태를 묶은 파일을 실수로 덮어쓰지 않는다.
if [ -e "$1" ]; then
  echo "$1: 이미 있다. 덮어쓰지 않는다. 다른 경로를 주거나 그 파일을 먼저 지운다" >&2
  exit 1
fi
mkdir -p "$(dirname "$1")"
dir=$(cd "$(dirname "$1")" && pwd)
file=$(basename "$1")
cd "$(dirname "$0")/../.."

# 묶다가 실패하거나 Ctrl-C로 끊어도 멈춘 채로 두지 않는다. dash는 INT로 끝날 때 EXIT trap을 돌리지 않아서 exit로 바꾼다.
trap 'docker compose up -d' EXIT
trap 'exit 1' INT TERM
# stop은 기본으로 10초만 기다리고 강제로 죽인다. 그러면 정상 종료가 아닌 상태가 묶여 되돌릴 때마다 MySQL이 crash recovery를 하며 뜬다.
docker compose stop -t 300 app mysqld-exporter mysql

docker compose run --rm --no-deps -T --entrypoint sh -v "$dir":/backup mysql \
  -c 'tar -cf "/backup/$1" -C /var/lib/mysql . || { rm -f "/backup/$1"; exit 1; }' sh "$file"
echo "묶었다: $dir/$file"
