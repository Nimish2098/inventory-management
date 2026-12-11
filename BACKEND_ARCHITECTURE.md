# Backend Architecture

## Scope and stack

This document describes the backend source currently present in this project root. It follows the Spring Boot application in `src/main/java/com/miyuki/Inventory/Management`, Flyway migrations in `src/main/resources/db/migration`, and runtime settings in `src/main/resources/application*.yaml`. It does not describe the frontend or deployment beyond the local service wiring in `compose.yaml`.

The application is a Java 21 / Spring MVC service using Spring Security JWT, Spring Data JPA, PostgreSQL, Flyway, and Spring Data Redis. Hibernate validates the schema (`ddl-auto: validate`); Flyway owns schema creation and evolution. `compose.yaml` defines PostgreSQL 16 and Redis 7.

## Request-to-database topology

```mermaid
flowchart TB
    Client[HTTP client]
    WSClient[STOMP WebSocket client]
    Security[Spring Security filters<br/>stateless JWT / ROLE_USER]
    WSAuth[STOMP CONNECT JWT validation<br/>SUBSCRIBE authorization]
    Controller[REST Controller<br/>DTO binding / @Valid where declared]
    Service[Service<br/>business rules / @Transactional boundaries]
    Repo[Spring Data JPA repositories<br/>and JDBC batch writer]
    DB[(PostgreSQL<br/>Flyway-managed tables)]
    Error[Exception advice<br/>ProblemDetail / HTTP status]

    Client --> Security --> Controller
    Controller --> Service
    Service --> Repo --> DB
    DB --> Repo --> Service --> Controller --> Client
    Controller -. exception .-> Error -. error response .-> Client

    Controller -. tracking ingest .-> RedisStream[(Redis Stream<br/>tracking:positions)]
    RedisStream --> Consumer[Scheduled stream consumer]
    Consumer --> BatchWriter[JDBC batch writer<br/>transaction per call]
    BatchWriter --> DB
    Consumer --> CacheUpdate[Atomic Redis Lua cache update]
    CacheUpdate --> RedisKeys[(Redis hashes / GEO / set)]
    CacheUpdate -. PUBLISH tracking:live .-> PubSub[Redis Pub/Sub]
    PubSub --> Listener[Per-instance listener / LiveBuffer]
    Listener --> Broadcaster[Scheduled STOMP broadcaster]
    Broadcaster --> Topic[In-memory STOMP topic<br/>/topic/vehicles]
    WSClient --> WSAuth --> Topic

    DB --- Tables[Core tables: user_account, customer, warehouse,<br/>product, inventory_item, stock_movement,<br/>customer_order, order_item]
    DB --- Logistics[Logistics tables: driver, vehicle, delivery,<br/>delivery_event, route, route_stop, vehicle_position]
```

### Authentication, authorization, validation, and response mapping

- `/auth/register` and `/auth/login`, OpenAPI/Swagger paths, and `/ws/**` HTTP handshakes are permitted without a REST bearer token. Other HTTP requests require a valid stateless JWT with authority `ROLE_USER` or `USER`. Tokens are HS256, issuer `inventory-management`, and expire after one hour. Passwords are BCrypt encoded.
- Registration/login are implemented in `user/AuthController` and `UserService`; the JWT subject is the account ID. `CurrentUser` reads that subject (or a `UserAccount` principal) for owner-scoped operations.
- This is role-level access, not a separate administrator model: registration issues only `ROLE_USER`; no `ROLE_ADMIN`, `@PreAuthorize`, or admin controller was found. Customer/product/warehouse/order/stock queries generally scope by `CurrentUser.id()`. Fleet, delivery, route, and tracking operations use global IDs and do not show tenant/owner filters in their repositories/services.
- DTO validation runs only where controllers use `@Valid`; service-level checks also exist. Not all request DTOs are annotated at the controller boundary (for example, order creation performs its checks in `OrderService`). Bean-validation and malformed-request errors are mapped to 400 by Spring's `ApiExceptionHandler`/`GlobalExceptionHandler`; domain not-found/conflict/invalid-request errors map to 404/409/400. Tracking Redis/query failures have a dedicated 503 response with `Retry-After: 5`.
- Services map entities to response records directly or through explicit mappers (`WarehouseMapper`, `ProductMapper`, `InventoryMapper`). API responses are DTOs; JPA entities are not intentionally returned as the public contract.

