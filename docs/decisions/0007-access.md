# Milestone 5: Roles, rotation and admin tokens

**Two roles for tenant keys.** An owner key can do everything within its tenant. A viewer key can only read endpoints, deliveries and attempts, which suits a dashboard or a support team. Viewers have a list of allowed URLs, and everything else is refused. A new URL is therefore closed to them until someone opens it on purpose. A test reads all URLs from Spring and checks this.

**The last owner key can't be revoked, even if viewer keys are left.** A viewer key can't create keys, so the tenant would be locked out.

**Two signatures for 24 hours after a rotation.** The new secret can't reach the subscriber at the same moment as it reaches Relay. During the overlap, each delivery is signed with both secrets, and the subscriber accepts either one, so nothing is refused. This is also safe if the old secret has leaked: what counts is when the subscriber stops accepting it. The cost is that subscribers must handle a list of signatures.

**A rotation locks the endpoint's row.** Without the lock, two rotations at once would each return a new secret, but one of them would never be used.

**The admin key only gets a token.** `POST /admin/token` returns a JWT that lasts 30 minutes, and every other admin URL accepts only that. The permanent key is sent rarely, and a leaked token soon stops working. A token can't get another token, so it can't be extended. The cost is that a single token can't be revoked.

**No admin accounts.** Relay has one operator, so user names, passwords and resets would add risk without a benefit. The cost is that the log can't tell admins apart.

**HS256, one shared key.** The same app signs and checks the tokens, so nobody else needs a public key. The decoder accepts only this algorithm, which refuses tokens that claim to need no signature. The key is separate from the encryption key, so one leak doesn't expose both.

**Admins can't read tenants' data.** They manage tenants, but can't see events, endpoints or deliveries. That limits the damage if admin access leaks. The cost is that support staff need a viewer key from the tenant.
