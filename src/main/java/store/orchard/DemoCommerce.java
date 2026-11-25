package store.orchard;

import static store.orchard.ShopModel.*;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("demo & !prod")
class DemoCommerce implements CommerceGateway {
    @Override
    public String login(String code) {
        if (!code.matches("demo-[a-zA-Z0-9-]{1,64}")) {
            throw new Unavailable("DEMO_LOGIN");
        }
        return code;
    }

    @Override
    public PaymentParams prepay(Order order) {
        return new PaymentParams(true, null, null, null, null, null);
    }

    @Override
    public Payment queryPayment(Order order) {
        return new Payment(TradeState.ABSENT, order.id(), null, null, 0, 0, null);
    }

    @Override
    public void closePayment(Order order) {}

    @Override
    public RefundResult queryRefund(Refund refund) {
        return null;
    }

    @Override
    public RefundResult createRefund(Order order, Refund refund) {
        return new RefundResult(refund.id(), order.id(), order.transactionId(), order.total(),
                refund.amount(), RefundStatus.SUCCESS);
    }

}
