package store.orchard;

import static store.orchard.ShopModel.*;

import java.time.Instant;

interface CommerceGateway {
    enum TradeState { ABSENT, UNPAID, PAYING, PAID, CLOSED }

    record Payment(TradeState state, String orderId, String transactionId, String openId,
                   int orderTotal, int paidAmount, Instant paidAt) {}

    record PaymentParams(boolean demo, String timeStamp, String nonceStr,
                         String packageValue, String signType, String paySign) {}

    record RefundResult(String id, String orderId, String transactionId, int total, int amount, RefundStatus status) {}

    final class Unavailable extends RuntimeException {
        private final String code;

        Unavailable(String code) {
            super(code);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    String login(String code);

    PaymentParams prepay(Order order);

    Payment queryPayment(Order order);

    void closePayment(Order order);

    RefundResult queryRefund(Refund refund);

    RefundResult createRefund(Order order, Refund refund);

}
