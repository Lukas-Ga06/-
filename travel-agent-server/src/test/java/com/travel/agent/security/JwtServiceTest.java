package com.travel.agent.security;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V24 登录 token 契约：token 必须携带 uid/ver；没有 uid/ver 的历史 token 一律拒绝。
 */
class JwtServiceTest {

    private static final String SECRET = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));

    private final JwtService jwtService = new JwtService(SECRET, 1);
    private final Algorithm signer = Algorithm.HMAC384(Base64.getDecoder().decode(SECRET));

    private JWTCreator.Builder login() {
        return JWT.create().withSubject("alice").withClaim("uid", 42L).withClaim("ver", 0L)
                .withExpiresAt(Instant.now().plusSeconds(600));
    }

    @Test
    @DisplayName("签发的 token 携带 uid 与 token_version，校验后原样返回")
    void issuedTokenCarriesUserIdAndVersion() {
        String token = jwtService.generate("alice", 42L, 7L);

        JwtService.TokenIdentity identity = jwtService.validate(token);

        assertThat(identity).isNotNull();
        assertThat(identity.username()).isEqualTo("alice");
        assertThat(identity.userId()).isEqualTo(42L);
        assertThat(identity.tokenVersion()).isEqualTo(7L);
    }

    @Test
    @DisplayName("没有 uid/ver 的历史 token（同名重注册风险来源）被拒绝，需重新登录")
    void legacyTokenWithoutUidOrVersionIsRejected() {
        String legacy = JWT.create().withSubject("alice").withIssuedAt(Instant.now())
                .withExpiresAt(Instant.now().plusSeconds(600)).sign(signer);

        assertThat(jwtService.validate(legacy)).isNull();
    }

    @Test
    void signedTokenWithoutExpirationIsRejected() {
        String token = JWT.create().withSubject("alice").withClaim("uid", 42L).withClaim("ver", 0L)
                .sign(signer);
        assertThat(jwtService.validate(token)).isNull();
    }

    @Test
    void fractionalIdentityIsNotTruncated() {
        assertThat(jwtService.validate(login().withClaim("uid", 42.5).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withClaim("ver", 0.5).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withClaim("uid", "42").sign(signer))).isNull();
        assertThat(jwtService.validate(login().withClaim("ver", -1L).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withClaim("uid", 0L).sign(signer))).isNull();
    }

    @ParameterizedTest
    @CsvSource({"32,HS256", "47,HS256", "48,HS384", "63,HS384", "64,HS512", "80,HS512"})
    void preservesSigningAlgorithmAndLongClaims(int bytes, String expected) {
        byte[] raw = new byte[bytes];
        new SecureRandom().nextBytes(raw);
        var service = new JwtService(Base64.getEncoder().encodeToString(raw), 72);
        String token = service.generate("旅行者", 4_200_000_000L, 3_000_000_000L);

        var decoded = JWT.decode(token);
        assertThat(decoded.getAlgorithm()).isEqualTo(expected);
        assertThat(decoded.getExpiresAtAsInstant()).isEqualTo(decoded.getIssuedAtAsInstant().plusSeconds(service.expireSeconds()));
        assertThat(service.validate(token)).isEqualTo(new JwtService.TokenIdentity("旅行者", 4_200_000_000L, 3_000_000_000L));
    }

    @Test
    void onlyAcceptsCurrentUncompressedLoginTokensWithConfiguredAlgorithm() {
        assertThat(jwtService.validate(login().sign(signer))).isEqualTo(new JwtService.TokenIdentity("alice", 42L, 0));
        assertThat(jwtService.validate(login().withExpiresAt(Instant.now().minusSeconds(1)).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withNotBefore(Instant.now().plusSeconds(600)).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withHeader(Map.of("zip", "DEF")).sign(signer))).isNull();
        assertThat(jwtService.validate(login().withHeader(Map.of("crit", new String[]{"other"})).sign(signer))).isNull();
        assertThat(jwtService.validate(login().sign(Algorithm.HMAC256(Base64.getDecoder().decode(SECRET))))).isNull();
        assertThat(jwtService.validate(login().withSubject(" ").sign(signer))).isNull();
        assertThat(jwtService.validate(login().withClaim("extra", "a".repeat(4096)).sign(signer))).isNull();
        assertThat(jwtService.validate("a.b.c.d.e")).isNull();
        assertThat(jwtService.validate(null)).isNull();
        assertThat(jwtService.validate(" ")).isNull();
    }

    @Test
    void invalidConfigurationFailsAndEphemeralKeysAreIsolated() {
        assertThatThrownBy(() -> new JwtService("invalid!", 1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtService("YWJj", 1)).isInstanceOf(IllegalStateException.class);
        var local = new JwtService("", 1);
        String token = local.generate("alice", 42L, 0);
        assertThat(local.validate(token)).isNotNull();
        assertThat(new JwtService("", 1).validate(token)).isNull();
    }

    @Test
    @DisplayName("签名被篡改或随机字符串返回 null，不抛异常")
    void tamperedOrGarbageTokenIsRejected() {
        String token = jwtService.generate("alice", 1L, 0L);
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("a") ? "bb" : "aa");

        assertThat(jwtService.validate(tampered)).isNull();
        assertThat(jwtService.validate("not-a-jwt")).isNull();
    }
}
