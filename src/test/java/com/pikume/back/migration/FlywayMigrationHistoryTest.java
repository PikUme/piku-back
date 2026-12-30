package com.pikume.back.migration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Tag("mysql-migration")
class FlywayMigrationHistoryTest {

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
			.withDatabaseName("pikume")
			.withUsername("pikume")
			.withPassword("pikume");

	@Test
	@DisplayName("빈 DB에 모든 마이그레이션을 적용하고 다시 시작해도 이력이 유지된다")
	void appliesAllMigrationsOnce() throws IOException {
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		var jdbc = new JdbcTemplate(dataSource);
		var expectedScripts = new HashSet<String>();
		try (var paths = Files.walk(Path.of("src/main/resources/db/migration"))) {
			paths.filter(Files::isRegularFile)
					.map(path -> path.getFileName().toString())
					.filter(name -> name.matches("V.*__.*\\.sql"))
					.forEach(expectedScripts::add);
		}
		assertThat(expectedScripts).isNotEmpty();
		var builtScripts = new HashSet<String>();
		for (var resource : new PathMatchingResourcePatternResolver()
				.getResources("classpath*:db/migration/**/V*__*.sql")) {
			builtScripts.add(resource.getFilename());
		}
		assertThat(builtScripts).containsExactlyInAnyOrderElementsOf(expectedScripts);

		var first = Flyway.configure().dataSource(dataSource).baselineOnMigrate(true).baselineVersion("1").load();
		assertThat(first.migrate().migrationsExecuted).isEqualTo(expectedScripts.size());
		assertThat(jdbc.queryForList("SELECT script FROM flyway_schema_history WHERE version IS NOT NULL AND success = 1",
				String.class)).containsExactlyInAnyOrderElementsOf(expectedScripts);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0", Integer.class))
				.isZero();
		var history = jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");

		var restarted = Flyway.configure().dataSource(dataSource).baselineOnMigrate(true).baselineVersion("1").load();
		assertThat(restarted.migrate().migrationsExecuted).isZero();
		assertThat(jdbc.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank"))
				.isEqualTo(history);
	}
}
