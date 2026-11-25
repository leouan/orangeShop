package store.orchard;

import static store.orchard.ShopModel.*;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class Admin {
    record Filter(String value, String label) {}

    static final ZoneId SHOP_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(SHOP_ZONE);
    private static final List<Filter> FILTERS = List.of(new Filter("", "全部"), new Filter("PAID", "已付款"),
            new Filter("UNPAID", "待付款"), new Filter("CLOSED", "已关闭"));

    private final Catalog catalog;
    private final ShopStore store;
    private final Orders orders;
    private final boolean demo;

    Admin(Catalog catalog, ShopStore store, Orders orders, @Value("${shop.demo:false}") boolean demo) {
        this.catalog = catalog;
        this.store = store;
        this.orders = orders;
        this.demo = demo;
    }

    @ModelAttribute("demo")
    boolean demo() {
        return demo;
    }

    @GetMapping({"/admin", "/admin/catalog", "/admin/shipping"})
    String home() {
        return "redirect:/admin/orders";
    }

    @GetMapping("/admin/login")
    String login() {
        return "login";
    }

    @GetMapping("/admin/orders")
    String list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                @RequestParam(defaultValue = "0") int page, Model model) {
        String query = clean(q, 32, "订单号", true).toLowerCase(Locale.ROOT);
        String filter = FILTERS.stream().anyMatch(option -> option.value().equals(status)) ? status : "";
        List<Order> found = store.search(query, filter, CustomerApi.offset(page));
        List<Order> pageOrders = found.stream().limit(20).toList();
        model.addAttribute("orders", pageOrders);
        model.addAttribute("fullyRefundedOrderIds", store.fullyRefundedOrderIds(pageOrders));
        model.addAttribute("selling", catalog.product().selling());
        model.addAttribute("q", query);
        model.addAttribute("status", filter);
        model.addAttribute("filters", FILTERS);
        model.addAttribute("page", page);
        model.addAttribute("more", found.size() > 20);
        return "orders";
    }

    @PostMapping("/admin/sales")
    String sales(@RequestParam boolean selling, RedirectAttributes flash) {
        catalog.setSelling(selling);
        flash.addFlashAttribute("notice", selling ? "已恢复销售" : "已暂停销售");
        return "redirect:/admin/orders";
    }

    @GetMapping("/admin/orders/{id}")
    String order(@PathVariable String id, Model model) {
        Order order = store.order(id, false);
        model.addAttribute("detail", orders.detail(order));
        model.addAttribute("order", order);
        return "order";
    }

    @GetMapping("/admin/orders/export")
    void export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                HttpServletResponse response) throws IOException {
        if (from != null && to != null && to.isBefore(from)) {
            throw problem(HttpStatus.BAD_REQUEST, "结束日期不能早于开始日期");
        }
        Instant start = from == null ? null : from.atStartOfDay(SHOP_ZONE).toInstant();
        Instant end = to == null ? null : to.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant();
        List<Order> paid = store.paidForExport(start, end);
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename("收货清单.xlsx", java.nio.charset.StandardCharsets.UTF_8).build().toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        RecipientWorkbook.write(paid, response.getOutputStream());
    }

    @ExceptionHandler(ResponseStatusException.class)
    String expectedError(ResponseStatusException failure, HttpServletResponse response, Model model) {
        response.setStatus(failure.getStatusCode().value());
        model.addAttribute("message", failure.getReason());
        return "problem";
    }

    @org.springframework.stereotype.Component("display")
    static class Display {
        public String money(Integer cents) {
            return cents == null ? "—" : java.math.BigDecimal.valueOf(cents, 2).toPlainString();
        }

        public String time(Instant time) {
            return time == null ? "—" : TIME.format(time);
        }
    }
}
