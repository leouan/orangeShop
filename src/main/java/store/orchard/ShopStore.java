package store.orchard;

import static store.orchard.ShopModel.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ShopStore {
    private static final RowMapper<Order> ORDER = (rs, row) -> new Order(
            rs.getString("id"), rs.getString("open_id"), rs.getLong("sku_id"), rs.getString("product_name"),
            rs.getString("sku_name"), rs.getInt("quantity"), rs.getInt("unit_price"), rs.getInt("shipping_fee"),
            rs.getInt("total"), new Recipient(rs.getString("receiver"), rs.getString("phone"),
            rs.getString("province"), rs.getString("city"), rs.getString("district"),
                    rs.getString("address")), PaymentStatus.valueOf(rs.getString("payment_status")),
            time(rs, "created_at"), time(rs, "expires_at"),
            time(rs, "paid_at"), rs.getObject("paid_amount", Integer.class), rs.getString("transaction_id"));

    private static final RowMapper<Refund> REFUND = (rs, row) -> new Refund(
            rs.getString("id"), rs.getString("order_id"), rs.getInt("amount"), rs.getString("reason"),
            RefundStatus.valueOf(rs.getString("status")), time(rs, "created_at"));

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate namedDb;

    ShopStore(JdbcTemplate db, NamedParameterJdbcTemplate namedDb) {
        this.db = db;
        this.namedDb = namedDb;
    }

    void lockRequest(String openId, UUID requestKey) {
        db.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, openId + ":" + requestKey);
    }

    Order findByRequest(String openId, UUID requestKey) {
        return db.query("SELECT * FROM shop_order WHERE open_id = ? AND request_key = ?",
                ORDER, openId, requestKey).stream().findFirst().orElse(null);
    }

    void insert(Order order, UUID requestKey) {
        var recipient = order.recipient();
        db.update("""
                INSERT INTO shop_order (id, open_id, request_key, sku_id, product_name, sku_name, quantity,
                    unit_price, shipping_fee, total, receiver, phone, province, city, district, address, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, order.id(), order.openId(), requestKey, order.skuId(), order.productName(), order.skuName(),
                order.quantity(), order.unitPrice(), order.shippingFee(), order.total(), recipient.name(),
                recipient.phone(), recipient.province(), recipient.city(), recipient.district(), recipient.address(),
                timestamp(order.createdAt()), timestamp(order.expiresAt()));
    }

    Order order(String id, boolean lock) {
        return db.query(lock ? "SELECT * FROM shop_order WHERE id = ? FOR UPDATE" : "SELECT * FROM shop_order WHERE id = ?",
                ORDER, id).stream().findFirst().orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "订单不存在"));
    }

    Order customerOrder(String id, String openId) {
        return db.query("SELECT * FROM shop_order WHERE id = ? AND open_id = ?", ORDER, id, openId)
                .stream().findFirst().orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "订单不存在"));
    }

    List<Order> customerOrders(String openId, int offset) {
        return db.query("""
                SELECT * FROM shop_order WHERE open_id = ? ORDER BY created_at DESC, id DESC LIMIT 21 OFFSET ?
                """, ORDER, openId, offset);
    }

    List<Order> search(String query, String status, int offset) {
        return db.query("""
                SELECT * FROM shop_order
                WHERE (strpos(id, ?) > 0 OR ? = '')
                  AND CASE ?
                    WHEN 'UNPAID' THEN payment_status = 'UNPAID'
                    WHEN 'PAID' THEN payment_status = 'PAID'
                    WHEN 'CLOSED' THEN payment_status = 'CLOSED'
                    ELSE true END
                ORDER BY created_at DESC, id DESC LIMIT 21 OFFSET ?
                """, ORDER, query, query, status, offset);
    }

    Set<String> fullyRefundedOrderIds(List<Order> orders) {
        if (orders.isEmpty()) {
            return Set.of();
        }
        var ids = orders.stream().map(Order::id).toList();
        return Set.copyOf(namedDb.queryForList("""
                SELECT r.order_id FROM refund r JOIN shop_order o ON o.id = r.order_id
                WHERE r.order_id IN (:ids) AND r.status = 'SUCCESS'
                GROUP BY r.order_id, o.total
                HAVING sum(r.amount) = o.total
                """, Map.of("ids", ids), String.class));
    }

    void markPaid(String id, String transactionId, Instant at, int paidAmount) {
        db.update("UPDATE shop_order SET payment_status = 'PAID', transaction_id = ?, paid_at = ?, paid_amount = ? WHERE id = ?",
                transactionId, timestamp(at), paidAmount, id);
    }

    void close(String id) {
        db.update("UPDATE shop_order SET payment_status = 'CLOSED' WHERE id = ?", id);
    }

    List<String> unpaid(Instant now) {
        return db.queryForList("""
                SELECT id FROM shop_order WHERE payment_status = 'UNPAID'
                ORDER BY (expires_at <= ?) DESC, created_at LIMIT 100
                """, String.class, timestamp(now));
    }

    List<Order> paidForExport(Instant from, Instant through) {
        return db.query("""
                SELECT * FROM shop_order o
                WHERE o.payment_status = 'PAID'
                  AND (CAST(? AS timestamptz) IS NULL OR o.paid_at >= ?)
                  AND (CAST(? AS timestamptz) IS NULL OR o.paid_at < ?)
                  AND COALESCE((SELECT SUM(r.amount) FROM refund r WHERE r.order_id = o.id AND r.status = 'SUCCESS'), 0) < o.total
                ORDER BY o.paid_at, o.id
                """, ORDER, timestamp(from), timestamp(from), timestamp(through), timestamp(through));
    }

    List<Refund> refunds(String orderId) {
        return db.query("SELECT * FROM refund WHERE order_id = ? ORDER BY created_at, id", REFUND, orderId);
    }

    Refund refund(String refundId) {
        return db.query("SELECT * FROM refund WHERE id = ?", REFUND, refundId).stream().findFirst()
                .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "退款单不存在"));
    }

    void updateRefund(String id, RefundStatus status) {
        db.update("UPDATE refund SET status = ? WHERE id = ?", status.name(), id);
    }

    List<String> pendingRefunds() {
        return db.queryForList("""
                SELECT id FROM refund WHERE status IN ('PROCESSING', 'ABNORMAL') ORDER BY created_at LIMIT 100
                """, String.class);
    }

    static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant time(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
