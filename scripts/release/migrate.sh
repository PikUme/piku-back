#!/bin/sh
# Flyway 상세 출력과 DB 연결 정보가 배포 로그에 남지 않도록 한다.
java -Dloader.path=/app/migration -Dloader.main=com.pikume.release.Migrate \
  -cp /app/app.jar org.springframework.boot.loader.launch.PropertiesLauncher >/dev/null 2>&1
status=$?
case "$status" in
  0|2|42) exit "$status" ;;
  *) exit 1 ;;
esac
