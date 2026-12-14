## Table of Contents

- [Design Details](#design-details)
  - [High-Level Workflow](#high-level-workflow)
  - [API Design](#api-design)
  - [Test Cases](#test-cases)
    - [Unit Test Cases & Integration Test Cases](#unit-test-cases--integration-test-cases)
    - [E2E Test Cases](#e2e-test-cases)
      - [Case 1 Submit a card ending in odd number](#case-1-submit-a-card-ending-in-odd-number)
      - [Case 2 Submit a card ending in even number](#case-2-submit-a-card-ending-in-even-number)
      - [Case 3 Submit a card ending in zero number](#case-3-submit-a-card-ending-in-zero-number)
      - [Case 4 Submit similar request in case 1 but different amount](#case-4-submit-similar-request-in-case-1-but-different-amount)
  - [Future Enhancement for Real Product](#future-enhancement-for-real-product)
- [Instructions for candidates](#instructions-for-candidates)
  - [Requirements](#requirements)
  - [Template structure](#template-structure)
  - [API Documentation](#api-documentation)
  - [Docker integration tests](#docker-integration-tests)
  - [Submit a synthetic payment](#submit-a-synthetic-payment)

# Design Details

## High-Level Workflow

The merchant sends a `request_id` with each payment attempt. The gateway uses
that key and a fingerprint of the payment fields to distinguish a retry from a
different request. The bank returns the authorization decision, and the gateway
generates the payment UUID the merchant uses for lookup.

```mermaid
sequenceDiagram
    participant M as Merchant
    participant G as Payment gateway
    participant R as In-memory repository
    participant B as Acquiring bank

    M->>G: POST /payment with request_id
    G->>G: Validate request fields
    alt Invalid request
        G-->>M: 400 Bad Request with Rejected and field errors
    else Valid request fields
        G->>R: Look up the saved payment and submission claim
        R-->>G: Saved response, claim, or no match
        alt Known request ID
            G->>G: Compare the payment fingerprint
            G-->>M: Saved response, recorded error, or 409 Conflict
        else New request ID
            G->>G: Check current card expiry
            alt Card has expired
                G-->>M: 400 Bad Request with Rejected
            else Card is valid
                G->>R: Claim the request ID atomically
                alt Another request already owns the claim
                    G-->>M: Replay the existing submission or return 409 Conflict
                else Claim acquired
                    G->>B: POST /payments with payment details
                    alt Explicit bank decision
                        B-->>G: Authorized or declined
                        G->>R: Save the decision with a new payment UUID
                        G-->>M: 200 OK with the payment UUID and status
                    else Bank error or timeout
                        G->>R: Record the processing error on the claim
                        G-->>M: 502 Bad Gateway, 503 Service Unavailable, or 504 Gateway Timeout
                    end
                end
            end
        end
    end

    opt Merchant looks up a payment
        M->>G: GET /payment/{id} with the payment UUID
        G->>R: Find the payment by UUID
        R-->>G: Stored payment or no match
        G-->>M: 200 OK with the stored payment or 404 Not Found
    end
```

The controller handles HTTP requests and responses. `PaymentRequestValidator`
checks input, `PaymentGatewayService` coordinates validation and submission,
and `AcquiringBankClient` calls the bank. `PaymentsRepository` holds payment
results and submission claims for the life of the gateway process.

## API Design

- `POST /payment` accepts payment details and the merchant's `request_id` in the
  JSON body. Its successful response includes `id` and `postRequestId`.
- `GET /payment/{id}` uses the gateway-generated `id` from the submission
  response. Its successful response includes the merchant's original `requestId`.

The table covers the responses documented for these two operations in the [OpenAPI specification](openapi.yml).

| HTTP response | Operation | Payment status | When the gateway returns it |
| --- | --- | --- | --- |
| `200 OK` | POST, GET | `Authorized` or `Declined` | POST returns the bank decision or replays a saved result. GET returns the stored payment. |
| `400 Bad Request` | POST | `Rejected` | The body is unreadable or fails validation, such as an expired card or unsupported currency. The response includes field errors. |
| `400 Bad Request` | GET | — | The path parameter cannot be parsed as a payment UUID. |
| `404 Not Found` | GET | — | The gateway has no stored payment for that UUID. |
| `409 Conflict` | POST | — | `REQUEST_ID_CONFLICT` means the gateway cannot verify the request as an identical retry. `REQUEST_IN_PROGRESS` means the matching submission is still running. |
| `415 Unsupported Media Type` | POST | — | The request body uses an unsupported content type. |
| `500 Internal Server Error` | POST | — | An unexpected error occurred during payment processing. |
| `502 Bad Gateway` | POST | — | The bank returned an invalid decision or an unexpected HTTP status. |
| `503 Service Unavailable` | POST | — | The bank connection failed, or the bank returned HTTP 503. |
| `504 Gateway Timeout` | POST | — | The bank response timed out, or the bank returned HTTP 504. The payment outcome may be unknown. |

An identical retry replays a saved result or a recorded technical error
without another bank call. Payment status is omitted from technical errors.

## Test Cases

### Unit Test Cases & Integration Test Cases
Run `./gradlew test` for unit and controller tests. Run
`./gradlew integrationTest` with Docker to exercise the running gateway and
Mountebank over HTTP.

| Scenario | Expected result | Coverage |
| --- | --- | --- |
| Submit a card ending in 7 or 8 | The simulator approves the odd ending and declines the even ending. Both return HTTP 200 with a payment UUID. The response omits the CVV and bank authorization code. | Unit, controller, integration |
| Submit a card ending in 0 and retry the same request | Both calls return HTTP 503. The bank receives one request. | Unit, controller, integration |
| Submit an expired card or unsupported currency | The gateway returns HTTP 400 with `Rejected` and the relevant field error. The bank receives no request. | Unit, controller, integration |
| Retry an authorized payment with the same request ID and fields | The gateway returns the original response and payment UUID. The bank receives one request. | Unit, controller, integration |
| Change the amount under an already used request ID | The gateway returns HTTP 409 with `REQUEST_ID_CONFLICT`. The original response remains available and the bank receives one request. | Unit, controller, integration |
| Retry while the original bank call is still running | The retry returns HTTP 409 with `REQUEST_IN_PROGRESS`. The original request is the only one sent to the bank. | Service unit test |
| Receive an invalid bank decision or a timeout | The gateway returns HTTP 502 for an invalid decision and HTTP 504 for a timeout. | Client unit tests cover invalid JSON, incomplete decisions, read timeouts, and upstream 504. Integration tests cover an invalid decision and an upstream 504 over HTTP. |
| Look up a payment by UUID | A saved UUID returns the original payment. An unknown UUID returns HTTP 404. | Controller tests cover both results. Integration tests retrieve a payment created through POST. |

Validator unit tests additionally check missing or blank fields, multiple
errors in one response, numeric limits, strict JSON types, and expiry across
month and year boundaries. Bank-client unit tests check the outgoing URL,
HTTP method, and JSON fields, and verify HTTP 503 mapping for connection
failures and connection timeouts.

### E2E Test Cases
#### Case 1 Submit a card ending in odd number
![Case1_CardWithOddNumber.png](screenPics/Case1_CardWithOddNumber.png)

#### Case 2 Submit a card ending in even number
![Case2_CardWithEvenNumber.png](screenPics/Case2_CardWithEvenNumber.png)

#### Case 3 Submit a card ending in zero number
![Case3_CardWithZeroNumber.png](screenPics/Case3_CardWithZeroNumber.png)

#### Case 4 Submit similar request in case 1 but different amount
![Case4_SimilarRequestWithCase1ButDifferentAmount.png](screenPics/Case4_SimilarRequestWithCase1ButDifferentAmount.png)

## Future Enhancement for Real Product

- Save payment requests durably before acknowledging them so processing can resume after a crash. [TODO](src/main/java/com/checkout/payment/gateway/service/PaymentGatewayService.java#L67)
- Limit outgoing requests so the gateway does not overload the bank. [TODO](src/main/java/com/checkout/payment/gateway/client/AcquiringBankClient.java#L41)
- Recover missing bank results through signed webhooks or a status lookup. [TODO](src/main/java/com/checkout/payment/gateway/service/PaymentGatewayService.java#L128)
- Classify bank failures, return definitive failures as recorded, and retry only when safe. [TODO](src/main/java/com/checkout/payment/gateway/service/PaymentGatewayService.java#L90)
- Send a bank-supported token or session reference over TLS for queued payments. [TODO](src/main/java/com/checkout/payment/gateway/client/AcquiringBankClient.java#L73)

# Instructions for candidates

This is the Java version of the Payment Gateway challenge. If you haven't already read this [README.md](https://github.com/cko-recruitment/) on the details of this exercise, please do so now.

## Requirements
- JDK 17
- Docker

## Template structure

src/ - A skeleton SpringBoot Application

test/ - Some simple JUnit tests

imposters/ - contains the bank simulator configuration. Don't change this

.editorconfig - don't change this. It ensures a consistent set of rules for submissions when reformatting code

docker-compose.yml - configures the bank simulator


## API Documentation
For documentation openAPI is included, and it can be found under the following url: **http://localhost:8090/swagger-ui/index.html**

**Feel free to change the structure of the solution, use a different library etc.**

## Docker integration tests

With Docker running, use `./gradlew integrationTest`. Gradle starts Mountebank
on temporary loopback ports and removes the container after the suite. The tests
send HTTP requests to the running gateway, which calls the Mountebank container.
The regular `./gradlew test` command runs the Docker-free suite.

If Docker Desktop on macOS reports that `docker-credential-desktop` is missing,
add its CLI directory to the shell's `PATH`. Pulling the image separately makes
any registry or proxy error visible before running Gradle.

```sh
export PATH="$HOME/.docker/bin:$PATH"
docker pull bbyars/mountebank:2.8.1
./gradlew integrationTest
```
**Notes:** Optional docker image mirror: docker.xuanyuan.run/bbyars/mountebank:2.8.1

To use an already running Mountebank with
`src/test/resources/payment-bank-imposter.json` loaded, pass both
`-PintegrationBankUrl=http://localhost:8081` and
`-PintegrationBankAdminUrl=http://localhost:2525` to `integrationTest`.

If the host payment port differs from the imposter's listening port inside the
container, also pass `-PintegrationBankPort=<internal-port>`. Automatically
started test containers use internal port 8081 regardless of the host mapping.

To reuse the Compose `bank_simulator` on port 8080 without pulling an image or
starting another container, run:

```sh
./gradlew integrationTest \
  -PintegrationBankUrl=http://localhost:8080 \
  -PintegrationBankAdminUrl=http://localhost:2525 \
  -PintegrationBankFixture=true
```

`integrationBankFixture=true` temporarily loads the integration-test stubs and
restores the original stubs when the task finishes, including on test failure.
Avoid sending manual payments to this simulator during the test run. If the
Gradle process is forcibly terminated, restart the simulator to reload its
original configuration.

## Submit a synthetic payment

Start the Mountebank imposter with `docker compose up bank_simulator`,
then start the gateway in another terminal with `./gradlew bootRun`.

```sh
curl -i http://localhost:8090/payment \
  -H 'Content-Type: application/json' \
  -d '{"request_id":"demo-order-001","card_number":"2222405343248877","expiry_month":12,"expiry_year":2030,"currency":"GBP","amount":100,"cvv":"123"}'
```

Use the response UUID in `GET /payment/{id}`. Repeat the same request to replay
the result, or change the amount under the same `request_id` to see HTTP 409.
The Mountebank imposter is for synthetic data. Replay state lasts for
the lifetime of the gateway process.
