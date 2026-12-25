# Distributed Rate Limiter

A distributed, Redis-backed rate limiter for Spring Boot APIs. The system runs three service instances behind an Nginx load balancer, supports three rate-limiting algorithms, exposes an admin control plane for runtime rule changes, and includes a React dashboard for traffic visibility. A scheduled AI analysis module is planned as a separate service.

![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.3](https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen)
![Redis 7](https://img.shields.io/badge/Redis-7-red)
![React 18](https://img.shields.io/badge/React-18-blue)
![Docker Compose](https://img.shields.io/badge/Docker-Compose-2496ED)

---

## Table of Contents

- [Overview](#overview)
- [Why this project](#why-this-project)
- [Highlights](#highlights)
- [Architecture](#architecture)
  - [System overview](#system-overview)
  - [Three architectural planes](#three-architectural-planes)
  - [Request lifecycle](#request-lifecycle)
  - [Why Nginx is the only entry point](#why-nginx-is-the-only-entry-point)
- [Modules](#modules)
- [Rate-limiting algorithms](#rate-limiting-algorithms)
- [Redis data model](#redis-data-model)
- [API reference](#api-reference)
  - [Protected API](#protected-api)
  - [Admin control plane](#admin-control-plane)
  - [Metrics and suggestions](#metrics-and-suggestions)
- [Getting started](#getting-started)
  - [Prerequisites](#prerequisites)
  - [Environment configuration](#environment-configuration)
  - [Start the application](#start-the-application)
  - [Verify the deployment](#verify-the-deployment)
  - [Change a client rule at runtime](#change-a-client-rule-at-runtime)
  - [Reset test data](#reset-test-data)
- [Configuration](#configuration)
- [Testing and concurrency validation](#testing-and-concurrency-validation)
  - [Core unit tests](#core-unit-tests)
  - [Distributed concurrency test](#distributed-concurrency-test)
  - [Observed test results](#observed-test-results)
- [Observability and dashboard](#observability-and-dashboard)
- [Design decisions and trade-offs](#design-decisions-and-trade-offs)
- [Roadmap: AI Analyzer](#roadmap-ai-analyzer)
- [Project structure](#project-structure)
- [Security and production considerations](#security-and-production-considerations)
- [License](#license)

---

## Overview

The Distributed Rate Limiter demonstrates how to enforce consistent request quotas when an API is horizontally scaled across multiple application instances.

All service replicas use Redis as the shared source of truth for rate-limit rules and counters. Each request is evaluated by an algorithm-specific Lua script that performs the relevant read, decision, and update atomically inside Redis. Nginx distributes incoming traffic across three Spring Boot service instances.

The project is organized around three concerns:

- **Request enforcement:** evaluate every protected request and return rate-limit headers or an HTTP `429` response.
- **Runtime administration:** create, update, and delete per-client rules without restarting the service instances.
- **Observability:** record allowed and rejected requests in Redis, expose metrics through the service, and display traffic in a React dashboard.

The planned AI Analyzer is intentionally outside the request path. It will analyze historical traffic summaries and publish recommendations; it will not make synchronous decisions for incoming API requests.

## Why this project

Rate limiting is straightforward on a single server but becomes a distributed-systems problem when requests can reach multiple instances. If each instance maintains its own in-memory counter, clients can exceed their intended quota by spreading requests across replicas. A database-backed counter can also become a contention point unless the check-and-update operation is atomic.

This project addresses those problems with the following design:

- **Redis and Lua scripts** perform the rate-limit decision as one atomic operation. Concurrent requests handled by different service instances cannot independently consume the same remaining slot.
- **Shared Redis state** keeps rules and counters consistent across all service replicas.
- **Nginx load balancing** distributes requests across three service copies so the system can be exercised as a horizontally scaled deployment.
- **A runtime control plane** stores client-specific rules in Redis. Rule changes are picked up on the next request without a restart or redeployment.
- **Metrics and a dashboard** make allowed and rejected traffic observable.
- **A planned AI Analyzer** will use traffic summaries to suggest rule adjustments without becoming part of the critical request path.

The end-to-end concurrency test is designed to send 200 simultaneous requests through Nginx and verify exact enforcement. With a configured limit of 50, the expected result is 50 allowed requests and 150 rejected requests.

## Highlights

- Three selectable algorithms: **Fixed Window**, **Token Bucket**, and **Sliding Window Log**.
- Atomic rate-limit decisions through Redis Lua scripts invoked with `EVALSHA`.
- Automatic Lua script reload when Redis returns `NOSCRIPT`, such as after a Redis restart or script-cache flush.
- Redis server time used by Token Bucket and Sliding Window Log to avoid application-instance clock skew.
- Runtime per-client rules stored as Redis hashes and read during request processing.
- Configurable **fail-open** and **fail-closed** behavior when Redis is unavailable.
- Three Spring Boot service replicas behind Nginx.
- A standalone concurrency test that sends parallel requests through the load balancer and asserts the allowed/rejected counts.
- React dashboard with traffic charts, rejection breakdown, busiest-client table, and a suggestions panel.
- Prometheus metrics exposed through Spring Boot Actuator at `/actuator/prometheus`.
- Planned Spring AI + Ollama analyzer for scheduled traffic analysis and Redis-backed suggestions.

---

## Architecture

### System overview

The deployment contains an Nginx entry point, three instances of the rate-limiter service, and one shared Redis instance. The dashboard is served separately and uses its own Nginx configuration to proxy requests to the backend Nginx.

**High-Level Design diagram**

<!-- Add the HLD diagram here. Suggested location: docs/images/hld.png. -->

<!-- Uncomment after adding the diagram at the suggested path. -->
<!-- ![AI Rate Limiter High-Level Design](docs/images/hld.png) -->

### Three architectural planes

| Plane | Request / data flow | Responsibility |
|---|---|---|
| **Data plane** | Client → Nginx → service replica → interceptor → Redis → controller | Enforce rate limits on every `/api/**` request. |
| **Control plane** | Admin → `AdminController` → `rule:{clientId}` in Redis | Create, update, and remove per-client rules. Changes apply on the next request. |
| **Observability plane** | Interceptor → `MetricsRecorder` → Redis → `MetricsController` → dashboard | Record and display allowed and rejected traffic. |

### Request lifecycle

1. A client sends a request, such as `GET /api/ping`, to the backend Nginx entry point on host port `8080`.
2. Nginx distributes the request across the three service replicas. It sets `X-Real-IP` to the client address, replacing any value supplied by the incoming client.
3. `RateLimitInterceptor`, registered only for `/api/**`, resolves the client identity:
   - If an `X-API-Key` is present **and** a rule exists for that key, the client ID is `key:<api-key>`.
   - Otherwise, the client ID falls back to `ip:<X-Real-IP>`.
4. The service loads the client's rule from `rule:{clientId}` in Redis. If no rule is stored, it uses the default rule from `application.yml`.
5. The selected algorithm executes its Lua script in Redis. The script performs the relevant check and state update atomically. Time-sensitive algorithms use Redis's clock.
6. The interceptor adds `X-RateLimit-Limit` and `X-RateLimit-Remaining` to the response and records the outcome through `MetricsRecorder`.
7. If the request exceeds the configured limit, the service returns HTTP `429` with a `Retry-After` header through `GlobalExceptionHandler`.
8. If Redis is unavailable, the configured failure policy applies: fail-open allows the request and marks it as bypassed; fail-closed returns HTTP `503`.

### Why Nginx is the only entry point

The service trusts `X-Real-IP` when resolving IP-based clients. That header is only trustworthy when clients cannot connect directly to the service containers and spoof it.

In `docker-compose.yml`, the service replicas use Docker `expose` rather than publishing their ports to the host. They are reachable by the backend Nginx over the Docker network, but not directly from the host. Client traffic therefore has to pass through Nginx, which sets the forwarded client address.

This network boundary is part of the client-identification design, not just a deployment preference. Do not publish the service ports directly in an environment where clients can reach them.

## Modules

| Module | Technology / type | Responsibility | Status |
|---|---|---|---|
| `rate-limiter-core` | Plain Java library; no Spring dependency | Algorithm contract, three limiter implementations, Lua script runner, rule and result models. | Implemented |
| `rate-limiter-service` | Spring Boot application; three replicas | HTTP API, interceptor, admin control plane, metrics endpoints, and Prometheus integration. | Implemented |
| `dashboard` | React, Vite, Recharts | Live traffic dashboard, client table, and suggestions UI. | Implemented; suggestion actions depend on backend enablement |
| `load-tests` | Standalone Java source | Distributed concurrency proof and throughput/latency reporting. | Implemented |
| `ai-analyzer` | Planned Spring Boot application + Spring AI | Scheduled analysis of traffic summaries and Redis-backed suggestions. | Planned |

### `rate-limiter-core`

A plain Java module that contains the rate-limiting logic independently of Spring MVC or the service's HTTP layer.

- `RateLimitAlgorithm` defines `tryAcquire(clientKey, rule)` and `type()`.
- `FixedWindowLimiter`, `TokenBucketLimiter`, and `SlidingWindowLimiter` implement the supported algorithms.
- `LuaScriptRunner` loads scripts by SHA and invokes them with `EVALSHA`. It reloads a script and retries when Redis responds with `NOSCRIPT`.
- `RateLimitRule`, `AlgorithmType`, and `RateLimitResult` provide typed rule, algorithm, and result models.
- `resources/lua/*.lua` contains the atomic Redis scripts.

### `rate-limiter-service`

The Spring Boot application is run as three replicas.

- `RateLimitInterceptor` resolves the client identity, loads its rule, invokes the configured limiter, sets response headers, records metrics, and applies the Redis failure policy.
- `WebConfig` registers the interceptor for `/api/**` only. Admin, metrics, and Actuator endpoints are not rate-limited by this interceptor.
- `RuleStore` owns the Redis `rule:{clientId}` storage format.
- `AdminController` implements rule management and protects those endpoints with `X-Admin-Key` using a constant-time comparison.
- `MetricsRecorder` and `MetricKeys` write per-minute counters to Redis and update Prometheus counters.
- `MetricsController` exposes read-only metrics feeds. The suggestions read endpoint is pending enablement in the current service implementation.
- `DemoController` exposes `GET /api/ping` as the protected example endpoint.
- `GlobalExceptionHandler` formats rate-limit and service-unavailable responses.

### `dashboard`

The React + Vite application uses Recharts for traffic visualizations.

- Polls the service every five seconds through `App.jsx`, with pause/resume controls.
- Displays summary cards, an allowed/rejected traffic chart, and a rejection breakdown.
- Shows a searchable and sortable list of active clients with masked IDs and applicable rule details.
- Includes a suggestions panel with status and Apply/Dismiss controls. These actions require the corresponding suggestions endpoints to be enabled in the backend.
- Uses its own Nginx instance to serve the static application and proxy `/api`, `/metrics`, `/admin`, and `/suggestions` to the backend Nginx. This keeps browser requests same-origin and avoids requiring CORS configuration for the dashboard.

### `load-tests`

Contains a standalone Java concurrency test that sends concurrent requests through the public Nginx entry point. It validates distributed enforcement across the service replicas and reports throughput and latency measurements.

---

## Rate-limiting algorithms

The algorithm is selected per client through the stored rule. All three implementations execute their state transitions atomically in Redis.

| Algorithm | How it works | Lua script | Clock source |
|---|---|---|---|
| **Fixed Window** | Increments a counter for the current window and applies an expiry to the counter. Requests are allowed while the counter is within the configured limit. | `fixed_window.lua` | Relative Redis TTL; no application timestamp is required. |
| **Token Bucket** | Maintains a token balance. Tokens refill at `refillPerSecond`; when that value is `0`, the configured limit is refilled over `windowSeconds`. A request consumes a token when one is available. | `token_bucket.lua` | `redis.call('TIME')` |
| **Sliding Window Log** | Stores request timestamps in a sorted set, removes timestamps outside the rolling window, counts the remaining entries, and adds the current request when capacity is available. | `sliding_window.lua` | `redis.call('TIME')` |

### Runtime algorithm selection

Algorithm selection is runtime data rather than a hard-coded interceptor branch. Update a client's rule through `PUT /admin/rules/{clientId}` and set `algorithm` to one of:

- `FIXED_WINDOW`
- `TOKEN_BUCKET`
- `SLIDING_WINDOW`

The dispatch map in `RedisConfig` is built from the available limiter beans. Adding another implementation should therefore require a new limiter and its registration, rather than changing the interceptor's request flow.

### Clock-skew handling

Token Bucket and Sliding Window Log read time using Redis's `TIME` command inside their Lua scripts. All service replicas consequently use the same clock for refill and rolling-window calculations.

Fixed Window uses an incrementing counter and relative expiry, so it does not depend on an application-instance timestamp. The local clock is used only for dashboard minute bucketing in `MetricKeys.currentMinute()`. A small clock difference there may place a metric in a neighboring minute, but it does not affect rate-limit enforcement.

---

## Redis data model

Redis is the shared source of truth for client rules, traffic counters, active-client indexes, and (once enabled) AI suggestions.

| Key pattern | Redis type | Fields / members | TTL |
|---|---|---|---|
| `rule:{clientId}` | Hash | `algorithm`, `limit`, `windowSeconds`, `refillPerSecond` | No expiry; persists until deleted. |
| `metrics:{minute}:{clientId}` | Hash | `allowed`, `rejected` | 24 hours |
| `metrics:clients:{minute}` | Set | Client IDs active during that minute | 24 hours |
| `suggestions:index` | Sorted set | Suggestion ID as member; creation timestamp as score | No expiry specified |
| `suggestion:{id}` | Hash | `clientId`, `text`, `createdAt`, `status` (`PENDING`, `APPLIED`, `DISMISSED`) | No expiry specified |

`{minute}` is the Unix epoch timestamp in milliseconds divided by `60,000`, as generated by `MetricKeys`.

Client IDs use one of these formats:

- `key:<apiKey>` for a recognized API key.
- `ip:<address>` for an IP-based client.

The admin API rejects client IDs that do not use one of these prefixes. API keys are masked before they are returned to the dashboard (for example, `key:abcd***`). IP addresses are displayed as-is.

---

## API reference

All paths below are relative to the backend Nginx entry point, normally `http://localhost:8080`.

### Protected API

The example protected endpoint is:

| Method | Path | Description | Successful response |
|---|---|---|---|
| `GET` | `/api/ping` | Demonstrates a request protected by the rate-limit interceptor. | `200 OK` with `{"message":"pong"}` |

The controller itself does not implement rate-limiting logic. The interceptor enforces the rule before the request reaches the controller.

**Response headers**

| Header | Purpose |
|---|---|
| `X-RateLimit-Limit` | Configured request limit. |
| `X-RateLimit-Remaining` | Remaining capacity reported by the selected algorithm. |
| `Retry-After` | Returned with a `429` response to indicate when a retry may be appropriate. |
| `X-RateLimit-Status` | Set to `bypassed` when Redis is unavailable and fail-open is enabled. |

### Admin control plane

Every admin request requires the `X-Admin-Key` header.

| Method | Path | Body | Result |
|---|---|---|---|
| `GET` | `/admin/rules/{clientId}` | None | `200 OK` with the stored rule, or `404 Not Found`. |
| `PUT` | `/admin/rules/{clientId}` | Rule JSON | `200 OK` with the saved rule. |
| `DELETE` | `/admin/rules/{clientId}` | None | `204 No Content`, or `404 Not Found` if the rule does not exist. After deletion, the client uses the default rule. |

**Example rule body**

```json
{
  "algorithm": "FIXED_WINDOW",
  "limit": 5,
  "windowSeconds": 60,
  "refillPerSecond": 0
}
```

Validation and constraints:

- The request body uses `@Valid` to return a clear `400 Bad Request` for invalid input.
- `RateLimitRule` validates the rule again so invalid data is not stored in Redis.
- `clientId` must begin with `key:` or `ip:` and must not exceed 200 characters.
- The `X-Admin-Key` comparison uses `MessageDigest.isEqual` for constant-time comparison.

### Metrics and suggestions

These are read-only feeds intended for the dashboard. Any of the three service replicas can answer them.

| Method | Path | Description |
|---|---|---|
| `GET` | `/metrics/summary?minutes=1..60` | Returns aggregate totals and one zero-filled data point per minute, ordered oldest first. |
| `GET` | `/metrics/clients?minutes=1..60` | Returns up to the 50 busiest clients and their applicable rules. |
| `GET` | `/suggestions` | Returns the newest AI suggestions. The read side is pending enablement in the current service implementation. |

The documented status codes are `200`, `204`, `400`, `401`, `404`, `429`, and `503`.

---

## Getting started

### Prerequisites

- Docker Engine or Docker Desktop.
- Docker Compose v2.
- JDK 17 or newer to run the standalone load test; Java 21 is recommended.

The application services run through Docker Compose, so a local Maven installation is not required for the normal container-based startup flow.

### Environment configuration

Create a `.env` file in the repository root:

```dotenv
ADMIN_KEY=change-me
FAIL_OPEN=true
VITE_API_TARGET=http://localhost:8080
```

Configuration notes:

- `ADMIN_KEY` must be consistent wherever the admin API is used, including the service, dashboard build/configuration, and load test.
- The default value `change-me` is intended only for local development and triggers a startup warning.
- An empty admin key disables the admin API.
- `FAIL_OPEN` controls the intended Redis failure policy when it is passed through to the service configuration.
- Do not commit real credentials or production secrets to the repository. Keep local `.env` files out of version control.

### Start the application

From the repository root:

```bash
docker compose up --build -d
docker compose ps
```

Wait until Redis and the service instances are healthy and the Nginx and dashboard containers are running. The service health check has a 40-second start period.

Expected local endpoints:

| Component | Host port | Notes |
|---|---:|---|
| Backend Nginx | `8080` | Public entry point; distributes requests across three service replicas. |
| Dashboard | `3000` | React dashboard. |
| Rate-limiter service replicas | Internal `8080` | Exposed only on the Docker network; not published to the host. |
| Redis | Internal `6379` | Not published to the host. Use `docker compose exec redis redis-cli` to inspect it. |

### Verify the deployment

Check service health and call the protected endpoint:

```bash
curl http://localhost:8080/actuator/health
curl -i http://localhost:8080/api/ping
```

The health endpoint should return a status of `UP`. The ping endpoint should return `200 OK` while the applicable client quota has capacity, along with the `X-RateLimit-*` response headers.

Open the dashboard at:

```text
http://localhost:3000
```

### Change a client rule at runtime

Create or update a rule for the API key `demo`:

```bash
curl -X PUT http://localhost:8080/admin/rules/key:demo \
  -H "X-Admin-Key: change-me" \
  -H "Content-Type: application/json" \
  -d '{"algorithm":"FIXED_WINDOW","limit":5,"windowSeconds":60,"refillPerSecond":0}'
```

Send seven requests using that API key:

```bash
for i in $(seq 1 7); do
  curl -s -o /dev/null -w "%{http_code}\n" \
    -H "X-API-Key: demo" \
    http://localhost:8080/api/ping
done
```

With a fresh window, the expected status sequence is five `200` responses followed by two `429` responses.

### Reset test data

Clear traffic metrics while keeping client rules:

```bash
docker compose exec redis redis-cli --scan --pattern 'metrics:*' \
  | xargs -r docker compose exec -T redis redis-cli DEL
```

Delete rules created by the concurrency test:

```bash
docker compose exec redis redis-cli --scan --pattern 'rule:key:loadtest-*' \
  | xargs -r docker compose exec -T redis redis-cli DEL
```

The first command resets dashboard metrics but leaves rules intact. The second command removes rules whose client IDs use the `loadtest-` prefix.

---

## Configuration

The following is the relevant configuration shape from `rate-limiter-service/src/main/resources/application.yml`:

```yaml
server:
  port: 8080
  shutdown: graceful

spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s

redis:
  host: ${REDIS_HOST:localhost}
  port: 6379

ratelimit:
  default-rule:
    algorithm: TOKEN_BUCKET # FIXED_WINDOW | TOKEN_BUCKET | SLIDING_WINDOW
    limit: 100
    window-seconds: 60
    refill-per-second: 0  # 0 = refill `limit` tokens every `window-seconds`
  fail-open: true         # true = allow when Redis is down; false = return 503
  admin-key: ${ADMIN_KEY:change-me}
```

The default rule is a fallback for clients that do not have a stored rule. A client-specific rule takes precedence and can be changed through `PUT /admin/rules/{clientId}`.

The `.env` file and Docker Compose environment determine which variables reach the service container. Ensure the Compose file passes any environment-driven settings, such as `ADMIN_KEY`, `REDIS_HOST`, and the selected fail-open policy, into the service.

---

## Testing and concurrency validation

Testing is split between isolated algorithm tests and an end-to-end concurrency test that exercises the distributed deployment through Nginx.

### Core unit tests

The `rate-limiter-core` module includes tests for algorithm behavior independently of the HTTP service:

| Test | Coverage |
|---|---|
| `FixedWindowLimiterTest` | Allows requests up to the configured limit, blocks the next request, and allows requests again after the window expires. |
| `TokenBucketLimiterTest` | Enforces the available token balance and verifies token refill over time. |
| `ConcurrencyTest` | Sends concurrent operations for one key and verifies that the allowed count does not exceed the configured limit. |

Run the complete Maven test suite from the repository root:

```bash
mvn test
```

Run only the core module tests:

```bash
mvn -pl rate-limiter-core test
```

**Detailed test-case documentation**

<!-- Add the detailed test-case matrix or link the test-case document here. Suggested location: docs/testing/test-cases.md. -->

### Distributed concurrency test

The end-to-end test is located at `load-tests/concurrency-proof/ParallelRequestTest.java`. It is a standalone Java source file and requires JDK 17 or newer.

Run it after the Docker Compose stack is healthy:

```bash
cd load-tests/concurrency-proof
java ParallelRequestTest.java
```

The test performs the following steps:

1. Creates a fresh API key for the test run.
2. Creates a deterministic rule using `FIXED_WINDOW` and a 60-second window.
3. Warms up the service through `/actuator/health`, which is not rate-limited.
4. Fires 200 requests concurrently through Nginx, allowing the load balancer to distribute traffic across the three service replicas.
5. Asserts that `allowed == limit` and `rejected == threads - limit`.
6. Checks that rate-limit headers are present, reports throughput and latency, and exits with status `0` or `1` depending on the assertions.

The test rule is retained in Redis by default so the dashboard can display the tested algorithm and limit. Set `KEEP_RULE=false` to remove it after the run.

Supported environment variables:

| Variable | Purpose |
|---|---|
| `API_BASE` | Backend base URL. |
| `ADMIN_KEY` | Admin key used to configure the test rule. |
| `LIMIT` | Number of requests expected to be allowed. |
| `THREADS` | Number of concurrent requests. |
| `ALGORITHM` | Algorithm configured for the test client. |
| `WINDOW_SECONDS` | Test rule window size. |
| `REFILL_PER_SECOND` | Token refill rate when using Token Bucket. |
| `SKIP_WARMUP` | Controls the warm-up request. |
| `KEEP_RULE` | Controls whether the test rule remains in Redis. |

### Observed test results

The following measurements were recorded on a laptop using Docker Desktop. Throughput and latency depend on the host machine, Docker configuration, and runtime conditions; treat them as observations from that environment rather than universal performance guarantees.

| Test shape (`LIMIT / THREADS`) | Allowed | Rejected | Throughput | p50 latency | p95 latency |
|---|---:|---:|---:|---:|---:|
| `200 / 200` (no rejections) | 200 | 0 | ~902 req/s | 121 ms | 155 ms |
| `50 / 200` (exactness validation) | 50 | 150 | Not recorded | Not recorded | Not recorded |

Run the two configurations with:

```bash
LIMIT=200 THREADS=200 java ParallelRequestTest.java
LIMIT=50 THREADS=200 java ParallelRequestTest.java
```

---

## Observability and dashboard

The system records request outcomes and exposes them through Redis-backed metrics, Actuator, and the React dashboard.

### Metrics collection

- `MetricsRecorder` increments per-client, per-minute `allowed` and `rejected` counters in Redis.
- Rejected requests are counted as well as successful requests.
- `MetricKeys` builds the minute-based Redis key names and tracks active clients for each minute.
- Metrics keys have a 24-hour TTL.
- Prometheus metrics are available from `/actuator/prometheus`.
- Application health is available from `/actuator/health`.

### Dashboard capabilities

Open the dashboard at `http://localhost:3000` after starting the stack.

- Five-second automatic refresh with pause/resume controls.
- Summary cards for allowed requests, rejected requests, rejection percentage, and active clients.
- Stacked bar chart for allowed and rejected traffic over time.
- Donut chart for rejection distribution.
- Searchable and sortable busiest-client table with masked API keys, algorithm badges, limits, and windows.
- Suggestions panel for AI-generated recommendations, with Apply/Dismiss controls planned to be connected to the service endpoints.

The dashboard's Nginx serves the static bundle and proxies `/api`, `/metrics`, `/admin`, and `/suggestions` to the backend Nginx. Browser requests therefore remain same-origin.

**Dashboard screenshots**

<!-- Add dashboard screenshots here. Suggested location: docs/images/dashboard/. -->

Suggested screenshots:

1. Summary cards showing allowed, rejected, rejection percentage, and active clients.
2. Traffic-over-time stacked chart.
3. Rejection breakdown donut chart.
4. Busiest-client table showing masked IDs and rule details.
5. Suggestions panel (after the analyzer and suggestion endpoints are enabled).

---

## Design decisions and trade-offs

Detailed Architecture Decision Records are intended to live in `docs/adr/`:

- `docs/adr/001-why-lua-scripts.md`
- `docs/adr/002-algorithm-tradeoffs.md`

### Why Lua scripts

The rate-limit operation must combine checking the current state and updating it. If those actions happen as separate Redis commands, concurrent requests can observe the same remaining capacity and both proceed. A Lua script executes atomically on Redis, allowing the check and state transition to happen as one operation.

Scripts are loaded and invoked by SHA using `EVALSHA`. If Redis no longer has a script cached and returns `NOSCRIPT`, `LuaScriptRunner` reloads the script and retries.

### Algorithm trade-offs

- **Fixed Window:** simple and efficient, but requests can cluster around a window boundary and produce a short burst across adjacent windows.
- **Token Bucket:** supports controlled bursts while replenishing capacity at a configured rate.
- **Sliding Window Log:** enforces a rolling time window accurately, at the cost of storing request timestamps and using more Redis memory.

### Redis failure policy

The service makes Redis failure behavior explicit:

- **Fail-open:** allow the request when Redis is unavailable and return `X-RateLimit-Status: bypassed`.
- **Fail-closed:** reject the request with HTTP `503 Service Unavailable` when the limiter cannot reach Redis.

The appropriate policy depends on the protected API and its availability/security requirements.

### Lettuce instead of Jedis

The project uses Lettuce for Redis access. Lettuce supports a thread-safe shared connection, so a separate connection pool is not required for the plain `EVALSHA` usage described here. The configured Redis operation timeout is 200 ms.

### No local rule cache

The service performs a Redis rule lookup during request processing rather than caching rules locally. This adds a Redis call per request, but ensures a rule update is visible to all service replicas on the next request without cache invalidation or propagation logic.

### Client identity behavior

An API key is treated as a client identity only when a matching rule is stored for it. Unknown API keys fall back to the IP identity derived from `X-Real-IP`. This allows explicitly configured API-key quotas while retaining IP-based default behavior.

### Endpoint boundaries

The interceptor is registered only for `/api/**`. Admin, metrics, and Actuator endpoints are outside the rate-limited data plane. The admin endpoints require `X-Admin-Key`; metrics and suggestions endpoints currently have no authentication and are intended for local/demo use unless protected by an external authentication layer.

---

## Roadmap: AI Analyzer

> **Status: Planned.** The AI Analyzer is not part of the current request path and should not be treated as an implemented production capability until the separate module and its integration endpoints are enabled.

The planned `ai-analyzer/` module will be a second Spring Boot application using Spring AI and Ollama for development. It will run scheduled analysis in the background. The analyzer and rate-limiter service will not call each other directly; Redis will be their integration contract.

### Planned processing flow

1. `AnalysisScheduler` enables scheduling and runs at a configurable interval, with a default target of approximately five minutes. Each scheduled run is wrapped in exception handling so a failed analysis does not stop future executions.
2. `MetricsReader` reads `metrics:{minute}:{clientId}` and `metrics:clients:{minute}` keys and builds one `TrafficSummary` per client. A summary includes totals, rejection percentage, peak and average requests per minute, and the current rule.
3. `SuggestionService` loads `prompts/analysis-prompt.st`, sends the supplied traffic numbers to Spring AI's `ChatClient`, and parses a fixed JSON response.
4. Prompt constraints require the model to use only the supplied metrics, follow the expected JSON shape, and recommend no change when traffic appears normal.
5. The analyzer stores each suggestion in Redis for the service and dashboard to read.

### Planned Redis writes

```redis
ZADD suggestions:index <createdAt> <id>
HSET suggestion:{id} clientId <clientId> text <text> createdAt <createdAt> status PENDING
```

### Planned service integration

The following service-side changes are planned:

- Enable `GET /suggestions` in `MetricsController` (the read-side implementation is currently pending enablement).
- Add `POST /admin/suggestions/{id}/apply` to apply a recommendation.
- Add `POST /admin/suggestions/{id}/dismiss` to dismiss a recommendation.

The dashboard already contains the suggestions panel, but these actions depend on the backend endpoints being implemented and enabled.

### Failure handling

If Ollama is unavailable, the analyzer should log the failure and skip that run. The scheduler should continue and attempt analysis again on its next scheduled execution. The analyzer service should be added to `docker-compose.yml` when the module is implemented.

---

## Project structure

```text
ai-rate-limiter/
├── pom.xml                              # Parent POM: modules, Java 21, Spring Boot and Spring AI BOMs
├── README.md
├── docker-compose.yml                   # Redis, 3 service replicas, Nginx, dashboard; analyzer planned
├── .env                                 # Local environment variables; do not commit real secrets
├── docs/
│   ├── adr/
│   │   ├── 001-why-lua-scripts.md       # Atomicity and Redis failure policy
│   │   └── 002-algorithm-tradeoffs.md   # Algorithm and Redis-client trade-offs
│   ├── images/
│   │   ├── hld.png                      # Add the High-Level Design diagram
│   │   └── dashboard/                   # Add dashboard screenshots
│   └── testing/
│       └── test-cases.md                # Add the detailed test-case matrix
├── nginx/
│   └── nginx.conf                       # Load balances 3 copies and sets X-Real-IP
├── rate-limiter-core/                   # Plain Java library; no Spring dependency
│   └── src/main/
│       ├── java/com/ayush/ratelimitercore/
│       │   ├── algorithm/               # Interface, result, Lua runner, three limiters
│       │   └── config/                  # AlgorithmType and RateLimitRule
│       └── resources/lua/
│           ├── fixed_window.lua
│           ├── token_bucket.lua
│           └── sliding_window.lua
├── rate-limiter-service/                # Spring Boot app, deployed as 3 copies
│   └── src/main/java/com/ayush/ratelimiterservice/
│       ├── Config/                      # RedisConfig, WebConfig, properties
│       ├── Interceptor/                 # RateLimitInterceptor
│       ├── Rules/                       # RuleStore
│       ├── Metrics/                     # MetricsRecorder and MetricKeys
│       ├── Controller/                  # DemoController, AdminController, MetricsController
│       └── Exception/                   # Exceptions and GlobalExceptionHandler
├── ai-analyzer/                         # Planned Spring AI + Ollama scheduler and suggestions
├── dashboard/                           # React + Vite + Recharts
│   ├── Dockerfile
│   ├── nginx.dashboard.conf
│   ├── vite.config.js
│   ├── package.json
│   └── src/
│       ├── App.jsx
│       ├── api/client.js
│       ├── components/*.jsx
│       └── styles.css
└── load-tests/
    └── concurrency-proof/
        └── ParallelRequestTest.java     # Concurrent requests through Nginx
```

The tree above reflects the documented module layout. Some folders, especially `ai-analyzer/`, are planned and should be added when that module is implemented.

---

## Security and production considerations

This repository demonstrates distributed rate limiting and observability. Before exposing it to production traffic, review the following areas:

- Replace the development `ADMIN_KEY` with a strong secret supplied through a secret manager or protected environment variable.
- Keep service replicas reachable only through the trusted reverse proxy so clients cannot spoof `X-Real-IP` by bypassing Nginx.
- Put authentication and authorization in front of admin, metrics, and suggestions endpoints. The metrics and suggestions feeds are currently unauthenticated and are suitable only for local/demo use unless protected externally.
- Use TLS at the public ingress and define an appropriate secret-rotation process.
- Choose fail-open or fail-closed based on the impact of bypassing quotas versus returning `503` during a Redis outage.
- Set Redis persistence, memory limits, access controls, network policy, and monitoring according to the deployment's availability and data-retention requirements.
- Review the 24-hour metrics retention period and the no-expiry rule/suggestion keys against operational and privacy requirements.
- Load-test with representative traffic, client distributions, payload sizes, and Redis failure scenarios before selecting production limits.

## License

The project is intended to use the **Apache-2.0 License**.