### Service transactions, database safety, and rollback

| Operation | Transaction boundary and database behavior |
|---|---|
| Order creation | `OrderService.createOrder` is `@Transactional`. It validates and combines duplicate product/warehouse lines, locks each owned inventory row with `PESSIMISTIC_WRITE`, checks stock, decrements quantity, records `OUTBOUND` movements, and persists the order/items. A runtime validation/stock/database failure rolls back the transaction, including all stock and movement writes. |
| Order cancel / confirm / vehicle assignment | Transactional methods in `OrderService`. Cancel, confirm, and assign first lock the owner-scoped order row. Cancellation locks/restores inventory and records `INBOUND` movements; assignment also pessimistically locks the shared vehicle. Status/availability failures abort the transaction. |
| Inventory initialize / adjust / transfer | Mutation methods in `InventoryitemService` are `@Transactional`. Adjust/transfer pessimistically lock existing stock rows; transfer changes both rows and records both movement entries in the same transaction. A newly created inventory row is protected by the unique `(product_id, warehouse_id)` constraint. |
| Delivery lifecycle | `DeliveryService` and `DeliveryTransitionService` are class-level `@Transactional`; transition `apply` is `MANDATORY` and joins its caller's transaction. Status update, stock hooks (if any), and audit event are one unit. `saveAndFlush` detects stale `@Version` state within the transaction; failure rolls back the transition. Event keys are unique per delivery when supplied. |
| Route creation/cancellation | `RouteService` is class-level `@Transactional`. Route, stops, and delivery assignment/unassignment audit transitions participate in the same transaction. A partial unique index allows only one PLANNED/ACTIVE route per vehicle even under races. |
| Fleet CRUD | `VehicleService` and `DriverService` are class-level `@Transactional`; vehicle and delivery entities have `@Version` fields. Database uniqueness additionally protects vehicle plates, driver licenses, and one vehicle per non-null driver. |
| User registration/login and reads | Registration is transactional; login/current-user reads are read-only transactions. |
| Customer/product/warehouse CRUD | No service-level transaction annotation on ordinary CRUD methods. Repository writes use Spring Data repository transactions; multi-repository validation-plus-write paths are not wrapped in an explicit service transaction. Warehouse CSV import is explicitly transactional. |
| Position ingestion/persistence | The HTTP ingestion request appends to Redis, not PostgreSQL. The asynchronous consumer calls `PositionBatchWriter`, which uses `TransactionTemplate` for an all-or-nothing JDBC batch. PostgreSQL uniqueness on `(vehicle_id, recorded_at)` makes redelivery idempotent. Redis cache mutation and PostgreSQL commit are separate systems, not one distributed transaction. |

For order and inventory mutations, PostgreSQL row locks coordinate competing requests; there is no Redis distributed lock. Entity/database constraints are the final guard for uniqueness, foreign keys, coordinate ranges on tracking/delivery, and route/driver assignment invariants. Standard Spring transaction rollback behavior applies to unchecked failures; no custom rollback policy was found.

## Persistent model and repository paths

Flyway `V1` creates the account, customer, warehouse, product, inventory, movement, order, and order-item tables. `V2` adds driver, vehicle, delivery, delivery audit, route, route stops, and vehicle positions. `V3` adds delivery action/idempotency audit fields and the per-delivery key index. `V4` replaces the position time index with the unique deduplication index. `V5` adds address/location columns to customer and warehouse. `V6` adds `customer_order.vehicle_id`, its foreign key to `vehicle`, and an index.

| Tables | Main relationships / notable constraints |
|---|---|
| `user_account`, `customer`, `warehouse`, `product` | Customer, warehouse, and product have owner links to `user_account`. Unique email/SKU/code constraints are defined in the migrations and entity/repository paths. |
| `inventory_item`, `stock_movement` | Inventory belongs to one product and warehouse; unique `(product_id, warehouse_id)`. Movements reference an inventory row and store signed quantity changes and a movement type. |
| `customer_order`, `order_item` | Orders belong to a customer; order items reference product and warehouse. `customer_order.vehicle_id` is nullable and references `vehicle` (V6). |
| `driver`, `vehicle` | Vehicle optionally references a driver; a partial unique index prevents one driver being assigned to multiple vehicles. Vehicle has optimistic versioning. |
| `delivery`, `delivery_event` | Delivery stores `order_id` as a plain `BIGINT`, not a foreign key or JPA relation to `customer_order`. Events are append-style audit entries; `(delivery_id, idempotency_key)` is unique for non-null keys. Delivery has optimistic versioning. |
| `route`, `route_stop` | Route references a vehicle; stops reference route and delivery with unique sequence and delivery per route. A partial unique index allows only one open route per vehicle. |
| `vehicle_position` | Position rows reference vehicle and are unique by `(vehicle_id, recorded_at)` after V4; repository reads newest positions or bounded histories. |

