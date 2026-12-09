# broken-shop

An intentionally broken Spring Boot shop for demonstrating the
`springboot-mcp-toolkit` diagnostic MCP server. It exposes Actuator fully
(`management.endpoints.web.exposure.include=*`), runs dangerous config
(`ddl-auto=create-drop`, `show-sql=true`, no active profile, unbounded cache),
and ships three endpoints that simulate real production incidents.

## Run it

```bash
cd examples/broken-shop
docker compose up --build
```

or locally:

```bash
mvn spring-boot:run
```

The app listens on `http://localhost:8080`.

## Trigger the incidents

```bash
# 1. Real thread deadlock (AB-BA lock ordering) — threads stay BLOCKED forever
curl http://localhost:8080/simulate/deadlock

# 2. HikariCP connection leak — pool is maximum-pool-size=2, leaks one conn per call
curl http://localhost:8080/simulate/db-leak
curl http://localhost:8080/simulate/db-leak
curl http://localhost:8080/simulate/db-leak   # pool now exhausted

# 3. Latency + 500 spikes
for i in 1 2 3; do curl http://localhost:8080/simulate/slow-checkout; done
```

## Point the toolkit at it

```bash
java -jar springboot-mcp-toolkit.jar \
  --actuator-url=http://localhost:8080/actuator \
  --app-package=com.example
```

Then ask your MCP client:

```
"Run the pre-prod-security-audit prompt"
"diagnose_incident — what is wrong with broken-shop?"
"find-deadlock"
```

The toolkit should flag: deadlocked `deadlock-worker-*` threads, an exhausted
HikariCP pool, HTTP 5xx/latency signal, `ddl-auto=create-drop`, `show-sql=true`,
`exposure.include=*`, missing `spring.profiles.active`, and unbounded caches —
while scrubbing the demo secrets (`Sup3rSecretDbP@ss!`, JWTs, API keys) from
any `/actuator/env` output.

## Verify reachability first

```bash
java -jar springboot-mcp-toolkit.jar --doctor --actuator-url=http://localhost:8080/actuator
```
