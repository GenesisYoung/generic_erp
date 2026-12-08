package com.gsgd.generic_erp.service.purchase.quotation;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.BomDifference;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.FeeAmount;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Item;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderLine;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderSummary;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Plan;
import com.gsgd.generic_erp.dto.purchase.QuotationViews;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.SupplierPrice;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.UnitCalc;

/**
 * Writes a quotation plan as an .xlsx workbook in the reader's language.
 * Sheet 1: order information, order lines, product materials, packaging
 * materials, subtotals, fees, profit and totals (with any warnings). Sheet 2:
 * every supplier price that was compared, the chosen one marked.
 */
public final class QuotationExcelExporter {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private QuotationExcelExporter() {
    }

    /** File name without characters that break a download header or a file system. */
    public static String fileName(Plan plan, Locale locale) {
        String no = plan.order().orderNo() == null ? "" : plan.order().orderNo().replaceAll("[\\\\/:*?\"<>|\\s]", "_");
        return I18n.t(locale, "quotation.excel.fileName", no) + ".xlsx";
    }

    public static byte[] write(Plan plan, Locale locale) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles st = new Styles(wb);
            wb.setForceFormulaRecalculation(true);
            quotationSheet(wb.createSheet(sheetName(I18n.t(locale, "quotation.excel.sheetQuotation"))), plan,
                    locale, st);
            supplierSheet(wb.createSheet(sheetName(I18n.t(locale, "quotation.excel.sheetSuppliers"))), plan,
                    locale, st);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sheetName(String s) {
        String clean = s.replaceAll("[\\\\/?*\\[\\]:]", " ");
        return clean.length() > 31 ? clean.substring(0, 31) : clean;
    }

    private static final String[] ITEM_HEADERS = { "no", "product", "bom", "level", "materialCode", "materialName",
            "spec", "unit", "qtyPerUnit", "orderQty", "totalQty", "supplier", "unitPrice", "unitTotalPrice",
            "amount", "cheapest",
            "basePrice", "priceCheck", "priceSource", "lastPurchaseDate" };