## Redis integration: streams, Pub/Sub, cache keys, and sockets

Redis is configured by `spring.data.redis.host` and `port` (defaults `localhost:6379` in the base YAML; environment variables can override them). Redis is used by vehicle tracking only; no Redis cache abstraction, Redis lock, or Redis event publisher for orders, inventory, routes, or deliveries was found.

| Mechanism | Exact name(s) and behavior |
|---|---|
| Position stream | `tracking:positions` by default (`tracking.stream-key`). `POST /api/tracking/positions` validates a batch (up to 500 points), verifies the vehicle exists, drops timestamps older than 24h or more than 5m in the future, appends one stream record per HTTP batch, and returns 202 with accepted/rejected counts. Stream fields are `vehicleId`, `receivedAt`, and newline-delimited `data`. This response means queued, not yet committed to PostgreSQL. |
| Consumer group | `tracking-writer` (`tracking.group`), created with `XGROUP CREATE ... MKSTREAM` from offset `0`. Scheduled poll interval defaults to 200ms; batch size 100. Consumer name defaults to `HOSTNAME` or `worker-1`. The consumer reads its pending entries before new records, persists before acknowledging, and retries infrastructure failures. This is at-least-once processing. Stream trimming is approximately 100,000 records. |
| Dead-letter stream | `tracking:positions:dead` (`tracking.dead-letter-key`), trimmed approximately to 10,000. Malformed entries and row-level data-integrity failures are dead-lettered; database/infrastructure failures remain pending for retry. A batch constraint failure is retried row-by-row to isolate invalid rows. |
| Latest-position cache | Per-vehicle hash `tracking:latest:<vehicleId>` with `recordedAt`, `lat`, `lng`, `speed`, and `heading`; default hash TTL is 24h. `tracking:geo` is a Redis GEO key and `tracking:vehicles` is a Redis set. `PositionCache` updates these via one Lua script; the timestamp comparison and update are atomic. The GEO members and vehicle IDs are not explicitly expired/removed; reads skip IDs whose latest hash has expired. |
| Pub/Sub channel | `tracking:live` (`tracking.live-channel`) receives a compact CSV payload `vehicleId,recordedAtMillis,lat,lng,speed,heading` only when the Lua script accepts a newer position. Every enabled app instance subscribes using `LiveRedisConfig`; its listener decodes and coalesces the newest update per vehicle in memory. |
| STOMP WebSocket | `/ws` endpoint; simple in-memory broker topic `/topic/vehicles` is **not** a Redis channel. Every ~500ms, `LiveBroadcaster` sends one array of the buffered latest positions. STOMP CONNECT requires a bearer JWT; authenticated clients may subscribe only to `/topic/vehicles`; client SEND is rejected. WebSocket is server-to-client for this topic. |

The tracking consumer and live broadcaster default to enabled unless `tracking.consumer-enabled` or `tracking.live.enabled` is set false. The listed Redis names are property-backed defaults and can be overridden with corresponding `tracking.*` settings.

**Planned / Not found in code:** no Redis Pub/Sub channel or Redis Stream/consumer group for order lifecycle, stock/sales events, delivery/route dispatch, dashboard aggregation, or administrator notifications. No distributed-lock key or Redis-backed database cache was found. No Redis/geocoder integration for customer or warehouse addresses was found. These are not implied by the tracking channel/topic and should be treated as unimplemented unless code is added.

## Domain flows

### Customer and warehouse location setup

