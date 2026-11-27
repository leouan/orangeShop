package store.orchard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static store.orchard.ShopModel.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest(properties = {"shop.demo-db=", "shop.job-initial-delay-ms=600000"})
@ActiveProfiles("demo")
@AutoConfigureMockMvc
class ShopIntegrationTest {
    static final Recipient ADDRESS = new Recipient("验收顾客", "13800001234", "广东省", "深圳市", "光明区", "示例街道 12 号");
    static final Instant START = Instant.parse("2026-11-24T08:00:00Z");
    final RequestPostProcessor owner = user("owner").roles("OWNER");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired Orders orders;
    @Autowired Catalog catalog;
    @Autowired MutableClock clock;
    @MockitoSpyBean DemoCommerce gateway;
    long tenJin;
    long twentyJin;

    @BeforeEach
    void prepare() {
        clock.now = START;
        db.update("TRUNCATE refund, parcel, shop_order, customer_session");
        db.update("DELETE FROM sku WHERE weight_jin IS NULL");
        db.update("UPDATE product SET selling = true WHERE id = 1");
        tenJin = catalog.options().get(0).id();
        twentyJin = catalog.options().get(1).id();
    }

    @Test
    void anyoneCanOpenThePreviewAndSeeTheTwoFixedPrices() throws Exception {
        mvc.perform(get("/shop")).andExpect(status().isOk())
                .andExpect(content().string(containsString("收货信息")))
                .andExpect(content().string(containsString("模拟付款")));
        mvc.perform(get("/api/product")).andExpect(status().isOk())
                .andExpect(jsonPath("$.product.selling").value(true)).andExpect(jsonPath("$.options.length()").value(2))
                .andExpect(jsonPath("$.options[0].weightJin").value(10)).andExpect(jsonPath("$.options[0].price").value(5000))
                .andExpect(jsonPath("$.options[1].weightJin").value(20)).andExpect(jsonPath("$.options[1].price").value(10000));
        mvc.perform(get("/api/product/image")).andExpect(content().contentType(MediaType.IMAGE_JPEG));
        quote(tenJin, 3).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(15000));
        quote(twentyJin, 2).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(20000))
                .andExpect(jsonPath("$.shippingFee").value(0));
        quote(tenJin, 11).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(55000));
    }

    @Test
    void multipleBoxesCanBePaidAndSeenOnlyByTheirCustomerAndMerchant() throws Exception {
        String buyer = token("demo-buyer");
        var payload = new PlaceOrder(UUID.randomUUID(), twentyJin, 2, ADDRESS, 20000);
        String id = place(payload, buyer);
        assertThat(place(payload, buyer)).isEqualTo(id);
        String path = "/api/orders/" + id;
        mvc.perform(post(path + "/prepay").header("Authorization", buyer))
                .andExpect(jsonPath("$.payment.demo").value(true));
        pay(id, buyer).andExpect(jsonPath("$.summary.paidAmount").value(20000));
        pay(id, buyer).andExpect(jsonPath("$.summary.paymentStatus").value("已付款"));
        mvc.perform(get("/api/orders").header("Authorization", buyer))
                .andExpect(jsonPath("$.orders.length()").value(1)).andExpect(jsonPath("$.orders[0].quantity").value(2));
        mvc.perform(get(path).header("Authorization", token("demo-other"))).andExpect(status().isNotFound());
        mvc.perform(get("/admin/orders/" + id)).andExpect(status().is3xxRedirection());
        mvc.perform(formLogin("/admin/login").user("owner").password("local-orchard-demo"))
                .andExpect(redirectedUrl("/admin/orders"));
        mvc.perform(get("/admin/orders").with(owner).param("status", "PAID").param("q", id))
                .andExpect(content().string(containsString("20 斤 × 2 箱")))
                .andExpect(content().string(containsString("/admin/orders/" + id + "?status=PAID&amp;q=" + id + "&amp;page=0")));
        mvc.perform(get("/admin/orders/" + id).with(owner)).andExpect(status().isOk())
                .andExpect(content().string(containsString("¥200.00")))
                .andExpect(content().string(containsString(ADDRESS.fullAddress())));
        mvc.perform(get("/admin/orders/" + id).with(owner).param("status", "PAID").param("q", id).param("page", "2"))
                .andExpect(content().string(containsString("/admin/orders?status=PAID&amp;q=" + id + "&amp;page=2")));
    }

    @Test
    void regionChoicesCascadeAndOrdersRequireMatchingRegions() throws Exception {
        mvc.perform(get("/api/regions")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(31))
                .andExpect(jsonPath("$[?(@.name == '广东省')].cities[?(@.name == '深圳市')].districts[*]",
                        org.hamcrest.Matchers.hasItem("光明区")));
        String buyer = token("demo-regions");
        var mismatch = new Recipient("验收顾客", "13800001234", "广东省", "深圳市", "天河区", "示例街道 12 号");
        placeRequest(new PlaceOrder(UUID.randomUUID(), tenJin, 1, mismatch, 5000), buyer)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("请选择匹配的省、市和区县"));
        var noDistrict = new Recipient("验收顾客", "13800001234", "广东省", "东莞市", "东莞市", "示例街道 12 号");
        String id = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, noDistrict, 5000), buyer);
        mvc.perform(get("/api/orders/" + id).header("Authorization", buyer))
                .andExpect(jsonPath("$.recipient.fullAddress").value("广东省 东莞市 示例街道 12 号"));
    }

    @Test
    void pauseRejectsNewOrdersButAllowsAnExistingOrderToBePaid() throws Exception {
        String bearer = token("demo-pause-buyer");
        String pending = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), bearer);
        mvc.perform(post("/admin/sales").with(owner).param("selling", "false")).andExpect(status().isForbidden());
        toggleSales(false);
        mvc.perform(get("/api/product")).andExpect(jsonPath("$.product.selling").value(false));
        mvc.perform(get("/admin/orders").with(owner)).andExpect(content().string(containsString("恢复销售")));
        quote(tenJin, 1).andExpect(status().isConflict());
        var draft = new PlaceOrder(UUID.randomUUID(), tenJin, 3, ADDRESS, 15000);
        placeRequest(draft, bearer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("暂时无货")));
        pay(pending, bearer).andExpect(jsonPath("$.summary.paidAmount").value(5000));
        toggleSales(true);
        placeRequest(draft, bearer).andExpect(status().isOk());
    }

    @Test
    void serverRejectsTamperedPriceAndInvalidQuantity() throws Exception {
        String bearer = token("demo-bad-order");
        placeRequest(new PlaceOrder(UUID.randomUUID(), twentyJin, 2, ADDRESS, 10000), bearer)
                .andExpect(status().isConflict());
        quote(tenJin, 0).andExpect(status().isBadRequest());
        quote(twentyJin, Integer.MAX_VALUE).andExpect(status().isBadRequest());
    }

    @Test
    void authorizedExportContainsOnlyEligiblePaidOrdersOnTheSelectedLocalDate() throws Exception {
        String buyer = token("demo-export");
        clock.now = Instant.parse("2026-11-23T15:59:59Z");
        String previousDay = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        pay(previousDay, buyer);
        clock.now = Instant.parse("2026-11-23T16:00:00Z");
        String paid = place(new PlaceOrder(UUID.randomUUID(), twentyJin, 2, ADDRESS, 20000), buyer);
        pay(paid, buyer);

        clock.now = Instant.parse("2026-11-24T15:59:59Z");
        String sameDay = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        pay(sameDay, buyer);
        addRefund(sameDay, 1000);
        String unpaid = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        String refunded = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        pay(refunded, buyer);
        addRefund(refunded, 5000);
        clock.now = Instant.parse("2026-11-24T16:00:00Z");
        String nextDay = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        pay(nextDay, buyer);

        String path = "/admin/orders/export";
        String list = "/admin/orders";
        mvc.perform(post(path).with(csrf())).andExpect(status().is3xxRedirection());
        mvc.perform(post(path).with(owner).param("orderIds", paid)).andExpect(status().isForbidden());
        mvc.perform(get(list).param("exportPreview", "1")).andExpect(status().is3xxRedirection());
        mvc.perform(post(path).with(owner).with(csrf()).param("orderIds", paid)
                        .param("from", "2026-11-25").param("to", "2026-11-24"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(list).with(owner).param("exportPreview", "1").param("from", "2026-11-25").param("to", "2026-11-24"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(list).with(owner))
                .andExpect(content().string(containsString("id=\"export-status-filter\"")))
                .andExpect(content().string(containsString("id=\"payment-status-filter\"")))
                .andExpect(content().string(not(containsString("下载收货清单"))));
        mvc.perform(get(list).with(owner).param("exportPreview", "1").param("from", "2026-11-26"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("所选付款日期内没有可导出的已付款订单")))
                .andExpect(content().string(containsString("id=\"export-status-filter\"")))
                .andExpect(content().string(not(containsString("下载收货清单"))));
        mvc.perform(get(list).with(owner).param("exportPreview", "1")
                        .param("from", "2026-11-24").param("to", "2026-11-24"))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().string(containsString("共 2 笔可导出订单")))
                .andExpect(content().string(containsString(paid)))
                .andExpect(content().string(containsString("/admin/orders/" + paid
                        + "?exportPreview=1&amp;from=2026-11-24&amp;to=2026-11-24")))
                .andExpect(content().string(containsString(sameDay)))
                .andExpect(content().string(containsString(ADDRESS.fullAddress())))
                .andExpect(content().string(containsString("导出状态")))
                .andExpect(content().string(containsString(">查看订单 <span")))
                .andExpect(content().string(containsString("未导出")))
                .andExpect(content().string(containsString("下载收货清单")))
                .andExpect(content().string(containsString("type=\"hidden\" name=\"from\" value=\"2026-11-24\"")))
                .andExpect(content().string(containsString("type=\"hidden\" name=\"to\" value=\"2026-11-24\"")))
                .andExpect(content().string(not(containsString(unpaid))))
                .andExpect(content().string(not(containsString(refunded))))
                .andExpect(content().string(not(containsString(previousDay))))
                .andExpect(content().string(not(containsString(nextDay))))
                .andExpect(result -> {
                    String html = result.getResponse().getContentAsString();
                    assertThat(html.indexOf(sameDay)).isLessThan(html.indexOf(paid));
                });
        mvc.perform(get(list + "/" + paid).with(owner).param("exportPreview", "1")
                        .param("from", "2026-11-24").param("to", "2026-11-24"))
                .andExpect(content().string(containsString("/admin/orders?exportPreview=1&amp;from=2026-11-24&amp;to=2026-11-24")));
        mvc.perform(get(list + "/" + paid).with(owner).param("exportPreview", "1").param("from", "2026-11-24"))
                .andExpect(content().string(containsString("href=\"/admin/orders?exportPreview=1&amp;from=2026-11-24\"")));
        mvc.perform(post(path).with(owner).with(csrf()))
                .andExpect(status().isBadRequest()).andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        mvc.perform(post(path).with(owner).with(csrf()).param("from", "2026-11-24").param("to", "2026-11-24")
                        .param("orderIds", paid, previousDay, nextDay, unpaid, refunded))
                .andExpect(status().isConflict()).andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
        var response = mvc.perform(post(path).with(owner).with(csrf()).param("from", "2026-11-24").param("to", "2026-11-24")
                        .param("orderIds", paid))
                .andExpect(status().isOk()).andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString(".xlsx")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse();
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(response.getContentAsByteArray()))) {
            var sheet = book.getSheet("收货清单");
            assertThat(sheet.getLastRowNum()).isEqualTo(1);
            var row = sheet.getRow(1);
            assertThat(row.getCell(0).getStringCellValue()).isEqualTo(paid);
            assertThat(row.getCell(1).getStringCellValue()).isEqualTo("20 斤");
            assertThat(row.getCell(2).getNumericCellValue()).isEqualTo(2);
            assertThat(row.getCell(3).getStringCellValue()).isEqualTo(ADDRESS.name());
            assertThat(row.getCell(4).getCellType()).isEqualTo(CellType.STRING);
            assertThat(row.getCell(4).getStringCellValue()).isEqualTo(ADDRESS.phone());
            assertThat(row.getCell(5).getStringCellValue()).isEqualTo("广东省 深圳市 光明区 示例街道 12 号");
        }
        var firstExport = db.queryForObject("SELECT last_exported_at FROM shop_order WHERE id = ?", Timestamp.class, paid);
        assertThat(firstExport).isNotNull();
        mvc.perform(get(list).with(owner).param("q", paid))
                .andExpect(content().string(containsString(">已导出</span>")));
        mvc.perform(get(list).with(owner).param("exportStatus", "exported").param("status", "PAID")
                        .param("receiver", ADDRESS.name()))
                .andExpect(model().attribute("orders", hasSize(1)))
                .andExpect(content().string(containsString("/admin/orders/" + paid)))
                .andExpect(content().string(not(containsString(sameDay))));
        mvc.perform(get(list).with(owner).param("exportStatus", "unexported").param("status", "UNPAID"))
                .andExpect(model().attribute("orders", hasSize(1)))
                .andExpect(content().string(containsString("/admin/orders/" + unpaid)));
        mvc.perform(get(list).with(owner).param("exportStatus", "exported").param("status", "UNPAID"))
                .andExpect(model().attribute("orders", hasSize(0)));
        mvc.perform(get(list).with(owner).param("exportPreview", "1").param("exportStatus", "exported")
                        .param("from", "2026-11-24").param("to", "2026-11-24"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/admin/orders/" + paid
                        + "?exportPreview=1&amp;from=2026-11-24&amp;to=2026-11-24&amp;exportStatus=exported")))
                .andExpect(content().string(not(containsString(sameDay))));
        mvc.perform(get(list).with(owner).param("exportPreview", "1").param("exportStatus", "unexported")
                        .param("from", "2026-11-24").param("to", "2026-11-24"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(sameDay)))
                .andExpect(content().string(not(containsString(paid))));
        mvc.perform(get(list + "/" + paid).with(owner).param("exportPreview", "1").param("exportStatus", "exported")
                        .param("from", "2026-11-24").param("to", "2026-11-24"))
                .andExpect(content().string(containsString("href=\"/admin/orders?exportPreview=1&amp;from=2026-11-24&amp;to=2026-11-24&amp;exportStatus=exported\"")));
        var repeat = mvc.perform(post(path).with(owner).with(csrf()).param("orderIds", paid, sameDay))
                .andExpect(status().isConflict()).andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andExpect(jsonPath("$.message").value(containsString("1 笔已导出")))
                .andExpect(jsonPath("$.exportedOrderIds.length()").value(1))
                .andExpect(jsonPath("$.exportedOrderIds[0]").value(paid))
                .andReturn().getResponse();
        String confirmation = json.readTree(repeat.getContentAsByteArray()).get("confirmVersion").asText();
        assertThat(db.queryForObject("SELECT last_exported_at FROM shop_order WHERE id = ?", Timestamp.class, paid))
                .isEqualTo(firstExport);
        assertThat(db.queryForObject("SELECT last_exported_at FROM shop_order WHERE id = ?", Timestamp.class, sameDay))
                .isNull();
        var confirmed = mvc.perform(post(path).with(owner).with(csrf()).param("orderIds", paid, sameDay)
                        .param("confirmedVersion", confirmation))
                .andExpect(status().isOk()).andReturn().getResponse();
        try (var book = WorkbookFactory.create(new ByteArrayInputStream(confirmed.getContentAsByteArray()))) {
            var sheet = book.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(2);
            assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo(paid);
            assertThat(sheet.getRow(2).getCell(0).getStringCellValue()).isEqualTo(sameDay);
        }
        mvc.perform(post(path).with(owner).with(csrf()).param("orderIds", paid, sameDay).param("confirmedVersion", confirmation))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value(containsString("2 笔已导出")))
                .andExpect(jsonPath("$.exportedOrderIds[0]").value(paid))
                .andExpect(jsonPath("$.exportedOrderIds[1]").value(sameDay));
        addRefund(paid, 20000);
        mvc.perform(post(path).with(owner).with(csrf()).param("orderIds", paid, sameDay))
                .andExpect(status().isConflict())
                .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andExpect(jsonPath("$.message").value("所选订单有变化，请重新查询并核对。"));
    }

    @Test
    void merchantListsShowTenOrdersPerPageInPaymentOrder() throws Exception {
        String buyer = token("demo-admin-pagination");
        var paidIds = new ArrayList<String>();
        for (int i = 0; i < 12; i++) {
            clock.now = START.plusSeconds(i * 60L);
            String id = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
            pay(id, buyer);
            db.update("UPDATE shop_order SET created_at = ? WHERE id = ?",
                    Timestamp.from(START.minusSeconds(i * 60L + 120)), id);
            paidIds.add(0, id);
        }
        String unpaid = place(new PlaceOrder(UUID.randomUUID(), tenJin, 1, ADDRESS, 5000), buyer);
        for (String query : new String[]{"", "?exportPreview=1&from=2026-11-24&to=2026-11-24"}) {
            String path = "/admin/orders" + query;
            String firstPage = mvc.perform(get(path).with(owner))
                    .andExpect(status().isOk())
                    .andExpect(model().attribute("orders", hasSize(10)))
                    .andExpect(content().string(containsString("第 1 页 / 共 2 页")))
                    .andExpect(content().string(containsString("name=\"pageNumber\"")))
                    .andExpect(content().string(containsString("下一页")))
                    .andExpect(content().string(not(containsString(paidIds.get(10)))))
                    .andExpect(content().string(not(containsString(unpaid))))
                    .andReturn().getResponse().getContentAsString();
            int previous = -1;
            for (String id : paidIds.subList(0, 10)) {
                int position = firstPage.indexOf(id);
                assertThat(position).isGreaterThan(previous);
                previous = position;
            }
            mvc.perform(get(path).with(owner).param("pageNumber", "2"))
                    .andExpect(status().isOk())
                    .andExpect(model().attribute("orders", hasSize(query.isEmpty() ? 3 : 2)))
                    .andExpect(content().string(containsString(paidIds.get(10))))
                    .andExpect(content().string(containsString(paidIds.get(11))))
                    .andExpect(content().string(containsString("第 2 页 / 共 2 页")))
                    .andExpect(content().string(containsString("上一页")))
                    .andExpect(content().string(containsString("disabled>下一页</button>")));
        }
        mvc.perform(get("/admin/orders/" + paidIds.get(10)).with(owner)
                        .param("exportPreview", "1").param("from", "2026-11-24").param("page", "1"))
                .andExpect(content().string(containsString("/admin/orders?exportPreview=1&amp;from=2026-11-24&amp;page=1")));
        mvc.perform(get("/admin/orders").with(owner).param("receiver", "验收").param("phone", "1234")
                        .param("status", "PAID").param("pageNumber", "2"))
                .andExpect(status().isOk())
                .andExpect(model().attribute("orders", hasSize(2)))
                .andExpect(content().string(containsString("共 12 条订单")))
                .andExpect(content().string(containsString(ADDRESS.fullAddress())));
        mvc.perform(get("/admin/orders").with(owner).param("receiver", "验收").param("phone", "9999"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("共 0 条订单")));
    }

    @Test
    void existingOrderKeepsItsSnapshotAndOldOptionsAreUnavailableForNewOrders() throws Exception {
        long legacy = db.queryForObject("""
                INSERT INTO sku(name, price, stock, enabled) VALUES ('10 斤家庭箱', 6500, 3, true) RETURNING id
                """, Long.class);
        String id = UUID.randomUUID().toString().replace("-", "");
        db.update("""
                INSERT INTO shop_order (id, open_id, request_key, sku_id, product_name, sku_name, quantity,
                    unit_price, shipping_fee, total, receiver, phone, province, address, created_at, expires_at)
                VALUES (?, ?, ?, ?, '赣南脐橙', '10 斤家庭箱', 2, 6500, 1600, 14600,
                    ?, ?, ?, ?, ?, ?)
                """, id, "demo-history", UUID.randomUUID(), legacy, ADDRESS.name(), ADDRESS.phone(),
                "广东", "深圳市光明区示例街道 12 号", ShopStore.timestamp(START), ShopStore.timestamp(START.plusSeconds(1800)));
        quote(legacy, 1).andExpect(status().isNotFound());
        String buyer = token("demo-history");
        mvc.perform(get("/api/orders/" + id).header("Authorization", buyer))
                .andExpect(jsonPath("$.summary.total").value(14600)).andExpect(jsonPath("$.shippingFee").value(1600))
                .andExpect(jsonPath("$.recipient.fullAddress").value("广东 深圳市光明区示例街道 12 号"));
        pay(id, buyer).andExpect(jsonPath("$.summary.paidAmount").value(14600));
        mvc.perform(get("/admin/orders/" + id).with(owner))
                .andExpect(content().string(containsString("¥146.00")));
    }

    @Test
    void overdueOrderClosesOnlyAfterThePaymentProviderConfirms() throws Exception {
        String buyer = token("demo-expiry");
        String id = place(new PlaceOrder(UUID.randomUUID(), tenJin, 2, ADDRESS, 10000), buyer);
        clock.now = START.plus(Duration.ofMinutes(31));
        doReturn(new CommerceGateway.Payment(CommerceGateway.TradeState.UNPAID, id, null, null, 0, 0, null))
                .when(gateway).queryPayment(any());
        doThrow(new CommerceGateway.Unavailable("WECHAT_TIMEOUT")).doNothing().when(gateway).closePayment(any());
        String path = "/api/orders/" + id;
        mvc.perform(post(path + "/refresh").header("Authorization", buyer)).andExpect(status().isServiceUnavailable());
        mvc.perform(get(path).header("Authorization", buyer)).andExpect(jsonPath("$.summary.paymentStatus").value("待付款"));
        mvc.perform(post(path + "/refresh").header("Authorization", buyer))
                .andExpect(jsonPath("$.summary.paymentStatus").value("已关闭"));
    }

    @Test
    void signedPaymentNotificationRejectsWrongMerchantAndIsIdempotent(@TempDir Path credentials) throws Exception {
        var provider = new WechatNotificationFixture(credentials, json, orders);
        String customer = "demo-webhook";
        String buyer = token(customer);
        String id = place(new PlaceOrder(UUID.randomUUID(), tenJin, 3, ADDRESS, 15000), buyer);
        String path = "/api/orders/" + id;
        var payment = new HashMap<String, Object>(Map.of("mchid", "1900000999", "appid", WechatNotificationFixture.APP,
                "out_trade_no", id, "transaction_id", "440000000000000000001", "trade_state", "SUCCESS",
                "success_time", START.toString(), "payer", Map.of("openid", customer),
                "amount", Map.of("total", 15000, "payer_total", 15000, "currency", "CNY")));
        provider.send("payments", "TRANSACTION.SUCCESS", payment).andExpect(status().isInternalServerError());
        mvc.perform(get(path).header("Authorization", buyer)).andExpect(jsonPath("$.summary.paymentStatus").value("待付款"));
        payment.put("mchid", WechatNotificationFixture.MERCHANT);
        provider.send("payments", "TRANSACTION.SUCCESS", payment).andExpect(status().isNoContent());
        provider.send("payments", "TRANSACTION.SUCCESS", payment).andExpect(status().isNoContent());
        mvc.perform(get(path).header("Authorization", buyer)).andExpect(jsonPath("$.summary.paidAmount").value(15000));
    }

    private void addRefund(String id, int amount) {
        db.update("INSERT INTO refund VALUES (?, ?, ?, ?, '已退款的历史记录', 'SUCCESS', ?)",
                UUID.randomUUID().toString().replace("-", ""), id, UUID.randomUUID(), amount, ShopStore.timestamp(clock.instant()));
    }

    private ResultActions quote(long sku, int quantity) throws Exception {
        return mvc.perform(post("/api/quote").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new QuoteRequest(sku, quantity))));
    }

    private ResultActions placeRequest(PlaceOrder draft, String buyer) throws Exception {
        return mvc.perform(post("/api/orders").header("Authorization", buyer)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(draft)));
    }

    private String place(PlaceOrder draft, String buyer) throws Exception {
        return json.readTree(placeRequest(draft, buyer).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private ResultActions pay(String id, String buyer) throws Exception {
        return mvc.perform(post("/api/orders/" + id + "/demo-pay").header("Authorization", buyer))
                .andExpect(status().isOk());
    }

    private void toggleSales(boolean selling) throws Exception {
        mvc.perform(post("/admin/sales").with(owner).with(csrf()).param("selling", Boolean.toString(selling)))
                .andExpect(redirectedUrl("/admin/orders"));
    }

    private String token(String code) throws Exception {
        var body = mvc.perform(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("code", code))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "Bearer " + json.readTree(body).get("token").asText();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock {
        volatile Instant now = START;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
