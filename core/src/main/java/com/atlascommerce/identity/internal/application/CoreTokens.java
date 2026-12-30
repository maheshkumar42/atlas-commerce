package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.ServiceTokens;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
class CoreTokens implements ServiceTokens {

  private final AccessTokens tokens;

  CoreTokens(AccessTokens tokens) {
    this.tokens = tokens;
  }

  @Override
  public String create(String permission) {
    return tokens.create("core", Set.of(permission));
  }
}
