# MySQL 이미지가 DB를 처음 만들 때 한 번 읽어 들인다. 실행 권한을 주면 docker_process_sql을 쓸 수 없다.
docker_process_sql <<EOSQL
CREATE USER 'exporter'@'%' IDENTIFIED BY '${MYSQL_EXPORTER_PASSWORD}' WITH MAX_USER_CONNECTIONS 3;
GRANT PROCESS, REPLICATION CLIENT, SELECT ON *.* TO 'exporter'@'%';
EOSQL
