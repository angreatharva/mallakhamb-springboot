# Dependencies

Every direct dependency, its version and why it is here (05 §3). Versions live in
[gradle/libs.versions.toml](gradle/libs.versions.toml); Spring-managed ones follow the Spring Boot 4.2.0 BOM.
Locked by `gradle.lockfile` per project and checked by `gradle/verification-metadata.xml` (sha256).
Known-vulnerability scan: `osv-scanner` over the lockfiles (CI job `dependencies`; ignores in
[osv-scanner.toml](osv-scanner.toml), each with its reason).

## Shipped in the war

| Dependency | Version | Why |
|---|---|---|
| spring-boot-starter-webmvc | BOM (Boot 4.2.0) | HTTP layer (Express routes) |
| spring-boot-starter-data-mongodb | BOM | MongoDB via `MongoTemplate` (D1: same collections, no JPA) |
| spring-boot-starter-tomcat-runtime (`providedRuntime`) | BOM, Tomcat pinned to 11.0.29 | embedded server for `java -jar`; also deployable to Tomcat 11 (D11) |
| spring-security-crypto | BOM | BCrypt for password checks (identity I2, K62) |
| netty-socketio-core (com.socketio4j) | 4.0.1 | Socket.IO v4 server (Stage 5, ADR-003, spike M4) |
| icu4j | 77.1 | JS `localeCompare` as ICU collation (F17, K84) |
| pdfbox | 3.0.8 | walk-in paper form and certificates PDFs (W7b, K155) |
| zxing core | 3.5.4 | QR codes on the paper form and certificates |
| poi-ooxml | 6.0.1 | walk-in Excel template and reader (W7c) |
| angus-mail | BOM | the smtp (nodemailer) email provider (K149) |
| prometheus-metrics-core, -instrumentation-jvm, -exposition-textformats (io.prometheus) | 1.10.0 | `GET /metrics` with Node's metric names, labels and buckets; `process_*` and `jvm_*`. Not Micrometer: its instrumentation adds labels |
| `:kernel`, `:engines` | this repo | value types and the domain engines (JDK only) |

## Build and test only

| Dependency | Version | Why |
|---|---|---|
| spring-boot-starter-test, junit-jupiter, assertj, mockito | BOM | tests |
| archunit-junit5 | 1.5.1 | architecture rules (04 §6) |
| jackson-databind (tools.jackson) | BOM | test JSON |
| socket.io-client (io.socket) | 2.1.2 | the socket contract tests' client; pulls okhttp 3 / okio 1 / org.json 20090211, test classpath only |
| error_prone_core / nullaway / jspecify | 2.53.0 / 0.14.4 / 1.0.1 | compile-time checks (K43) |
| spotless + palantir-java-format | 8.12.0 / 2.103.0 | formatting |
| tomcat (distribution zip) | 11.0.29 | the D11 Tomcat smoke test (`:app:tomcatSmoke`) |
