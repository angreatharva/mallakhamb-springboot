package com.mallakhamb.modules.walkin.web;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * What a workbook holds, as lines of text: its sheets in tab order, each sheet's frozen pane, column widths and
 * hidden columns, every cell with a value or a style (value, bold, size, number format, bottom border), and every
 * list validation per cell. Two workbooks with the same lines read and look the same, whatever their bytes (W7c:
 * POI against ExcelJS).
 */
public final class XlsxGeometry {

    private XlsxGeometry() {}

    public static List<String> of(byte[] xlsx) throws IOException {
        List<String> out = new ArrayList<>();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            out.add("creator " + wb.getProperties().getCoreProperties().getCreator());
            for (Sheet sheet : wb) {
                out.add("sheet " + sheet.getSheetName());
                var pane = sheet.getPaneInformation();
                out.add("frozen "
                        + (pane == null || !pane.isFreezePane()
                                ? "none"
                                : pane.getVerticalSplitPosition() + "," + pane.getHorizontalSplitPosition()));
                for (int c = 0; c < 26; c++) {
                    if (sheet.isColumnHidden(c)) {
                        out.add("col " + c + " hidden");
                    }
                }
                for (int c = 0; c < 8; c++) {
                    out.add("col " + c + " width "
                            + String.format(Locale.ROOT, "%.1f", sheet.getColumnWidth(c) / 256.0));
                }
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        String value = switch (cell.getCellType()) {
                            case STRING -> "'" + cell.getStringCellValue() + "'";
                            case NUMERIC -> String.valueOf(cell.getNumericCellValue());
                            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                            default -> "";
                        };
                        CellStyle s = cell.getCellStyle();
                        var font = ((XSSFCellStyle) s).getFont();
                        String look = (font.getBold() ? " bold" : "")
                                + (font.getFontHeightInPoints() != 11 ? " size" + font.getFontHeightInPoints() : "")
                                + ("General".equals(s.getDataFormatString()) ? "" : " fmt " + s.getDataFormatString())
                                + (s.getBorderBottom().getCode() == 0 ? "" : " border " + s.getBorderBottom());
                        if (!value.isEmpty() || !look.isEmpty()) {
                            out.add("cell " + cell.getAddress() + " " + value + look);
                        }
                    }
                }
                TreeSet<String> lists = new TreeSet<>();
                for (DataValidation v : sheet.getDataValidations()) {
                    String[] items = v.getValidationConstraint().getExplicitListValues();
                    String formula =
                            items == null ? v.getValidationConstraint().getFormula1() : String.join(",", items);
                    for (CellRangeAddress range : v.getRegions().getCellRangeAddresses()) {
                        for (int r = range.getFirstRow(); r <= range.getLastRow(); r++) {
                            for (int c = range.getFirstColumn(); c <= range.getLastColumn(); c++) {
                                lists.add(String.format(
                                        Locale.ROOT,
                                        "list %6s %s blank=%s",
                                        new CellAddress(r, c),
                                        formula,
                                        v.getEmptyCellAllowed()));
                            }
                        }
                    }
                }
                out.addAll(lists);
            }
        }
        return out;
    }
}
