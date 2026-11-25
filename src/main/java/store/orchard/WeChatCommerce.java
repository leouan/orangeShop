package store.orchard;

import static store.orchard.ShopModel.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.JsonObject;
import com.wechat.pay.java.core.RSAPublicKeyConfig;
import com.wechat.pay.java.core.exception.ServiceException;
import com.wechat.pay.java.core.exception.WechatPayException;
import com.wechat.pay.java.core.http.DefaultHttpClientBuilder;
import com.wechat.pay.java.core.notification.NotificationParser;
import com.wechat.pay.java.core.notification.RequestParam;
import com.wechat.pay.java.service.payments.jsapi.JsapiServiceExtension;
import com.wechat.pay.java.service.payments.jsapi.model.Amount;
import com.wechat.pay.java.service.payments.jsapi.model.CloseOrderRequest;
import com.wechat.pay.java.service.payments.jsapi.model.Payer;
import com.wechat.pay.java.service.payments.jsapi.model.PrepayRequest;
import com.wechat.pay.java.service.payments.jsapi.model.QueryOrderByOutTradeNoRequest;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.wechat.pay.java.service.refund.RefundService;
import com.wechat.pay.java.service.refund.model.AmountReq;
import com.wechat.pay.java.service.refund.model.CreateRequest;
import com.wechat.pay.java.service.refund.model.QueryByOutRefundNoRequest;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("prod")
@EnableConfigurationProperties(WeChatCommerce.Configuration.class)
class WeChatCommerce implements CommerceGateway {
    @ConfigurationProperties("shop.wechat")
    record Configuration(String appId, String appSecret, String merchantId, String merchantSerial,
                         String privateKeyPath, String publicKeyId, String publicKeyPath,
                         String apiV3Key, String baseUrl) {}

    private static final String WECHAT = "https://api.weixin.qq.com";
    private static final Duration TIMEOUT = Duration.ofSeconds(8);

    private final Configuration config;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final JsapiServiceExtension payments;
    private final RefundService refunds;
    private final NotificationParser notifications;

    WeChatCommerce(Configuration config, ObjectMapper json) {
        this.config = config;
        this.json = json;
        URI base = URI.create(config.baseUrl());
        if (!"https".equalsIgnoreCase(base.getScheme()) || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null || !base.getPath().matches("/?")) {
            throw new IllegalArgumentException("SHOP_PUBLIC_BASE_URL must be a public HTTPS origin");
        }
        var payConfig = new RSAPublicKeyConfig.Builder()
                .merchantId(config.merchantId()).merchantSerialNumber(config.merchantSerial())
                .privateKeyFromPath(config.privateKeyPath()).apiV3Key(config.apiV3Key())
                .publicKeyId(config.publicKeyId()).publicKeyFromPath(config.publicKeyPath()).build();
        var client = new DefaultHttpClientBuilder().config(payConfig).connectTimeoutMs(4000)
                .readTimeoutMs(6000).writeTimeoutMs(4000).build();
        payments = new JsapiServiceExtension.Builder().config(payConfig).httpClient(client).build();
        refunds = new RefundService.Builder().config(payConfig).httpClient(client).build();
        notifications = new NotificationParser(payConfig);
    }

    @Override
    public String login(String code) {
        JsonNode result = request("/sns/jscode2session?appid=" + encode(config.appId())
                + "&secret=" + encode(config.appSecret()) + "&js_code=" + encode(code)
                + "&grant_type=authorization_code");
        check(result);
        String openId = result.path("openid").asText();
        if (openId.isBlank()) {
            throw new Unavailable("MISSING_OPENID");
        }
        return openId;
    }

    @Override
    public PaymentParams prepay(Order order) {
        var request = new PrepayRequest();
        request.setAppid(config.appId());
        request.setMchid(config.merchantId());
        request.setDescription(shortText(order.productName() + " " + order.skuName(), 120));
        request.setOutTradeNo(order.id());
        request.setTimeExpire(order.expiresAt().atOffset(ZoneOffset.ofHours(8)).withNano(0).toString());
        request.setNotifyUrl(callback("/api/wechat/payments"));
        var payer = new Payer();
        payer.setOpenid(order.openId());
        request.setPayer(payer);
        var amount = new Amount();
        amount.setCurrency("CNY");
        amount.setTotal(order.total());
        request.setAmount(amount);
        try {
            var result = payments.prepayWithRequestPayment(request);
            return new PaymentParams(false, result.getTimeStamp(), result.getNonceStr(),
                    result.getPackageVal(), result.getSignType(), result.getPaySign());
        } catch (WechatPayException failure) {
            throw translate(failure);
        }
    }

    @Override
    public Payment queryPayment(Order order) {
        var request = new QueryOrderByOutTradeNoRequest();
        request.setMchid(config.merchantId());
        request.setOutTradeNo(order.id());
        try {
            return paymentResult(payments.queryOrderByOutTradeNo(request));
        } catch (WechatPayException failure) {
            Unavailable error = translate(failure);
            if (error.code().equals("ORDER_NOT_EXIST")) {
                return new Payment(TradeState.ABSENT, order.id(), null, null, 0, 0, null);
            }
            throw error;
        }
    }

