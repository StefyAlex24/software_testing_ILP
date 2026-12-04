# Informatics Large Practical Coursework 2: CampusShop DataHub Dispatch Manifest Hub

This repository contains my Spring Boot service for ILP Coursework 2. It accepts a carrier's dispatch manifest, calculates charges for parcels and registers a shipment, as instructed by the coursework specification.

The original manifest gets saved in S3 and a summary of the shipment gets saved in DynamoDB. Parcel prices come from the tariff service. When a tariff cannot be found, the parcel is still included in the shipment but has no charge (fields are null).

## What the service does

| Request | Result |
| --- | --- |
| `POST /dispatch/manifests` | Register a manifest and return the shipment details |
| `GET /shipments/{shipmentRef}` | Get a shipment summary |
| `GET /shipments/{shipmentRef}/manifest` | Get the original manifest |
| `GET /carriers/{carrierId}/shipments` | List a carrier's shipments |
| `DELETE /shipments/{shipmentRef}` | Delete the shipment and its original manifest |
| `GET /actuator/health` | Check whether the service is running |

Invalid manifests return HTTP 400. A manifest number that has already been registered returns HTTP 409. An unknown shipment reference returns HTTP 404.

## To run the application

You need Docker Desktop. From the project directory, run:

```bash
docker compose up --build
```

This starts the application, the tariff service and LocalStack. LocalStack provides S3 and DynamoDB locally. The `aws-init` service creates the bucket and table before the application starts.

The application is available at `http://localhost:8080`. You can check it with:

```bash
curl http://localhost:8080/actuator/health
```

To stop the services, run:

```bash
docker compose down
```

## Example of a request

Once the application is up and running, this request registers a manifest:

```bash
curl -X POST http://localhost:8080/dispatch/manifests \
  -H 'Content-Type: application/json' \
  -d '{
    "manifestNo": "example-manifest-1",
    "carrier": {
      "carrierId": "example-carrier-1",
      "name": "Campus Couriers",
      "contactEmail": "ops@example.com"
    },
    "dispatchDate": "2026-11-20",
    "originWarehouse": "EDI-01",
    "parcels": [
      {"tariffCode": "TRF-1", "weightKg": 2.5},
      {"tariffCode": "TRF-2", "weightKg": 0.8}
    ]
  }'
```

The response includes a `shipmentRef`. Use it in the shipment routes above. The same manifest number cannot be registered twice while the first shipment exists.

## Testing

The tests use Java 21 and Maven. The 51 automated tests use JUnit 5, Spring MockMvc and the storage integration tests use LocalStack. If you want to test from WSL, have Docker Desktop running, and use:

```bash
docker compose up -d localstack aws-init
docker compose wait aws-init
bash mvnw -B clean verify
```

The tests cover pricing, validation, tariff lookups, registration, storage and the shipment routes. Maven writes test results to `target/surefire-reports/` and a coverage report to `target/site/jacoco/index.html`.

## Project files

| Location                             | Contents                                         |
| ------------------------------------ | ------------------------------------------------ |
| `src/main/java/`                     | Application code                                 |
| `src/test/java/`                     | JUnit, integration and system tests              |
| `src/main/resources/application.yml` | Application settings                             |
| `aws/`                               | Setup for the local S3 bucket and DynamoDB table |
| `docker-compose.yml`                 | Local services                                   |
| `pom.xml`                            | Maven dependencies and build settings            |
- The Supporting Documents folder is evidence for the Software Testing Portfolio
## Notes

- This repository only contains the finalised coursework 2 for ILP, since it adds more functionality and complexity than coursework 1
- Endpoints are implemented as per coursework instructions
- Postman can also be used to run specific requests to target certain conditions and provides a more interactive way of testing.

Student ID: s2637245
