package dev.relay.delivery;

import io.netty.channel.socket.nio.NioDatagramChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.resolver.AbstractAddressResolver;
import io.netty.resolver.AddressResolver;
import io.netty.resolver.AddressResolverGroup;
import io.netty.resolver.dns.DnsAddressResolverGroup;
import io.netty.resolver.dns.DnsNameResolverBuilder;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.Promise;
import java.net.InetSocketAddress;
import java.util.List;

/**
 * Looks up host names for the HTTP client and refuses addresses that aren't public.
 *
 * <p>The client connects to exactly the addresses returned here. Checking the name earlier wouldn't
 * be safe, because DNS could give a different answer by the time of the connection.
 */
class PublicAddressResolver extends AddressResolverGroup<InetSocketAddress> {

  static class BlockedAddressException extends RuntimeException {

    BlockedAddressException() {
      super("The endpoint is not a public address");
    }
  }

  private final AddressResolverGroup<InetSocketAddress> dns =
      new DnsAddressResolverGroup(
          new DnsNameResolverBuilder()
              .datagramChannelType(NioDatagramChannel.class)
              .socketChannelType(NioSocketChannel.class));

  @Override
  protected AddressResolver<InetSocketAddress> newResolver(EventExecutor executor) {
    AddressResolver<InetSocketAddress> lookup = dns.getResolver(executor);
    return new AbstractAddressResolver<>(executor, InetSocketAddress.class) {

      /** Always "no". Otherwise the client skips this class for plain IPs such as 127.0.0.1. */
      @Override
      protected boolean doIsResolved(InetSocketAddress address) {
        return false;
      }

      @Override
      protected void doResolve(InetSocketAddress address, Promise<InetSocketAddress> promise) {
        if (address.isUnresolved()) {
          lookup
              .resolve(address)
              .addListener((Future<InetSocketAddress> found) -> finish(found, promise));
        } else {
          finish(executor.newSucceededFuture(address), promise);
        }
      }

      @Override
      protected void doResolveAll(
          InetSocketAddress address, Promise<List<InetSocketAddress>> promise) {
        if (address.isUnresolved()) {
          lookup
              .resolveAll(address)
              .addListener((Future<List<InetSocketAddress>> found) -> finishAll(found, promise));
        } else {
          finishAll(executor.newSucceededFuture(List.of(address)), promise);
        }
      }
    };
  }

  private static void finish(Future<InetSocketAddress> found, Promise<InetSocketAddress> promise) {
    if (!found.isSuccess()) {
      promise.setFailure(found.cause());
    } else if (!isPublic(found.getNow())) {
      promise.setFailure(new BlockedAddressException());
    } else {
      promise.setSuccess(found.getNow());
    }
  }

  /** One private address among several is enough to refuse, since the client may try them all. */
  private static void finishAll(
      Future<List<InetSocketAddress>> found, Promise<List<InetSocketAddress>> promise) {
    if (!found.isSuccess()) {
      promise.setFailure(found.cause());
    } else if (!found.getNow().stream().allMatch(PublicAddressResolver::isPublic)) {
      promise.setFailure(new BlockedAddressException());
    } else {
      promise.setSuccess(found.getNow());
    }
  }

  private static boolean isPublic(InetSocketAddress address) {
    return PublicAddresses.isPublic(address.getAddress());
  }

  @Override
  public void close() {
    super.close();
    dns.close();
  }
}
