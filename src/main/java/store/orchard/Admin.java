package store.orchard;

import static store.orchard.ShopModel.*;

import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.util.DigestUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

@Controller
class Admin {
    record Filter(String value, String label) {}
    private record PaymentPeriod(Instant start, Instant end) {}

    private static final int PAGE_SIZE = 10;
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
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    String list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String status,
                @RequestParam(defaultValue = "") String receiver, @RequestParam(defaultValue = "") String phone,
                @RequestParam(defaultValue = "") String exportStatus,
                @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) Integer pageNumber, Model model) {
        String query = clean(q, 32, "订单号", true).toLowerCase(Locale.ROOT);
        Filter paymentFilter = FILTERS.stream().filter(option -> option.value().equals(status))
                .findFirst().orElse(FILTERS.get(0));
        Map<String, String> search = Map.of("q", query, "status", paymentFilter.value(),
                "exportStatus", exportedFilter(exportStatus) == null ? "" : exportStatus,
                "receiver", clean(receiver, 40, "收货人", true), "phone", clean(phone, 20, "手机号", true));
        int currentPage = showPage(model, page, pageNumber, store.countSearch(search));
        List<Order> pageOrders = store.search(search, PAGE_SIZE, (long) currentPage * PAGE_SIZE);
        model.addAttribute("orders", pageOrders);
        model.addAttribute("fullyRefundedOrderIds", store.fullyRefundedOrderIds(pageOrders));
        model.addAttribute("selling", catalog.product().selling());
        model.addAllAttributes(search);
        model.addAttribute("filters", FILTERS);
        model.addAttribute("paymentFilterLabel", paymentFilter.label());
        model.addAttribute("exportPreview", false);
        return "orders";
    }

    @GetMapping(value = "/admin/orders", params = "exportPreview")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    String previewExport(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                         @RequestParam(defaultValue = "") String exportStatus,
                         @RequestParam(defaultValue = "0") int page,
                         @RequestParam(required = false) Integer pageNumber,
                         HttpServletResponse response, Model model) {
        Boolean exported = exportedFilter(exportStatus);
        PaymentPeriod period = paymentPeriod(from, to);
        long total = store.countExportable(period.start(), period.end(), exported);
        int currentPage = showPage(model, page, pageNumber, total);
        List<Order> paid = store.previewExport(period.start(), period.end(), exported, PAGE_SIZE, (long) currentPage * PAGE_SIZE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        model.addAttribute("exportPreview", true);
        model.addAttribute("from", from);
        model.addAttribute("to", to);
        model.addAttribute("exportStatus", exported == null ? null : exportStatus);
        model.addAttribute("orders", paid);
        model.addAttribute("selling", catalog.product().selling());
        return "orders";
    }

    @PostMapping("/admin/sales")
    String sales(@RequestParam boolean selling, RedirectAttributes flash) {
        catalog.setSelling(selling);
        flash.addFlashAttribute("notice", selling ? "已恢复销售" : "已暂停销售");
        return "redirect:/admin/orders";
    }

    @GetMapping("/admin/orders/{id}")
    String order(@PathVariable String id, @RequestParam Map<String, String> navigation, Model model) {
        Order order = store.order(id, false);
        model.addAttribute("detail", orders.detail(order));
        model.addAttribute("order", order);
        List<String> filters = navigation.containsKey("exportPreview")
                ? List.of("exportPreview", "from", "to", "exportStatus", "page")
                : List.of("status", "q", "page", "receiver", "phone", "exportStatus");
        var orderList = UriComponentsBuilder.fromPath("/admin/orders");
        filters.stream().filter(navigation::containsKey).forEach(name -> orderList.queryParam(name, "{" + name + "}"));
        model.addAttribute("orderListUrl", orderList.encode().buildAndExpand(navigation).toUriString());
        return "order";
    }

    @PostMapping("/admin/orders/export")
    @Transactional
    ResponseEntity<?> export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                             @RequestParam(name = "orderIds", required = false) List<String> orderIds,
                             @RequestParam(required = false) String confirmedVersion) throws IOException {
        if (orderIds == null || orderIds.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "请至少勾选一笔订单。"));
        }
        Set<String> selected = Set.copyOf(orderIds);
        PaymentPeriod period = paymentPeriod(from, to);
        store.lockExportOrders(selected);
        List<Order> paid = store.paidForExport(period.start(), period.end(), selected);
        if (paid.size() != selected.size()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "所选订单有变化，请重新查询并核对。"));
        }
        List<String> alreadyExported = paid.stream().filter(order -> order.lastExportedAt() != null)
                .map(Order::id).toList();
        if (!alreadyExported.isEmpty()) {
            String version = exportVersion(paid);
            if (!version.equals(confirmedVersion)) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                        "message", "所选订单中有 " + alreadyExported.size() + " 笔已导出，请核对以下订单是否已发货。",
                        "exportedOrderIds", alreadyExported,
                        "confirmVersion", version));
            }
        }
        var file = new ByteArrayOutputStream();
        RecipientWorkbook.write(paid, file);
        store.markExported(selected);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("收货清单.xlsx", StandardCharsets.UTF_8).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(file.toByteArray());
    }

    private static Boolean exportedFilter(String status) {
        return switch (status) {
            case "exported" -> true;
            case "unexported" -> false;
            default -> null;
        };
    }

    private static int showPage(Model model, int page, Integer pageNumber, long total) {
        long requested = pageNumber == null ? page : (long) pageNumber - 1;
        if (requested < 0) {
            throw problem(HttpStatus.BAD_REQUEST, "页码无效");
        }
        long totalPages = total == 0 ? 0 : (total - 1) / PAGE_SIZE + 1;
        int currentPage = (int) Math.min(requested, Math.max(0, totalPages - 1));
        model.addAttribute("page", currentPage);
        model.addAttribute("totalPages", totalPages);
        model.addAttribute("totalOrders", total);
        return currentPage;
    }

    private static PaymentPeriod paymentPeriod(LocalDate from, LocalDate to) {
        if (from != null && to != null && to.isBefore(from)) {
            throw problem(HttpStatus.BAD_REQUEST, "结束日期不能早于开始日期");
        }
        Instant start = from == null ? null : from.atStartOfDay(SHOP_ZONE).toInstant();
        Instant end = to == null ? null : to.plusDays(1).atStartOfDay(SHOP_ZONE).toInstant();
        return new PaymentPeriod(start, end);
    }

    private static String exportVersion(List<Order> orders) {
        String version = orders.stream().map(order -> order.id() + ":" + order.lastExportedAt())
                .collect(Collectors.joining("\n"));
        return DigestUtils.md5DigestAsHex(version.getBytes(StandardCharsets.UTF_8));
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
