package org.testcontainers.jdbc.mysql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.jdbc.ContainerDatabaseDriver;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import static org.assertj.core.api.Assertions.assertThat;

class MySQLDatabaseContainerDriverTest {

    @Test
    void shouldRespectBothUrlPropertiesAndParameterProperties() throws SQLException {
        ContainerDatabaseDriver driver = new ContainerDatabaseDriver();
        String url = "jdbc:tc:mysql:8.0.36://hostname/databasename?padCharsWithSpace=true";
        Properties properties = new Properties();
        properties.setProperty("maxRows", "1");

        try (Connection connection = driver.connect(url, properties)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE arbitrary_table (length_5_string CHAR(5))");
                statement.execute("INSERT INTO arbitrary_table VALUES ('abc')");
                statement.execute("INSERT INTO arbitrary_table VALUES ('123')");

                // Check that maxRows is set
                try (ResultSet resultSet = statement.executeQuery("SELECT * FROM arbitrary_table")) {
                    resultSet.next();
                    assertThat(resultSet.isFirst()).isTrue();
                    assertThat(resultSet.isLast()).isTrue();
                }

                // Check that pad with chars is set
                try (ResultSet resultSet = statement.executeQuery("SELECT * FROM arbitrary_table")) {
                    assertThat(resultSet.next()).isTrue();
                    assertThat(resultSet.getString(1)).isEqualTo("abc  ");
                }
            }
        }
    }

    @Test
    void shouldFindInitFunctionThroughContextClassLoader(@TempDir Path classes) throws Exception {
        // An init function class that only a child classloader can see, as when Testcontainers is
        // loaded by a parent classloader (application servers, build tool plugins).
        Path source = classes.resolve("ChildOnlyInitFunction.java");
        Files.write(
            source,
            (
                "public class ChildOnlyInitFunction {\n" +
                "    public static void init(java.sql.Connection connection) throws java.sql.SQLException {\n" +
                "        try (java.sql.Statement statement = connection.createStatement()) {\n" +
                "            statement.execute(\"CREATE TABLE created_by_init_function (id INT)\");\n" +
                "        }\n" +
                "    }\n" +
                "}\n"
            ).getBytes(StandardCharsets.UTF_8)
        );
        compile(source);
        String url = "jdbc:tc:mysql:8.0.36://hostname/childloader?TC_INITFUNCTION=ChildOnlyInitFunction::init";

        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (URLClassLoader child = new URLClassLoader(new URL[] { classes.toUri().toURL() }, original)) {
            thread.setContextClassLoader(child);
            try (
                Connection connection = new ContainerDatabaseDriver().connect(url, new Properties());
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM created_by_init_function")
            ) {
                assertThat(resultSet.next()).isTrue();
            }
        } finally {
            thread.setContextClassLoader(original);
            ContainerDatabaseDriver.killContainer(url);
        }
    }

    private static void compile(Path source) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        int result = compiler.run(null, null, null, "-d", source.getParent().toString(), source.toString());
        if (result != 0) {
            throw new IOException("Could not compile " + source);
        }
    }
}
