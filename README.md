# Financial API Gateway

A microservices-based financial transaction platform demonstrating distributed systems patterns: API gateway routing, event-driven processing with Kafka (fan-out), JWT authentication, distributed rate limiting, and rule-based fraud detection.

Built as a portfolio project to demonstrate backend architecture and distributed systems design. 
Took inspiration after completing J.P. Morgan simulation and decided to expand on it. This project mimics a person-to-person payment app (e.g Cash App), with deposits and withdrawals, compared to full traditional banking

**[See how it works in your browser](https://andyybanh.github.io/financial-api-gateway/):** step through a payment, and see what happens when something breaks. Nothing to install.

## Table of Contents
- [Overview](#overview)
- [Architecture](#architecture)
- [Resilience](#resilience)
- [Tech Stack](#tech-stack)
- [Getting Started](#getting-started)
- [Testing](#testing)
- [Logging](#logging)
- [Performance & Metrics](#performance--metrics)
- [Current Limitations](#current-limitations)

## Overview

This project simulates a financial transaction system split across four independently deployable services, communicating both synchronously (REST via Feign) and asynchronously (events via Kafka). A client interacts only with a single API Gateway, which handles authentication, rate limiting, and request routing to the appropriate downstream service.

## Architecture

[![Architecture diagram: the gateway, three services, Kafka topics and databases](./docs/architecture-preview.png)](https://andyybanh.github.io/financial-api-gateway/)

*Click the diagram to open the interactive version and step through a payment.*

### Endpoints

Clients only call the gateway. Everything except register and login needs a token.

| Method | Path | What it does |
|---|---|---|
| POST | `/api/v1/auth/register` | Create a user |
| POST | `/api/v1/auth/login` | Log in and get a token |
| POST | `/api/v1/accounts` | Open an account |
| GET | `/api/v1/accounts/{accountId}` | Get one account |
| GET | `/api/v1/accounts?accountNumber=` | Find an account by its number |
| GET | `/api/v1/accounts?userId=` | List a user's accounts |
| POST | `/api/v1/transactions` | Send money to another account |
| POST | `/api/v1/transactions/deposit` | Add money |
| POST | `/api/v1/transactions/withdraw` | Take money out |
| GET | `/api/v1/transactions/{transactionId}` | Get one transaction and its status |
| GET | `/api/v1/transactions?accountNumber=&status=` | List an account's transactions (`status` is optional) |
| GET | `/api/v1/fraud/{alertId}` | Get one fraud alert |
| GET | `/api/v1/fraud?transactionId=` | Find the alert for a transaction |

The services also have internal endpoints for calling each other, which the gateway doesn't expose.

### Data model

Each service has its own database, so the lines between services are shared IDs, not foreign keys.

```mermaid
erDiagram
    users ||--o{ accounts : owns
    accounts ||--o{ transactions : "sends or receives"
    transactions ||--o| fraud_alerts : "may trigger"
    transactions ||--o| transaction_outbox : "waits to be sent"
    transactions ||--o| processed_transactions : "result saved"
    processed_transactions ||--o| account_outbox : "waits to be sent"

    users {
        uuid user_id PK
        string email
        string password
        enum role
        datetime created_at
    }
    accounts {
        uuid id PK
        uuid user_id
        string account_number
        decimal balance
        enum account_type
        datetime created_at
    }
    transactions {
        uuid transaction_id PK
        string sender_id
        string recipient_id
        decimal amount
        enum type
        enum status
        datetime created_at
    }
    fraud_alerts {
        uuid alert_id PK
        uuid transaction_id
        enum reason
        enum severity
        datetime created_at
    }
    transaction_outbox["outbox_events (Transaction Service)"]
    processed_transactions["processed_transactions (Account Service)"]
    account_outbox["outbox_events (Account Service)"]
```

### Request and event flow

**Request flow (synchronous):**
```
Client → Gateway (rate limit filter → JWT auth filter → routing) → downstream service
```

**Transaction flow (asynchronous, event-driven):**
```
POST /transactions → Transaction Service checks both accounts (Feign) → saves PENDING + outbox event
    → TransactionEvent published to "transactions"
        → Account Service (account-group) → moves the money, at most once per transaction → saves result + outbox event
            → TransactionResultEvent published to "transaction-results"
                → Transaction Service (transaction-group) → sets COMPLETE or FAILED
        → Fraud Service (fraud-group) → checks fraud rules (calls Account and Transaction services)
            → saves a FraudAlert if flagged
Failed events are retried, then sent to a dead-letter topic (see Resilience).
```

**Fan-out:** Each transaction event is published once, and the Account Service and Fraud Service each get their own copy. One moves the money while the other checks for fraud, so a slow or failing fraud check doesn't hold up the payment, and a new service can start listening without changing the Transaction Service.

## Resilience

- **Transactional outbox:** Saving to the database and sending to Kafka are two separate steps, so a crash in between could lose an event or send one for data that was never saved. Instead, each service saves its data and the event together in one database transaction, and a background job sends saved events to Kafka. If Kafka is down, events wait in the database and go out once it's back.
- **Retries with backoff:** If a consumer fails to handle an event, it tries again a few times, waiting longer each time, so short outages (like a service restarting) fix themselves. Errors that a retry can't fix, like a malformed message, skip straight to the dead-letter topic.
- **Dead-letter topics:** Events that still fail after retrying are set aside in a separate topic instead of blocking the ones behind them, so they can be inspected and replayed by hand. If the Account Service gives up on a transaction, it marks it FAILED so it doesn't stay PENDING forever.
- **Safe duplicates:** The outbox and retries can deliver the same event more than once. Every consumer recognizes a repeat and ignores it, so money only moves once and a status can't be overwritten.

## Tech Stack

- **Backend:** Spring Boot, Spring Cloud Gateway, Spring WebFlux
- **Messaging:** Apache Kafka
- **Caching / Rate Limiting:** Redis, Bucket4j
- **Database:** PostgreSQL 
- **Inter-service Communication:** OpenFeign
- **Authentication:** JWT (JJWT)
- **Testing:** JUnit 5, Mockito, k6
- **Infrastructure:** Docker

## Getting Started

### Prerequisites
- Docker & Docker Compose
- (Optional, for local development outside Docker) Java 21, Maven

### Running locally

```bash
git clone <repo-url>
cd financial-api-gateway
```

Each service requires its own `.env.local` file (not committed to source control). See `.env.example` in the project root for the required variables (database connection, Kafka bootstrap servers, JWT secret, Redis host).

Start the full stack from the project root:

```bash
docker compose up --build
```

This starts all four services, four PostgreSQL instances, Redis, Kafka, and Zookeeper on a shared Docker network.

### Verifying it's running

You can use the curl commands below, but an API client like Postman is easier for trying more endpoints, since it can save your token and reuse it between requests.

```bash
# Register a user
curl -X POST http://localhost:8080/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{"email":"alice@test.com","password":"password123"}'

# Login
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email":"alice@test.com","password":"password123"}'
```

Use the returned JWT as a `Bearer` token for all subsequent requests.

```bash
# Create an account, using the userId from the register response
curl -X POST http://localhost:8080/api/v1/accounts \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"userId":"<userId>","accountType":"CHECKING"}'

# Deposit money, using the accountNumber from the previous response
curl -X POST http://localhost:8080/api/v1/transactions/deposit \
  -H "Authorization: Bearer <token>" -H "Content-Type: application/json" \
  -d '{"accountNumber":"<accountNumber>","amount":100.00}'
```

Withdrawals work the same way at `/api/v1/transactions/withdraw`. Both return `PENDING` first; the balance changes once the transaction is `COMPLETE`.

## Testing

Unit tests focus on business logic with real branching/decision paths, rather than pass-through CRUD.

```bash
cd <service>   # accountservice | fraudservice | transactionservice | gatewayservice
./mvnw test
```

Tests don't need Docker: the `test` profile uses in-memory H2, embedded Kafka and a mocked Redis.

## Logging

Services log through SLF4J (`@Slf4j`) with async Log4j2, so request threads don't wait on log I/O.

- **Log the start:** each entry point logs a `DEBUG` line with its IDs.
- **Log failures once, where they happen:** `WARN` for expected failures, `ERROR` for faults that need attention.
- **No "done" logs:** a start line with no `WARN`/`ERROR` after it means success.
- **Business state changes** (transaction processed, fraud alert created, user registered...) log one `INFO` line.
- **Logs carry IDs only:** never passwords, tokens, emails, account numbers, amounts or whole DTOs.

| Level | Used for |
|---|---|
| `DEBUG` | Start of an operation |
| `INFO` | Business state changes |
| `WARN` | Expected failure, handled |
| `ERROR` | Failed, needs attention |

Default level is `INFO`. For a step-by-step trace, set `LOGGING_LEVEL_COM_FINANCIALAPIGATEWAY=DEBUG` in a service's `.env.local`.

## Performance & Metrics

Load tested `POST /api/v1/transactions` through the gateway with k6, at fixed request rates. How to run it: [`loadtests/README.md`](loadtests/README.md).

| Test | Requests | p50 | p95 | p99 | Errors |
|---|---|---|---|---|---|
| Steady 200 req/s, 2 min | 24,001 | 4.2 ms | 25.8 ms | 67.6 ms | 0% |
| Stress 25 → 400 req/s, 5 min | 57,741 | 4.4 ms | 29.8 ms | 88.7 ms | 0% |

- **Hardware:** Apple M3, 8 GB RAM; full stack in Docker (8 CPUs, 4 GB); clean database for each run.
- **At 400 req/s,** 8 requests (0.01%) were dropped, and the Fraud Service falls behind on events. The API stays fast because fraud checks run asynchronously.
- **Key fixes:** batched rate-limit updates in Redis, security filters run once per request, role read from the JWT (no DB lookup), and an indexed time-window count for the fraud frequency rule.

**Kafka end-to-end** (publish → balance updated, single transactions): ~492 ms after warm-up, ~1.8 s cold start.

## Current Limitations

- **Ownership only partly enforced:** users can only move money from and look up their own accounts, but anyone logged in can view fraud alerts or open an account under another user's ID. The checks also rely on requests going through the gateway, so calling a service directly bypasses them.
- **Repeated requests:** sending the same request twice creates two transactions. Only repeated events are recognized as duplicates.
- **Rule-based fraud detection:** three simple rules, not ML.
- **One Kafka broker, one partition per topic:** fine locally, but it limits throughput (the Fraud Service can't scale out) and has no failover.
- **No dead-letter consumer:** failed events are retried, then parked in a DLT for manual replay.
- **One instance per service:** the outbox job assumes a single copy of each service. Two copies would both send the same events. That's still safe because duplicates are ignored, but it's wasted work.
