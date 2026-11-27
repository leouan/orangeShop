package store.orchard;

import static store.orchard.ShopModel.*;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
class Orders {
    record Checkout(PaymentStatus status, CommerceGateway.PaymentParams payment) {}

    private static final Logger log = LoggerFactory.getLogger(Orders.class);
    private final ShopStore store;
    private final Catalog catalog;
    private final RegionDirectory regions;
    private final CommerceGateway gateway;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final Duration hold;

    Orders(ShopStore store, Catalog catalog, RegionDirectory regions, CommerceGateway gateway, TransactionOperations transactions, Clock clock,
           @Value("${shop.hold-minutes}") int holdMinutes) {
        this.store = store;
        this.catalog = catalog;
        this.regions = regions;
        this.gateway = gateway;
        this.transactions = transactions;
        this.clock = clock;
        hold = Duration.ofMinutes(holdMinutes);
    }

    Quote quote(QuoteRequest request) {
        return catalog.quote(request.skuId(), request.quantity(), false);
    }

    Order place(String openId, PlaceOrder request) {
        return transactions.execute(status -> {
            store.lockRequest(openId, request.requestKey());
            Recipient entered = request.recipient();
            Recipient recipient = new Recipient(entered.name().strip(), entered.phone(), entered.province(),
                    entered.city(), entered.district(), entered.address().strip());
            Order previous = store.findByRequest(openId, request.requestKey());
            if (previous != null) {
                if (previous.skuId() != request.skuId() || previous.quantity() != request.quantity()
                        || previous.total() != request.quotedTotal()
                        || !previous.recipient().equals(recipient)) {
                    throw problem(HttpStatus.CONFLICT, "订单请求已经使用，请重新确认订单");
                }
                return previous;
            }
            if (!regions.contains(recipient.province(), recipient.city(), recipient.district())) {
                throw problem(HttpStatus.BAD_REQUEST, "请选择匹配的省、市和区县");
            }
            var quote = catalog.quote(request.skuId(), request.quantity(), true);
            if (quote.total() != request.quotedTotal()) {
                throw problem(HttpStatus.CONFLICT, "应付金额有误，请重新确认");
            }
            var now = clock.instant();
            Order order = new Order(newId(), openId, quote.skuId(), catalog.product().name(), quote.skuName(),
                    quote.quantity(), quote.unitPrice(), 0, quote.total(), recipient,
                    PaymentStatus.UNPAID, now, now.plus(hold), null, null, null, null);
            store.insert(order, request.requestKey());
            return order;
        });
    }

    Checkout checkout(String id, String openId) {
        store.customerOrder(id, openId);
        return transactions.execute(status -> {
            Order order = refreshLocked(store.order(id, true));
            if (order.paymentStatus() != PaymentStatus.UNPAID || !clock.instant().isBefore(order.expiresAt())) {
                return new Checkout(order.paymentStatus(), null);
            }
            return new Checkout(PaymentStatus.UNPAID, gateway.prepay(order));
        });
    }

    Order refresh(String id, String openId) {
        store.customerOrder(id, openId);
        return refresh(id);
    }

    Order refresh(String id) {
        return transactions.execute(status -> refreshLocked(store.order(id, true)));
    }

    private Order refreshLocked(Order order) {
        if (order.paymentStatus() != PaymentStatus.UNPAID) {
            return order;
        }
        var payment = gateway.queryPayment(order);
        if (!order.id().equals(payment.orderId())) {
            throw new CommerceGateway.Unavailable("PAYMENT_ORDER_MISMATCH");
        }
        if (payment.state() == CommerceGateway.TradeState.PAID) {
            return applyPaymentLocked(order, payment);
        }
        if (payment.state() == CommerceGateway.TradeState.CLOSED) {
            return closeLocked(order);
        }
        if (clock.instant().isBefore(order.expiresAt()) || payment.state() == CommerceGateway.TradeState.PAYING) {
            return order;
        }
        if (payment.state() == CommerceGateway.TradeState.UNPAID) {
            // A payment may finish between query and close. A failed close leaves the reservation intact.
            gateway.closePayment(order);
        }
        return closeLocked(order);
    }

    private Order closeLocked(Order order) {
        store.close(order.id());
        return store.order(order.id(), false);
    }

