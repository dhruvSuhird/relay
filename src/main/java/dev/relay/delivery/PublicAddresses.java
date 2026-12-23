package dev.relay.delivery;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

/**
 * Tells public internet addresses from ones that only mean something inside a network, such as
 * 127.0.0.1 or the cloud metadata service at 169.254.169.254. Without this, a tenant could register
 * an internal address and use Relay to reach it (server-side request forgery).
 */
final class PublicAddresses {

  private static final List<Range> PRIVATE_IPV4 =
      List.of(
          new Range(8, 0), // this network
          new Range(8, 10), // private
          new Range(10, 100, 64), // carrier-grade NAT
          new Range(8, 127), // loopback
          new Range(16, 169, 254), // link-local, cloud metadata
          new Range(12, 172, 16), // private
          new Range(24, 192, 0, 0), // protocol assignments
          new Range(24, 192, 0, 2), // documentation
          new Range(16, 192, 168), // private
          new Range(15, 198, 18), // benchmarks
          new Range(24, 198, 51, 100), // documentation
          new Range(24, 203, 0, 113), // documentation
          new Range(3, 224)); // multicast, reserved and broadcast: 224.0.0.0 and up

  /** All public IPv6 addresses are in 2000::/3. These parts of it are still not public. */
  private static final Range GLOBAL_IPV6 = new Range(3, 0x20);

  private static final List<Range> EXCLUDED_IPV6 =
      List.of(
          new Range(23, 0x20, 0x01, 0x00), // protocol assignments, including Teredo tunnels
          new Range(32, 0x20, 0x01, 0x0d, 0xb8), // documentation
          new Range(16, 0x20, 0x02)); // 6to4, which hides an IPv4 address

  /** NAT64 (64:ff9b::/96): the last 4 bytes are the IPv4 address that is really contacted. */
  private static final Range NAT64 = new Range(96, 0x00, 0x64, 0xff, 0x9b);

  private PublicAddresses() {}

  static boolean isPublic(InetAddress address) {
    byte[] bytes = address.getAddress();
    if (address instanceof Inet4Address) {
      return isPublicIpv4(bytes);
    }
    if (NAT64.contains(bytes)) {
      return isPublicIpv4(Arrays.copyOfRange(bytes, 12, 16));
    }
    return GLOBAL_IPV6.contains(bytes)
        && EXCLUDED_IPV6.stream().noneMatch(range -> range.contains(bytes));
  }

  private static boolean isPublicIpv4(byte[] bytes) {
    return PRIVATE_IPV4.stream().noneMatch(range -> range.contains(bytes));
  }

  /** The first {@code bits} bits of an address, given as whole bytes; missing bytes are zero. */
  private record Range(int bits, int... start) {

    boolean contains(byte[] address) {
      for (int bit = 0; bit < bits; bit++) {
        int index = bit / 8;
        int mask = 0x80 >> (bit % 8);
        int expected = index < start.length ? start[index] : 0;
        if ((address[index] & mask) != (expected & mask)) {
          return false;
        }
      }
      return true;
    }
  }
}
