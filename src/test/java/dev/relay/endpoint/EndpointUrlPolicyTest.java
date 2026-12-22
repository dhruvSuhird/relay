package dev.relay.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.common.error.InvalidFieldException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EndpointUrlPolicyTest {

  private final EndpointUrlPolicy policy = new EndpointUrlPolicy(false);

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://example.com/hooks",
        "https://example.com:8443/hooks?source=relay",
        "HTTPS://example.com"
      })
  void acceptsHttpsUrls(String url) {
    assertThatCode(() -> policy.check(url)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not a url",
        "example.com/hooks",
        "http://example.com/hooks",
        "ftp://example.com/hooks",
        "https:///hooks",
        "https://user:password@example.com/hooks",
        "https://example.com:99999/hooks",
        "https://example.com:0/hooks",
        "https://example.com/hooks#fragment"
      })
  void rejectsUnsafeOrInvalidUrls(String url) {
    assertThatThrownBy(() -> policy.check(url))
        .isInstanceOfSatisfying(
            InvalidFieldException.class, e -> assertThat(e.field()).isEqualTo("url"));
  }

  @Test
  void acceptsHttpOnlyWhenAllowed() {
    var localPolicy = new EndpointUrlPolicy(true);

    assertThatCode(() -> localPolicy.check("http://localhost:9000/hooks"))
        .doesNotThrowAnyException();
    assertThatThrownBy(() -> localPolicy.check("ftp://localhost/hooks"))
        .isInstanceOf(InvalidFieldException.class);
  }
}
