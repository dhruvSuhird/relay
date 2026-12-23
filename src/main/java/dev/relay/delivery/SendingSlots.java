package dev.relay.delivery;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;

/**
 * Limits how many deliveries this instance sends at once. Each tenant has its own share, so a slow
 * subscriber can only use up the slots of the tenant it belongs to.
 */
class SendingSlots {

  private final int perTenant;
  private final Semaphore total;
  private final ConcurrentMap<UUID, Integer> taken = new ConcurrentHashMap<>();

  SendingSlots(int perTenant, int total) {
    this.perTenant = perTenant;
    this.total = new Semaphore(total);
  }

  /** False when the tenant's share is used up. Waits when the whole instance is busy. */
  boolean tryTake(UUID tenantId) {
    if (taken.merge(tenantId, 1, Integer::sum) > perTenant) {
      reduce(tenantId);
      return false;
    }
    total.acquireUninterruptibly();
    return true;
  }

  void giveBack(UUID tenantId) {
    total.release();
    reduce(tenantId);
  }

  private void reduce(UUID tenantId) {
    taken.computeIfPresent(tenantId, (id, count) -> count == 1 ? null : count - 1);
  }
}
