# Third-party dependencies

No third-party implementation sources or JARs are vendored in this repository.
The root POM pins direct dependencies. Host plugins shading this library must
retain applicable licenses and notices for all redistributed dependencies.

| Dependency | Version | Source / license |
| --- | --- | --- |
| OkHttp | 4.12.0 | https://github.com/square/okhttp — Apache-2.0 |
| Gson | 2.13.2 | https://github.com/google/gson — Apache-2.0 |
| Okio | Transitive from pinned OkHttp | https://github.com/square/okio — Apache-2.0 |
| Kotlin standard library | Transitive from pinned OkHttp | https://github.com/JetBrains/kotlin — Apache-2.0 |

The single artifact contains public API and transport implementation.
Core contract provenance is recorded in `docs/core-compatibility.md`.
EasyBot Bridge was reviewed for convenient embedding and method design;
no EasyBot source code or wire format is incorporated.

Local builds and JUnit 5 unit and loopback WebSocket tests run via `mvn verify` (test scope uses `org.junit.jupiter:junit-jupiter` 5.12.2 under EPL-2.0, which is not packaged or redistributed in the artifact). External Minecraft server runtime validation remains the host plugin's responsibility.
