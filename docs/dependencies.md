# Dependencies and licenses

Every dependency is checked for compatibility with the project's licenses (SPEC §9) and recorded here
**before** it is added. Apache-2.0, MIT, BSD and MPL-2.0 are compatible with GPL-3.0-or-later. Ask the
maintainer before adding anything with another license.

Versions live in `gradle/libs.versions.toml` (single source of truth); this file records licenses and why
each dependency is there.

## Shipped in the app (runtime)

| Dependency | License | Used for | Since |
|---|---|---|---|
| Kotlin stdlib (`org.jetbrains.kotlin`) | Apache-2.0 | Language runtime | Phase 0 |
| AndroidX core-ktx, activity-compose, lifecycle-runtime-compose, navigation-compose | Apache-2.0 | Android/Compose integration | Phase 0 |
| Jetpack Compose (BOM, ui, material3, ui-tooling-preview) | Apache-2.0 | UI | Phase 0 |
| Hilt (`hilt-android`) + `hilt-navigation-compose` | Apache-2.0 | Dependency injection | Phase 0 |
| Room (`room-runtime`, `room-ktx`) | Apache-2.0 | Local database | Phase 0 |
| kotlinx.serialization (`kotlinx-serialization-json`) | Apache-2.0 | Snapshot manifests, registry parsing | Phase 1 |
| AndroidX DataStore (`datastore-preferences`), `lifecycle-viewmodel-compose`, Compose `material-icons-core` | Apache-2.0 | App settings, ViewModels, basic icons | Phase 1 |
| AndroidX WorkManager (`work-runtime-ktx`) | Apache-2.0 | Periodic and network-triggered background sync (`:app`, Phase 2) | Phase 2 |
| kotlinx.coroutines (`-core`, `-android`) | Apache-2.0 | Async work in the app and data layer | Phase 1 |
| OkHttp (`com.squareup.okhttp3:okhttp`) and Okio | Apache-2.0 | Registry download (`:core:registry`) | Phase 1 |
| RE2/J (`com.google.re2j:re2j` 1.8) | BSD-3-Clause | **All regular expressions that come from registry data** (runner-profile `match` rules, templates, globs): linear-time matching, no backreferences or lookaround, so community data cannot cause catastrophic backtracking (ReDoS). `java.util.regex` / `kotlin.text.Regex` must not be used on registry-supplied patterns (ADR 0004). Pure Java, also runs on Android. | Phase 1 |

### Steam (`:backend:steam`, Phase 3, added in the offline spike 3.0)

Licenses were read from each artifact's POM (or, where the POM has none, from its parent POM or the jar's own license
file) by `./gradlew :backend:steam:spikeLicenses --no-configuration-cache`. All are compatible with GPL-3.0-or-later.

