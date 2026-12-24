/* 기존 DB 환경변수와 실행 JAR의 SQL로 Flyway를 한 번 실행한다. */
package com.pikume.release;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;

public final class Migrate {
    private Migrate() {
    }

    public static void main(String[] args) {
        String url = System.getenv("PROD_DB_URL");
        String username = System.getenv("PROD_DB_USERNAME");
        String password = System.getenv("PROD_DB_PASSWORD");
        if (url == null || url.isBlank() || username == null || username.isBlank()
                || password == null || password.isEmpty()) {
            System.exit(2);
        }

        try {
            Flyway flyway = Flyway.configure()
                    .dataSource(url, username, password)
                    .baselineOnMigrate(true)
                    .baselineVersion("1")
                    .load();
            try {
                flyway.migrate();
            } catch (FlywayException exception) {
                System.exit(42);
            }
        } catch (RuntimeException exception) {
            System.exit(1);
        }
    }
}
