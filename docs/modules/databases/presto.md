# Presto Module

!!! note
    This module is deprecated, use Trino module.

See [Database containers](./index.md) for documentation and usage that is common to all database container types.

## Usage example

The examples use the [JUnit 5 extension](../../test_framework_integration/junit_5.md) (`testcontainers-junit-jupiter`) and [AssertJ](https://assertj.github.io/doc/).

Running Presto as a stand-in for in a test:

```java
@Testcontainers
class SomeTest {

    @Container
    PrestoContainer presto = new PrestoContainer("ghcr.io/trinodb/presto:344");

    @Test
    void someTestMethod() {
        String url = presto.getJdbcUrl();

        ... create a connection and run test as normal
```

Presto comes with several catalogs preconfigured. Most useful ones for testing are

* `tpch` catalog using the [Presto TPCH Connector](https://prestosql.io/docs/current/connector/tpch.html).
  This is a read-only catalog that defines standard TPCH schema, so is available for querying without a need
  to create any tables.
* `memory` catalog using the [Presto Memory Connector](https://prestosql.io/docs/current/connector/memory.html).
  This catalog can be used for creating schemas and tables and does not require any storage, as everything
  is stored fully in-memory.

Example test using the `tpch` and `memory` catalogs:

```java
@Testcontainers
class SomeTest {

    @Container
    PrestoContainer prestoSql = new PrestoContainer("ghcr.io/trinodb/presto:344");

    @Test
    void queryMemoryAndTpchConnectors() throws SQLException {
        try (Connection connection = prestoSql.createConnection();
             Statement statement = connection.createStatement()) {
            // Prepare data
            statement.execute("CREATE TABLE memory.default.table_with_array AS SELECT 1 id, ARRAY[1, 42, 2, 42, 4, 42] my_array");

            // Query Presto using newly created table and a builtin connector
            try (ResultSet resultSet = statement.executeQuery("" +
                "SELECT nationkey, element " +
                "FROM tpch.tiny.nation " +
                "JOIN memory.default.table_with_array twa ON nationkey = twa.id " +
                "LEFT JOIN UNNEST(my_array) a(element) ON true " +
                "ORDER BY element OFFSET 1 FETCH NEXT 3 ROWS WITH TIES ")) {
                List<Integer> actualElements = new ArrayList<>();
                while (resultSet.next()) {
                    actualElements.add(resultSet.getInt("element"));
                }
                assertThat(actualElements).containsExactly(2, 4, 42, 42, 42);
            }
        }
    }
}
```

## Adding this module to your project dependencies

Add the following dependency to your `pom.xml`/`build.gradle` file:

=== "Gradle"
    ```groovy
    testImplementation "org.testcontainers:testcontainers-presto:{{latest_version}}"
    ```
=== "Maven"
    ```xml
    <dependency>
        <groupId>org.testcontainers</groupId>
        <artifactId>testcontainers-presto</artifactId>
        <version>{{latest_version}}</version>
        <scope>test</scope>
    </dependency>
    ```

!!! hint
    Adding this Testcontainers library JAR will not automatically add the Presto JDBC driver JAR to your project.
    You should ensure that your project has the Presto JDBC driver as a dependency, if you plan on using it.
    Refer to [Presto project download page](https://prestosql.io/download.html) for instructions.


