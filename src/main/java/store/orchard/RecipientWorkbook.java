package store.orchard;

import static store.orchard.ShopModel.Order;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

final class RecipientWorkbook {
    static void write(List<Order> orders, OutputStream output) throws IOException {
        try (var book = new SXSSFWorkbook()) {
            var sheet = book.createSheet("收货清单");
            var header = sheet.createRow(0);
            var headings = List.of("订单号", "每箱重量", "箱数", "收货人", "手机号", "完整地址");
            int[] characterWidths = {36, 16, 10, 18, 19, 64};
            for (int i = 0; i < headings.size(); i++) {
                header.createCell(i).setCellValue(headings.get(i));
                sheet.setColumnWidth(i, characterWidths[i] * 256);
            }
            sheet.createFreezePane(0, 1);
            int rowIndex = 1;
            for (Order order : orders) {
                var row = sheet.createRow(rowIndex++);
                var recipient = order.recipient();
                row.createCell(0).setCellValue(order.id());
                row.createCell(1).setCellValue(order.skuName());
                row.createCell(2).setCellValue(order.quantity());
                row.createCell(3).setCellValue(recipient.name());
                row.createCell(4).setCellValue(recipient.phone());
                row.createCell(5).setCellValue(recipient.fullAddress());
            }
            book.write(output);
        }
    }

    private RecipientWorkbook() {}
}
