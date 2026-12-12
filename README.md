# axion-auth-service

## Metrics

Spring Boot Actuator serves `/actuator/health` and `/actuator/prometheus` (JVM, HTTP
requests, connection pool) on a separate management port `24083`, bound to
`127.0.0.1`. It is not reachable through the app port `24003` or the API gateway.
On the VPS the monitoring agent scrapes it locally:

```sh
curl -s localhost:24083/actuator/prometheus
```
