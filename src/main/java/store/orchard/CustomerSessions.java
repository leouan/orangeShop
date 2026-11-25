package store.orchard;

import static store.orchard.ShopModel.problem;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
class CustomerSessions {
    private final JdbcTemplate db;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    CustomerSessions(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    String issue(String openId) {
        if (openId.isBlank() || openId.length() > 128) {
            throw problem(HttpStatus.UNAUTHORIZED, "微信登录失败");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        db.update("INSERT INTO customer_session(token_hash, open_id, expires_at) VALUES (?, ?, ?)",
                hash(token), openId, ShopStore.timestamp(clock.instant().plus(Duration.ofDays(30))));
        return token;
    }

    String require(String authorization) {
        if (authorization == null || !authorization.matches("Bearer [0-9a-f]{64}")) {
            throw problem(HttpStatus.UNAUTHORIZED, "请重新登录");
        }
        return db.query("SELECT open_id FROM customer_session WHERE token_hash = ? AND expires_at > ?",
                (rs, row) -> rs.getString(1), hash(authorization.substring(7)), ShopStore.timestamp(clock.instant()))
                .stream().findFirst().orElseThrow(() -> problem(HttpStatus.UNAUTHORIZED, "请重新登录"));
    }

    @Scheduled(fixedDelay = 3600000)
    void purgeExpired() {
        db.update("DELETE FROM customer_session WHERE expires_at <= ?", ShopStore.timestamp(clock.instant()));
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
