package com.travel.agent.security;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.JWTVerifier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;

/**
 * JWT 签发与校验。登录 JWT 只从 Authorization 头或 httpOnly Cookie 读取——
 * <b>不再接受查询参数</b>（72 小时凭证进 URL 等于写进代理日志、浏览器历史与 Referer）。
 * EventSource / {@code <img>} 这类无法自定义请求头的场景改用短期只读票据（见 {@link AccessTicketService}）。
 *
 * 密钥来源：环境变量 JWT_SECRET（Base64，解码后 >= 32 字节）。
 * 未配置时生成一次性随机密钥，便于本地开箱即用，但重启后已签发的 token 全部失效。
 */
@Slf4j
@Component
public class JwtService {

    /** HS256 要求的最小密钥长度（字节） */
    private static final int MIN_KEY_BYTES = 32;
    private static final int MAX_TOKEN_LENGTH = 4096;

    /** 临时密钥生成用：复用同一实例而不是每次 new（SecureRandom 的熵池初始化不便宜） */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final byte[] key;
    private final Algorithm algorithm;
    private final JWTVerifier verifier;
    private final long expireHours;

    public JwtService(@Value("${travel.jwt.secret:}") String secret,
                      @Value("${travel.jwt.expire-hours:72}") long expireHours) {
        this.key = resolveKey(secret);
        // 沿用已签发会话的密钥长度分档，验签算法只由服务端配置决定。
        this.algorithm = signingAlgorithm(key);
        this.verifier = JWT.require(algorithm).build();
        this.expireHours = expireHours;
    }

    private static Algorithm signingAlgorithm(byte[] key) {
        if (key.length >= 64) return Algorithm.HMAC512(key);
        if (key.length >= 48) return Algorithm.HMAC384(key);
        return Algorithm.HMAC256(key);
    }

    private static byte[] resolveKey(String secret) {
        if (secret == null || secret.isBlank()) {
            byte[] ephemeral = new byte[64];
            SECURE_RANDOM.nextBytes(ephemeral);
            log.warn("未配置环境变量 JWT_SECRET，已生成一次性随机密钥：服务重启后所有已签发 token 将失效。"
                    + "生产环境请注入固定密钥（Base64，>= 32 字节，可用 openssl rand -base64 48 生成）。");
            return ephemeral;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(secret.trim().getBytes(StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWT_SECRET 必须是 Base64 编码的字符串，可用 openssl rand -base64 48 生成", e);
        }
        if (decoded.length < MIN_KEY_BYTES) {
            throw new IllegalStateException("JWT_SECRET 解码后长度不足 " + MIN_KEY_BYTES
                    + " 字节（当前 " + decoded.length + "），请重新生成：openssl rand -base64 48");
        }
        return decoded;
    }

    /**
     * 登录 token 携带的身份。
     *
     * <p>{@code uid} 是用户主键：注销后同名重新注册会拿到新的主键，旧 token 不会串到新账号。
     * {@code tokenVersion} 与 {@code users.token_version} 对应，版本 +1 即吊销该用户全部 token。
     */
    public record TokenIdentity(String username, Long userId, long tokenVersion) { }

    /**
     * 签发登录 token。
     *
     * @param username     用户名（subject，保留给日志与兼容展示；鉴权以 uid 为准）
     * @param userId       用户主键（uid）
     * @param tokenVersion 用户当前 token 版本（ver）
     */
    public String generate(String username, Long userId, long tokenVersion) {
        Instant now = Instant.now();
        return JWT.create()
                .withSubject(username)
                .withClaim("uid", userId)
                .withClaim("ver", tokenVersion)
                .withIssuedAt(now)
                .withExpiresAt(now.plusSeconds(expireSeconds()))
                .sign(algorithm);
    }

    /** token 有效期（秒）：httpOnly Cookie 的 maxAge 与之对齐，避免「token 还没过期 Cookie 先没了」 */
    public long expireSeconds() {
        return expireHours * 3600L;
    }

    /**
     * 校验签名与有效期并返回身份；非法、过期或缺少 {@code uid/ver} 的旧 token 返回 null。
     *
     * <p>旧 token 没有 uid/ver 时一律拒绝：部署 V24 后所有在线会话需要重新登录一次，
     * 以换取「注销即失效、同名重注册不串号」的确定性（见 data-deletion.md §3.1）。
     */
    public TokenIdentity validate(String token) {
        if (token == null || token.length() > MAX_TOKEN_LENGTH || token.isBlank()) return null;
        DecodedJWT jwt;
        try {
            jwt = verifier.verify(token);
        } catch (JWTVerificationException | IllegalArgumentException | DateTimeException | ArithmeticException invalid) {
            return null;
        }
        if (jwt.getExpiresAtAsInstant() == null || !jwt.getHeaderClaim("zip").isMissing()
                || !jwt.getHeaderClaim("crit").isMissing()) return null;
        String username = jwt.getClaim("sub").asString();
        Long uid = integerClaim(jwt.getClaim("uid"));
        Long ver = integerClaim(jwt.getClaim("ver"));
        if (username == null || username.isBlank() || uid == null || uid <= 0 || ver == null || ver < 0) return null;
        return new TokenIdentity(username, uid, ver);
    }

    private static Long integerClaim(Claim claim) {
        Object value = claim.as(Object.class);
        if (value instanceof Integer number) return number.longValue();
        return value instanceof Long number ? number : null;
    }

    /**
     * 从签名密钥派生用途隔离的子密钥（例如短期只读票据）。
     * 分离后，票据无法被当作登录凭证使用，登录态泄露也不会连带影响票据。
     */
    public SecretKey deriveKey(String purpose) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(key);
            digest.update(purpose.getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest.digest(), "HmacSHA256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法派生票据密钥", e);
        }
    }
}
