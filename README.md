# springboot-mcp-toolkit

A **read-only** MCP diagnostic server for Spring Boot — point any AI agent at your running service and ask it to debug production issues in seconds, not hours.

[![CI](https://github.com/baddamsanni/springboot-mcp-toolkit/actions/workflows/ci.yml/badge.svg)](https://github.com/baddamsanni/springboot-mcp-toolkit/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/baddamsanni/springboot-mcp-toolkit)](https://github.com/baddamsanni/springboot-mcp-toolkit/releases)
[![Java 17+](https://img.shields.io/badge/Java-17%2B-orange)](https://openjdk.org/projects/jdk/17/)
[![Spring Boot 3.5](https://img.shields.io/badge/Spring%20Boot-3.5-green)](https://spring.io/projects/spring-boot)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

> [!IMPORTANT]
> **100% Read-Only & Secret-Scrubbed.** Every remote call is `GET`-only — enforced at the HTTP client layer (`POST`/`PUT`/`PATCH`/`DELETE` are rejected before they hit the wire). Every Actuator response passes through a mandatory scrubber that redacts passwords, JDBC credentials, JWTs, Bearer tokens, API keys, and sensitive env values *before* anything reaches the LLM — even if the target app disabled Actuator masking. Every tool invocation is audit-logged (timestamp, tool, target, duration, status) to stderr.

## What is this

Something breaks in production — errors spiking, an endpoint slow, the DB hanging. Normally you SSH in, tail logs, run `jstack`, check Actuator, query `pg_stat_activity` — 20–40 minutes of context switching before you even have a hypothesis.

With this toolkit you open Claude Desktop, Cursor, VS Code, or Windsurf, point the agent at your running service's Actuator endpoint, and ask *"why is `/api/orders` slow right now?"* The agent calls `diagnose_incident`, correlates health + JVM + HikariCP + HTTP metrics + thread dumps into a ranked root-cause summary — in seconds.

## Quickstart (10 seconds)

Requires **Java 17+**. Spring Boot 3.5 / Spring AI 1.1.x.

### Option A — fat JAR

```bash
# download the latest release jar
curl -L -o springboot-mcp-toolkit.jar \
  https://github.com/baddamsanni/springboot-mcp-toolkit/releases/latest/download/springboot-mcp-toolkit.jar

# stdio mode (default) — for Claude Desktop / Cursor
java -jar springboot-mcp-toolkit.jar \
  --actuator-url http://localhost:8080/actuator \
  --app-package com.example.shop

# Streamable HTTP mode — for VS Code Copilot / Windsurf / remote agents
java -jar springboot-mcp-toolkit.jar \
  --transport http --port 8090 \
  --actuator-url http://localhost:8080/actuator
```

### Option B — JBang

```bash
jbang springboot-mcp-toolkit.jar --actuator-url http://localhost:8080/actuator
```

### Option C — Docker

```bash
docker run -p 8081:8081 \
  -e ACTUATOR_URL=http://host.docker.internal:8080/actuator \
  ghcr.io/baddamsanni/springboot-mcp-toolkit:latest
# MCP endpoint: http://localhost:8081/mcp
```

### Verify your target with `--doctor`

Before wiring up an agent, check reachability, auth, latency, and which Actuator endpoints are exposed:

```bash
java -jar springboot-mcp-toolkit.jar \
  --doctor --actuator-url http://localhost:8080/actuator
```

```
Target:      http://localhost:8080/actuator
Reachable:   yes (12ms)
Health:      DOWN
Auth:        ok
Endpoints:   health ✓  metrics ✓  threaddump ✓  env ✓  beans ✓  startup ✗  loggers ✗
Missing:     startup, loggers — some tools will return partial data
```

Exit code `0` = healthy, `1` = reachable but problems found, `2` = unreachable.

## Connecting your AI agent

The toolkit defaults to **stdio** transport for local desktop clients, or **Streamable HTTP** (`POST /mcp`) for IDE/remote clients.

### Claude Desktop

`~/Library/Application Support/Claude/claude_desktop_config.json` (macOS) or `%APPDATA%\Claude\claude_desktop_config.json` (Windows):

```json
{
  "mcpServers": {
    "springboot-toolkit": {
      "command": "java",
      "args": [
        "-jar", "/path/to/springboot-mcp-toolkit.jar",
        "--actuator-url", "http://localhost:8080/actuator",
        "--app-package", "com.example.shop"
      ]
    }
  }
}
```

### Cursor

`.cursor/mcp.json` in your project (or `~/.cursor/mcp.json` globally):

```json
{
  "mcpServers": {
    "springboot-toolkit": {
      "command": "java",
      "args": [
        "-jar", "/path/to/springboot-mcp-toolkit.jar",
        "--actuator-url", "http://localhost:8080/actuator"
      ]
    }
  }
}
```

### VS Code (Copilot)

`.vscode/mcp.json` — uses the HTTP transport:

```json
{
  "servers": {
    "springboot-toolkit": {
      "type": "http",
      "url": "http://localhost:8081/mcp"
    }
  }
}
```

Start the server first: `java -jar springboot-mcp-toolkit.jar --transport http --actuator-url http://localhost:8080/actuator` (HTTP port defaults to `8081`).

### Windsurf

`~/.codeium/windsurf/mcp_config.json`:

```json
{
  "mcpServers": {
    "springboot-toolkit": {
      "serverUrl": "http://localhost:8081/mcp"
    }
  }
}
```

## Securing a remote target

If your Actuator endpoint sits behind auth, pass credentials via env vars or CLI flags — never hardcoded:

```bash
export ACTUATOR_TOKEN="eyJ..."
# or
java -jar springboot-mcp-toolkit.jar \
  --actuator-token "$TOKEN" \
  --actuator-url https://internal.example.com/actuator
```

| Flag | Env var | Purpose |
|---|---|---|
| `--transport stdio\|http` | `MCP_TRANSPORT` | Transport (default `stdio`) |
| `--port` | `MCP_PORT` | HTTP port (default `8081`) |
| `--doctor` | `DOCTOR=true` | Check target and exit |
| `--actuator-url` | `ACTUATOR_URL` | Actuator base URL (default `http://localhost:8080/actuator`) |
| `--actuator-token` | `ACTUATOR_TOKEN` | `Authorization: Bearer …` |
| `--actuator-username` / `--actuator-password` | `ACTUATOR_USERNAME` / `ACTUATOR_PASSWORD` | HTTP Basic auth |
| `--actuator-headers "K: V,K2: V2"` | `ACTUATOR_HEADERS` | Custom headers (gateways/mTLS) |
| `--actuator-connect-timeout` / `--actuator-read-timeout` | `ACTUATOR_CONNECT_TIMEOUT` / `ACTUATOR_READ_TIMEOUT` | Timeouts (default 5s / 15s) |
| `--app-package` | `APP_PACKAGE` | Package prefix highlighted in thread dumps |
| `--audit-file` | `TOOLKIT_AUDIT_FILE` | Audit log file (stderr always) |

All flags accept both `--flag=value` and `--flag value` forms. Standard `--spring.*` / `--server.*` args also pass through.

## Tools

14 read-only tools — pre-analyzed, token-efficient summaries instead of multi-MB JSON dumps.

### Remote Actuator diagnostics (target any Spring Boot app)

| Tool | What it does |
|---|---|
| `diagnose_incident` | **Flagship.** One-shot triage: correlates `/health`, JVM heap/GC, HikariCP pool pressure, HTTP 5xx/latency, and deadlocked/blocked threads into a ranked root-cause summary. |
| `analyze_thread_dump` | Fetches `/actuator/threaddump`, detects deadlocks (incl. BLOCKED lock cycles the JDK misses), groups identical stacks by count, highlights your app-package frames. Also works on a local dump (no target needed). |
| `diagnose_db_pool` | HikariCP active/idle/pending/max + acquire metrics; flags pool exhaustion and suspected connection leaks. |
| `audit_prod_config` | Scans `/env` + `/conditions` for footguns: `ddl-auto=create-drop|update`, `show-sql=true`, `exposure.include=*`, DevTools, missing profile, unbounded caches. |
| `analyze_startup_and_beans` | Slowest startup steps, circular bean dependencies (3-color DFS), bloated contexts. |
| `compare_instances` | Diffs two Actuator URLs (healthy pod vs degraded, staging vs prod): health, JVM/Hikari/HTTP metrics, scrubbed env, thread states. |

### Local JVM / database tools (no remote target needed)

| Tool | What it does | Safe because |
|---|---|---|
| `get_db_schema` | Tables, columns, PKs, FKs | `DatabaseMetaData` only — zero SQL |
| `run_readonly_query` | Caller-supplied SELECT | JSqlParser AST rejects non-SELECT |
| `explain_query_plan` | EXPLAIN for a query | Read-only plan inspection |
| `get_trace_by_id` | Distributed trace lookup | Micrometer tracing, read-only |
| `get_endpoint_metrics` | Per-endpoint request/error/latency | Reads collected meters only |
| `analyze_recent_logs` | Tail + group recent log lines | Read-only file access |
| `analyze_cache_performance` | Hit ratio, evictions per cache | Read-only stats |
| `detect_config_drift` | Flags risky runtime properties | Environment inspection only |
| `run_diagnostic_workflow` | Orchestrates the above by symptom | Calls read-only tools only |
| `analyze_thread_dump` | (local mode) ThreadMXBean dump | Read-only JVM introspection |

## Prompts & Resources

Built-in MCP prompts (slash-style diagnostic playbooks):

| Prompt | Purpose |
|---|---|
| `triage-latency` | Structured latency investigation workflow |
| `hunt-memory-leak` | Memory leak hunting checklist |
| `find-deadlock` | Deadlock detection workflow |
| `pre-prod-security-audit` | Pre-production security review |

Live read-only resources:

| URI | Contents |
|---|---|
| `spring://health/summary` | Current health status + components |
| `spring://jvm/memory` | Heap/non-heap usage snapshot |
| `spring://hikari/pool` | HikariCP pool utilization |

## Try it: the Broken Shop demo

`examples/broken-shop` is a self-contained Spring Boot app with three deliberate faults — a real thread deadlock, a HikariCP connection leak, and latency/500 spikes — plus every config footgun `audit_prod_config` knows.

```bash
cd examples/broken-shop
docker compose up --build
```

Then point the toolkit at it and trigger the faults:

```bash
# in another terminal — fire the incidents
# (each /db-leak call leaks one connection; pool max is 2, so two calls exhaust it)
curl http://localhost:8080/simulate/deadlock &
curl http://localhost:8080/simulate/db-leak &
curl http://localhost:8080/simulate/db-leak &
curl "http://localhost:8080/simulate/slow-checkout" &

# verify the target
java -jar springboot-mcp-toolkit.jar --doctor --actuator-url http://localhost:8080/actuator

# ask your agent: "run diagnose_incident against http://localhost:8080/actuator"
```

`diagnose_incident` reports the deadlock cycle, pool exhaustion + suspected leak, 5xx spike, and every config footgun — secrets scrubbed.

Or run it without Docker:

```bash
cd examples/broken-shop && mvn spring-boot:run
```

## Token Usage Tracking

Every tool call is intercepted by a Spring AOP aspect and recorded to the embedded H2 `tool_invocation` table (session, tool, token estimate, duration). Inspect via Actuator:

```bash
# in HTTP mode the toolkit's own server listens on :8081
curl http://localhost:8081/actuator/token-usage
curl http://localhost:8081/actuator/token-usage/by-tool
```

## Safety Model

- **Read-only by construction** — `GET`-only HTTP guard rejects mutations at the client layer; local tools use `DatabaseMetaData`, JSqlParser AST validation, ThreadMXBean, and read-only file access. There is no code path capable of writing to your systems.
- **Secret scrubbing** — key-based redaction + regex masking (JWT/Bearer/Basic/JDBC creds/PEM keys) applied to *every* remote payload before it reaches the LLM.
- **Audit trail** — every tool invocation logged as JSON to stderr (and `logs/spring.log` in HTTP mode): `{timestamp, toolName, targetUrl, durationMs, status}`.
- **Defense in depth** — still recommend a read-only DB credential and minimal Actuator exposure on the target.

## Stack

- Java 17+ · Spring Boot 3.5 · Spring AI 1.1.x (MCP: stdio + Streamable HTTP)
- Micrometer / Actuator · Spring AOP · JSqlParser · H2

## Contributing

PRs welcome — `mvn verify` must pass (72 tests: unit + live Actuator integration). See `DIAGNOSTIC_TOOLS.md` for tool internals.

## License

[MIT](LICENSE)
