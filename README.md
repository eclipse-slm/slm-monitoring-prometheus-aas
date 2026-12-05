# Eclipse SLM - Prometheus AAS

Prometheus-based monitoring adapter providing an Asset Administration Shell (AAS) API for the Eclipse SLM project.

## Overview

This project exposes Prometheus monitoring metrics through an AAS (Asset Administration Shell) interface, enabling integration of Prometheus-collected metrics into Industry 4.0 environments using the AAS standard.

## Features

- Exposes Prometheus metrics via AAS Submodel API
- RESTful HTTP endpoints for metric retrieval
- Served with the AAS SDK server modules (`aas.server.spring`), API version V3.0
- Support for platform resource monitoring

## Technology Stack

- **Java 21**
- **Spring Boot 4.1.x**
- **Spring Cloud 2025.1.x**
- **AAS SDK** (`aas.server.spring`, `aas.bom` 1.1.x) for the AAS HTTP API
- **aas4j** for AAS model handling

## API

The service serves a submodel repository (AAS API V3.0, `/submodels`, `/description`, ...) below its context path
(`/monitoring/aas` by default). It has one kind of submodel, PlatformResources, available for every resource:

| | |
|---|---|
| Submodel id | `PlatformResources-<resourceId>` |
| URL | `<base>/submodels/<Base64URL(submodel id)>` |
| Example | `http://localhost:9080/monitoring/aas/submodels/UGxhdGZvcm1SZXNvdXJjZXMt...` |

The submodel is generated on request from the metrics Prometheus holds for the resource (`resource_id` label). The
resource id must be a UUID. If Prometheus holds no metrics for the resource, there is no submodel (404). `GET
/submodels` lists the resources that have a `resource_id` label in Prometheus. The OpenAPI document is at
`/v3/api-docs/aas`.

## Build

```bash
mvn clean install
```

## Configuration

The application can be configured via `application.properties` or `application.yml`. Key configurations include:

- Server port
- Prometheus host and port (`prometheus.host`, `prometheus.port`)
- Consul service discovery

## License

SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0
