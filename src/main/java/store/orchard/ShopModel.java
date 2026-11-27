package store.orchard;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class ShopModel {
    enum PaymentStatus {
        UNPAID("待付款"), PAID("已付款"), CLOSED("已关闭");

        private final String label;

        PaymentStatus(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    enum RefundStatus {
        PROCESSING("处理中"), SUCCESS("退款成功"), CLOSED("已关闭"), ABNORMAL("待核实");

        private final String label;

        RefundStatus(String label) {
            this.label = label;
        }

        boolean holdsBalance() {
            return this == PROCESSING || this == ABNORMAL;
        }

        public String getLabel() {
            return label;
        }
    }

    record Product(String name, String subtitle, String description, String contact, String privacy,
                   boolean customImage, boolean selling) {}

    record SaleOption(long id, String name, int weightJin, int price) {}

    record Recipient(@NotBlank @Size(max = 40) String name,
                     @NotBlank @Pattern(regexp = "1[0-9]{10}") String phone,
                     @NotBlank @Size(max = 12) String province,
                     @NotBlank @Size(max = 32) String city,
                     @NotBlank @Size(max = 32) String district,
                     @NotBlank @Size(max = 240) String address) {
        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public String fullAddress() {
            String region = Stream.of(province, city, district).filter(part -> !part.isBlank())
                    .distinct().collect(Collectors.joining(" "));
            return region + " " + address;
        }
    }

    record QuoteRequest(@Min(1) long skuId, @Min(1) int quantity) {}

    record PlaceOrder(@NotNull UUID requestKey, @Min(1) long skuId,
                      @Min(1) int quantity, @NotNull @Valid Recipient recipient, @Min(1) int quotedTotal) {}

    record Quote(long skuId, String skuName, int quantity, int unitPrice, int subtotal,
                 int shippingFee, int total) {}

    record Refund(String id, String orderId, int amount, String reason, RefundStatus status, Instant createdAt) {}

    record Order(String id, String openId, long skuId, String productName, String skuName,
                 int quantity, int unitPrice, int shippingFee, int total, Recipient recipient,
                 PaymentStatus paymentStatus, Instant createdAt, Instant expiresAt, Instant paidAt,
                 Integer paidAmount, String transactionId, Instant lastExportedAt) {}

    record OrderDetail(List<Refund> refunds, int refundedAmount) {}

    static String clean(String value, int maximum, String label, boolean allowEmpty) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.length() > maximum || (!allowEmpty && cleaned.isEmpty())) {
            throw problem(HttpStatus.BAD_REQUEST, label + "填写有误");
        }
        return cleaned;
    }

    static ResponseStatusException problem(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }

    private ShopModel() {}
}
