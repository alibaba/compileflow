# CompileFlow Order Fulfillment Example

This Spring Boot service uses CompileFlow to coordinate order validation, pricing, risk assessment, inventory, payment,
shipment, and notifications through a REST endpoint. It listens only on `127.0.0.1` and does not implement
authentication or authorization, so do not expose it on a shared network.

## Prerequisites

- A full JDK 17, 21, or 25; this example compiles Java-language scripts
- A local checkout of this repository
- `curl` to call the example endpoint

## Run

Install the required modules and start the example from the repository root:

```bash
./mvnw install -pl :compileflow-spring-boot-starter-tbbpm -am -DskipTests
./mvnw -f examples/spring-boot-order-fulfillment/pom.xml spring-boot:run
```

At startup, [`OrderFulfillmentWorkflow`](src/main/java/com/alibaba/compileflow/examples/order/workflow/OrderFulfillmentWorkflow.java)
enables `includeProcessCalls(true)` for preflight. The engine follows the `priceOrder` call in
[`order-fulfillment.bpm`](src/main/resources/flows/order-fulfillment.bpm) and checks
[`order-pricing.bpm`](src/main/resources/flows/order-pricing.bpm) without running business actions.
If the pricing file is missing, startup fails before the service accepts its first order.

In another terminal, send an order that succeeds after one transient payment failure:

```bash
curl -sS http://localhost:8080/api/orders/fulfill \
  -H 'Content-Type: application/json' \
  -H 'X-Invocation-Id: demo-order-1001' \
  -d '{
    "orderId": "order-1001",
    "customerTier": "PLATINUM",
    "destinationCountry": "US",
    "items": [
      {"sku": "SKU-PHYSICAL", "quantity": 2, "digital": false},
      {"sku": "DIGITAL-LICENSE", "quantity": 1, "digital": true}
    ],
    "subtotalCents": 12000,
    "paymentFailUntilAttempt": 2,
    "fraudSignal": false,
    "giftOrder": true
  }'
```

The response includes:

```json
{
    "status": "FULFILLED",
    "riskScore": 10,
    "discountCents": 2400,
    "payableCents": 9600,
    "shipmentPlan": "SKU-PHYSICALx2",
    "loyaltyEvent": "LOYALTY:PLATINUM:order-1001",
    "customsDocument": "CUSTOMS:US:order-1001",
    "giftPacking": "GIFT_PACK:order-1001"
}
```

Set `subtotalCents` to `100000` to reach `REVIEW_REQUIRED`, or set `fraudSignal` to `true` to reach `REJECTED`. Both are normal HTTP 200 responses. The review branch returns a decision and ends the process; it does not create a review task or suspend execution. Use a Durable Wait if a later human decision must resume a run.

For a fresh order, set `paymentFailUntilAttempt` to `1` for no simulated failure, `2` or `3` for recovery within the three-attempt policy, or `4` to exhaust retries and receive HTTP 422. This field is required in the HTTP request; omitting it leaves the Java primitive at zero, which business validation rejects. Use a new order ID when repeating a retry experiment.

Stop the application with `Ctrl+C` in the terminal running Maven.

## Workflow

```mermaid
flowchart TB
    request[HTTP order] --> validate[Validate]
    validate --> pricing[Pricing subprocess]
    pricing --> risk{Risk score}
    risk -->|high| rejected[Rejected + audit]
    risk -->|medium| review[Return REVIEW_REQUIRED + audit]
    risk -->|low| fork{Parallel}
    fork --> inventory[Reserve inventory]
    fork --> payment[Authorize payment + retry]
    inventory --> join{Join}
    payment --> join
    join --> shipment[Build physical shipment]
    shipment --> fanout{Conditional fan-out}
    fanout --> notify[Customer notification]
    fanout --> loyalty[Loyalty]
    fanout --> customs[Customs]
    fanout --> gift[Gift packing]
    notify --> notificationJoin{Join selected branches}
    loyalty --> notificationJoin
    customs --> notificationJoin
    gift --> notificationJoin
    notificationJoin --> fulfilled[Fulfilled + audit]
    fulfilled --> endNode[End]
    rejected --> endNode
    review --> endNode
```

## What it demonstrates

| Capability                       | Use in this example                                                                                   |
| -------------------------------- | ----------------------------------------------------------------------------------------------------- |
| Spring Boot auto-configuration   | Configures a `ProcessEngine` and resolves component actions from Spring beans                                                     |
| Host component actions           | Resolves `orderOperations` by name and declared type from the engine's `ApplicationContext`            |
| Strict preflight                 | Checks the order flow and its pricing dependency at startup                                           |
| Structured business data         | Passes `OrderRequest` and `OrderItem` as typed process variables                                      |
| Process call                     | Invokes a separately defined pricing process through `bpmCall`                                        |
| Java-language script             | Calculates the member discount, payable amount, and business status                                   |
| Exclusive gateway                | Routes low-, medium-, and high-risk orders                                                            |
| Parallel gateway                 | Reserves inventory and authorizes payment concurrently, then joins                                    |
| Invocation policy                | Retries simulated failures that occur before payment acceptance; the adapter deduplicates by order ID |
| Foreach and Continue             | Iterates over line items and excludes digital products from shipment                                  |
| Inclusive gateway                | Runs applicable loyalty, customs, gift, and notification actions                                      |
| Invocation attribution           | Maps `X-Invocation-Id` to `ProcessExecutionOptions.invocationId`; generates an ID if absent or blank   |
| Controlled response              | Maps process variables to a stable `OrderResponse`                                                    |
| Failure contract                 | Maps `ProcessExecutionException` to an HTTP 422 response containing the error code and message                                        |
| Actuator                         | Exposes health, info, and metrics endpoints                                                           |

For persistent Timer, Wait, Outbox, and recovery behavior, see the
[`spring-boot-durable-postgresql`](../spring-boot-durable-postgresql/README.md) example.

Each HTTP request executes a new ordinary process invocation. `X-Invocation-Id` provides attribution, not request deduplication. Inventory and notification actions are simulated; the example does not roll back or compensate a completed action if another branch fails. The request also supplies the subtotal, customer tier, and fraud signal directly; a production service must obtain or validate these values against trusted business data.

The simulated payment adapter uses the order ID as its idempotency key. Repeating the same order and amount returns the
original authorization; reusing the order ID with a different amount fails. This ledger is in memory, scoped to a single
application instance, and is lost on restart. It is not a production payment idempotency store. Retries occur only for failures raised
before payment acceptance. Do not retry a real payment after a timeout or connection loss unless its acceptance status
can be reconciled; use Durable Effect recovery for uncertain outcomes.

## Verify

```bash
./mvnw test \
  -pl examples/spring-boot-order-fulfillment \
  -Pexamples -am \
  -Dtest=OrderFulfillmentApplicationTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

The startup test hides the pricing file from a second application context and checks that preflight identifies
`example.order.pricing` as the missing dependency. The other tests cover successful fulfillment, transient payment
recovery, exhausted payment retries, review-required and rejected orders, the HTTP JSON contract, and rejection of
malformed invocation headers with HTTP 400 before business execution. They also verify missing-tier validation and
concurrent payment attempts. The simulated adapter retains one authorization for the same order and amount, rejects
a changed amount, and does not count reuse as a new payment attempt.