- `POST /customer` accepts `CreateCustomerRequest`; `@Valid` requires name/email and checks email format, coordinate bounds, and that latitude/longitude are supplied together. `CustomerService` also checks name/email and assigns the authenticated owner. Customer response mapping returns address fields and coordinates.
- `POST /warehouse` and `PUT /warehouse/{id}` accept address, city, state, postal code, latitude, and longitude. `WarehouseMapper` copies these into the entity and response. The DTO validates code/name/capacity but does not validate coordinate bounds or require a coordinate pair; CSV import parses optional latitude/longitude but likewise does not enforce those constraints. Records are owner-scoped.
- No geocoding, address normalization/lookup, or spatial database type is present. `OrderService.assignVehicle` requires valid coordinate pairs on both the order's customer and its single source warehouse before assignment.

### Order lifecycle, stock deduction, and sales/reorder demand

The REST order endpoints are `POST /order`, `GET /order[/{id}|/pending]`, and `PUT /order/{id}/cancel`, `/confirm`, or `/assign-vehicle`. New orders start `PENDING`. Creation verifies the owned customer, product, warehouse, and inventory rows; duplicate product/warehouse lines are combined; inventory is decremented under row locks and an `OUTBOUND` `stock_movement` is recorded per combined line. The order and its items are then saved. This is not a two-stage “deduct on confirm” process: stock is deducted at creation.

Confirmation changes only `PENDING` to `CONFIRMED`; cancellation is allowed only while pending and restores item quantities with `INBOUND` movement entries. Repeated cancellation of an already-cancelled order is idempotent. `REJECTED` exists in the enum, but no endpoint/service transition to it was found. `OrderResponse` is assembled by `OrderService` from order items, customer, first item's source warehouse, assigned vehicle, and the vehicle's driver name.

Reorder recommendations at `/api/stock/reorder-recommendations` and `/alerts` use historical `OUTBOUND` movements as demand, bucketed by day over a configured window; they calculate demand, safety stock, reorder point, suggested quantity, and stock status in service code. This is the implemented sales/demand aggregation path; there is no separate sales table/event stream.

### Vehicle, driver, assignment, and dispatch

- `/api/vehicles` and `/api/drivers` provide fleet CRUD/list operations. Vehicles have statuses `AVAILABLE`, `ON_ROUTE`, `MAINTENANCE`, and `OFFLINE`; a driver must be active and cannot be assigned to more than one vehicle.
- The order-specific `PUT /order/{id}/assign-vehicle` is owner-scoped through the order and locks both order and vehicle. It requires a confirmed order, no existing assignment, all items from exactly one warehouse, valid customer/warehouse coordinates, and an `AVAILABLE` vehicle. It stores `customer_order.vehicle_id` and changes vehicle status to `ON_ROUTE`. This operation does not publish a Redis event.
- A separate dispatch model uses `/api/deliveries`, `/api/routes`, and delivery transition endpoints. Route creation writes `route`/`route_stop` and transitions included deliveries CREATED → ASSIGNED; canceling a route resets only ASSIGNED deliveries to CREATED. This model is not joined to the order model: `delivery.order_id` has no FK to `customer_order`, and no bridge connecting order assignment to route creation was found.
- Delivery transitions are state-machine checked and audited, including optional idempotency keys. A critical implementation boundary: `StockHook` is an interface with no implementation bean in source. `DeliveryTransitionService` logs a warning when none is present; therefore delivery PICK_UP and RETURN transitions do **not** currently deduct or restore inventory. Stock deduction that is actually wired is the order-creation flow above.

### Dashboard and administrator aggregation

No dashboard controller/service or administrator-only API/role was found. Available aggregation-like reads are:

- Tracking `GET /api/tracking/vehicles/live`: Redis latest-position cache only; empty if no recent cache entries or after Redis loss.
- Tracking `GET /api/tracking/vehicles/{id}/latest`: Redis first, PostgreSQL latest-position fallback.
- Tracking `GET /api/tracking/vehicles/{id}/history`: PostgreSQL range query, newest bounded set returned oldest-first.
- Reorder recommendation/alert endpoints: owner-scoped calculation from inventory and movement history.

Live tracking and fleet endpoints are authenticated at the general `ROLE_USER` layer but not visibly owner-scoped, unlike inventory/reorder endpoints. No asynchronous Redis messages are produced for administrative metrics or business-domain events.

## End-to-end sequence diagrams

