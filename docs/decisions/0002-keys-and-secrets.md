# Milestone 1: Keys and secrets

**API keys are hashed; signing secrets are encrypted.** Relay only ever checks an API key, so a one-way hash is enough. It must read a signing secret back to sign each delivery, so that has to be reversible.

**SHA-256 for API keys, not bcrypt.** Slow hashes protect passwords that people choose, because those can be guessed. Our keys are 256 random bits, so guessing is hopeless, and a slow hash would only delay every request.

**Keys have a public prefix** (`rly_<prefix>_<secret>`). It finds the row through an index, and then the hash is compared in constant time. It also shows which key leaked without revealing the key.

**AES-256-GCM, tied to the endpoint's ID.** GCM detects tampering. The ID is authenticated along with the secret, so a value copied to another row won't decrypt. Each value gets a random IV, because reusing one breaks GCM, and a version byte leaves room to change the format or key later.

**Every bad key gets the same 401, and another tenant's endpoint is a 404.** Neither answer tells a caller what exists.

**Revoking a key locks the tenant's row.** Without the lock, two requests could each see two active keys, revoke one each, and lock the tenant out. A test runs both at once.

**Known gap: private addresses (SSRF).** Registration accepts URLs that point at private addresses, such as `https://127.0.0.1`. Blocking them there wouldn't be enough, because a hostname can resolve to a private address later. The delivery worker must check the real address when it connects, in Milestone 3.