    @Override
    public void closePayment(Order order) {
        var request = new CloseOrderRequest();
        request.setMchid(config.merchantId());
        request.setOutTradeNo(order.id());
        try {
            payments.closeOrder(request);
        } catch (WechatPayException failure) {
            Unavailable error = translate(failure);
            if (!List.of("ORDER_CLOSED", "ORDER_NOT_EXIST").contains(error.code())) {
                throw error;
            }
        }
    }

    Payment paymentNotification(RequestParam request) {
        return paymentResult(notifications.parse(request, Transaction.class));
    }

    private Payment paymentResult(Transaction result) {
        if (!Objects.equals(config.appId(), result.getAppid()) || !Objects.equals(config.merchantId(), result.getMchid())) {
            throw new Unavailable("PAYMENT_ACCOUNT_MISMATCH");
        }
        TradeState state = switch (result.getTradeState()) {
            case SUCCESS, REFUND -> TradeState.PAID;
            case CLOSED, REVOKED -> TradeState.CLOSED;
            case NOTPAY, PAYERROR -> TradeState.UNPAID;
            case USERPAYING, ACCEPT -> TradeState.PAYING;
        };
        if (state != TradeState.PAID) {
            return new Payment(state, result.getOutTradeNo(), null, null, 0, 0, null);
        }
        var amount = result.getAmount();
        if (amount == null || !"CNY".equals(amount.getCurrency()) || amount.getTotal() == null) {
            throw new Unavailable("PAYMENT_AMOUNT_MISSING");
        }
        int paid = amount.getPayerTotal() == null ? amount.getTotal() : amount.getPayerTotal();
        return new Payment(state, result.getOutTradeNo(), result.getTransactionId(), result.getPayer().getOpenid(),
                amount.getTotal(), paid, Instant.parse(result.getSuccessTime()));
    }

    @Override
    public RefundResult queryRefund(Refund refund) {
        var query = new QueryByOutRefundNoRequest();
        query.setOutRefundNo(refund.id());
        try {
            return refundResult(refunds.queryByOutRefundNo(query));
        } catch (WechatPayException failure) {
            Unavailable error = translate(failure);
            if (error.code().equals("RESOURCE_NOT_EXISTS")) {
                return null;
            }
            throw error;
        }
    }

    @Override
    public RefundResult createRefund(Order order, Refund refund) {
        var request = new CreateRequest();
        request.setTransactionId(order.transactionId());
        request.setOutRefundNo(refund.id());
        request.setReason(refund.reason());
        request.setNotifyUrl(callback("/api/wechat/refunds"));
        var amount = new AmountReq();
        amount.setCurrency("CNY");
        amount.setTotal((long) order.total());
        amount.setRefund((long) refund.amount());
        request.setAmount(amount);
        try {
            return refundResult(refunds.create(request));
        } catch (WechatPayException failure) {
            throw translate(failure);
        }
    }

    RefundResult refundNotification(RequestParam request) {
        JsonObject result = notifications.parse(request, JsonObject.class);
        if (!config.merchantId().equals(result.get("mchid").getAsString())) {
            throw new Unavailable("REFUND_ACCOUNT_MISMATCH");
        }
        JsonObject amount = result.getAsJsonObject("amount");
        return new RefundResult(result.get("out_refund_no").getAsString(), result.get("out_trade_no").getAsString(),
                result.get("transaction_id").getAsString(), amount.get("total").getAsInt(),
                amount.get("refund").getAsInt(), RefundStatus.valueOf(result.get("refund_status").getAsString()));
    }

    private RefundResult refundResult(com.wechat.pay.java.service.refund.model.Refund result) {
        return new RefundResult(result.getOutRefundNo(), result.getOutTradeNo(), result.getTransactionId(),
                Math.toIntExact(result.getAmount().getTotal()), Math.toIntExact(result.getAmount().getRefund()),
                RefundStatus.valueOf(result.getStatus().name()));
    }

    private JsonNode request(String path) {
        try {
            var request = HttpRequest.newBuilder(URI.create(WECHAT + path)).timeout(TIMEOUT).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new Unavailable("WECHAT_HTTP_" + response.statusCode());
            }
            return json.readTree(response.body());
        } catch (java.io.IOException failure) {
            throw new Unavailable("WECHAT_CONNECTION");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new Unavailable("WECHAT_INTERRUPTED");
        }
    }

    private static void check(JsonNode result) {
        int code = result.path("errcode").asInt();
        if (code != 0) {
            throw new Unavailable("WECHAT_" + code);
        }
    }

    private String callback(String path) {
        return config.baseUrl().replaceFirst("/$", "") + path;
    }

    private static String shortText(String value, int maximumBytes) {
        var result = new StringBuilder();
        int bytes = 0;
        for (int codePoint : value.codePoints().toArray()) {
            String character = Character.toString(codePoint);
            bytes += character.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > maximumBytes) {
                break;
            }
            result.append(character);
        }
        return result.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Unavailable translate(WechatPayException failure) {
        String code = failure instanceof ServiceException service ? service.getErrorCode() : null;
        return new Unavailable(code != null && code.matches("[A-Z0-9_]{1,60}") ? code : "WECHAT_PAY_UNAVAILABLE");
    }
}
