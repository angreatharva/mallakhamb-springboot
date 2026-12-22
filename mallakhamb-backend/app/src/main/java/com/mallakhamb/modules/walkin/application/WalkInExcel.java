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

    /**
     * {@code _parseFlat(wb)}'s heading search over the first 10 rows of each sheet ({@code rows} = each sheet's rows
     * as cell texts): a sheet with Player Name and Date of Birth headings is the flat sheet.
     *
     * <p>shortcut: only the heading checks and their errors are ported; reading the rows of a flat (MKXL2) sheet
     * (the desk v2 "Fill from Excel" on a new-template file, and the bulk import) is not, so a sheet that passes them
     * is refused. Port {@code _parseFlat} when the bulk import is.
     */
    private static ApiException flatHeadingsError(List<List<List<Object>>> sheets, Rulebook r) {
        for (List<List<Object>> rows : sheets) {
            for (int i = 0; i < Math.min(10, rows.size()); i++) {
                Set<String> found = new LinkedHashSet<>();
                boolean apparatusColumns = false;
                for (Object text : rows.get(i)) {
                    String key = headerKey(text);
                    FlatColumn col = FLAT_COLUMNS.stream()
                            .filter(x -> x.aliases().contains(key))
                            .findFirst()
                            .orElse(null);
                    if (col != null) {
                        found.add(col.key());
                    }
                    apparatusColumns |= r.apparatus().all().stream()
                            .anyMatch(a -> key.equals(
                                    a.wire().replaceAll(" Mallakhamb$", "").toLowerCase(Locale.ROOT)));
                }
                if (found.contains("playerName") && found.contains("dateOfBirth")) {
                    boolean withApparatusColumns = apparatusColumns;
                    List<String> missing = FLAT_COLUMNS.stream()
                            .filter(c -> c.required()
                                    && !found.contains(c.key())
                                    && !(c.key().equals("apparatus") && withApparatusColumns))
                            .map(FlatColumn::header)
                            .toList();
                    if (!missing.isEmpty()) {
                        return invalid("These columns are missing: " + String.join(", ", missing)
                                + ". Use the Excel template from the desk.");
                    }
                    return invalid("Reading a one-sheet (MKXL2) Excel file is not supported by this server yet. Use the"
                            + " desk's Players form.");
                }
            }
        }
        return invalid("Could not find the column headings. The sheet needs: "
                + String.join(
                        ", ",
                        FLAT_COLUMNS.stream()
                                .filter(FlatColumn::required)
                                .map(FlatColumn::header)
                                .toList())
                + ".");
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
        Rulebook r = rulebooks.current();
        // .xlsx is a zip ("PK"); anything else may be a CSV, but never binary (an old .xls, a protected workbook)
        if (buffer[0] != 0x50 || buffer.length < 2 || buffer[1] != 0x4b) {
            for (byte b : buffer) {
                if (b == 0) {
                    throw invalid("This is not an .xlsx or .csv file. Save it as .xlsx, and do not protect it with a"
                            + " password.");
                }
            }
            // shortcut: CSV rows are split on commas, quotes unread; enough to look for the headings
            List<List<Object>> csv = new ArrayList<>();
            for (String line : new String(buffer, java.nio.charset.StandardCharsets.UTF_8).split("\r?\n|\r", -1)) {
                csv.add(new ArrayList<>(List.of((Object[]) line.split(",", -1))));
            }
            throw flatHeadingsError(List.of(csv), r);
        }
        try (Workbook wb = open(buffer)) {
            Sheet coachSheet = sheet(wb, "Coach");
            Sheet players = sheet(wb, "Players");
            if (players == null || coachSheet == null) {
                List<List<List<Object>>> sheets = new ArrayList<>();
                for (Sheet ws : wb) {
                    List<List<Object>> rows = new ArrayList<>();
                    for (int i = 0; i <= Math.min(9, ws.getLastRowNum()); i++) {
                        List<Object> cells = new ArrayList<>();
                        Row row = ws.getRow(i);
                        if (row != null) {
                            for (Cell c : row) {
                                cells.add(cellText(c));
                            }
                        }
                        rows.add(cells);
                    }
                    sheets.add(rows);
                }
                throw flatHeadingsError(sheets, r);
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
