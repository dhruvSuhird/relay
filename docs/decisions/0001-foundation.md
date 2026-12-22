# Milestone 1: Foundation

**Spring Boot 4.2, not 3.5.** Free support for 3.5 ended in June 2026, and 4.2 has it until December 2027. The cost is fewer tutorials.

**One app, split into packages.** A modular monolith keeps deployment and transactions simple. Modules stay separate: `endpoint` stores a tenant's ID, not a `Tenant`, and `common` defines the `TenantAuthenticator` interface that `tenant` implements. The cost is that modules can't be scaled one by one.

**Flyway changes the schema; Hibernate only checks it.** Every change is reviewed, ordered and repeatable. The app won't start if the entities and tables disagree.

**Tests use real Postgres, not H2.** H2 handles arrays and row locks differently, so passing tests would prove less. The cost is that tests need Docker.
