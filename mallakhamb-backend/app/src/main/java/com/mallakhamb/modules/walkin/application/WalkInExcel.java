package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * services/walk-in/excel.service.js with utils/walk-in/excel-layout.util.js: the template the desk hands out, and
 * the reader for a filled one. Reading never creates anything: the coach's details and the player rows, with an error
 * per bad cell. ExcelJS's reading is kept: a number in a date format is a date (midnight UTC), a formula gives its
 * result, rich text its words.
 */
@Component
public class WalkInExcel {

    static final String TEMPLATE_VERSION = "MKXL1";
    private static final int MAX_ROWS = 200;
    private static final int TEMPLATE_ROWS = 60;
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String VERSION_CELL = "Z1";
    private static final int VERSION_COL = 25;
    private static final String[][] COACH_FIELDS = {
        {"firstName", "Coach first name"},
        {"lastName", "Coach last name"},
        {"email", "Coach email"},
        {"phone", "Coach phone"},
        {"teamName", "Team name"}
    };
    private static final Set<String> YES = Set.of("yes", "y", "1", "true", "x");
    private static final Set<String> NO = Set.of("", "no", "n", "0", "false", "-");

    private final RulebookRegistry rulebooks;
    private final Clock clock;

    WalkInExcel(RulebookRegistry rulebooks, Clock clock) {
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    /** One Players column: key, header, width, and the apparatus it ticks (or null). */
    record Column(
            String key, String header, int width, @Nullable String apparatus) {}

    /** {@code PLAYER_COLUMNS}: the five fixed columns, then one per apparatus ("Pole (Yes / No)"). */
    static List<Column> columns(Rulebook r) {
        List<Column> out = new ArrayList<>(List.of(
                new Column("firstName", "First name", 20, null),
                new Column("lastName", "Last name", 20, null),
                new Column("dateOfBirth", "Date of birth (DD-MM-YYYY)", 26, null),
                new Column("gender", "Gender (Male / Female)", 22, null),
                new Column("ageGroup", "Age group (optional)", 20, null)));
        r.apparatus()
                .all()
                .forEach(a -> out.add(new Column(
                        "app:" + a.wire(), a.wire().replaceAll(" Mallakhamb$", "") + " (Yes / No)", 16, a.wire())));
        return out;
    }

    /** {@code AGE_GROUP_CHOICES}: every group the COP runs, boys' then girls', once each. */
    static List<String> ageGroupChoices(Rulebook r) {
        Set<String> out = new LinkedHashSet<>();
        for (Gender g : List.of(Gender.MALE, Gender.FEMALE)) {
            r.ageGroups().byGender().getOrDefault(g, List.of()).forEach(a -> out.add(a.wire()));
        }
        return new ArrayList<>(out);
    }

    // ---- the template

    /** {@code template()}: the blank template, as .xlsx bytes. */
    public byte[] template() {
        Rulebook r = rulebooks.current();
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            var props = wb.getProperties().getCoreProperties();
            props.setCreator("Mallakhamb India walk-in desk");
            props.setCreated(Optional.of(Date.from(clock.instant())));
            Font bold = wb.createFont();
            bold.setBold(true);
            CellStyle boldStyle = wb.createCellStyle();
            boldStyle.setFont(bold);

            // the Coach sheet comes first in the tab bar: fill it first
            Sheet coach = wb.createSheet("Coach");
            Sheet players = wb.createSheet("Players");
            Sheet help = wb.createSheet("Read me");

            List<Column> cols = columns(r);
            players.createFreezePane(0, 1);
            Row head = players.createRow(0);
            for (int i = 0; i < cols.size(); i++) {
                players.setColumnWidth(i, cols.get(i).width() * 256);
                Cell c = head.createCell(i);
                c.setCellValue(cols.get(i).header());
                c.setCellStyle(boldStyle);
            }
            Cell version = head.createCell(VERSION_COL);
            version.setCellValue(TEMPLATE_VERSION);
            version.setCellStyle(boldStyle);
            players.setColumnHidden(VERSION_COL, true);
            CellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("dd-mm-yyyy"));
            List<String> groups = new ArrayList<>();
            ageGroupChoices(r).forEach(g -> groups.add(Eligibility.ageGroupLabel(g, null)));
            DataValidationHelper dv = players.getDataValidationHelper();
            for (int i = 0; i < cols.size(); i++) {
                Column col = cols.get(i);
                String[] list = col.key().equals("gender")
                        ? new String[] {"Male", "Female"}
                        : col.key().equals("ageGroup")
                                ? groups.toArray(String[]::new)
                                : col.apparatus() != null ? new String[] {"Yes", "No"} : null;
                if (list != null) {
                    var v = dv.createValidation(
                            dv.createExplicitListConstraint(list), new CellRangeAddressList(1, TEMPLATE_ROWS, i, i));
                    v.setEmptyCellAllowed(true);
                    v.setShowErrorBox(false);
                    players.addValidationData(v);
                }
                if (col.key().equals("dateOfBirth")) {
                    for (int row = 1; row <= TEMPLATE_ROWS; row++) {
                        Row rr = players.getRow(row) == null ? players.createRow(row) : players.getRow(row);
                        rr.createCell(i).setCellStyle(dateStyle);
                    }
                }
            }

            coach.setColumnWidth(0, 22 * 256);
            coach.setColumnWidth(1, 40 * 256);
            CellStyle line = wb.createCellStyle();
            line.setBorderBottom(BorderStyle.THIN);
            for (int i = 0; i < COACH_FIELDS.length; i++) {
                Row row = coach.createRow(i);
                Cell label = row.createCell(0);
                label.setCellValue(COACH_FIELDS[i][1]);
                label.setCellStyle(boldStyle);
                row.createCell(1).setCellStyle(line);
            }
            coach.getRow(0).createCell(VERSION_COL).setCellValue(TEMPLATE_VERSION);
            coach.setColumnHidden(VERSION_COL, true);

            help.setColumnWidth(0, 110 * 256);
            String[] lines = {
                "Mallakhamb walk-in registration - Excel template",
                "",
                "One coach per file. Fill the Coach sheet, then one player per row on the Players sheet.",
                "Names in English letters (A-Z). Capitals are fine; the desk tidies them.",
                "Date of birth as DD-MM-YYYY (for example 05-08-2014).",
                "Gender: Male or Female. Age group may be left empty - the desk picks the youngest group the player"
                        + " fits.",
                "Age is counted on 31 December of the competition year (COP 1.8.3.2). A player may play up, never down.",
                "Apparatus: Yes for each one the player enters.",
                "Do NOT write any password in this file. The coach types passwords at the desk.",
                "Players get no email: each gets a Player ID and starts with the coach's default player password.",
                "At most " + MAX_ROWS + " players per file."
            };
            for (int i = 0; i < lines.length; i++) {
                help.createRow(i).createCell(0).setCellValue(lines[i]);
            }
            Font title = wb.createFont();
            title.setBold(true);
            title.setFontHeightInPoints((short) 14);
            CellStyle titleStyle = wb.createCellStyle();
            titleStyle.setFont(title);
            help.getRow(0).getCell(0).setCellStyle(titleStyle);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- reading

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static final Pattern BRACKETS = Pattern.compile("\\[[^\\]]*]");
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"");
    private static final Pattern DATE_CHARS = Pattern.compile("[ymdhMsb]+");

