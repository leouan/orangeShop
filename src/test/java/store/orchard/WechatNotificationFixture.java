package store.orchard;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Supplies signed WeChat-shaped notifications locally, using only disposable test keys. */
final class WechatNotificationFixture {
    static final String MERCHANT = "1900000109";
    static final String APP = "wx0000000000000001";
    private static final String PUBLIC_KEY_ID = "PUB_KEY_ID_0114234445252026010100000000000000000";
    private static final String AES_KEY = "01234567890123456789012345678901";

    private final ObjectMapper json;
    private final KeyPair platformKey;
    private final MockMvc webhook;

    WechatNotificationFixture(Path directory, ObjectMapper json, Orders orders) throws Exception {
        this.json = json;
        var rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        var merchantKey = rsa.generateKeyPair();
        platformKey = rsa.generateKeyPair();
        Path merchantFile = directory.resolve("merchant.pem");
        Path platformFile = directory.resolve("platform.pem");
        Files.writeString(merchantFile, pem("PRIVATE KEY", merchantKey.getPrivate().getEncoded()));
        Files.writeString(platformFile, pem("PUBLIC KEY", platformKey.getPublic().getEncoded()));
        var configuration = new WeChatCommerce.Configuration(APP, "fixture-not-used", MERCHANT, "0123456789ABCDEF",
                merchantFile.toString(), PUBLIC_KEY_ID, platformFile.toString(), AES_KEY, "https://fixture.invalid");
        var adapter = new WeChatCommerce(configuration, json);
        webhook = MockMvcBuilders.standaloneSetup(new WechatCallbacks(adapter, orders)).build();
    }

    ResultActions send(String path, String type, Map<String, ?> payload) throws Exception {
        String nonce = UUID.randomUUID().toString().substring(0, 12);
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String headerNonce = UUID.randomUUID().toString();
        String resourceType = path.equals("payments") ? "transaction" : "refund";
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(AES_KEY.getBytes(UTF_8), "AES"),
                new GCMParameterSpec(128, nonce.getBytes(UTF_8)));
        cipher.updateAAD(resourceType.getBytes(UTF_8));
        String ciphertext = Base64.getEncoder().encodeToString(cipher.doFinal(json.writeValueAsBytes(payload)));
        String body = json.writeValueAsString(Map.of("id", UUID.randomUUID(), "create_time", Instant.now(),
                "event_type", type, "resource_type", "encrypt-resource", "summary", "local fixture",
                "resource", Map.of("algorithm", "AEAD_AES_256_GCM", "original_type", resourceType,
                        "ciphertext", ciphertext, "nonce", nonce, "associated_data", resourceType)));
        var signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(platformKey.getPrivate());
        signature.update((timestamp + "\n" + headerNonce + "\n" + body + "\n").getBytes(UTF_8));
        return webhook.perform(post("/api/wechat/" + path).contentType(MediaType.APPLICATION_JSON)
                .header("Wechatpay-Serial", PUBLIC_KEY_ID).header("Wechatpay-Timestamp", timestamp)
                .header("Wechatpay-Nonce", headerNonce)
                .header("Wechatpay-Signature", Base64.getEncoder().encodeToString(signature.sign()))
                .content(body));
    }

    private static String pem(String type, byte[] key) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(key)
                + "\n-----END " + type + "-----\n";
    }
}
