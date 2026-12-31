# Online shopping backend

This is a Java/Spring microservices backend for an online shop. Its modules
include service discovery and configuration, an API gateway, identity,
catalog, stock, cart, order and mock payment services.

## Requirements

- Java 21
- Maven 3.6.3 or later
- Docker with Compose (PostgreSQL, Redis, and the tests run by `mvn verify`)

The project uses Spring Boot 4.2.1 and Spring Cloud 2026.0.1. The
[Spring Cloud release announcement](https://spring.io/blog/2026/12/18/spring-cloud-2026-0-1-has-been-released)
confirms that this release train is based on that Spring Boot version.

## Architecture

- `discovery-server` provides Eureka service discovery; `config-server` serves
  the checked-in `config-repo`.
- `api-gateway` validates JWTs, applies Redis-backed rate limits, and routes
  `/api/**` requests to services registered in Eureka.
- `user-service` owns accounts and roles; `token-service` issues signed access
  tokens and rotates opaque refresh tokens.
- `product-service`, `inventory-service`, `cart-service`, `order-service` and
  `payment-service` implement the shopping workflow. Order and payment
  communicate with each other and other services through internal endpoints.
- PostgreSQL stores service-owned data; Redis backs gateway rate limiting.
  `service-common` supplies shared API errors, logging, rate limiting and
  security support.

The standard checkout and payment path is gateway → cart/order → inventory and
product, then payment → internal order callback. The payment processor and
refund processor are mocks, not real payment integrations.

## Local setup

1. Install Java 21, Maven 3.6.3+, Docker with Compose, and OpenSSL.
2. Copy `.env.example` to `.env`. Fill in the required database passwords,
   `INTERNAL_SERVICE_SECRET` (at least 32 characters), and
   `JWT_PRIVATE_KEY_LOCATION`. To generate and safely add only a missing or
   blank payment database password, run `.\Add-PaymentPassword.ps1`; it writes
   the generated value to `.env` and does not print it.
3. Generate an RSA private key outside the repository and set its path in
   `.env`:

   ```powershell
   New-Item -ItemType Directory -Force "$env:USERPROFILE\.keys" | Out-Null
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$env:USERPROFILE\.keys\jwt-private.pem"
   ```

4. Run `mvn verify` from the repository root to build and test. To launch the
   local stack, run `.\start-local.ps1`; it starts PostgreSQL/Redis, provisions
   service databases, packages the applications, then starts and health-checks
   each service. Stop the application processes and containers with
   `.\stop-local.ps1`.

The local scripts read `.env` to configure the child services. Keep `.env` and
the signing key out of version control. The `mvn verify` tests use
Testcontainers and need Docker; they do not require starting the application
services or loading `.env`.

## Known limitations

- Payment/refunds are simulated; no real processor, card data handling,
  settlement, or external payment guarantees are implemented.
- The config server and local Compose infrastructure are intended for
  development. Secure and isolate service/config endpoints before deployment.
- The gateway rate limiter uses the immediate peer IP and does not trust
  forwarded headers; callers behind a proxy share its rate limit.
- Logout revokes refresh tokens but an issued access token remains usable until
  its short expiration. There is no default administrator.
- Cross-service checkout is recovered with retries, but there is no distributed
  transaction; recovery and refund obligations depend on persisted service
  state and idempotent callbacks.

## Build

Run `mvn verify` from the project root.

## Run the infrastructure

From the project root, after building, start these in separate terminals:

```shell
java -jar discovery-server/target/discovery-server-0.0.1-SNAPSHOT.jar
java -jar config-server/target/config-server-0.0.1-SNAPSHOT.jar
```

Eureka listens on port 8761 and the Config Server on port 8888. The latter
registers with Eureka at `http://localhost:8761/eureka/` by default; override
this using `EUREKA_URL`. Their health endpoints are
`http://localhost:8761/actuator/health` and
`http://localhost:8888/actuator/health`.

The Config Server uses the native profile and reads `config-repo` relative to
the working directory. Start it from the project root, or set
`CONFIG_REPO_LOCATION` to an absolute Spring resource location such as
`file:///C:/config-repo/`. For example, request
`http://localhost:8888/example/default` to see the shared configuration.

These servers are currently unauthenticated and intended only for local
development. Do not expose them to untrusted networks or place secrets in the
configuration repository.

## API gateway

Start Redis with `docker compose up -d redis`, then start discovery and config
as above and run
`java -jar api-gateway/target/api-gateway-0.0.1-SNAPSHOT.jar` from the project
root. `JWKS_URI` defaults to
`http://localhost:8082/.well-known/jwks.json` (the token service); `stage` and
`prod` require it and `JWT_ISSUER` to be set.

The gateway listens on port 8080 and requires its configuration server at
startup. Override the config server address with `CONFIG_SERVER_URL` and the
Eureka address with `EUREKA_URL`. Redis defaults to `localhost:6379`; override
`REDIS_HOST` and `REDIS_PORT` as needed. The shared and gateway-specific
configuration lives in `config-repo`, with `stage` and `prod` profile
overrides. Select a profile with `SPRING_PROFILES_ACTIVE`.

The gateway forwards these paths unchanged to their corresponding Eureka
service IDs: `/api/users/**`, `/api/tokens/**`, `/api/products/**`,
`/api/inventory/**`, `/api/carts/**`, `/api/orders/**`, and
`/api/payments/**`. Only `POST /api/users/register`,
`POST /api/tokens/login`, `POST /api/tokens/refresh`, and
`GET /actuator/health` are public. Every other request requires a JWT with a
valid signature, timestamps, issuer (`JWT_ISSUER`) and audience
(`JWT_AUDIENCE`, default `online-shopping-api`). `/api/users/admin/**` also
requires the `ADMIN` role, and `/internal/**` is always denied. The business
service paths are the contract for the not-yet-implemented services.

The rate limiter applies to routed requests by immediate peer IP and route.
It does not trust forwarded IP headers, so requests behind a proxy share the
proxy's limit unless a trusted-proxy strategy is added. Set
`RATE_LIMIT_REPLENISH` and `RATE_LIMIT_BURST` to adjust the token bucket.
Login has a separate limit of one attempt per second with a burst of five per
client IP (`LOGIN_RATE_LIMIT_REPLENISH` and `LOGIN_RATE_LIMIT_BURST`). The
token-service should remain private behind the gateway.
Redis failures return 503 rather than allowing unrestricted traffic. The
Actuator health endpoint is not a gateway route and is not rate-limited.
The Compose Redis configuration is for local development only; production
Redis and configuration endpoints require network isolation and appropriate
authentication and transport security.

Gateway-generated errors use JSON with `status`, `error`, and `message` fields;
responses from downstream services are passed through. Structured logs
include Micrometer trace and span IDs, and tracing can be exported to Zipkin.

## Identity services

### Secrets and database

1. Copy `.env.example` to `.env` (ignored by Git) and fill in every value.
   `INTERNAL_SERVICE_SECRET` needs at least 32 characters and is shared by
   services that authenticate internal calls.
2. Create a signing key outside the repository and point
   `JWT_PRIVATE_KEY_LOCATION` at it, for example
   `file:///C:/secure/jwt-private.pem`:

   ```powershell
   New-Item -ItemType Directory -Force "$env:USERPROFILE\.keys" | Out-Null
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$env:USERPROFILE\.keys\jwt-private.pem"
   ```

3. Run `docker compose up -d --wait postgres redis`. PostgreSQL listens on
   `127.0.0.1:5433`. The databases and their users are created only when the
   data volume is first initialised; changing a password in `.env` later does
   not update the database.
   To rotate the local PostgreSQL role passwords and service secrets together,
   run `.\rotate-secrets.ps1`. It starts PostgreSQL if needed and retains the
   data volume. Restart application services afterward so they load the new
   values.

Compose reads `.env`, but the Java services do not. Export the values in each
terminal that runs a service, for example in PowerShell:

```powershell
Get-Content .env | Where-Object { $_ -match '^[A-Z_]+=' } | ForEach-Object {
    $name, $value = $_ -split '=', 2
    Set-Item "env:$name" $value
}
```

Then, with discovery and config running:

```shell
java -jar user-service/target/user-service-0.0.1-SNAPSHOT.jar
java -jar token-service/target/token-service-0.0.1-SNAPSHOT.jar
```

Flyway creates the schemas at startup. Override database settings with
`USER_DB_URL`, `USER_DB_USERNAME`, `TOKEN_DB_URL` and `TOKEN_DB_USERNAME`.
`SERVICE_RATE_LIMIT` (default 50) is the requests per second allowed by each
service instance, shared by all callers.

### Endpoints

| Endpoint | Access |
| --- | --- |
| `POST /api/users/register` | Public; always assigns `CUSTOMER` |
| `GET`, `PUT /api/users/me` | `profile:read`, `profile:write` |
| `GET /api/users/admin/{id}` | `ADMIN` with `user:read` |
| `PUT /api/users/admin/{id}/roles` | `ADMIN` with `role:manage` |
| `POST /api/tokens/login`, `/refresh` | Public |
| `POST /api/tokens/logout` | Access token and `{"refreshToken": "..."}` |
| `GET /.well-known/jwks.json` (port 8082) | Public; not routed by the gateway |
| `/internal/**` (port 8081) | Token service only, via `X-Service-Credential` |

Swagger UI is at `http://localhost:8081/swagger-ui.html` and
`http://localhost:8082/swagger-ui.html`; it is disabled in `prod`.

Access tokens last 15 minutes. Refresh tokens last 7 days, within a 30-day
limit per login, and are replaced on every use. Reusing an old one revokes that
login's tokens. Logout revokes refresh tokens only: an issued access token
remains valid until it expires.

There is no default administrator. To promote the first one, register the
account and run this against `user_service_db`, then log in again:

```sql
INSERT INTO user_roles (user_id, role_id)
SELECT u.id, r.id FROM users u, roles r
WHERE u.email = 'admin@example.com' AND r.name = 'ADMIN';
```

The services accept connections on all interfaces. Restrict network access to
ports 8081 and 8082 outside local development.

## Product service

The product service listens on port 8083 and validates JWT signatures, issuer
and audience itself. It uses `PRODUCT_DB_URL`,
`PRODUCT_DB_USERNAME` (default `product_service`) and
`PRODUCT_DB_PASSWORD`; set these with the other local secrets in `.env`.

The Compose PostgreSQL init scripts only run when the data volume is first
created. Since the existing volume is retained, create the additional product
database and role idempotently after starting PostgreSQL:

```shell
docker compose up -d postgres
docker compose --profile db-init run --rm product-db-init
```

This will not delete, recreate or reset the existing database volume. The
provisioner creates `product_service_db` and `product_service` if missing and
updates the role password from `PRODUCT_DB_PASSWORD`; Flyway then creates the
catalog schema on service startup. Fresh PostgreSQL volumes also include the
product database through `docker/postgres/init.sql`.

Run the service from the project root after discovery, config and the token
service are available:

```shell
java -jar product-service/target/product-service-0.0.1-SNAPSHOT.jar
```

All catalog reads require a logged-in user. Only `ADMIN` can mutate categories
or products. Product endpoints are `GET /api/products` and
`GET /api/products/{id}` (read), plus `POST /api/products`, `PUT /api/products/{id}`
and `DELETE /api/products/{id}` (admin). Search/filter parameters are `search`, `categoryId`, `minPrice`,
`maxPrice` and `active`; pagination uses `page`, `size` (capped at 100) and
`sort` (`name`, `price`, `createdAt` or `updatedAt`). Categories use
`/api/products/categories` with CRUD, pagination and `search`. A category
cannot be deleted while products still reference it.

OpenAPI/Swagger is available at `http://localhost:8083/swagger-ui.html` in
local development and is disabled in `prod`. The common API error format,
structured trace-aware logging and per-instance service rate limit apply.

## Inventory service

The inventory service listens on port 8084 and validates JWT signatures,
issuer and audience itself. It uses `INVENTORY_DB_URL`,
`INVENTORY_DB_USERNAME` (default `inventory_service`) and
`INVENTORY_DB_PASSWORD`; set these with the other local secrets in `.env`.

The Compose init scripts do not run again on the retained PostgreSQL volume.
After starting PostgreSQL, create the independent inventory database and role
without deleting or resetting the volume:

```shell
docker compose up -d postgres
docker compose --profile db-init run --rm inventory-db-init
```

The idempotent provisioner creates `inventory_service_db` and
`inventory_service` if missing and sets the role password from
`INVENTORY_DB_PASSWORD`. Flyway creates the inventory schema at service
startup. Fresh PostgreSQL volumes also create the database via
`docker/postgres/init.sql`.

Run the service from the project root after discovery, config, token and
product services are available:

```shell
java -jar inventory-service/target/inventory-service-0.0.1-SNAPSHOT.jar
```

Authenticated users can `GET /api/inventory/{productId}`. An `ADMIN` can
initialize stock with `POST /api/inventory/{productId}/stock` and
`{"availableQuantity": 10}`, then adjust the available quantity with
`PATCH /api/inventory/{productId}/stock` and `{"delta": -2}`. Both mutation
operations verify the product through the load-balanced product service;
transient failures use a circuit breaker and retry only the idempotent GET.

The order-service-only endpoints are `POST /internal/reservations` with an
`X-Service-Credential` header, and
`POST /internal/reservations/{orderId}/confirm` or `/release`. They are not
exposed by the API gateway (`/internal/**` is denied). Reservations are
idempotent for a given order ID and identical item list; reusing an order ID
with different items conflicts. PostgreSQL row locks serialize stock updates
so concurrent reservations cannot oversell. Unconfirmed reservations expire
after 15 minutes by default (`RESERVATION_TTL`) and return their quantities to
available stock; confirm removes the quantity from reserved stock, while
release returns it to available stock. The expiry check runs every second by
default.

Swagger is available at `http://localhost:8084/swagger-ui.html` locally and is
disabled in `prod`. Internal reservation operations are omitted from the API
documentation.

## Cart service

The cart service listens on port 8085 and validates JWT signatures, issuer and
audience itself. It uses `CART_DB_URL`,
`CART_DB_USERNAME` (default `cart_service`) and `CART_DB_PASSWORD`; set these
with the other local secrets in `.env`.

The Compose PostgreSQL init scripts do not run again on the retained database
volume. After starting PostgreSQL, create the independent cart database and
role without deleting or resetting the volume:

```shell
docker compose up -d postgres
docker compose --profile db-init run --rm cart-db-init
```

The idempotent provisioner creates `cart_service_db` and `cart_service` if
missing and updates the role password from `CART_DB_PASSWORD`. Flyway creates
the cart schema at service startup. Fresh PostgreSQL volumes also include the
cart database through `docker/postgres/init.sql`.

Run the service from the project root after discovery, config, token,
product and inventory services are available:

```shell
java -jar cart-service/target/cart-service-0.0.1-SNAPSHOT.jar
```

All cart routes are scoped to the authenticated JWT subject; user IDs are not
accepted in request bodies or URLs. `GET /api/carts` returns the current cart.
`POST /api/carts/items` adds a quantity, `PUT /api/carts/items/{productId}`
sets its quantity, `DELETE /api/carts/items/{productId}` removes it, and
`DELETE /api/carts` clears it. Product name and current price come from
product-service; client-supplied prices are ignored. Add and update operations
also check available stock through inventory-service, without reserving it.
Repeated add requests increment the existing item; quantities that exceed
available stock return `409`.

Both dependencies are reached through Eureka load balancing, with bounded
timeouts, retry and circuit breakers. Dependency outages return `503`, while
catalog validation errors are reported separately. Swagger is available at
`http://localhost:8085/swagger-ui.html` locally and disabled in `prod`.

The internal cart cleanup endpoint is available only to services using
`X-Service-Credential`. It removes only the paid quantity, preserving quantity
added after checkout. Cleanup is idempotent by order ID; removed-and-readded
items and explicit cart edits are preserved.

## Order service

The order service listens on port 8086 and uses its own `order_service_db` and
`order_service` PostgreSQL role. Set `ORDER_DB_PASSWORD` in `.env`. On an
existing PostgreSQL volume, provision it without resetting or deleting that
volume:

```shell
docker compose up -d postgres
docker compose --profile db-init run --rm order-db-init
```

Flyway creates the order schema at startup. Run the service from the project
root after discovery, config, token, product, inventory and cart services are
available:

```shell
java -jar order-service/target/order-service-0.0.1-SNAPSHOT.jar
```

`POST /api/orders` checks out the authenticated user's cart and requires an
`Idempotency-Key`. It snapshots current product details and prices, then
reserves every item in one inventory-service request before returning a
`PENDING_PAYMENT` order. Reusing the key for that user returns the same order.
`GET /api/orders` and `GET /api/orders/{id}` return only the authenticated
user's orders.

The payment-service integration contract is
`POST /internal/orders/{orderId}/payment-result` with
`X-Service-Credential` and `{"eventId":"<uuid>","outcome":"SUCCESS"}` or
`"FAILURE"`. The endpoint is not exposed by the gateway. Repeating an event
with the same data is safe; reusing its ID with different data conflicts.
Success confirms inventory and triggers version-checked cart cleanup. Failure
cancels the order and releases reserved stock. If success arrives after stock
reservation expiry (or after cancellation), the response is
`REFUND_REQUIRED`; the payment service must treat that saved result as a
durable refund obligation and process the refund idempotently. Repeating the
callback returns the same saved result.
Order-service recovery retries incomplete reservation, confirmation, release
and cart-cleanup work after service timeouts or process restarts.

The mock payment service listens on port 8087 and uses its own
`payment_service_db` database and `payment_service` PostgreSQL role. Set
`PAYMENT_DB_PASSWORD` in `.env`. On an existing PostgreSQL volume, provision
the role and database without resetting or deleting that volume:

```shell
docker compose up -d postgres
docker compose --profile db-init run --rm payment-db-init
```

`POST /api/payments/{orderId}` requires the authenticated owner and an
`Idempotency-Key`. The service loads the owner-scoped order from order-service,
uses that service's total, and accepts only `PENDING_PAYMENT` orders. Each
order can be charged once regardless of key reuse. Payment outcomes are
reported to the internal order callback; pending callbacks are persisted and
retried after outages or restarts. A `REFUND_REQUIRED` callback creates one
mock refund per payment. Set `MOCK_PAYMENT_OUTCOME=FAILURE` to exercise the
failure path; the default mock outcome is `SUCCESS`. Flyway manages the payment
schema at startup.

## Modules

- Infrastructure: `discovery-server`, `config-server`, `api-gateway`
- Identity: `user-service`, `token-service`
- Shared library: `service-common` (errors, logging, rate limiting, JWT roles)
- Business: `product-service`, `inventory-service`, `cart-service`,
  `order-service` (implemented), `payment-service`
- Configuration repository: `config-repo`

Keep credentials and signing keys outside the repository. The ignore rules
provide a safeguard, but do not replace a dedicated secrets manager.
