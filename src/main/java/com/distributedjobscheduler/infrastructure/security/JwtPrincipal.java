package com.distributedjobscheduler.infrastructure.security;

public record JwtPrincipal(String ownerId, boolean admin) {
}
