# JUnit 4

## Manually controlling container lifecycle

Containers do not implement JUnit 4's `TestRule`, so `@Rule`/`@ClassRule` cannot be used to manage their lifecycle. Instead, manually start the container in a `@BeforeClass`/`@Before` annotated method in your tests. Tear down will be done automatically on JVM exit, but you can of course also use an `@AfterClass`/`@After` annotated method to manually call the `stop()` method on your container.

*Example of starting a container in a `@Before` annotated method:*

```java
public class SimpleMySQLTest {
    private MySQLContainer mysql = new MySQLContainer("mysql:8.0.36");
    
    @Before
    public void before() {
        mysql.start();
    }
    
    @After
    public void after() {
        mysql.stop();
    }
    
    // [...]
}
```

## Singleton containers

Note that the [singleton container pattern](manual_lifecycle_control.md#singleton-containers) is also an option when
using JUnit 4.
