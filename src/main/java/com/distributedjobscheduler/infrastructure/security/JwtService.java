package com.distributedjobscheduler.infrastructure.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

@Service
public class JwtService {

    private final SecretKey signingKey;
    private final String issuer;

    public JwtService(JwtProperties properties) {
        if (properties.secret() == null || properties.secret().isBlank()) {
            throw new IllegalStateException(
                    "security.jwt.secret (JWT_SECRET) must be configured");
        }
        this.signingKey = signingKey(properties.secret());
        this.issuer = properties.issuer();
    }

    public JwtPrincipal verify(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(signingKey)
                .requireIssuer(issuer)
                .build()
                .parseSignedClaims(token)
                .getPayload();

        String ownerId = claims.getSubject();
        if (ownerId == null || ownerId.isBlank()) {
            throw new JwtException("JWT subject is missing");
        }
        return new JwtPrincipal(ownerId, "ADMIN".equals(claims.get("role", String.class)));
    }

    public String issue(String ownerId, boolean admin) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(ownerId)
                .issuer(issuer)
                .claim("role", admin ? "ADMIN" : "USER")
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(3_600)))
                .signWith(signingKey)
                .compact();
    }

    private static SecretKey signingKey(String secret) {
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secret);
        } catch (RuntimeException e) {
            keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        }
        if (keyBytes.length < 32) {
            throw new IllegalStateException(
                    "security.jwt.secret must decode to at least 32 bytes");
        }
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
