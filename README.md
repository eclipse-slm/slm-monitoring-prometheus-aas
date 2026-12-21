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

The memory and CPU histograms cover the last 10 minutes with one value per minute: Prometheus scrapes the resources
every 60 s and keeps only the node_exporter metrics this service queries (`slm-stack/prometheus/prometheus.yml`).

### Access

The AAS API needs a Keycloak token (`Authorization: Bearer`); the OpenAPI documentation and the actuator (management
port 9081, not published) are open. A caller only gets the PlatformResources submodels of resources it may read; for
others it gets 404, and `GET /submodels` leaves them out. The Resource Management decides
(`POST /resources/access-checks`, with the caller's token, via `common.access-check` of slm-common); answers are
cached for 30 s per token and resource. If the Resource Management cannot be asked, or no access check is configured,
no submodel is served.

## Build

```bash
mvn clean install
```

## Configuration

The application can be configured via `application.properties` or `application.yml`. Key configurations include:

- Server port
- Prometheus host and port (`prometheus.host`, `prometheus.port`)
- Access check and tokens (`slm.access-check.resource-management-url`, `slm.access-check.jwk-set-uri` (internal
  Keycloak URL), `slm.access-check.issuer` (external realm URL, as in the tokens), `slm.access-check.cache-ttl`)
- Audience of the tokens (`slm.access-check.audiences`): a token must contain one of them in `aud`, otherwise the
  request is answered with 401; the installation sets the Keycloak client id `prometheus-aas`, which the callers'
  clients (`ui`) get as audience by a mapper. Empty: not checked.
- Consul service discovery

## License

SPDX-License-Identifier: Apache-2.0

Licensed under the Apache License, Version 2.0: https://www.apache.org/licenses/LICENSE-2.0

## Discovery of scrape targets

prometheus-aas tells Prometheus what to scrape (HTTP service discovery at
`http://<host>:9081/actuator/prometheus-targets`, management port, not published). The targets come from the
Asset Interfaces Description (AID) submodels `AssetInterfacesDescription-<resource id>` that the Resource Management
serves for the resources: every interface with purpose `https://eclipse.dev/slm/aas/purposes/prometheus-metrics`,
HTTP binding and `nosec` security.

- At start and after every (re)connection to the MQTT broker: full synchronization over the Submodel Registry.
- In between: submodel events (`sm-repository/+/submodels/+`). The submodel is always read where its descriptor
  points, never taken from the event.
- The token of the service account (Keycloak client `prometheus-aas`, role `slm-resource-reader`) is only sent to
  `slm.monitoring.discovery.trusted-endpoints` (`<base>` or `<base>=<base reached from here>`).
- AID submodels at other endpoints are ignored (warning in the log): the Submodel Registry accepts descriptors
  without authentication, and a forged AID would make Prometheus scrape any address. Today all AID submodels come
  from the Resource Management. `slm.monitoring.discovery.only-trusted-sources: false` reads them anyway (only where
  the registry is protected). Sources on the devices will need a rule bound to the address of the resource.
- For every resource with targets the PlatformResources submodel is registered (descriptor and shell reference).
