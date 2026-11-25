package store.orchard;

import com.wechat.pay.java.core.notification.RequestParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Profile("prod")
class WechatCallbacks {
    private static final Logger log = LoggerFactory.getLogger(WechatCallbacks.class);
    private final WeChatCommerce gateway;
    private final Orders orders;

    WechatCallbacks(WeChatCommerce gateway, Orders orders) {
        this.gateway = gateway;
        this.orders = orders;
    }

    @PostMapping("/api/wechat/payments")
    ResponseEntity<Void> payment(@RequestHeader(value = "Wechatpay-Serial") String serial,
                                 @RequestHeader("Wechatpay-Timestamp") String timestamp,
                                 @RequestHeader("Wechatpay-Nonce") String nonce,
                                 @RequestHeader("Wechatpay-Signature") String signature, @RequestBody String body) {
        return acknowledge(() -> orders.paymentNotification(
                gateway.paymentNotification(request(serial, timestamp, nonce, signature, body))));
    }

    @PostMapping("/api/wechat/refunds")
    ResponseEntity<Void> refund(@RequestHeader("Wechatpay-Serial") String serial,
                                @RequestHeader("Wechatpay-Timestamp") String timestamp,
                                @RequestHeader("Wechatpay-Nonce") String nonce,
                                @RequestHeader("Wechatpay-Signature") String signature, @RequestBody String body) {
        return acknowledge(() -> orders.refundNotification(
                gateway.refundNotification(request(serial, timestamp, nonce, signature, body))));
    }

    private static RequestParam request(String serial, String time, String nonce, String signature, String body) {
        return new RequestParam.Builder().serialNumber(serial).timestamp(time).nonce(nonce).signature(signature)
                .body(body).build();
    }

    private static ResponseEntity<Void> acknowledge(Runnable action) {
        try {
            action.run();
            return ResponseEntity.noContent().build();
        } catch (RuntimeException failure) {
            // Never include the notification body, provider request, or personal data in logs.
            log.warn("WeChat notification rejected ({})", failure.getClass().getSimpleName());
            return ResponseEntity.internalServerError().build();
        }
    }
}