| Dependency | License | Used for |
|---|---|---|
| `in.dragonbra:javasteam` 1.8.0 | MIT | Steam client protocol: login (QR, credentials, Steam Guard), Cloud, licenses, presence. Unofficial; see ADR 0007 |
| `com.google.zxing:core` 3.5.3 | Apache-2.0 | QR-code encoder for the Steam login QR (pure Java, no Android or network use; its decoder is used by the encoder's round-trip test) |
| `com.google.protobuf:protobuf-java` 4.31.1 | BSD-3-Clause (in `protobuf-parent`'s POM) | Message types of the Steam protocol. JavaSteam gives it runtime scope only, so the module declares it itself |
| `io.ktor:ktor-client-core`, `-cio`, `-websockets`, `-http`, `-io`, `-network`, `-network-tls`, `-utils`, `-events`, `-sse`, `-serialization`, `-websocket-serialization` 3.3.3 | Apache-2.0 | Transitive of JavaSteam: its connection to Steam's servers (TCP and WebSocket) |
| `org.jetbrains.kotlinx:kotlinx-io-core`, `-bytestring` 0.8.0 | Apache-2.0 | Transitive of Ktor |
| `org.apache.commons:commons-lang3` 3.20.0 | Apache-2.0 (license header of its POM) | Transitive of JavaSteam |
| `org.slf4j:slf4j-api` 2.0.17 | MIT (`META-INF/LICENSE.txt` in the jar; its POMs carry no license) | Transitive of JavaSteam and Ktor (logging API) |
| OkHttp 5.3.2 / Okio 3.16.4, kotlinx-coroutines 1.10.2, kotlinx-serialization 1.9.0, Kotlin stdlib | Apache-2.0 | Transitive of JavaSteam; Gradle resolves them to the versions this project already uses |

Costs: the debug APK grew from 43.0 MB to 66.1 MB (+23 MB), mostly JavaSteam's generated protobuf classes. Release
builds are not minified (`isMinifyEnabled = false`), so the release APK grows by about the same; whether to enable R8
with keep rules is a separate decision (ADR 0007).

## Build-time only (not shipped)

| Dependency | License | Used for |
|---|---|---|
| Android Gradle Plugin | Apache-2.0 | Android builds |
| Kotlin Gradle plugin + Compose compiler plugin | Apache-2.0 | Kotlin/Compose compilation |
| KSP (`com.google.devtools.ksp`) | Apache-2.0 | Annotation processing for Room/Hilt |
| Hilt compiler (Dagger), Room compiler | Apache-2.0 | Code generation |
| `kotlin-metadata-jvm` | Apache-2.0 | Pulled in by Dagger/Room. **Temporary workaround:** `:app` overrides its version to our Kotlin version (see `app/build.gradle.kts`) because Hilt 2.61 bundles 2.4.x, which cannot read Kotlin 2.5 metadata. Remove the override once a Hilt release supports Kotlin 2.5 natively. |
| detekt (`io.gitlab.arturbosch.detekt`) | Apache-2.0 | Static analysis |
| ktlint-gradle plugin (`org.jlleitschuh.gradle.ktlint`) and ktlint | MIT | Code style |
| Gradle wrapper | Apache-2.0 | Build tool |
| `compose-ui-tooling` (debug only) | Apache-2.0 | Compose previews in debug builds |

## Registry validator tooling (`:registry-schema`, not shipped in the APK)

| Dependency | License | Notes |
|---|---|---|
| `com.networknt:json-schema-validator` | Apache-2.0 | JSON Schema (draft 2020-12) validation; used by the CLI and the registry's CI |
| Jackson 3 (`tools.jackson.core:jackson-databind`, `jackson-core`, `jackson-dataformat-yaml`), `jackson-annotations` | Apache-2.0 | Transitive of the validator |
| `com.ethlo.time:itu` | Apache-2.0 | Transitive of the validator (date-time formats) |
| `org.snakeyaml:snakeyaml-engine` | Apache-2.0 | Transitive of the validator |
| `slf4j-simple` | MIT | Logging backend for the CLI (runtime only) |

## Test only

| Dependency | License | Notes |
|---|---|---|
| `kotlin-test` | Apache-2.0 | Assertions |
| `com.squareup.okhttp3:mockwebserver3` | Apache-2.0 | Fake HTTP server for the registry fetcher tests |
| `androidx.room:room-testing` | Apache-2.0 | `MigrationTestHelper` for the Room migration tests (instrumented, test-only) |
| JUnit Jupiter (JUnit 5) + `junit-platform-launcher` | EPL-2.0 | Approved by the maintainer for test-only use; not shipped in the app |

`android-junit5` (JUnit 5 for Android modules) is **not** used yet. Add it here when an Android module
first gets JUnit 5 tests.

## Instrumented tests only (`androidTest`, run on a device/emulator; never in the APK)

| Dependency | License | Notes |
|---|---|---|
| AndroidX Test (`androidx.test:runner`, `core-ktx`, `androidx.test.ext:junit`) | Apache-2.0 | Instrumentation runner and helpers |
| **JUnit 4** (`junit:junit`, transitive of AndroidX Test) | **EPL-1.0** | Required by AndroidX Test's runner. Approved by the maintainer for instrumented tests only; all JVM unit tests use JUnit 5 |
| `kotlinx-coroutines-test` | Apache-2.0 | Coroutine test helpers |
| Compose UI test (`androidx.compose.ui:ui-test-junit4`, version from the Compose BOM) | Apache-2.0 | Checks what a screen shows and whether a button is enabled |

(JavaSteam and protobuf-java above are `implementation` dependencies of `:backend:steam` again since the adapter in
task 3.5; the app gets them through that module.)

## Not yet added (later phases, per SPEC)

Chicory and rcheevos: each gets a row here when added.
