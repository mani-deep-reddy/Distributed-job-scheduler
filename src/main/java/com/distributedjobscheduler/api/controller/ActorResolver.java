package com.distributedjobscheduler.api.controller;

import com.distributedjobscheduler.application.support.Actor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Resolves the verified caller into the application-layer {@link Actor}.
 *
 * <p>SecurityConfig already rejects unauthenticated calls; this check is defense
 * in depth so a misconfigured filter chain cannot bypass owner scoping/auditing.
 */
@Component
public class ActorResolver {

    public Actor resolve(Authentication authentication) {
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new AuthenticationCredentialsNotFoundException(
                    "Authentication is required");
        }

        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()));
        return new Actor(authentication.getName(), admin);
    }
}