    Order demoPay(String id, String openId) {
        store.customerOrder(id, openId);
        return transactions.execute(status -> {
            Order order = refreshLocked(store.order(id, true));
            if (order.paymentStatus() != PaymentStatus.UNPAID || !clock.instant().isBefore(order.expiresAt())) {
                return order;
            }
            return applyPaymentLocked(order, new CommerceGateway.Payment(CommerceGateway.TradeState.PAID,
                    id, "DEMO-" + id, openId, order.total(), order.total(), clock.instant()));
        });
    }

    void paymentNotification(CommerceGateway.Payment payment) {
        transactions.executeWithoutResult(status -> applyPaymentLocked(store.order(payment.orderId(), true), payment));
    }

    private Order applyPaymentLocked(Order order, CommerceGateway.Payment payment) {
        if (payment.state() != CommerceGateway.TradeState.PAID || !order.id().equals(payment.orderId())
                || payment.orderTotal() != order.total() || payment.paidAmount() < 0
                || payment.paidAmount() > order.total() || !order.openId().equals(payment.openId())
                || payment.paidAt() == null || payment.transactionId() == null || payment.transactionId().isBlank()) {
            throw new CommerceGateway.Unavailable("PAYMENT_DETAILS_MISMATCH");
        }
        if (order.paymentStatus() == PaymentStatus.PAID
                && Objects.equals(order.transactionId(), payment.transactionId())
                && Objects.equals(order.paidAmount(), payment.paidAmount())) {
            return order;
        }
        if (order.paymentStatus() != PaymentStatus.UNPAID) {
            throw new CommerceGateway.Unavailable("PAYMENT_STATUS_CONFLICT");
        }
        store.markPaid(order.id(), payment.transactionId(), payment.paidAt(), payment.paidAmount());
        return store.order(order.id(), false);
    }

    OrderDetail detail(Order order) {
        List<Refund> refunds = store.refunds(order.id());
        int succeeded = refunds.stream().filter(it -> it.status() == RefundStatus.SUCCESS).mapToInt(Refund::amount).sum();
        return new OrderDetail(refunds, succeeded);
    }

    void syncRefund(String id) {
        transactions.executeWithoutResult(status -> {
            Order order = store.order(store.refund(id).orderId(), true);
            Refund refund = store.refund(id);
            if (!refund.status().holdsBalance()) {
                return;
            }
            var result = gateway.queryRefund(refund);
            if (result == null) {
                result = gateway.createRefund(order, refund);
            }
            applyRefundLocked(order, refund, result);
        });
    }

    void refundNotification(CommerceGateway.RefundResult result) {
        transactions.executeWithoutResult(status ->
                applyRefundLocked(store.order(result.orderId(), true), store.refund(result.id()), result));
    }

    private void applyRefundLocked(Order order, Refund refund, CommerceGateway.RefundResult result) {
        if (!refund.id().equals(result.id()) || !refund.orderId().equals(result.orderId())
                || !order.id().equals(result.orderId()) || !Objects.equals(order.transactionId(), result.transactionId())
                || order.total() != result.total() || refund.amount() != result.amount()) {
            throw new CommerceGateway.Unavailable("REFUND_DETAILS_MISMATCH");
        }
        if (refund.status() == result.status() || !refund.status().holdsBalance()) {
            return;
        }
        store.updateRefund(refund.id(), result.status());

    }

    @Scheduled(fixedDelayString = "${shop.payment-refresh-ms:60000}", initialDelayString = "${shop.job-initial-delay-ms:15000}")
    void refreshPayments() {
        for (String id : store.unpaid(clock.instant())) {
            attempt("payment", id, () -> refresh(id));
        }
    }

    @Scheduled(fixedDelayString = "${shop.refund-refresh-ms:60000}", initialDelayString = "${shop.job-initial-delay-ms:15000}")
    void refreshRefunds() {
        for (String id : store.pendingRefunds()) {
            attempt("refund", id, () -> syncRefund(id));
        }
    }

    private static void attempt(String operation, String id, Runnable task) {
        try {
            task.run();
        } catch (CommerceGateway.Unavailable failure) {
            log.warn("Could not reconcile {} {} ({})", operation, id, failure.code());
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
