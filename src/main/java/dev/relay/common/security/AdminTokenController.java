package dev.relay.common.security;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** The only URL that accepts the admin key, so the permanent key is rarely sent. */
@RestController
class AdminTokenController {

  private final AdminTokens tokens;

  AdminTokenController(AdminTokens tokens) {
    this.tokens = tokens;
  }

  @PostMapping(path = "/admin/token", produces = MediaType.APPLICATION_JSON_VALUE)
  AdminToken issue() {
    return tokens.issue();
  }
}
