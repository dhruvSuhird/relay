package dev.relay.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.relay.delivery.PublicAddressResolver.BlockedAddressException;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.ImmediateEventExecutor;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** WebhookSenderTest checks the same through real requests, but can't reach a public address. */
class PublicAddressResolverTest {

  private static final InetSocketAddress PUBLIC = new InetSocketAddress("8.8.8.8", 443);
  private static final InetSocketAddress PRIVATE = new InetSocketAddress("169.254.169.254", 80);

  private final MultiThreadIoEventLoopGroup threads =
      new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
  private final PublicAddressResolver resolver = new PublicAddressResolver();

  @AfterEach
  void close() {
    resolver.close();
    threads.shutdownGracefully();
  }

  @Test
  void returnsAPublicAddress() {
    var lookup = resolver.getResolver(threads.next());

    assertThat(lookup.resolve(PUBLIC).awaitUninterruptibly().getNow()).isEqualTo(PUBLIC);
    assertThat(lookup.resolveAll(PUBLIC).awaitUninterruptibly().getNow()).containsExactly(PUBLIC);
  }

  /** The address is the metadata service of cloud providers, a common target of such attacks. */
  @Test
  void refusesAPrivateAddress() {
    var lookup = resolver.getResolver(threads.next());

    assertThat(lookup.resolve(PRIVATE).awaitUninterruptibly().cause())
        .isInstanceOf(BlockedAddressException.class);
    assertThat(lookup.resolveAll(PRIVATE).awaitUninterruptibly().cause())
        .isInstanceOf(BlockedAddressException.class);
  }

  @Test
  void refusesANameThatPointsToAPrivateAddress() {
    var localhost = InetSocketAddress.createUnresolved("localhost", 80);

    assertThat(
            resolver.getResolver(threads.next()).resolve(localhost).awaitUninterruptibly().cause())
        .isInstanceOf(BlockedAddressException.class);
  }

  @Test
  void passesOnThatANameIsUnknown() {
    var unknown = InetSocketAddress.createUnresolved("does-not-exist.invalid", 80);

    assertThat(resolver.getResolver(threads.next()).resolve(unknown).awaitUninterruptibly().cause())
        .isInstanceOf(UnknownHostException.class);
  }

  /** The client tries all addresses of a name, so an attacker could hide a private one there. */
  @Test
  void refusesANameWithOnePrivateAddressAmongPublicOnes() {
    var executor = ImmediateEventExecutor.INSTANCE;
    var promise = executor.<List<InetSocketAddress>>newPromise();

    PublicAddressResolver.finishAll(executor.newSucceededFuture(List.of(PUBLIC, PRIVATE)), promise);

    assertThat(promise.cause()).isInstanceOf(BlockedAddressException.class);
  }
}
