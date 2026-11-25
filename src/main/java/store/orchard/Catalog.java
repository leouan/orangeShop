package store.orchard;

import static store.orchard.ShopModel.*;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

@Service
class Catalog {
    record Image(byte[] bytes, String type) {}

    private static final RowMapper<SaleOption> OPTION = (rs, row) -> new SaleOption(
            rs.getLong("id"), rs.getString("name"), rs.getInt("weight_jin"), rs.getInt("price"));

    private final JdbcTemplate db;

    Catalog(JdbcTemplate db) {
        this.db = db;
    }

    Product product() {
        return db.queryForObject("""
                SELECT name, subtitle, description, contact, privacy, image IS NOT NULL AS custom_image, selling
                FROM product WHERE id = 1
                """, (rs, row) -> new Product(rs.getString("name"), rs.getString("subtitle"),
                rs.getString("description"), rs.getString("contact"), rs.getString("privacy"),
                rs.getBoolean("custom_image"), rs.getBoolean("selling")));
    }

    Image image() {
        return db.queryForObject("SELECT image, image_type FROM product WHERE id = 1",
                (rs, row) -> new Image(rs.getBytes("image"), rs.getString("image_type")));
    }

    void setSelling(boolean selling) {
        db.update("UPDATE product SET selling = ? WHERE id = 1", selling);
    }

    List<SaleOption> options() {
        return db.query("SELECT id, name, weight_jin, price FROM sku WHERE weight_jin IS NOT NULL ORDER BY weight_jin", OPTION);
    }

    Quote quote(long optionId, int quantity, boolean placingOrder) {
        Boolean selling = db.queryForObject(placingOrder ? "SELECT selling FROM product WHERE id = 1 FOR SHARE"
                : "SELECT selling FROM product WHERE id = 1", Boolean.class);
        if (!Boolean.TRUE.equals(selling)) {
            throw problem(HttpStatus.CONFLICT, "暂时无货，请稍后再来");
        }
        var option = db.query("SELECT id, name, weight_jin, price FROM sku WHERE id = ? AND weight_jin IS NOT NULL",
                OPTION, optionId).stream().findFirst().orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "请选择 10 斤或 20 斤"));
        long total = option.price() * (long) quantity;
        if (quantity < 1 || total > Integer.MAX_VALUE) {
            throw problem(HttpStatus.BAD_REQUEST, "购买箱数超出可付款范围");
        }
        return new Quote(option.id(), option.name(), quantity, option.price(), (int) total, 0, (int) total);
    }
}
