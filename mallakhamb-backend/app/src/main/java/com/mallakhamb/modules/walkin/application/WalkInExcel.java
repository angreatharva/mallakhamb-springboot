package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.vocabulary.Gender;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFSheet;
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
    /** excel-layout.util.js {@code FLAT_VERSION}: the current template, one flat sheet, one player per row. */
    private static final String FLAT_VERSION = "MKXL2";

    private static final int MAX_TEAMS = 20;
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

    /** One MKXL2 column: key, header, width, whether a file must have it, and the headings it is read under. */
    record FlatColumn(String key, String header, int width, boolean required, List<String> aliases) {}

    private static FlatColumn flat(String key, String header, int width, boolean required, String... aliases) {
        return new FlatColumn(key, header, width, required, List.of(aliases));
    }

    /** {@code FLAT_COLUMNS}: the MKXL2 sheet's columns (the reader finds them by header, not position). */
    private static final List<FlatColumn> FLAT_COLUMNS = List.of(
            flat("number", "#", 6, false, "#", "no", "srno", "sno", "sr", "serialno", "rowno"),
            flat("teamName", "Team Name", 22, true, "team", "teamname"),
            flat("coachName", "Coach Name", 22, true, "coach", "coachname"),
            flat("coachEmail", "Coach Email", 30, true, "coachemail", "email", "emailid", "coachemailid"),
            flat(
                    "coachPhone",
                    "Coach Phone",
                    16,
                    true,
                    "coachphone",
                    "phone",
                    "mobile",
                    "coachmobile",
                    "phoneno",
                    "mobileno"),
            flat("coachPassword", "Coach Password", 18, false, "coachpassword", "password"),
            flat(
                    "playerPassword",
                    "Player Password",
                    18,
                    false,
                    "playerpassword",
                    "playerdefaultpassword",
                    "defaultplayerpassword"),
            flat("playerName", "Player Name", 26, true, "playername", "player", "name", "athletename", "athlete"),
            flat("dateOfBirth", "Date of Birth (DD/MM/YYYY)", 24, true, "dateofbirth", "dob", "birthdate"),
            flat("gender", "Gender", 12, true, "gender", "sex", "boygirl"),
            flat("ageGroup", "Age Group (optional)", 20, false, "agegroup", "group"),
            flat("apparatus", "Apparatus", 22, true, "apparatus"));

    /** {@code headerKey(text)}: "Date of Birth (DD/MM/YYYY)" is "dateofbirth"; "#" stays "#". */
    private static String headerKey(@Nullable Object text) {
        String t = (text instanceof Date || text == null ? "" : text.toString())
                .replaceAll("\\([^)]*\\)", "")
                .strip()
                .toLowerCase(Locale.ROOT);
        return t.equals("#") ? "#" : t.replaceAll("[^a-z0-9]", "");
    }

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

            Sheet players = wb.createSheet("Players");
            Sheet help = wb.createSheet("Read me");

            players.createFreezePane(0, 1);
            Row head = players.createRow(0);
            for (int i = 0; i < FLAT_COLUMNS.size(); i++) {
                players.setColumnWidth(i, FLAT_COLUMNS.get(i).width() * 256);
                Cell c = head.createCell(i);
                c.setCellValue(FLAT_COLUMNS.get(i).header());
                c.setCellStyle(boldStyle);
            }
            Cell version = head.createCell(VERSION_COL);
            version.setCellValue(FLAT_VERSION);
            version.setCellStyle(boldStyle);
            players.setColumnHidden(VERSION_COL, true);
            // text, so Excel cannot turn 08/09/2002 into a date in the wrong order
            CellStyle textStyle = wb.createCellStyle();
            textStyle.setDataFormat(wb.createDataFormat().getFormat("@"));
            List<String> groups = new ArrayList<>();
            ageGroupChoices(r).forEach(g -> groups.add(Eligibility.ageGroupLabel(g, null)));
            DataValidationHelper dv = players.getDataValidationHelper();
            for (int i = 0; i < FLAT_COLUMNS.size(); i++) {
                String key = FLAT_COLUMNS.get(i).key();
                String[] list = key.equals("gender")
                        ? new String[] {"Male", "Female"}
                        : key.equals("ageGroup") ? groups.toArray(String[]::new) : null;
                if (list != null) {
                    var v = dv.createExplicitListConstraint(list);
                    var validation = dv.createValidation(v, new CellRangeAddressList(1, TEMPLATE_ROWS, i, i));
                    validation.setEmptyCellAllowed(true);
                    validation.setShowErrorBox(false);
                    players.addValidationData(validation);
                }
                if (key.equals("dateOfBirth") || key.equals("coachPhone")) {
                    for (int row = 1; row <= TEMPLATE_ROWS; row++) {
                        Row rr = players.getRow(row) == null ? players.createRow(row) : players.getRow(row);
                        rr.createCell(i).setCellStyle(textStyle);
                    }
                }
            }

            help.setColumnWidth(0, 110 * 256);
            String[] lines = {
                "Mallakhamb walk-in registration - Excel template",
                "",
                "One player per row. Several teams may share the file: every row carries its team and coach.",
                "Rows with the same Coach Email are one team. Use the same Team Name, phone and passwords on all of"
                        + " them.",
                "Names in English letters (A-Z). Player Name: first name, then surname (\"Atharva Angre\").",
                "Date of Birth as DD/MM/YYYY (for example 08/09/2002), with the year in full.",
                "Gender: Male or Female. Apparatus: Pole, Rope, Hanging - several separated by commas.",
                "Age Group may be left empty - the desk picks the youngest group the player fits.",
                "Age is counted on 31 December of the competition year (COP 1.8.3.2). A player may play up, never down.",
                "Coach Password and Player Password are needed only for a coach who has no account yet:",
                "  8 or more characters, with an upper-case letter, a lower-case letter and a number.",
                "  An existing coach's passwords are never changed by this file.",
                "THIS FILE CONTAINS PASSWORDS. Send it only to the competition office and delete it after the import.",
                "Players get no email: each gets a Player ID and starts with the coach's Player Password.",
                "At most " + MAX_ROWS + " players and " + MAX_TEAMS + " teams per file."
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
    static final String NOT_A_GROUP = "\u0000";

    /** {@code ageGroupFromLabel(text)}: "Under 12" / "under12" → 'Under12'; '' → null; else {@link #NOT_A_GROUP}. */
    static @Nullable String ageGroupFromLabel(Rulebook r, @Nullable Object text) {
        String t = str(text).replaceAll(WalkInDesk.JS_SPACE, "").toLowerCase(Locale.ROOT);
        if (t.isEmpty()) {
            return null;
        }
        t = t.replaceFirst("^u-?(\\d+)$", "under$1"); // "U12" is "under12"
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

    // ---- the workbook, as ExcelJS lays it out

    /** One sheet as the reader sees it: rows and columns count from 1; a cell's text (or a Date) and number format. */
    private interface Grid {
        String name();

        int rowCount();

        /** The last column of a row. */
        int colCount(int row);

        Object text(int row, int col);

        String numFmt(int row, int col);
    }

    private record PoiGrid(Sheet sheet) implements Grid {
        public String name() {
            return sheet.getSheetName();
        }

        public int rowCount() {
            return sheet.getPhysicalNumberOfRows() == 0 ? 0 : sheet.getLastRowNum() + 1;
        }

        public int colCount(int row) {
            Row r = sheet.getRow(row - 1);
            return r == null ? 0 : Math.max(0, r.getLastCellNum());
        }

        public Object text(int row, int col) {
            return cellText(cell(sheet, row - 1, col - 1));
        }

        public String numFmt(int row, int col) {
            Cell c = cell(sheet, row - 1, col - 1);
            return c == null ? "" : c.getCellStyle().getDataFormatString();
        }
    }

    /** A CSV as one sheet (values as typed: no numbers, no dates); a cell past the end of its row is empty. */
    private record CsvGrid(List<List<String>> rows) implements Grid {
        public String name() {
            return "";
        }

        public int rowCount() {
            return rows.size();
        }

        public int colCount(int row) {
            return rows.get(row - 1).size();
        }

        public Object text(int row, int col) {
            List<String> r = rows.get(row - 1);
            return col <= r.size() ? JsStrings.trim(r.get(col - 1)) : "";
        }

        public String numFmt(int row, int col) {
            return "";
        }
    }

    /** What {@code _load} gives: the sheets in order, and the format. */
    private record Loaded(
            String format, List<Grid> sheets, @Nullable Workbook workbook) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            if (workbook != null) {
                workbook.close();
            }
        }
    }

    /** {@code _load(buffer)}: an .xlsx, or a CSV turned into one sheet. */
    private static Loaded load(byte @Nullable [] buffer) {
        if (buffer == null || buffer.length == 0) {
            throw invalid("Choose the filled Excel file");
        }
        if (buffer.length > MAX_BYTES) {
            throw invalid("The Excel file is larger than 1 MB");
        }
        // .xlsx is a zip ("PK"); anything else may be a CSV, but never binary (an old .xls, a protected workbook)
        if (buffer[0] == 0x50 && buffer.length > 1 && buffer[1] == 0x4b) {
            Workbook wb = open(buffer);
            List<Grid> sheets = new ArrayList<>();
            for (Sheet s : wb) {
                sheets.add(new PoiGrid(s));
            }
            return new Loaded("xlsx", sheets, wb);
        }
        for (byte b : buffer) {
            if (b == 0) {
                throw invalid("This is not an .xlsx or .csv file. Save it as .xlsx, and do not protect it with a"
                        + " password.");
            }
        }
        String text = new String(buffer, java.nio.charset.StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        try {
            return new Loaded("csv", List.of(new CsvGrid(CsvRows.parse(text))), null);
        } catch (CsvRows.ParseError e) {
            throw new IllegalStateException(e.getMessage(), e); // Node's promise rejects: a 500
        }
    }

    // ---- the sheet's teams

    record SheetIssue(String field, String message) {}

    /** One player row of a sheet; {@code swapped} is the date read the other way round, when Excel may have. */
    record SheetRow(
            int excelRow,
            @Nullable String number,
            String firstName,
            String lastName,
            String dateOfBirth,
            String dobRaw,
            @Nullable String swapped,
            @Nullable String gender,
            String ageGroupText,
            List<String> apparatus,
            List<SheetIssue> issues) {}

    record SheetCoach(
            String name,
            String firstName,
            String lastName,
            String email,
            String phone,
            String password,
            String playerPassword) {}

    record SheetTeam(
            String key,
            int firstRow,
            String teamName,
            SheetCoach coach,
            List<SheetRow> rows,
            List<String> problems,
            List<String> notes) {}

    record Parsed(String format, int rowCount, List<SheetTeam> teams) {}

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final Pattern TWO_DIGIT_YEAR = Pattern.compile("^\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2}$");
    private static final List<String> COACH_KEYS = List.of("teamName", "coachName", "coachEmail", "coachPhone");

    /** {@code String(v || '')}, a Date as its ISO text. */
    private static String text(@Nullable Object v) {
        if (v == null || "".equals(v)) {
            return "";
        }
        return v instanceof Date d ? d.toInstant().toString() : v.toString();
    }

    /** {@code tidy(v)}: upper case, single spaces, trimmed. */
    private static String tidy(@Nullable Object v) {
        return JsStrings.trim(text(v).toUpperCase(Locale.ROOT).replaceAll(WalkInDesk.JS_SPACE, " "));
    }

    /** {@code sameText(v)}: compared without case or spaces. */
    private static String sameText(@Nullable Object v) {
        return tidy(v).replaceAll(WalkInDesk.JS_SPACE, "");
    }

    /** {@code apparatusFromText(text)}: the apparatus named ("found"), and the words that are none ("unknown"). */
    private static Map<String, List<String>> apparatusFromText(Rulebook r, @Nullable Object value) {
        List<String> found = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String part : text(value).split("[,;/+&\\n]|\\b(?i:and)\\b", -1)) {
            String t = JsStrings.trim(part).toLowerCase(Locale.ROOT);
            if (t.isEmpty()) {
                continue;
            }
            String match = null;
            for (var a : r.apparatus().all()) {
                String name = a.wire();
                if (t.startsWith(name.substring(0, 4).toLowerCase(Locale.ROOT))) {
                    match = name;
                    break;
                }
            }
            if (match != null) {
                if (!found.contains(match)) {
                    found.add(match);
                }
            } else {
                unknown.add(t);
            }
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        out.put("found", found);
        out.put("unknown", unknown);
        return out;
    }

    private static final Pattern FMT_NOISE = Pattern.compile("\"[^\"]*\"|\\[[^\\]]*]");

    /** {@code dateCheckOf(cell, iso)}: a date Excel shows month-first, with a day that could have been the month. */
    private static @Nullable String swappedDate(String numFmt, @Nullable String iso) {
        String fmt = FMT_NOISE.matcher(numFmt.toLowerCase(Locale.ROOT)).replaceAll("");
        int m = fmt.indexOf('m');
        int d = fmt.indexOf('d');
        if (m < 0 || d < 0 || m > d || iso == null) {
            return null;
        }
        String[] parts = iso.split("-", -1);
        String y = parts[0];
        String mo = parts[1];
        String day = parts[2];
        if (Integer.parseInt(day) > 12 || day.equals(mo)) {
            return null;
        }
        return y + "-" + day + "-" + mo;
    }

    /** A team while its rows are read. */
    private static final class Draft {
        final String key;
        int firstRow;
        String email = "";
        final Map<String, List<String>> values = new LinkedHashMap<>();
        final List<SheetRow> rows = new ArrayList<>();

        Draft(String key) {
            this.key = key;
            for (String k : List.of("teamName", "coachName", "coachPhone", "coachPassword", "playerPassword")) {
                values.put(k, new ArrayList<>());
            }
        }
    }

    /** {@code _parseFlat(wb)}: MKXL2, any number of teams in one sheet; the columns are found by their headings. */
    private Parsed parseFlat(List<Grid> sheets) {
        Rulebook r = rulebooks.current();
        Grid found = null;
        int headerRow = 0;
        Map<String, Integer> cols = new LinkedHashMap<>();
        List<Object[]> appCols = new ArrayList<>();
        for (Grid ws : sheets) {
            for (int row = 1; row <= Math.min(10, ws.rowCount()) && found == null; row++) {
                Map<String, Integer> here = new LinkedHashMap<>();
                List<Object[]> apps = new ArrayList<>();
                for (int c = 1; c <= ws.colCount(row); c++) {
                    String key = headerKey(ws.text(row, c));
                    FlatColumn col = FLAT_COLUMNS.stream()
                            .filter(x -> x.aliases().contains(key))
                            .findFirst()
                            .orElse(null);
                    if (col != null && !here.containsKey(col.key())) {
                        here.put(col.key(), c);
                    }
                    for (var a : r.apparatus().all()) {
                        if (key.equals(a.wire().replaceAll(" Mallakhamb$", "").toLowerCase(Locale.ROOT))) {
                            apps.add(new Object[] {c, a.wire()});
                            break;
                        }
                    }
                }
                if (here.containsKey("playerName") && here.containsKey("dateOfBirth")) {
                    found = ws;
                    headerRow = row;
                    cols = here;
                    appCols = apps;
                }
            }
            if (found != null) {
                break;
            }
        }
        if (found == null) {
            throw invalid("Could not find the column headings. The sheet needs: "
                    + String.join(
                            ", ",
                            FLAT_COLUMNS.stream()
                                    .filter(FlatColumn::required)
                                    .map(FlatColumn::header)
                                    .toList())
                    + ".");
        }
        Map<String, Integer> have = cols;
        boolean hasAppCols = !appCols.isEmpty();
        List<String> missing = FLAT_COLUMNS.stream()
                .filter(c ->
                        c.required() && !have.containsKey(c.key()) && !(c.key().equals("apparatus") && hasAppCols))
                .map(FlatColumn::header)
                .toList();
        if (!missing.isEmpty()) {
            throw invalid("These columns are missing: " + String.join(", ", missing)
                    + ". Use the Excel template from the desk.");
        }

        Map<String, Draft> teams = new LinkedHashMap<>();
        int rowCount = 0;
        Map<String, Object> prev = null;
        for (int row = headerRow + 1; row <= found.rowCount(); row++) {
            Map<String, Object> raw = new LinkedHashMap<>();
            for (var e : cols.entrySet()) {
                raw.put(e.getKey(), found.text(row, e.getValue()));
            }
            List<String> apps = new ArrayList<>();
            for (Object[] a : appCols) {
                apps.add(JsStrings.trim(text(found.text(row, (Integer) a[0]))).toLowerCase(Locale.ROOT));
            }
            boolean blank = apps.stream().allMatch(String::isEmpty);
            for (var e : raw.entrySet()) {
                if (!e.getKey().equals("number") && !"".equals(e.getValue())) {
                    blank = false;
                }
            }
            if (blank) {
                continue;
            }
            // Team and coach written once, on the team's first row: carry them down.
            if (prev != null && COACH_KEYS.stream().noneMatch(k -> truthy(raw.get(k)))) {
                for (String k : List.of(
                        "teamName", "coachName", "coachEmail", "coachPhone", "coachPassword", "playerPassword")) {
                    if (!truthy(raw.get(k))) {
                        raw.put(k, prev.get(k));
                    }
                }
            }
            prev = raw;
            rowCount++;
            if (rowCount > MAX_ROWS) {
                throw invalid("At most " + MAX_ROWS + " players per file. Split it into two.");
            }

            List<SheetIssue> issues = new ArrayList<>();
            List<String> words = new ArrayList<>();
            for (String w : tidy(raw.get("playerName")).split(" ", -1)) {
                if (!w.isEmpty()) {
                    words.add(w);
                }
            }
            if (words.isEmpty()) {
                issues.add(new SheetIssue("firstName", "Player Name is empty"));
            } else if (words.size() == 1) {
                issues.add(new SheetIssue("lastName", "Write the first name and the surname"));
            }

            Object rawDob = raw.get("dateOfBirth");
            String dob = isoDate(rawDob);
            String dobText = rawDob instanceof Date ? "" : text(rawDob);
            if ("".equals(rawDob)) {
                issues.add(new SheetIssue("dateOfBirth", "Date of Birth is empty"));
            } else if (dob == null && TWO_DIGIT_YEAR.matcher(dobText).matches()) {
                issues.add(new SheetIssue("dateOfBirth", "\"" + dobText + "\": write the year in full (DD/MM/YYYY)"));
            } else if (dob == null) {
                issues.add(
                        new SheetIssue("dateOfBirth", "Could not read \"" + dobText + "\" as a date (use DD/MM/YYYY)"));
            }

            String gender = genderOf(raw.get("gender"));
            if (gender == null) {
                issues.add(new SheetIssue(
                        "gender",
                        truthy(raw.get("gender"))
                                ? "\"" + text(raw.get("gender")) + "\" is not Male or Female"
                                : "Gender is empty"));
            }

            List<String> apparatus = new ArrayList<>();
            if (cols.containsKey("apparatus")) {
                Map<String, List<String>> read = apparatusFromText(r, raw.get("apparatus"));
                apparatus = new ArrayList<>(nn(read.get("found")));
                if (!nn(read.get("unknown")).isEmpty()) {
                    issues.add(new SheetIssue(
                            "apparatus",
                            "Apparatus \"" + String.join(", ", nn(read.get("unknown")))
                                    + "\" - write Pole, Rope or Hanging"));
                }
            }
            for (int i = 0; i < appCols.size(); i++) {
                String name = (String) appCols.get(i)[1];
                String v = apps.get(i);
                if (YES.contains(v) && !apparatus.contains(name)) {
                    apparatus.add(name);
                } else if (!NO.contains(v) && !YES.contains(v)) {
                    issues.add(new SheetIssue(
                            "apparatus", name.replaceAll(" Mallakhamb$", "") + ": \"" + v + "\" - write Yes or No"));
                }
            }
            if (apparatus.isEmpty() && issues.stream().noneMatch(i -> i.field().equals("apparatus"))) {
                issues.add(new SheetIssue("apparatus", "Apparatus is empty"));
            }

            String email = JsStrings.trim(text(raw.get("coachEmail"))).toLowerCase(Locale.ROOT);
            String key = email.isEmpty() ? "row-" + row : email;
            Draft team = teams.computeIfAbsent(key, Draft::new);
            if (team.rows.isEmpty()) {
                team.firstRow = row;
            }
            for (var e : team.values.entrySet()) {
                String v = JsStrings.trim(text(raw.get(e.getKey())));
                if (!v.isEmpty() && !e.getValue().contains(v)) {
                    e.getValue().add(v);
                }
            }
            team.email = email;
            // no # column: `String(undefined)`, as Node writes it
            Object number = cols.containsKey("number") ? raw.get("number") : "undefined";
            team.rows.add(new SheetRow(
                    row,
                    "".equals(number) || number instanceof Date ? null : text(number),
                    words.isEmpty() ? "" : words.get(0),
                    words.size() > 1 ? String.join(" ", words.subList(1, words.size())) : "",
                    dob == null ? "" : dob,
                    dob != null ? "" : dobText,
                    rawDob instanceof Date ? swappedDate(found.numFmt(row, nn(cols.get("dateOfBirth"))), dob) : null,
                    gender,
                    raw.get("ageGroup") instanceof Date ? "" : JsStrings.trim(text(raw.get("ageGroup"))),
                    apparatus,
                    issues));
        }

        if (teams.size() > MAX_TEAMS) {
            throw invalid("At most " + MAX_TEAMS + " teams per file. Split it into two.");
        }

        List<SheetTeam> result = new ArrayList<>();
        for (Draft t : teams.values()) {
            List<String> problems = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            Map<String, List<String>> v = t.values;
            List<String> teamNames = distinct(nn(v.get("teamName")), WalkInExcel::sameText);
            List<String> coachNames = distinct(nn(v.get("coachName")), WalkInExcel::sameText);
            List<String> phones = distinct(nn(v.get("coachPhone")), x -> x.replaceAll("[^0-9]", ""));
            String coachName = coachNames.isEmpty() ? "" : coachNames.get(0);
            if (t.email.isEmpty()) {
                problems.add("Coach Email is empty");
            } else if (!EMAIL.matcher(t.email).matches()) {
                problems.add("Coach Email \"" + t.email + "\" is not a valid email address");
            }
            if (teamNames.isEmpty()) {
                problems.add("Team Name is empty");
            }
            if (teamNames.size() > 1) {
                problems.add((coachName.isEmpty() ? t.email : coachName) + " is listed with "
                        + String.join(" and ", teamNames) + ". A coach has one team: use one Team Name.");
            }
            if (phones.size() > 1) {
                problems.add("Coach Phone is different on some rows of this team");
            }
            if (nn(v.get("coachPassword")).size() > 1) {
                problems.add("Coach Password is different on some rows of this team");
            }
            if (nn(v.get("playerPassword")).size() > 1) {
                problems.add("Player Password is different on some rows of this team");
            }
            if (coachNames.size() > 1) {
                notes.add("Coach Name is written in different ways (" + String.join(" / ", coachNames) + "); \""
                        + coachName + "\" is used.");
            }
            List<String> nameWords = new ArrayList<>();
            for (String w : tidy(coachName).split(" ", -1)) {
                if (!w.isEmpty()) {
                    nameWords.add(w);
                }
            }
            String first = nameWords.isEmpty() ? "" : capital(nameWords.get(0));
            String last = String.join(
                    " ", nameWords.stream().skip(1).map(WalkInExcel::capital).toList());
            result.add(new SheetTeam(
                    t.key,
                    t.firstRow,
                    JsStrings.trim((teamNames.isEmpty() ? "" : teamNames.get(0)).replaceAll(WalkInDesk.JS_SPACE, " ")),
                    new SheetCoach(
                            coachName,
                            first,
                            last,
                            t.email,
                            phones.isEmpty() ? "" : phones.get(0),
                            nn(v.get("coachPassword")).isEmpty()
                                    ? ""
                                    : nn(v.get("coachPassword")).get(0),
                            nn(v.get("playerPassword")).isEmpty()
                                    ? ""
                                    : nn(v.get("playerPassword")).get(0)),
                    t.rows,
                    problems,
                    notes));
        }
        // The same team name under two emails is two coaches' teams: allowed, but said.
        List<SheetTeam> out = new ArrayList<>();
        for (SheetTeam t : result) {
            List<String> notes = new ArrayList<>(t.notes());
            List<SheetTeam> twins = result.stream()
                    .filter(o -> o != t
                            && !t.teamName().isEmpty()
                            && sameText(o.teamName()).equals(sameText(t.teamName())))
                    .toList();
            if (!twins.isEmpty()) {
                notes.add("Another team in this file is also called " + t.teamName() + " (coach "
                        + String.join(
                                ", ",
                                twins.stream()
                                        .map(o -> o.coach().email().isEmpty()
                                                ? o.coach().name()
                                                : o.coach().email())
                                        .toList())
                        + "): they are separate teams.");
            }
            out.add(new SheetTeam(t.key(), t.firstRow(), t.teamName(), t.coach(), t.rows(), t.problems(), notes));
        }
        return new Parsed("", rowCount, out);
    }

    private static <T> T nn(@Nullable T v) {
        return Objects.requireNonNull(v);
    }

    private static boolean truthy(@Nullable Object v) {
        return v != null && !"".equals(v);
    }

    /** {@code w[0] + w.slice(1).toLowerCase()}. */
    private static String capital(String w) {
        return w.substring(0, 1) + w.substring(1).toLowerCase(Locale.ROOT);
    }

    /** {@code [...new Map(list.map((x) => [norm(x), x])).values()]}: one per norm, in first-seen order, the last value. */
    private static List<String> distinct(List<String> list, java.util.function.Function<String, String> norm) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String x : list) {
            m.put(norm.apply(x), x);
        }
        return new ArrayList<>(m.values());
    }

    /** {@code parseTeams(buffer)}: a filled file read into teams (the passwords are for the service, never echoed). */
    Parsed parseTeams(byte @Nullable [] buffer) {
        try (Loaded loaded = load(buffer)) {
            if (loaded.workbook() != null && hasSheet(loaded, "Coach") && hasSheet(loaded, "Players")) {
                return legacyTeams(parseLegacy(loaded.workbook()));
            }
            Parsed flat = parseFlat(loaded.sheets());
            return new Parsed(loaded.format(), flat.rowCount(), flat.teams());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean hasSheet(Loaded loaded, String name) {
        return loaded.sheets().stream().anyMatch(g -> g.name().equals(name));
    }

    /** {@code _legacyTeams(parsed)}: MKXL1's single coach as one team. */
    @SuppressWarnings("unchecked")
    private static Parsed legacyTeams(Map<String, Object> parsed) {
        Map<Object, List<SheetIssue>> byRow = new LinkedHashMap<>();
        for (Object e : nn((List<Object>) parsed.get("errors"))) {
            Map<String, Object> m = (Map<String, Object>) e;
            if (m.get("excelRow") != null) {
                byRow.computeIfAbsent(m.get("excelRow"), k -> new ArrayList<>())
                        .add(new SheetIssue(nn((String) m.get("field")), nn((String) m.get("message"))));
            }
        }
        Map<String, Object> coach = nn((Map<String, Object>) parsed.get("coach"));
        String email = str(coach.get("email"));
        List<String> problems = new ArrayList<>();
        if (email.isEmpty()) {
            problems.add("Coach email is empty on the Coach sheet");
        } else if (!EMAIL.matcher(email).matches()) {
            problems.add("Coach email \"" + email + "\" is not a valid email address");
        }
        List<Object> rows = nn((List<Object>) parsed.get("rows"));
        if (rows.isEmpty()) {
            return new Parsed("MKXL1", 0, List.of());
        }
        List<String> names = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (truthy(coach.get(k))) {
                names.add(str(coach.get(k)));
            }
        }
        List<SheetRow> out = new ArrayList<>();
        for (Object o : rows) {
            Map<String, Object> r = (Map<String, Object>) o;
            out.add(new SheetRow(
                    nn((Integer) r.get("excelRow")),
                    null,
                    str(r.get("firstName")),
                    str(r.get("lastName")),
                    str(r.get("dateOfBirth")),
                    str(r.get("dobRaw")),
                    null,
                    (String) r.get("gender"),
                    str(r.get("ageGroup")),
                    nn((List<String>) r.get("apparatus")),
                    byRow.getOrDefault(r.get("excelRow"), List.of())));
        }
        return new Parsed(
                "MKXL1",
                rows.size(),
                List.of(new SheetTeam(
                        email.isEmpty() ? "coach-sheet" : email,
                        2,
                        str(coach.get("teamName")),
                        new SheetCoach(
                                String.join(" ", names),
                                str(coach.get("firstName")),
                                str(coach.get("lastName")),
                                email,
                                str(coach.get("phone")),
                                "",
                                ""),
                        out,
                        problems,
                        List.of())));
    }

    /**
     * {@code parse(buffer)}: one coach's details and rows, the desk v2 shape ("Fill from Excel"). A flat sheet
     * answers with its first team.
     */
    public Map<String, Object> parse(byte @Nullable [] buffer) {
        try (Loaded loaded = load(buffer)) {
            if (loaded.workbook() != null && hasSheet(loaded, "Coach") && hasSheet(loaded, "Players")) {
                return parseLegacy(loaded.workbook());
            }
            Parsed flat = parseFlat(loaded.sheets());
            Map<String, Object> out = new LinkedHashMap<>();
            if (flat.teams().isEmpty()) {
                out.put("coach", new LinkedHashMap<>());
                out.put("rows", new ArrayList<>());
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("excelRow", null);
                e.put("field", null);
                e.put("message", "The sheet has no players");
                out.put("errors", new ArrayList<>(List.of(e)));
                return out;
            }
            SheetTeam t = flat.teams().get(0);
            Map<String, Object> coach = new LinkedHashMap<>();
            coach.put("firstName", t.coach().firstName());
            coach.put("lastName", t.coach().lastName());
            coach.put("email", t.coach().email());
            coach.put("phone", t.coach().phone());
            coach.put("teamName", t.teamName());
            Rulebook r = rulebooks.current();
            List<Object> rows = new ArrayList<>();
            List<Object> errors = new ArrayList<>();
            for (SheetRow row : t.rows()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("excelRow", row.excelRow());
                m.put("firstName", row.firstName());
                m.put("lastName", row.lastName());
                m.put("dateOfBirth", row.dateOfBirth());
                m.put("dobRaw", row.dobRaw());
                m.put("gender", row.gender());
                m.put("apparatus", row.apparatus());
                String group = ageGroupFromLabel(r, row.ageGroupText());
                m.put("ageGroup", group == null || NOT_A_GROUP.equals(group) ? null : group);
                rows.add(m);
                for (SheetIssue i : row.issues()) {
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("excelRow", row.excelRow());
                    e.put("field", i.field());
                    e.put("message", i.message());
                    errors.add(e);
                }
            }
            out.put("coach", coach);
            out.put("rows", rows);
            out.put("errors", errors);
            out.put("teams", flat.teams().size());
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code _parseLegacy(wb)}: MKXL1, a Coach sheet and a Players sheet. */
    private Map<String, Object> parseLegacy(Workbook wb) {
        Rulebook r = rulebooks.current();
        Sheet coachSheet = Objects.requireNonNull(sheet(wb, "Coach"));
        Sheet players = Objects.requireNonNull(sheet(wb, "Players"));
        {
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

    // ---- the report

    private static final Map<String, String> STATUS = Map.of(
            "mapped", "Already mapped",
            "registered", "Already registered",
            "other-level", "Registered at another level",
            "new", "New player",
            "check", "Check",
            "critical", "Not imported");

    private static final String[] REPORT_HEADERS = {
        "#",
        "Excel row",
        "Team",
        "Coach Email",
        "Player",
        "Date of Birth",
        "Gender",
        "Age Group",
        "Apparatus",
        "Status",
        "Player ID",
        "Problem / note"
    };
    private static final int[] REPORT_WIDTHS = {6, 10, 22, 30, 28, 14, 10, 14, 22, 22, 30, 80};

    private static List<?> items(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static String orEmpty(@Nullable Object v) {
        return JsValues.truthy(v) ? JsValues.string(v) : "";
    }

    /**
     * {@code report(preview)}: every row of the file with what happened to it, built from the preview, so it can never
     * carry a password.
     */
    public byte[] report(Map<String, Object> preview) {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.getProperties().getCoreProperties().setCreator("Unknown"); // ExcelJS's default
            XSSFSheet ws = wb.createSheet("Import report");
            ws.createFreezePane(0, 1);
            XSSFFont boldFont = wb.createFont();
            boldFont.setBold(true);
            XSSFCellStyle bold = wb.createCellStyle();
            bold.setFont(boldFont);
            Row head = ws.createRow(0);
            for (int i = 0; i < REPORT_HEADERS.length; i++) {
                Cell c = head.createCell(i);
                c.setCellValue(REPORT_HEADERS[i]);
                c.setCellStyle(bold);
                ws.setColumnWidth(i, REPORT_WIDTHS[i] * 256);
            }
            Object custom = preview.get("customAgeGroups");
            int at = 1;
            for (Object t : items(preview.get("teams"))) {
                Object critical = JsValues.get(t, "critical");
                for (Object o : items(JsValues.get(t, "rows"))) {
                    String status = JsValues.string(JsValues.get(o, "status"));
                    boolean held = JsValues.truthy(critical) && !status.equals("mapped");
                    List<String> why = new ArrayList<>();
                    if (held) {
                        why.add(JsValues.string(critical));
                    }
                    for (Object i : items(JsValues.get(o, "issues"))) {
                        if (!"info".equals(JsValues.get(i, "level"))) {
                            why.add(JsValues.string(JsValues.get(i, "message")));
                        }
                    }
                    for (Object n : items(JsValues.get(o, "notes"))) {
                        why.add(JsValues.string(n));
                    }
                    Object dob = JsValues.get(o, "dateOfBirth");
                    List<String> apparatus = new ArrayList<>();
                    for (Object a : items(JsValues.get(o, "apparatus"))) {
                        apparatus.add(JsValues.string(a).replaceAll(" Mallakhamb$", ""));
                    }
                    Object group = JsValues.get(o, "ageGroup");
                    Object number = JsValues.get(o, "number");
                    Row row = ws.createRow(at++);
                    List<Object> values = new ArrayList<>();
                    values.add(number == null ? "" : number);
                    values.add(JsValues.get(o, "excelRow"));
                    values.add(JsValues.get(t, "teamName"));
                    values.add(JsValues.get(t, "key"));
                    values.add((orEmpty(JsValues.get(o, "firstName")) + " " + orEmpty(JsValues.get(o, "lastName")))
                            .strip());
                    values.add(
                            JsValues.truthy(dob)
                                    ? String.join(
                                            "/", reversed(JsValues.string(dob).split("-", -1)))
                                    : orEmpty(JsValues.get(o, "dobRaw")));
                    values.add(orEmpty(JsValues.get(o, "gender")));
                    values.add(JsValues.truthy(group) ? Eligibility.ageGroupLabel(group, custom) : "");
                    values.add(String.join(", ", apparatus));
                    values.add(held ? "Not imported" : STATUS.getOrDefault(status, status));
                    values.add(orEmpty(JsValues.get(JsValues.get(o, "player"), "loginId")));
                    values.add(String.join(" \u00b7 ", why));
                    for (int i = 0; i < values.size(); i++) {
                        Object v = values.get(i);
                        Cell c = row.createCell(i);
                        if (v instanceof Number n) {
                            c.setCellValue(n.doubleValue());
                        } else {
                            c.setCellValue(JsValues.string(v));
                        }
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> reversed(String[] parts) {
        List<String> out = new ArrayList<>(List.of(parts));
        java.util.Collections.reverse(out);
        return out;
    }
}
