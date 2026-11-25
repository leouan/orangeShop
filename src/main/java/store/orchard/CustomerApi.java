package store.orchard;

import static store.orchard.ShopModel.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class CustomerApi {
    record Login(@NotBlank @Size(max = 128) String code) {}
    record CatalogView(Product product, String imageUrl, List<SaleOption> options, boolean demo) {}
    record OrderSummary(String id, String productName, String skuName, int quantity, int total, Integer paidAmount,
                        String paymentStatus, Instant createdAt) {}
    record RefundView(int amount, String status, Instant createdAt) {}
    record CustomerOrder(OrderSummary summary, int unitPrice, int shippingFee, Recipient recipient,
                         Instant expiresAt, boolean canPay, List<RefundView> refunds,
                         int refundedAmount) {}

    private final Catalog catalog;
    private final RegionDirectory regions;
    private final Orders orders;
    private final ShopStore store;
    private final CommerceGateway gateway;
    private final CustomerSessions sessions;
    private final boolean demo;
    private final java.time.Clock clock;

    CustomerApi(Catalog catalog, RegionDirectory regions, Orders orders, ShopStore store, CommerceGateway gateway, CustomerSessions sessions,
                Environment environment, java.time.Clock clock) {
        this.catalog = catalog;
        this.regions = regions;
        this.orders = orders;
        this.store = store;
        this.gateway = gateway;
        this.sessions = sessions;
        this.demo = environment.acceptsProfiles(Profiles.of("demo & !prod"));
        this.clock = clock;
    }

    @GetMapping("/product")
    CatalogView product() {
        Product product = catalog.product();
        String image = product.customImage() || demo ? "/api/product/image" : "";
        return new CatalogView(product, image, catalog.options(), demo);
    }

    @GetMapping("/regions")
    List<RegionDirectory.Province> regions() {
        return regions.provinces();
    }

    @GetMapping("/product/image")
    ResponseEntity<?> image() {
        Catalog.Image image = catalog.image();
        if (image.bytes() != null) {
            return ResponseEntity.ok().cacheControl(CacheControl.noCache())
                    .contentType(MediaType.parseMediaType(image.type())).body(image.bytes());
        }
        var demoImage = new ClassPathResource("static/images/oranges.jpg");
        if (!demo || !demoImage.exists()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).body(demoImage);
    }

    @PostMapping("/session")
    Map<String, String> login(@Valid @RequestBody Login body) {
        try {
            return Map.of("token", sessions.issue(gateway.login(body.code())));
        } catch (CommerceGateway.Unavailable failure) {
            throw problem(HttpStatus.UNAUTHORIZED, "微信登录失败，请重试");
        }
    }

    @PostMapping("/quote")
    Quote quote(@Valid @RequestBody QuoteRequest request) {
        return orders.quote(request);
    }

    @PostMapping("/orders")
    OrderSummary place(@RequestHeader(value = "Authorization", required = false) String token,
                       @Valid @RequestBody PlaceOrder request) {
        Order order = orders.place(sessions.require(token), request);
        boolean fullyRefunded = order.paymentStatus() == PaymentStatus.PAID
                && store.fullyRefundedOrderIds(List.of(order)).contains(order.id());
        return summary(order, fullyRefunded);
    }

    @GetMapping("/orders")
    Map<String, Object> list(@RequestHeader(value = "Authorization", required = false) String token,
                             @RequestParam(defaultValue = "0") int page) {
        String openId = sessions.require(token);
        var records = store.customerOrders(openId, offset(page));
        var pageOrders = records.stream().limit(20).toList();
        var fullyRefunded = store.fullyRefundedOrderIds(pageOrders);
        return Map.of("orders", pageOrders.stream().map(order -> summary(order, fullyRefunded.contains(order.id()))).toList(),
                "more", records.size() > 20);
    }

    @GetMapping("/orders/{id}")
    CustomerOrder order(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable String id) {
        return detail(store.customerOrder(id, sessions.require(token)));
    }

    @PostMapping("/orders/{id}/prepay")
    Orders.Checkout prepay(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable String id) {
        return orders.checkout(id, sessions.require(token));
    }

    @PostMapping("/orders/{id}/refresh")
    CustomerOrder refresh(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable String id) {
        return detail(orders.refresh(id, sessions.require(token)));
    }

    @PostMapping("/orders/{id}/demo-pay")
    CustomerOrder demoPay(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable String id) {
        if (!demo) {
            throw problem(HttpStatus.NOT_FOUND, "页面不存在");
        }
        return detail(orders.demoPay(id, sessions.require(token)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> expectedError(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(Map.of("message", failure.getReason()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> validationError() {
        return ResponseEntity.badRequest().body(Map.of("message", "请检查规格、箱数、手机号和收货信息"));
    }

    @ExceptionHandler(CommerceGateway.Unavailable.class)
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(503).body(Map.of("message", "微信服务暂时不可用，请稍后查看订单或重试"));
    }

    static int offset(int page) {
        if (page < 0 || page > 50000) {
            throw problem(HttpStatus.BAD_REQUEST, "页码无效");
        }
        return 20 * page;
    }

    private CustomerOrder detail(Order order) {
        OrderDetail detail = orders.detail(order);
        return new CustomerOrder(summary(order, detail.refundedAmount() == order.total()),
                order.unitPrice(), order.shippingFee(), order.recipient(),
                order.expiresAt(), order.paymentStatus() == PaymentStatus.UNPAID && clock.instant().isBefore(order.expiresAt()),
                detail.refunds().stream().map(it -> new RefundView(it.amount(), it.status().getLabel(), it.createdAt())).toList(),
                detail.refundedAmount());
    }

    private static OrderSummary summary(Order order, boolean fullyRefunded) {
        String paymentStatus = fullyRefunded ? "已全额退款" : order.paymentStatus().getLabel();
        return new OrderSummary(order.id(), order.productName(), order.skuName(), order.quantity(), order.total(),
                order.paidAmount(), paymentStatus, order.createdAt());
    }
}
