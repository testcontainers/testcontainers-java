package org.testcontainers.postgresql;

import com.github.dockerjava.api.model.VolumesFrom;
import org.junit.jupiter.api.Test;
import org.testcontainers.PostgreSQLTestImages;
import org.testcontainers.db.AbstractContainerDatabaseTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.LogManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;

class PostgreSQLContainerTest extends AbstractContainerDatabaseTest {
    static {
        // Postgres JDBC driver uses JUL; disable it to avoid annoying, irrelevant, stderr logs during connection testing
        LogManager.getLogManager().getLogger("").setLevel(Level.OFF);
    }

    @Test
    void testSimple() throws SQLException {
        try ( // container {
            PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:9.6.12")
            // }
        ) {
            postgres.start();

            ResultSet resultSet = performQuery(postgres, "SELECT 1");
            int resultSetInt = resultSet.getInt(1);
            assertThat(resultSetInt).as("A basic SELECT query succeeds").isEqualTo(1);
            assertHasCorrectExposedAndLivenessCheckPorts(postgres);
        }
    }

    @Test
    void testCommandOverride() throws SQLException {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withCommand("postgres -c max_connections=42")
        ) {
            postgres.start();

            ResultSet resultSet = performQuery(postgres, "SELECT current_setting('max_connections')");
            String result = resultSet.getString(1);
            assertThat(result).as("max_connections should be overridden").isEqualTo("42");
        }
    }

    @Test
    void testUnsetCommand() throws SQLException {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withCommand("postgres -c max_connections=42")
                .withCommand()
        ) {
            postgres.start();

            ResultSet resultSet = performQuery(postgres, "SELECT current_setting('max_connections')");
            String result = resultSet.getString(1);
            assertThat(result).as("max_connections should not be overridden").isNotEqualTo("42");
        }
    }

    @Test
    void testMissingInitScript() {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withInitScript(null)
        ) {
            assertThatNoException().isThrownBy(postgres::start);
        }
    }

    @Test
    void testExplicitInitScript() throws SQLException {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withInitScript("somepath/init_postgresql.sql")
        ) {
            postgres.start();

            ResultSet resultSet = performQuery(postgres, "SELECT foo FROM bar");

            String firstColumnValue = resultSet.getString(1);
            assertThat(firstColumnValue).as("Value from init script should equal real value").isEqualTo("hello world");
        }
    }

    @Test
    void testExplicitInitScripts() throws SQLException {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withInitScripts("somepath/init_postgresql.sql", "somepath/init_postgresql_2.sql")
        ) {
            postgres.start();

            ResultSet resultSet = performQuery(
                postgres,
                "SELECT foo AS value FROM bar UNION SELECT bar AS value FROM foo"
            );

            String columnValue1 = resultSet.getString(1);
            resultSet.next();
            String columnValue2 = resultSet.getString(1);
            assertThat(columnValue1).as("Value from init script 1 should equal real value").isEqualTo("hello world");
            assertThat(columnValue2).as("Value from init script 2 should equal real value").isEqualTo("hello world 2");
        }
    }

    @Test
    void testWithAdditionalUrlParamInJdbcUrl() {
        try (
            PostgreSQLContainer postgres = new PostgreSQLContainer(PostgreSQLTestImages.POSTGRES_TEST_IMAGE)
                .withUrlParam("charSet", "UNICODE")
        ) {
            postgres.start();
            String jdbcUrl = postgres.getJdbcUrl();
            assertThat(jdbcUrl).contains("?");
            assertThat(jdbcUrl).contains("&");
            assertThat(jdbcUrl).contains("charSet=UNICODE");
        }
    }

    @Test
    void testInitializedDataDirectory() throws SQLException {
        try (PostgreSQLContainer first = new PostgreSQLContainer("postgres:16.8")) {
            first.start();
            try (
                Connection connection = first.createConnection("");
                Statement statement = connection.createStatement()
            ) {
                statement.execute("CREATE TABLE bar (foo VARCHAR(255))");
                statement.execute("INSERT INTO bar (foo) VALUES ('hello world')");
            }
            // Stop the server, but keep the container and its data volume
            first.getDockerClient().stopContainerCmd(first.getContainerId()).exec();

            try (
                PostgreSQLContainer second = new PostgreSQLContainer("postgres:16.8")
                    .withCreateContainerCmdModifier(cmd -> {
                        cmd.getHostConfig().withVolumesFrom(new VolumesFrom(first.getContainerId()));
                    })
            ) {
                second.start();

                ResultSet resultSet = performQuery(second, "SELECT foo FROM bar");
                assertThat(resultSet.getString(1))
                    .as("Value from the initialized data directory")
                    .isEqualTo("hello world");
            }
        }
    }

    private void assertHasCorrectExposedAndLivenessCheckPorts(PostgreSQLContainer postgres) {
        assertThat(postgres.getExposedPorts()).containsExactly(PostgreSQLContainer.POSTGRESQL_PORT);
        assertThat(postgres.getLivenessCheckPortNumbers())
            .containsExactly(postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT));
    }
}
