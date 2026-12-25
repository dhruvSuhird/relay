# Load test report

**This report is about `v0.7`.** The AI diagnosis in `v0.8` made Relay about 10% slower: in a new comparison, `intake` fell from 975 (800–1100) to 875 (800–950) events per second. [The decision note](decisions/0011-diagnosis.md#what-it-costs-in-speed) has the details.

Measured on 24 December 2026, on one laptop. All numbers can be measured again with `load-tests/run.sh`; how is explained below.

## Results

| | Before the fix | After the fix |
| --- | --- | --- |
| Most events per second (`intake`) | 700 (675–700) | 1050 (950–1050) |
| Time to arrive at 300 events per second (`delivery`) | p50 378 ms, p95 514 ms | p50 325 ms, p95 521 ms |
| Healthy subscribers while 1 of 5 fails (`failing`) | 100% delivered, p50 451 ms, p95 11.8 s | 100% delivered, p50 458 ms, p95 11.7 s |
| Subscriber down for 10 minutes, two instances (`recovery`) | not measured | 7,201 of 7,201 delivered, no duplicates |

Each number is the middle one of three runs. For `intake`, the range is in brackets. `recovery` ran once. p50 means that half of the events arrived within that time, and p95 means 95% did.

**Relay takes 50% more events after the fix, and even the worst run after it beats the best one before it.** At normal load, delivery is about as fast as before. No event was lost or delivered twice in any run.

**After the outage, the last event arrived 13.4 minutes after the subscriber was back.** The pauses between attempts grow, and by then one can last up to 13.5 minutes.

## The bottleneck

For each event, Relay finds the endpoints that want it and queues one delivery for each. Three threads do this, and they handled one event at a time. At 800 events per second, the metrics showed these threads busy all the time, with thousands of events queued, while Relay used about a fifth of the processor. Each event took 5 ms or more, almost all of it waiting for Postgres and Kafka to confirm.

The fix has two parts:

1. **Batches:** each thread takes up to 100 waiting events and confirms them together.
2. **Database connections:** each instance uses up to 20 instead of 10.

Each part alone helps, but Relay still can't keep up. With batches only, the next step waits for database connections. With more connections only, the three threads are as busy as before. One run each at 800 events per second:

| | p50 | p95 |
| --- | --- | --- |
| Before | 16.3 s | 28.2 s |
| Only batches | 3.5 s | 22.9 s |
| Only 20 connections | 12.3 s | 21.1 s |
| Both | 0.5 s | 1.9 s |

## What limits Relay now

**The next step, starting deliveries.** At 1400 events per second, which is too much, the six threads that take deliveries from the queue were busy all the time. They mark each delivery as started in Postgres, one at a time. All 20 database connections were in use, and a thread waited 5 ms for one. Relay itself used only a quarter of the processor. The next fix would be to do this in batches too.

Two more things cost time, even with little load:

- **Waiting for the outbox:** at normal load, most of the delivery time is waiting. Relay looks for new events every 500 ms, which costs about 250 ms on average.
- **A subscriber that never answers slows down its own tenant.** In `failing`, half of the broken endpoints never answer, and each request to them occupies one of the tenant's 10 sending slots for 10 seconds. The circuit breaker ends this after 5 failures. Until then, the tenant's healthy endpoints wait, which explains the p95 of almost 12 seconds. The limit of 10 slots is what protects other tenants.

## What metrics and logs cost

Nothing that these tests can show. `v0.6`, without them, managed 625 events per second (575–700) and the version with them 700 (675–700). The difference is within what varies from run to run.

## How it was measured

| | |
| --- | --- |
| Machine | MacBook Air, Apple M2 with 8 cores, 8 GB of memory, macOS 27.2.1 |
| Docker | OrbStack, 8 processors and 4 GB of memory |
| Relay | one instance (two in `recovery`), 768 MB, default settings, except that it may deliver to the test's own network |
| Postgres, Kafka, Redis | one container each, as in `docker-compose.yml` |
| Load | k6 at a fixed rate, 50 tenants with one endpoint each (five in `failing`) |
| Subscriber | nginx, which answers at once and logs each arrival |

- **`intake`** searches for the highest rate that Relay keeps up with. Each step lasts 20 seconds. It passes if there are no errors, 95% of requests are answered within 100 ms and 95% of events arrive within 2 seconds. A rate has to fail twice.
- **`delivery`** sends 300 events per second for a minute, a little under half of what Relay could take before the fix.
- **`failing`** sends 60 events per second for a minute, and each goes to five endpoints. One of the five is broken: for half of the tenants it answers 503, for the others never.
- **`recovery`** sends 10 events per second for 12 minutes. After one minute, the subscriber is gone for 10 minutes.

Versions were measured in turns, so a slow phase of the laptop affects all of them. A run only counts if the disk was fast right before and right after it, because every confirmed event is a write to disk. Six runs failed that check and were repeated. Two of them are in [load-test/disturbed](load-test/disturbed). The other four, all with 800 or 1400 events per second, weren't kept.

## Repeat it

```sh
./mvnw package -DskipTests
load-tests/run.sh intake
RATE=300 load-tests/run.sh delivery
RATE=60 load-tests/run.sh failing
load-tests/run.sh recovery
RATE=800 load-tests/run.sh delivery
```

These measure the current version. For the numbers before the fix, run `git checkout 05776b0` first, and for batches only, `git checkout 8fe6f85`. For connections only, take `05776b0` and add the two settings from `05e0519`. `WATCH=1` before a command also starts the dashboard. The raw results are in [load-test](load-test): `v0.6`, `before`, `after` and `overload`. For `v0.6`, the load tests and the higher memory limit were added to the old version, which is why its files say `v0.6-dirty`.

## What these numbers don't show

- **Real servers.** k6, Relay, Postgres, Kafka and the subscriber share 8 cores and one disk. On separate machines the numbers would be different, probably higher.
- **A real network.** Everything runs on one machine, so there is almost no delay between the parts.
- **Large events.** Each one is under 200 bytes.
- **Long periods.** The longest run took half an hour. A database with millions of events may be slower.
- **Several instances at full load.** Two instances only ran in `recovery`, with little load.
