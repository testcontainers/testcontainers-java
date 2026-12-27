# JUnit 4

Since Testcontainers 2.0, containers are no longer JUnit 4 rules, and Testcontainers has no JUnit 4 integration.
For new tests, use the [JUnit 5 extension](junit_5.md).

Testcontainers still works with JUnit 4 if you control the container lifecycle yourself, for example by starting
the container in a `@BeforeClass` method and stopping it in an `@AfterClass` method:

```java
public class SimpleMySQLTest {

    private static final MySQLContainer mysql = new MySQLContainer("mysql:8.0.36");

    @BeforeClass
    public static void startContainer() {
        mysql.start();
    }

    @AfterClass
    public static void stopContainer() {
        mysql.stop();
    }

    // [...]
}
```

For a fresh container in every test method, make the container field and both methods non-static and use `@Before`
and `@After` instead.
The [singleton container pattern](manual_lifecycle_control.md#singleton-containers) also works with JUnit 4.