    /** ExcelJS's {@code isDateFmt}: date letters outside brackets and quotes. */
    static boolean isDateFormat(@Nullable String fmt) {
        if (fmt == null || fmt.isEmpty()) {
            return false;
        }
        String f = QUOTED.matcher(BRACKETS.matcher(fmt).replaceAll("")).replaceAll("");
        return DATE_CHARS.matcher(f).find();
    }

    /** ExcelJS's {@code excelToDate}: a serial day number as a JS Date (1900 system). */
    private static Date excelDate(double serial) {
        return new Date(Math.round((serial - 25569) * 24 * 3600 * 1000));
    }

    /** {@code cellText(cell)}: plain text (trimmed) or a Date. */
    static Object cellText(@Nullable Cell cell) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
        return switch (type) {
            case NUMERIC -> {
                double v = cell.getNumericCellValue();
                // shortcut: ExcelJS turns a formula's numeric result into a Date only by its own rules; read here as
                // a plain cell (date format → date); no template formula gives a number
                yield isDateFormat(cell.getCellStyle().getDataFormatString())
                        ? excelDate(v)
                        : JsStrings.trim(JsNumber.toString(v));
            }
            case STRING -> JsStrings.trim(cell.getStringCellValue());
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            default -> ""; // blank, or an error value ({ error }: not text in cellText)
        };
    }

    private static String pad(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    private static final Pattern DMY = Pattern.compile("^(\\d{1,2})[-/.](\\d{1,2})[-/.](\\d{4})$");
    private static final Pattern YMD = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$");

    /** {@code isoDate(value)}: a date cell, or DD-MM-YYYY / DD/MM/YYYY / YYYY-MM-DD text, as YYYY-MM-DD, or null. */
    static @Nullable String isoDate(@Nullable Object value) {
        if (value instanceof Date d) {
            ZonedDateTime z = Instant.ofEpochMilli(d.getTime()).atZone(ZoneOffset.UTC);
            return z.getYear() + "-" + pad(z.getMonthValue()) + "-" + pad(z.getDayOfMonth());
        }
        String text = JsStrings.trim(str(value));
        int y;
        int mo;
        int d;
        Matcher m = DMY.matcher(text);
        if (m.matches()) {
            d = Integer.parseInt(m.group(1));
            mo = Integer.parseInt(m.group(2));
            y = Integer.parseInt(m.group(3));
        } else if ((m = YMD.matcher(text)).matches()) {
            y = Integer.parseInt(m.group(1));
            mo = Integer.parseInt(m.group(2));
            d = Integer.parseInt(m.group(3));
        } else {
            return null;
        }
        // Date.UTC: a year below 100 is 19xx, and a day or month out of range rolls over; either way no round trip
        if (y < 100
                || mo < 1
                || mo > 12
                || d < 1
                || d > java.time.YearMonth.of(y, mo).lengthOfMonth()) {
            return null;
        }
        return y + "-" + pad(mo) + "-" + pad(d);
    }

    private static @Nullable String genderOf(@Nullable Object text) {
        String t = JsStrings.trim(str(text)).toLowerCase(Locale.ROOT);
        if (List.of("male", "m", "boy", "boys").contains(t)) {
            return "Male";
        }
        if (List.of("female", "f", "girl", "girls").contains(t)) {
            return "Female";
        }
        return null;
    }

    /** Marks {@code ageGroupFromLabel}'s "anything else" (JS undefined), apart from '' (null). */
    private static final String NOT_A_GROUP = "\u0000";

    /** {@code ageGroupFromLabel(text)}: "Under 12" / "under12" → 'Under12'; '' → null; else {@link #NOT_A_GROUP}. */
    static @Nullable String ageGroupFromLabel(Rulebook r, @Nullable Object text) {
        String t = str(text).replaceAll(WalkInDesk.JS_SPACE, "").toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return null;
        }
        for (String g : ageGroupChoices(r)) {
            if (g.toLowerCase(Locale.ROOT).equals(t)
                    || Eligibility.ageGroupLabel(g, null)
                            .replaceAll(WalkInDesk.JS_SPACE, "")
                            .toLowerCase(Locale.ROOT)
                            .equals(t)) {
                return g;
            }
        }
        return NOT_A_GROUP;
    }

    /** {@code String(v || '')} for a cell's text (a Date is truthy). */
    private static String str(@Nullable Object v) {
        return v == null ? "" : v.toString();
    }

    private static @Nullable Sheet sheet(Workbook wb, String name) {
        for (Sheet s : wb) {
            if (s.getSheetName().equals(name)) {
                return s;
            }
        }
        return null;
    }

    private static @Nullable Cell cell(Sheet s, int row, int col) {
        Row r = s.getRow(row);
        return r == null ? null : r.getCell(col);
    }

    /** {@code parse(buffer)}: {@code { coach, rows, errors }}. */
    public Map<String, Object> parse(byte @Nullable [] buffer) {
        if (buffer == null || buffer.length == 0) {
            throw invalid("Choose the filled Excel file");
        }
        if (buffer.length > MAX_BYTES) {
            throw invalid("The Excel file is larger than 1 MB");
        }
        // .xlsx is a zip ("PK"); an old .xls, a CSV or a password-protected workbook is not
        if (buffer[0] != 0x50 || buffer.length < 2 || buffer[1] != 0x4b) {
            throw invalid("This is not an .xlsx file. Use the Excel template from the desk, and do not protect it with"
                    + " a password.");
        }
        Rulebook r = rulebooks.current();
        try (Workbook wb = open(buffer)) {
            Sheet coachSheet = sheet(wb, "Coach");
            Sheet players = sheet(wb, "Players");
            if (players == null || coachSheet == null) {
                throw invalid("This is not the walk-in template: the Coach and Players sheets are missing.");
            }
            if (!TEMPLATE_VERSION.equals(cellText(cell(players, 0, VERSION_COL)))) {
                throw invalid("This is an older or different template. Download the current Excel template and copy the"
                        + " players onto it.");
            }
            List<Column> cols = columns(r);
            for (int i = 0; i < cols.size(); i++) {
                if (!cols.get(i).header().equals(cellText(cell(players, 0, i)))) {
                    throw invalid("The Players sheet's columns were changed (\""
                            + cols.get(i).header() + "\" is missing). Use the template as it is.");
                }
            }

            Map<String, Object> coach = new LinkedHashMap<>();
            for (int i = 0; i < COACH_FIELDS.length; i++) {
                Object v = cellText(cell(coachSheet, i, 1));
                coach.put(COACH_FIELDS[i][0], v instanceof Date ? "" : JsStrings.trim(str(v)));
            }
            coach.put("email", str(coach.get("email")).toLowerCase(Locale.ROOT));

            List<Object> rows = new ArrayList<>();
            List<Object> errors = new ArrayList<>();
            List<String> apparatusNames = new ArrayList<>();
            r.apparatus().all().forEach(a -> apparatusNames.add(a.wire()));
            int rowCount = players.getLastRowNum() + 1;
            for (int excelRow = 2; excelRow <= rowCount; excelRow++) {
                Map<String, Object> raw = new LinkedHashMap<>();
                boolean empty = true;
                for (int i = 0; i < cols.size(); i++) {
                    Object v = cellText(cell(players, excelRow - 1, i));
                    raw.put(cols.get(i).key(), v);
                    empty &= "".equals(v);
                }
                if (empty) {
                    continue;
                }
                if (rows.size() >= MAX_ROWS) {
                    throw invalid("At most " + MAX_ROWS + " players per file. Split it into two.");
                }
                int at = excelRow;
                java.util.function.BiConsumer<String, String> err = (field, message) -> {
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("excelRow", at);
                    e.put("field", field);
                    e.put("message", message);
                    errors.add(e);
                };
                Object rawDob = raw.get("dateOfBirth");
                String dob = isoDate(rawDob);
                if ("".equals(rawDob)) {
                    err.accept("dateOfBirth", "Date of birth is empty");
                } else if (dob == null) {
                    err.accept("dateOfBirth", "Could not read \"" + str(rawDob) + "\" as a date (use DD-MM-YYYY)");
                }
                Object rawGender = raw.get("gender");
                String gender = genderOf(rawGender);
                if (gender == null) {
                    err.accept(
                            "gender",
                            "".equals(rawGender)
                                    ? "Gender is empty"
                                    : "\"" + str(rawGender) + "\" is not Male or Female");
                }
                Object rawGroup = raw.get("ageGroup");
                String group = ageGroupFromLabel(r, rawGroup);
                if (NOT_A_GROUP.equals(group)) {
                    err.accept("ageGroup", "\"" + str(rawGroup) + "\" is not an age group");
                }
                List<Object> apparatus = new ArrayList<>();
                for (Column c : cols) {
                    if (c.apparatus() == null) {
                        continue;
                    }
                    Object cellValue = raw.get(c.key());
                    String v = JsStrings.trim(str(cellValue)).toLowerCase(Locale.ROOT);
                    if (YES.contains(v)) {
                        apparatus.add(c.apparatus());
                    } else if (!NO.contains(v)) {
                        err.accept("apparatus", c.header() + ": \"" + str(cellValue) + "\" - write Yes or No");
                    }
                }
                String firstName = WalkInView.tidyName(raw.get("firstName"));
                String lastName = WalkInView.tidyName(raw.get("lastName"));
                if (firstName.isEmpty()) {
                    err.accept("firstName", "First name is empty");
                }
                if (lastName.isEmpty()) {
                    err.accept("lastName", "Last name is empty");
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("excelRow", excelRow);
                row.put("firstName", firstName);
                row.put("lastName", lastName);
                row.put("dateOfBirth", dob == null ? "" : dob);
                row.put("dobRaw", dob != null || rawDob instanceof Date ? "" : str(rawDob));
                row.put("gender", gender);
                row.put("ageGroup", NOT_A_GROUP.equals(group) ? null : group);
                apparatus.removeIf(a -> !apparatusNames.contains(a));
                row.put("apparatus", apparatus);
                rows.add(row);
            }
            if (rows.isEmpty()) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("excelRow", null);
                e.put("field", null);
                e.put("message", "The Players sheet has no players");
                errors.add(e);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("coach", coach);
            out.put("rows", rows);
            out.put("errors", errors);
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code wb.xlsx.load(buffer)}, its failure as Node words it. */
    private static Workbook open(byte[] buffer) {
        try {
            return new XSSFWorkbook(new ByteArrayInputStream(buffer));
        } catch (IOException | RuntimeException e) {
            throw invalid("Could not open this Excel file. Save it as .xlsx and try again.");
        }
    }
}
