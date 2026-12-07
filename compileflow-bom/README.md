# CompileFlow BOM

The CompileFlow Bill of Materials (BOM) selects compatible versions of CompileFlow modules and the tested Jackson 3, Tomcat, and MySQL Connector/J dependencies. It manages versions only; you still choose which engine, format, Spring Boot, Deploy, or Durable modules to add.

## Add the BOM

When using a published development snapshot, configure the [snapshot repository](../docs/en/quick-start.md#development-snapshots) in the consuming application.
When using the SDK built from this source checkout, install the BOM from the repository root before importing it into another application:

```bash
./mvnw install -pl compileflow-bom -am -DskipTests
```

Import it once in that application's POM, even when using a single starter:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.alibaba.compileflow</groupId>
            <artifactId>compileflow-bom</artifactId>
            <version>2.0.0-SNAPSHOT</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

Dependencies managed by the BOM can then omit their versions:

```xml
<dependency>
    <groupId>com.alibaba.compileflow</groupId>
    <artifactId>compileflow-spring-boot-starter-tbbpm</artifactId>
</dependency>
```

Importing the BOM does not add these dependencies to the classpath.

## Use it with Spring Boot

Your application still chooses its Spring Boot platform and test dependencies. If you import `spring-boot-dependencies` at the same level, put the CompileFlow BOM first. Maven will then use its tested Jackson 3, Tomcat, and MySQL Connector/J versions for dependencies declared in both BOMs. You can override versions in the application's own `dependencyManagement`, but you need to validate that combination.

If the application inherits `spring-boot-starter-parent`, also set `tomcat.version` and, for MySQL applications, `mysql.version`:

```xml
<properties>
    <tomcat.version>11.0.29</tomcat.version>
    <mysql.version>26.10.0</mysql.version>
</properties>
```

The Boot parent declares Tomcat and MySQL Connector/J versions directly in its dependency management, so importing a BOM in the child project cannot replace them. Setting these properties selects the versions tested with CompileFlow. The CompileFlow BOM still manages Jackson 3.

The tested Spring platform is Boot 4.1.3. It includes the [Actuator selector fix](https://spring.io/security/cve-2026-59413/) and [request-matcher fix](https://spring.io/security/cve-2026-59414/), but its BOM still selects Tomcat 11.0.27. CompileFlow therefore keeps the Tomcat family on 11.0.29 explicitly.

Applications that add Tomcat clustering with TLS-PSK must follow [CVE-2026-133325](https://tomcat.apache.org/security-11.html): use TLS 1.2 until the announced 11.0.30 fix is released. Workbench does not include the Tomcat Tribes clustering module; this restriction applies to host applications that add and configure it.

## Verify dependency selection

For contributors changing dependency management, run these checks from the repository root:

```bash
./mvnw validate -pl compileflow-bom
python3 scripts/verify_bom_consumers.py
```

The consumer check installs the current artifacts, then resolves dependencies for independent Engine, Durable, Deploy, and Spring Boot applications. These applications do not inherit the CompileFlow build parent. The check verifies runtime modules, providers, drivers, and migration resources, and rejects database providers that were not selected.

It also runs the packaged standalone Java example and starts and closes Spring applications using the base and format-specific starters. Dependency graphs, runtime classpaths, execution results, and logs are written to `target/bom-consumers/`.