### Order creation and transactional stock deduction

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant Security as Spring Security
    participant Controller as OrderController
    participant Service as OrderService
    participant CurrentUser
    participant Repos as JPA repositories
    participant DB as PostgreSQL

    Client->>Security: POST /order + bearer JWT
    Security->>Security: Verify issuer/signature/expiry and ROLE_USER
    Security->>Controller: Authenticated request
    Controller->>Service: createOrder(request)
    Service->>CurrentUser: Resolve JWT subject as owner ID
    Service->>Repos: Find owned customer, products, warehouses
    Repos->>DB: SELECT scoped entities
    DB-->>Repos: Entity rows
    Service->>Repos: Find inventory rows FOR UPDATE
    Repos->>DB: Lock inventory rows; check available quantity
    DB-->>Repos: Locked stock rows
    Service->>Repos: Save decremented inventory + OUTBOUND movement(s)
    Service->>Repos: Save customer_order + order_item(s)
    Repos->>DB: Flush/commit one service transaction
    DB-->>Repos: Persisted rows
    Service->>Service: Map entities to OrderResponse
    Service-->>Controller: OrderResponse
    Controller-->>Client: 201 Created + DTO
    Note over Service,DB: Any unchecked validation, stock, or persistence failure rolls back all writes in this transaction.
```

### Position ingestion through Redis and live broadcast

```mermaid
sequenceDiagram
    autonumber
    actor Device
    participant API as TrackingIngestController
    participant Ingest as PositionIngestionService
    participant Stream as Redis Stream
    participant Worker as PositionStreamConsumer
    participant DB as PostgreSQL
    participant Cache as PositionCache / Lua
    participant PubSub as Redis Pub/Sub
    participant Listener as LiveMessageListener
    participant Broadcaster as LiveBroadcaster
    participant Client as STOMP client

    Device->>API: POST /api/tracking/positions (JWT, validated batch)
    API->>Ingest: ingest batch
    Ingest->>DB: Verify vehicle exists
    DB-->>Ingest: Exists
    Ingest->>Stream: XADD one encoded entry for accepted points
    Stream-->>API: Entry ID
    API-->>Device: 202 Accepted (queued counts)
    Worker->>Stream: Scheduled group read / recover pending entries
    Stream-->>Worker: Batch record(s)
    Worker->>DB: JDBC batch insert in TransactionTemplate
    DB-->>Worker: Commit; duplicates skipped by unique index
    Worker->>Cache: Atomic latest-position update
    Cache->>Cache: Update hash, GEO, vehicle set; expire hash
    Cache->>PubSub: PUBLISH only if timestamp is newer
    PubSub-->>Listener: tracking:live payload on each app instance
    Worker->>Stream: XACK after persistence/cache attempt
    Listener->>Broadcaster: Coalesce newest position per vehicle
    Broadcaster->>Client: Send batch to /topic/vehicles (~500ms)
    Note over Worker,Stream: DB/infrastructure failures remain pending for retry; corrupt data goes to dead-letter stream.
```

## Endpoint inventory

| Area | Routes (methods are relative to the shown base path) |
|---|---|
| Auth | `/auth`: POST `/register`, POST `/login` |
| Current user | `/users`: GET `/me` |
| Customers | `/customer`: POST, GET; GET `/{id}` |
| Warehouses | `/warehouse`: POST, GET; GET/PUT/DELETE `/{id}`; POST `/import` |
| Products | `/product`: POST, GET; GET/PUT/DELETE `/{id}`; POST `/import` |
| Inventory | `/inventory`: GET, POST (adjustment); POST `/initial-stock`, `/transfers`, `/initial-stock/import`; GET `/low-stock`, `/{productId}/{warehouseId}`, and `/{productId}/{warehouseId}/movements` |
| Orders | `/order`: POST, GET; GET `/{id}`, `/pending`; PUT `/{id}/cancel`, `/confirm`, `/assign-vehicle` |
| Reorder | `/api/stock/reorder-recommendations`: GET `/`, `/alerts` |
| Fleet | `/api/vehicles` and `/api/drivers`: POST, GET, GET `/{id}`, PUT/DELETE `/{id}` |
| Delivery / route | `/api/deliveries`: CRUD plus GET `/{id}/events`; `/api/deliveries/{id}`: POST `/transitions`, GET `/allowed-actions`; `/api/routes`: POST, GET, GET `/{id}`, POST `/{id}/cancel` |
| Tracking | `/api/tracking`: POST `/positions`; `/api/tracking/vehicles`: GET `/live`, `/{id}/latest`, `/{id}/history` |
