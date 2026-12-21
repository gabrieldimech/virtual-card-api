# Load test results

These are the results of a load test run on 20 and 21 December 2026 with [k6](https://k6.io). They are kept for reference: the scripts that produced them are not part of the repository. They were used to choose the connection pool size and to find the bottlenecks described in the main README under [Scaling](../README.md#scaling).

For a small, steady load to watch on the dashboards, see `smoke.js` in this directory and step 3 of [Run](../README.md#run).

## What is measured

A **user** sent one request, waited 0.5 to 1.5 seconds after the answer, and repeated. The **maximum** is the most users for which 95% of requests finished within 500 ms and fewer than 1% failed. The application, a separate PostgreSQL and Kafka, and k6 ran on the same machine, with the rate limits raised.

| Scenario | Requests |
|---|---|
| `mixed` | 50% read a card, 20% read its history, 25% spend, 5% top up, over 1,000 cards |
| `payments` | Only spends, over 1,000 cards |
| `busy-card` | Only spends, all on the same card |

The test doubled the users until a goal was missed, then halved the gap until it was within 10%. Each step ran for 20 seconds after a 10 second ramp-up. The result also had to hold for 60 seconds; if it did not, the test stepped down by 10% until it did. At the end it checked that every balance equals its ledger.

## Results

Measured on 20 and 21 December 2026 on a laptop with an Intel i7-13700H (14 cores, 20 threads) and 30 GB of memory, running Ubuntu 26.04. The application, PostgreSQL, Kafka and k6 all ran on it. The connection pool had 40 connections, the size in `application.yml`.

| Scenario | Maximum users | Requests per second | Median | p95 | p99 | Failed |
|---|---|---|---|---|---|---|
| `mixed` | **8,775** | 8,215 | 1 ms | 9 ms | 35 ms | 0.6% |
| `payments` | **7,500** | 5,645 | 322 ms | 451 ms | 500 ms | 0% |
| `busy-card` | **450** | 361 | 212 ms | 484 ms | 674 ms | 0% |

After about 1.9 million payments across these runs, no balance differed from its ledger.

### Choosing the pool size

Only the pool size changed between these runs of the `payments` scenario:

| Pool | Maximum users | Payments per second |
|---|---|---|
| 10 | 2,700 | 2,201 |
| 20 | 4,250 | 3,229 |
| 30 | 5,500 | 4,359 |
| 40 | 7,500 | 5,645 |
| 60 | 8,100 | 6,210 |

Up to 40, payments per second grew almost in step with the pool, so the pool was the bottleneck. From 40 to 60 they grew by about 10%, about as much as results vary between runs, and at 60 the test reached Tomcat's connection limit. PostgreSQL accepts 100 connections by default, so 40 leaves room for a second instance and 60 does not. The pool is therefore set to 40.

With a pool of 10, the earlier results were 8,100 users for `mixed`, 2,812 for `payments` and 304 for `busy-card`.

### What limits each scenario

- **Mixed:** responses stay fast, but requests start to fail above about 8,800 users. Tomcat accepts 8,192 connections by default, and each user keeps one open. Faster responses do not raise this limit. Raising `server.tomcat.max-connections` would, but this machine could not measure it: k6 ran out of memory first.
- **Payments:** about 160 requests still waited for a connection, while PostgreSQL used about 5 of the 20 CPU threads. The time each payment holds its connection is now the limit, not the CPU.
- **Busy card:** payments on one card run one after another, because each holds the card's row lock until it commits. Above about 360 per second they queue and response times rise sharply. Results near the limit varied between runs.

### Audit events fall behind under load

To keep the events of one card in order, `OutboxPublisher` takes only one event per card in each batch. At high load it cannot keep up:

- **Many cards:** after the 60 second `payments` run at 7,500 users, 312,364 events were unpublished. They were sent within a few minutes after the load stopped.
- **One card:** after the 60 second `busy-card` run at 450 users, 21,810 events were unpublished. In an earlier run at 304 users, 16,931 events took about 37 minutes to send, about 8 per second.

No event is lost and payments are not slowed down by it, but **these maximums hold for payments, not for audit events**.

## Reading the results with care

- The rate limits were raised for the test. With the normal limits, all these users would share one IP address and most would get 429.
- k6 and the application competed for the same CPU, and there was no real network between them.
- The Tomcat settings were Spring Boot's defaults. The Java heap was limited to 2 GB.
- The runs were short and started with an empty database. They say nothing about hours of load or large tables.
- Repeated runs moved the maximum by up to about 10%.