    private static void quotationSheet(Sheet sh, Plan plan, Locale locale, Styles st) {
        int r = 0;
        OrderSummary o = plan.order();
        Row title = sh.createRow(r++);
        text(title, 0, I18n.t(locale, "quotation.excel.title", nv(o.orderNo())), st.title);
        sh.addMergedRegion(new CellRangeAddress(0, 0, 0, 8));
        r++;

        r = section(sh, r, I18n.t(locale, "quotation.excel.orderInfo"), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.orderNo"), o.orderNo(), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.customer"), join(o.customerCode(), o.customerName()), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.orderDate"), date(o.orderDate()), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.deliveryDate"), date(o.deliveryDate()), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.planNo"), join(o.planNo(), date(o.planDate())), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.bomStatus"), I18n.t(locale, "quotation.bom." + o.bomStatus()), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.bomSource"), I18n.t(locale, "quotation.bomSource."
                + (plan.bomSource() == null ? QuotationViews.BOM_SOURCE_ORDER : plan.bomSource())), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.currency"),
                plan.currency() == null ? "" : plan.currency(), st);
        r = pair(sh, r, I18n.t(locale, "quotation.excel.generatedAt"),
                plan.generatedAt() == null ? "" : plan.generatedAt().format(DATE_TIME), st);
        if (plan.missingPriceCount() > 0) {
            // Lines without any price count as 0: say so where nobody can miss it.
            Row inc = sh.createRow(r++);
            text(inc, 0, I18n.t(locale, "quotation.excel.incomplete", String.valueOf(plan.missingPriceCount())),
                    st.alert);
            sh.addMergedRegion(new CellRangeAddress(inc.getRowNum(), inc.getRowNum(), 0, 8));
        }
        r++;

        r = section(sh, r, I18n.t(locale, "quotation.excel.orderLines"), st);
        String[] lineHeaders = { "productCode", "productName", "spec", "qty", "unit", "productBom", "packagingBom",
                "lineMaterialCost", "lineTotal", "lineUnitPrice" };
        Row h = sh.createRow(r++);
        for (int c = 0; c < lineHeaders.length; c++) {
            text(h, c, I18n.t(locale, "quotation.excel.col." + lineHeaders[c]), st.header);
        }
        for (OrderLine l : plan.lines()) {
            Row row = sh.createRow(r++);
            text(row, 0, l.productCode(), st.cell);
            text(row, 1, l.productName(), st.cell);
            text(row, 2, l.spec(), st.cell);
            num(row, 3, l.qty(), st.qty);
            text(row, 4, l.unit(), st.cell);
            text(row, 5, l.productBomCode(), st.cell);
            text(row, 6, l.packagingBomCode(), st.cell);
            num(row, 7, l.materialCost(), st.money);
            num(row, 8, l.totalPrice(), st.money);
            num(row, 9, l.unitPrice(), st.price);
        }
        r++;

        BigDecimal productionQty = productionQty(plan);
        r = items(sh, r, I18n.t(locale, "quotation.excel.productMaterials"), plan.productItems(),
                I18n.t(locale, "quotation.excel.productSubtotal"), plan.productMaterialCost(),
                I18n.t(locale, "quotation.excel.productUnitCost"), productionQty, plan.lines(), locale, st);
        r++;
        r = items(sh, r, I18n.t(locale, "quotation.excel.packagingMaterials"), plan.packagingItems(),
                I18n.t(locale, "quotation.excel.packagingSubtotal"), plan.packagingMaterialCost(),
                I18n.t(locale, "quotation.excel.packagingUnitCost"), productionQty, plan.lines(), locale, st);
        r++;

        // The calculation per finished product: every base amount is per unit.
        String[] feeHeaders = { "item", "base", "rate", "baseAmount", "amount" };
        for (UnitCalc u : plan.units()) {
            r = section(sh, r, I18n.t(locale, "quotation.excel.calculationPerUnit", nv(u.productCode()),
                    u.qty() == null ? "" : u.qty().stripTrailingZeros().toPlainString()), st);
            Row fh = sh.createRow(r++);
            for (int c = 0; c < feeHeaders.length; c++) {
                text(fh, c, I18n.t(locale, "quotation.excel.col." + feeHeaders[c]), st.header);
            }
            r = unitRow(sh, r, I18n.t(locale, "quotation.excel.productUnitCost"), u.productUnitCost(), st, false);
            r = unitRow(sh, r, I18n.t(locale, "quotation.excel.packagingUnitCost"), u.packagingUnitCost(), st,
                    false);
            r = unitRow(sh, r, I18n.t(locale, "quotation.excel.bomUnitCost"), u.bomUnitCost(), st, true);
            List<FeeAmount> afterProfit = new ArrayList<>();
            for (FeeAmount f : u.fees()) {
                if ("PRICE".equals(f.base())) {
                    afterProfit.add(f);
                } else {
                    r = feeRow(sh, r, f, locale, st);
                }
            }
            r = unitRow(sh, r, I18n.t(locale, "quotation.excel.costBeforeProfit"), u.costBeforeProfit(), st, true);
            Row pr = sh.createRow(r++);
            text(pr, 0, I18n.t(locale, u.marginOverridden() ? "quotation.excel.profitManual" : "quotation.excel.profit",
                    u.marginTierMin() == null ? "" : u.marginTierMin().toPlainString()), st.cell);
            text(pr, 1, I18n.t(locale, "quotation.base.MATERIAL"), st.cell);
            pct(pr, 2, u.marginRate(), st);
            num(pr, 3, u.bomUnitCost(), st.price);
            num(pr, 4, u.profit(), st.price);
            for (FeeAmount f : afterProfit) {
                r = feeRow(sh, r, f, locale, st);
            }
            r = unitRow(sh, r, I18n.t(locale, "quotation.excel.unitPriceOfProduct"), u.unitPrice(), st, true);
            r = amountRow(sh, r, I18n.t(locale, "quotation.excel.lineTotal"), u.totalPrice(), st, false);
            r++;
        }
        r = section(sh, r, I18n.t(locale, "quotation.excel.calculation"), st);
        r = amountRow(sh, r, I18n.t(locale, "quotation.excel.materialCost"), plan.materialCost(), st, false);
        r = amountRow(sh, r, I18n.t(locale, "quotation.excel.total"), plan.totalPrice(), st, true);
        if (plan.unitPrice() != null) {
            Row ur = sh.createRow(r++);
            text(ur, 0, I18n.t(locale, "quotation.excel.unitPrice"), st.bold);
            num(ur, 4, plan.unitPrice(), st.price);
        }

        if (!plan.warnings().isEmpty()) {
            r++;
            r = section(sh, r, I18n.t(locale, "quotation.excel.warnings"), st);
            for (String w : plan.warnings()) {
                text(sh.createRow(r++), 0, w, st.cell);
            }
        }

        if (plan.bomDifferences() != null && !plan.bomDifferences().isEmpty()) {
            r++;
            r = bomDifferences(sh, r, plan.bomDifferences(), locale, st);
        }

        int[] widths = { 8, 16, 16, 8, 16, 24, 36, 8, 12, 12, 12, 26, 12, 14, 14, 12, 12, 12, 14, 12 };
        for (int c = 0; c < widths.length; c++) {
            sh.setColumnWidth(c, widths[c] * 256);
        }
        sh.createFreezePane(0, 1);
    }

    private static final String[] DIFF_HEADERS = { "no", "product", "diffType", "materialCode", "materialName",
        "spec", "orderBomQty", "standardBomQty" };

    /** Parts where the order BOM and the standard BOM (产品资料 > 产品BOM) differ, quantities per unit. */
    private static int bomDifferences(Sheet sh, int r, List<BomDifference> diffs, Locale locale, Styles st) {
        r = section(sh, r, I18n.t(locale, "quotation.excel.bomDifferences"), st);
        Row h = sh.createRow(r++);
        for (int c = 0; c < DIFF_HEADERS.length; c++) {
            text(h, c, I18n.t(locale, "quotation.excel.col." + DIFF_HEADERS[c]), st.header);
        }
        int n = 1;
        for (BomDifference d : diffs) {
            Row row = sh.createRow(r++);
            num(row, 0, BigDecimal.valueOf(n++), st.cell);
            text(row, 1, d.productCode(), st.cell);
            text(row, 2, I18n.t(locale, "quotation.diff." + d.type()), st.warn);
            text(row, 3, d.materialCode(), st.cell);
            text(row, 4, d.materialName(), st.cell);
            text(row, 5, d.spec(), st.cell);
            num(row, 6, d.orderQtyPerUnit(), st.qty);
            num(row, 7, d.standardQtyPerUnit(), st.qty);
        }
        return r;
    }

    /** Total production quantity: all order line quantities (the order total when no line has one). */
    static BigDecimal productionQty(Plan plan) {
        BigDecimal sum = BigDecimal.ZERO;
        boolean any = false;
        for (OrderLine l : plan.lines()) {
            if (l.qty() != null) {
                sum = sum.add(l.qty());
                any = true;
            }
        }
        return any ? sum : plan.order().totalQty();
    }

    /**
     * One material section. Total qty = usage per product x order qty and
     * amount = total qty x unit price are written as formulas, so the usage
     * visibly drives the cost; the subtotal is their sum and the unit cost
     * row = subtotal / total production quantity.
     */
    private static int items(Sheet sh, int r, String title, List<Item> items, String subtotalLabel,
            BigDecimal subtotal, String unitCostLabel, BigDecimal productionQty, List<OrderLine> lines,
            Locale locale, Styles st) {
        r = section(sh, r, title, st);
        Row h = sh.createRow(r++);
        for (int c = 0; c < ITEM_HEADERS.length; c++) {
            text(h, c, I18n.t(locale, "quotation.excel.col." + ITEM_HEADERS[c]), st.header);
        }
        int n = 1;
        int first = r;
        for (Item i : items) {
            int excelRow = r + 1;
            Row row = sh.createRow(r++);
            num(row, 0, BigDecimal.valueOf(n++), st.cell);
            text(row, 1, i.productCode(), st.cell);
            text(row, 2, i.bomCode(), st.cell);
            if (i.level() != null) {
                num(row, 3, BigDecimal.valueOf(i.level()), st.cell);
            } else {
                text(row, 3, "", st.cell);
            }
            boolean noPrice = i.unitPrice() == null;
            text(row, 4, i.materialCode(), noPrice ? st.missing : st.cell);
            boolean processing = QuotationViews.ITEM_PROCESSING.equals(i.itemType());
            text(row, 5, processing ? join(i.materialName(), I18n.t(locale, "quotation.excel.processingFee"))
                    : i.materialName(), noPrice ? st.missing : st.cell);
            text(row, 6, i.spec(), st.cell);
            text(row, 7, i.unit(), st.cell);
            num(row, 8, i.qtyPerUnit(), st.qty);
            num(row, 9, i.orderQty(), st.qty);
            formula(row, 10, "I" + excelRow + "*J" + excelRow, i.totalQty(), st.qty);
            text(row, 11, join(i.selectedSupplierCode(), i.selectedSupplierName()), st.cell);
            if (noPrice) {
                text(row, 12, I18n.t(locale, "quotation.excel.noPrice"), st.missing);
            } else {
                num(row, 12, i.unitPrice(), st.price);
            }
            formula(row, 13, "M" + excelRow + "*I" + excelRow, i.unitTotalPrice(), st.price);
            formula(row, 14, "K" + excelRow + "*M" + excelRow, i.amount(), st.money);
            num(row, 15, i.cheapestPrice(), st.price);
            num(row, 16, i.basePrice(), st.price);
            boolean bad = !"OK".equals(i.priceCheck()) && !"NO_BASE".equals(i.priceCheck());
            text(row, 17, I18n.t(locale, "quotation.check." + i.priceCheck()), bad ? st.warn : st.cell);
            text(row, 18, i.priceSource() == null ? "" : I18n.t(locale, "quotation.source." + i.priceSource()),
                    st.cell);
            text(row, 19, date(i.lastPurchaseDate()), st.cell);
        }
        if (items.isEmpty()) {
            text(sh.createRow(r++), 0, I18n.t(locale, "quotation.excel.none"), st.cell);
        }
        int last = r;
        // Component cost per unit = sum of the unit total prices, per finished product (order line).
        for (OrderLine l : lines) {
            BigDecimal value = BigDecimal.ZERO;
            boolean any = false;
            for (Item i : items) {
                if (java.util.Objects.equals(i.lineId(), l.lineId()) && i.unitTotalPrice() != null) {
                    value = value.add(i.unitTotalPrice());
                    any = true;
                }
            }
            if (!any) {
                continue;
            }
            Row c = sh.createRow(r++);
            text(c, 11, I18n.t(locale, "quotation.excel.componentUnitCost", nv(l.productCode())), st.bold);
            formula(c, 13, "SUMIF(B" + (first + 1) + ":B" + last + ",\"" + nv(l.productCode()).replace("\"", "\"\"")
                    + "\",N" + (first + 1) + ":N" + last + ")", value, st.priceBold);
        }
        int subtotalRow = r + 1;
        Row s = sh.createRow(r++);
        text(s, 13, subtotalLabel, st.bold);
        if (items.isEmpty()) {
            num(s, 14, subtotal, st.moneyBold);
        } else {
            formula(s, 14, "SUM(O" + (first + 1) + ":O" + last + ")", subtotal, st.moneyBold);
        }
        Row u = sh.createRow(r++);
        text(u, 9, I18n.t(locale, "quotation.excel.productionQty"), st.bold);
        num(u, 10, productionQty, st.qty);
        text(u, 13, unitCostLabel, st.bold);
        if (productionQty != null && productionQty.signum() > 0) {
            formula(u, 14, "O" + subtotalRow + "/K" + (subtotalRow + 1),
                    subtotal.divide(productionQty, 4, java.math.RoundingMode.HALF_UP), st.price);
        } else {
            text(u, 14, "", st.cell);
        }
        return r;
    }

    private static void supplierSheet(Sheet sh, Plan plan, Locale locale, Styles st) {
        String[] headers = { "kind", "materialCode", "materialName", "supplierCode", "supplierName", "price",
                "taxRate", "currency", "validFrom", "validTo", "selected", "priceSource", "lastPurchaseDate",
                "poNo" };
        Row h = sh.createRow(0);
        for (int c = 0; c < headers.length; c++) {
            text(h, c, I18n.t(locale, "quotation.excel.col." + headers[c]), st.header);
        }
        int r = 1;
        List<Item> all = new ArrayList<>(plan.productItems());
        all.addAll(plan.packagingItems());
        java.util.Set<String> done = new java.util.HashSet<>();
        for (Item i : all) {
            if (!done.add(i.kind() + "|" + i.materialCode())) {
                continue;
            }
            if (i.suppliers().isEmpty()) {
                Row row = sh.createRow(r++);
                text(row, 0, I18n.t(locale, "quotation.kind." + i.kind()), st.cell);
                text(row, 1, i.materialCode(), st.cell);
                text(row, 2, i.materialName(), st.cell);
                text(row, 3, I18n.t(locale, "quotation.check.NO_PRICE"), st.warn);
                continue;
            }
            for (SupplierPrice p : i.suppliers()) {
                Row row = sh.createRow(r++);
                text(row, 0, I18n.t(locale, "quotation.kind." + i.kind()), st.cell);
                text(row, 1, i.materialCode(), st.cell);
                text(row, 2, i.materialName(), st.cell);
                text(row, 3, p.supplierCode(), st.cell);
                text(row, 4, p.supplierName(), st.cell);
                num(row, 5, p.price(), st.price);
                num(row, 6, p.taxRate(), st.qty);
                text(row, 7, p.currency(), st.cell);
                text(row, 8, date(p.validFrom()), st.cell);
                text(row, 9, date(p.validTo()), st.cell);
                text(row, 10, p.key() != null && p.key().equals(i.selectedKey()) ? "✓" : "", st.cell);
                text(row, 11, p.source() == null ? "" : I18n.t(locale, "quotation.source." + p.source()), st.cell);
                text(row, 12, date(p.purchaseDate()), st.cell);
                text(row, 13, p.poNo(), st.cell);
            }
        }
        int[] widths = { 10, 16, 28, 14, 28, 12, 10, 8, 12, 12, 8, 14, 12, 14 };
        for (int c = 0; c < widths.length; c++) {
            sh.setColumnWidth(c, widths[c] * 256);
        }
        sh.createFreezePane(0, 1);
    }

    /** One fee of a per-unit calculation (4 decimals). */
    private static int feeRow(Sheet sh, int r, FeeAmount f, Locale locale, Styles st) {
        Row row = sh.createRow(r++);
        text(row, 0, I18n.t(locale, "quotation.fee." + f.code()), st.cell);
        text(row, 1, I18n.t(locale, "quotation.base." + f.base()), st.cell);
        if ("FIXED".equals(f.base())) {
            num(row, 2, f.ratePercent(), st.price);
        } else {
            pct(row, 2, f.ratePercent(), st);
        }
        num(row, 3, f.baseAmount(), st.price);
        num(row, 4, f.amount(), st.price);
        return r;
    }

    private static int unitRow(Sheet sh, int r, String label, BigDecimal amount, Styles st, boolean bold) {
        Row row = sh.createRow(r++);
        text(row, 0, label, bold ? st.bold : st.cell);
        num(row, 4, amount, bold ? st.priceBold : st.price);
        return r;
    }

    private static int amountRow(Sheet sh, int r, String label, BigDecimal amount, Styles st, boolean bold) {
        Row row = sh.createRow(r++);
        text(row, 0, label, bold ? st.bold : st.cell);
        num(row, 4, amount, bold ? st.moneyBold : st.money);
        return r;
    }

    private static int section(Sheet sh, int r, String title, Styles st) {
        text(sh.createRow(r), 0, title, st.section);
        return r + 1;
    }

    private static int pair(Sheet sh, int r, String label, String value, Styles st) {
        Row row = sh.createRow(r);
        text(row, 0, label, st.bold);
        text(row, 1, value, st.plain);
        sh.addMergedRegion(new CellRangeAddress(r, r, 1, 5));
        return r + 1;
    }

    private static void text(Row row, int col, String value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(value == null ? "" : value);
        c.setCellStyle(style);
    }

    /** A formula with its result already filled in (shown even before Excel recalculates). */
    private static void formula(Row row, int col, String f, BigDecimal value, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellFormula(f);
        c.setCellValue(value == null ? 0 : value.doubleValue());
        c.setCellStyle(style);
    }

    private static void num(Row row, int col, BigDecimal value, CellStyle style) {
        Cell c = row.createCell(col);
        if (value != null) {
            c.setCellValue(value.doubleValue());
        }
        c.setCellStyle(style);
    }

    /** Rates are kept as percent (2.5) and written as a fraction (0.025) with a % format. */
    private static void pct(Row row, int col, BigDecimal ratePercent, Styles st) {
        num(row, col, ratePercent == null ? null : ratePercent.movePointLeft(2), st.percent);
    }

    private static String date(LocalDate d) {
        return d == null ? "" : d.format(DATE);
    }

    private static String join(String a, String b) {
        if (a == null || a.isBlank()) {
            return nv(b);
        }
        return b == null || b.isBlank() ? a : a + " " + b;
    }

    private static String nv(String s) {
        return s == null ? "" : s;
    }

    private static final class Styles {
        final CellStyle title;
        final CellStyle section;
        final CellStyle header;
        final CellStyle cell;
        final CellStyle plain;
        final CellStyle bold;
        final CellStyle warn;
        final CellStyle missing;
        final CellStyle alert;
        final CellStyle qty;
        final CellStyle price;
        final CellStyle priceBold;
        final CellStyle money;
        final CellStyle moneyBold;
        final CellStyle percent;

        Styles(XSSFWorkbook wb) {
            Font titleFont = wb.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 14);
            Font boldFont = wb.createFont();
            boldFont.setBold(true);
            Font redFont = wb.createFont();
            redFont.setColor(IndexedColors.RED.getIndex());

            title = wb.createCellStyle();
            title.setFont(titleFont);
            section = wb.createCellStyle();
            section.setFont(boldFont);
            plain = wb.createCellStyle();
            bold = bordered(wb);
            bold.setFont(boldFont);
            header = bordered(wb);
            header.setFont(boldFont);
            header.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            header.setWrapText(true);
            cell = bordered(wb);
            warn = bordered(wb);
            warn.setFont(redFont);
            missing = bordered(wb);
            missing.setFont(redFont);
            missing.setFillForegroundColor(IndexedColors.ROSE.getIndex());
            missing.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Font alertFont = wb.createFont();
            alertFont.setBold(true);
            alertFont.setColor(IndexedColors.RED.getIndex());
            alertFont.setFontHeightInPoints((short) 12);
            alert = wb.createCellStyle();
            alert.setFont(alertFont);
            qty = numeric(wb, "#,##0.####");
            price = numeric(wb, "#,##0.0000##");
            priceBold = numeric(wb, "#,##0.0000##");
            priceBold.setFont(boldFont);
            money = numeric(wb, "#,##0.00");
            moneyBold = numeric(wb, "#,##0.00");
            moneyBold.setFont(boldFont);
            percent = numeric(wb, "0.00%");
        }

        private static CellStyle bordered(XSSFWorkbook wb) {
            CellStyle s = wb.createCellStyle();
            s.setBorderBottom(BorderStyle.THIN);
            s.setBorderTop(BorderStyle.THIN);
            s.setBorderLeft(BorderStyle.THIN);
            s.setBorderRight(BorderStyle.THIN);
            return s;
        }

        private static CellStyle numeric(XSSFWorkbook wb, String format) {
            CellStyle s = bordered(wb);
            s.setDataFormat(wb.createDataFormat().getFormat(format));
            return s;
        }
    }
}
