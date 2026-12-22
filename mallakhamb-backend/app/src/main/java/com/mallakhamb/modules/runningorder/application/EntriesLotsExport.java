package com.mallakhamb.modules.runningorder.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.text.LocaleCompare;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * entries-lots-export.service.js: the Excel downloads of a meet (owner, 2026-12-06). The entries workbook (one row per
 * paid team, paid-player counts by gender x age group) and the lots ZIP (one workbook per category, Team Lot | Team,
 * read through {@link RunningOrders#roster} as the Lots page reads it).
 */
@Service
public class EntriesLotsExport {

    /** A file to send: its bytes, content type and download name. */
    public record Download(byte[] bytes, String contentType, String fileName) {}

    private static final String[][] GENDERS = {{"Male", "Boys"}, {"Female", "Girls"}};
    private static final Map<String, String> TYPE_LABEL = Map.of(
            "competition_1", "Competition I", "competition_2", "Competition II", "competition_3", "Competition III");
    private static final String ALL_AGES = AgeGroup.ALL_AGES.wire();
    private static final Pattern UNSAFE = Pattern.compile("[\\\\/:*?\"<>|\\u0000-\\u001f]+");
    private static final Pattern SPACES =
            Pattern.compile("[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]+");
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RunningOrders orders;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public EntriesLotsExport(
            MongoTemplate mongo, MongooseCompat compat, RunningOrders orders, RulebookRegistry rulebooks, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.orders = orders;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    // ---- helpers

    /** "Under 14" safe as a file or folder name. */
    static String safeName(@Nullable Object s) {
        String v = JsValues.truthy(s) ? JsValues.string(s) : "";
        v = SPACES.matcher(UNSAFE.matcher(v).replaceAll(" ")).replaceAll(" ").strip();
        v = v.substring(0, Math.min(80, v.length()));
        return v.isEmpty() ? "Untitled" : v;
    }

    private static String ddmmyyyy(@Nullable Object d) {
        if (!JsValues.truthy(d) || !(d instanceof Date date)) {
            return "";
        }
        var utc = date.toInstant().atZone(ZoneOffset.UTC);
        return String.format("%02d-%02d-%d", utc.getDayOfMonth(), utc.getMonthValue(), utc.getYear());
    }

    private String today() {
        return ddmmyyyy(Date.from(clock.instant()));
    }

    /** certificate.service.js {@code contentDisposition(type, name)}: RFC 6266 with an ASCII fallback. */
    static String contentDisposition(String type, String name) {
        StringBuilder ascii = new StringBuilder();
        for (char c : name.toCharArray()) {
            ascii.append(c == '"' ? '\'' : c >= 0x20 && c <= 0x7E ? c : '_');
        }
        StringBuilder encoded = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c < 0x80 && (Character.isLetterOrDigit(c) || "-_.!~*'()".indexOf(c) >= 0)) {
                encoded.append((char) c);
            } else {
                encoded.append('%').append(String.format("%02X", c));
            }
        }
        return type + "; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded;
    }

    public static String disposition(String fileName) {
        return contentDisposition("attachment", fileName);
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    // ---- the meet

    private Document meet(Object competitionId, boolean populate) {
        // Competition.findById(id).lean(): the raw model, deleted meets included
        Document meet = compat.findById(mongo.getDb(), "Competition", competitionId, null);
        if (meet == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        if (populate) {
            compat.populate(mongo.getDb(), "Competition", List.of(meet), "registeredTeams.team", "name");
            compat.populate(
                    mongo.getDb(), "Competition", List.of(meet), "registeredTeams.coach", "firstName lastName phone");
        }
        return meet;
    }

    private List<String> meetLines(Document meet, String what) {
        List<String> place = new ArrayList<>();
        if (JsValues.truthy(meet.get("place"))) {
            place.add(JsValues.string(meet.get("place")));
        }
        List<String> dates = new ArrayList<>();
        for (String d : List.of(ddmmyyyy(meet.get("startDate")), ddmmyyyy(meet.get("endDate")))) {
            if (!d.isEmpty()) {
                dates.add(d);
            }
        }
        if (!dates.isEmpty()) {
            place.add(String.join(" to ", dates));
        }
        Object name = meet.get("name");
        return new ArrayList<>(List.of(
                (JsValues.truthy(name) ? JsValues.string(name) : "Competition") + " \u2014 " + what,
                String.join(" \u00b7 ", place),
                "Downloaded " + STAMP.format(clock.instant()) + " UTC"));
    }

    // ---- entries

    private static boolean isPaid(Map<?, ?> reg) {
        return JsValues.truthy(reg.get("isSubmitted")) || "completed".equals(reg.get("paymentStatus"));
    }

    private static String idOf(@Nullable Object v) {
        Object inner = JsValues.get(v, "_id");
        Object id = JsValues.truthy(inner) ? inner : v;
        return JsValues.truthy(id) ? JsValues.string(id) : "";
    }

    /** {@code paidPlayers(reg)}: a submitted team paid for everyone; a reopened one for the stamped players. */
    static List<Map<?, ?>> paidPlayers(Map<?, ?> reg) {
        List<Map<?, ?>> players = new ArrayList<>();
        for (Object p : list(reg.get("players"))) {
            if (p instanceof Map<?, ?> m && JsValues.truthy(m.get("player"))) {
                players.add(m);
            }
        }
        if (JsValues.truthy(reg.get("isSubmitted"))) {
            return players;
        }
        Set<String> paid = new LinkedHashSet<>();
        for (Object e : list(reg.get("paidEntries"))) {
            paid.add(idOf(JsValues.get(e, "player")));
        }
        return paid.isEmpty()
                ? players
                : players.stream()
                        .filter(p -> paid.contains(idOf(p.get("player"))))
                        .toList();
    }

    private static double amountPaid(Map<?, ?> reg) {
        double fromEntries = 0;
        for (Object e : list(reg.get("paidEntries"))) {
            double n = Js.toNumber(JsValues.get(e, "amount"));
            fromEntries += Double.isNaN(n) ? 0 : n;
        }
        if (fromEntries > 0) {
            return fromEntries;
        }
        double n = Js.toNumber(reg.get("paymentAmount"));
        return Double.isNaN(n) ? 0 : n;
    }

    private record Columns(String gender, String word, List<Object> groups, List<String> labels) {}

    private List<Columns> entryColumns(Rulebook r, Document meet, List<Map<?, ?>> regs) {
        Object custom = Eligibility.customAgeGroupsOf(meet);
        List<Columns> out = new ArrayList<>();
        for (String[] g : GENDERS) {
            Set<Object> groups = new LinkedHashSet<>();
            for (Object o : list(meet.get("ageGroups"))) {
                if (g[0].equals(JsValues.get(o, "gender"))) {
                    groups.add(JsValues.get(o, "ageGroup"));
                }
            }
            for (Map<?, ?> reg : regs) {
                for (Map<?, ?> p : paidPlayers(reg)) {
                    if (g[0].equals(p.get("gender")) && JsValues.truthy(p.get("ageGroup"))) {
                        groups.add(p.get("ageGroup"));
                    }
                }
            }
            List<Object> sorted = Eligibility.sortAgeGroups(r, new ArrayList<>(groups), custom);
            out.add(new Columns(
                    g[0],
                    g[1],
                    sorted,
                    sorted.stream()
                            .map(x -> Eligibility.ageGroupLabel(x, custom))
                            .toList()));
        }
        return out;
    }

    /** The Entries sheet as data: header labels, one row per paid team, a totals row. */
    record EntryRows(List<String> header, List<List<Object>> rows, List<Object> totals) {}

    EntryRows buildEntryRows(Document meet) {
        Rulebook r = rulebooks.current();
        List<Map<?, ?>> regs = new ArrayList<>();
        for (Object o : list(meet.get("registeredTeams"))) {
            if (o instanceof Map<?, ?> m && !Boolean.FALSE.equals(m.get("isActive")) && isPaid(m)) {
                regs.add(m);
            }
        }
        List<Columns> columns = entryColumns(r, meet, regs);
        List<String> header = new ArrayList<>(List.of("#", "Team", "Coach", "Coach phone"));
        for (Columns c : columns) {
            c.labels().forEach(l -> header.add(c.word() + " " + l));
            header.add(c.word() + " total");
        }
        header.addAll(List.of("Total players", "Amount paid (\u20b9)", "Paid on"));

        List<List<Object>> rows = new ArrayList<>();
        for (Map<?, ?> reg : regs) {
            List<Map<?, ?>> players = paidPlayers(reg);
            Object team = reg.get("team");
            Object coach = reg.get("coach");
            List<String> names = new ArrayList<>();
            for (String k : List.of("firstName", "lastName")) {
                if (JsValues.truthy(JsValues.get(coach, k))) {
                    names.add(JsValues.string(JsValues.get(coach, k)));
                }
            }
            List<Object> row = new ArrayList<>();
            row.add(0.0);
            row.add(JsValues.truthy(JsValues.get(team, "name")) ? JsValues.get(team, "name") : "");
            row.add(String.join(" ", names));
            row.add(JsValues.truthy(JsValues.get(coach, "phone")) ? JsValues.get(coach, "phone") : "");
            for (Columns c : columns) {
                List<Map<?, ?>> mine = players.stream()
                        .filter(p -> c.gender().equals(p.get("gender")))
                        .toList();
                for (Object g : c.groups()) {
                    row.add((double) mine.stream()
                            .filter(p -> Js.strictEquals(p.get("ageGroup"), g))
                            .count());
                }
                row.add((double) mine.size());
            }
            row.add((double) players.size());
            row.add(amountPaid(reg));
            Object paidOn = JsValues.truthy(reg.get("paymentVerifiedAt"))
                    ? reg.get("paymentVerifiedAt")
                    : reg.get("submittedAt");
            row.add(ddmmyyyy(paidOn));
            rows.add(row);
        }
        rows.sort((a, b) -> LocaleCompare.compare(JsValues.string(a.get(1)), JsValues.string(b.get(1))));
        for (int i = 0; i < rows.size(); i++) {
            rows.get(i).set(0, (double) (i + 1));
        }
        List<Object> totals = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            if (i == 1) {
                totals.add("TOTAL");
            } else if (i < 4 || i == header.size() - 1) {
                totals.add("");
            } else {
                double sum = 0;
                for (List<Object> row : rows) {
                    double n = Js.toNumber(row.get(i));
                    sum += Double.isNaN(n) ? 0 : n;
                }
                totals.add(sum);
            }
        }
        return new EntryRows(header, rows, totals);
    }

    /** {@code entriesWorkbook(competitionId)}. */
    public Download entries(Object competitionId) {
        Document meet = meet(competitionId, true);
        EntryRows built = buildEntryRows(meet);
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet ws = wb.createSheet("Entries");
            Styles styles = new Styles(wb);
            int start = titleRows(ws, styles, meetLines(meet, "Paid entries"));
            table(ws, styles, start, built.header(), built.rows(), built.totals());
            return new Download(
                    write(wb),
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "entries-" + safeName(meet.get("name")) + "-" + today() + ".xlsx");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- lots

    private record Category(String competitionType, String gender, Object ageGroup, String folder, String file) {}

    private List<Category> lotCategories(Rulebook r, Document meet) {
        boolean allAges = Eligibility.runsAllAges(meet);
        Object custom = Eligibility.customAgeGroupsOf(meet);
        List<Category> out = new ArrayList<>();
        for (Object t : list(meet.get("competitionTypes"))) {
            String type = slug(t);
            for (String[] g : GENDERS) {
                List<Object> groups = Eligibility.sortAgeGroups(
                        r, new ArrayList<>(new LinkedHashSet<>(Eligibility.categoryAgeGroups(meet, g[0]))), custom);
                for (Object ageGroup : groups) {
                    boolean keep = !allAges
                            || (ALL_AGES.equals(ageGroup)
                                    ? "competition_2".equals(type)
                                    : !"competition_2".equals(type));
                    if (keep) {
                        out.add(new Category(
                                type,
                                g[0],
                                ageGroup,
                                TYPE_LABEL.getOrDefault(type, type),
                                g[1] + " - " + safeName(Eligibility.ageGroupLabel(ageGroup, custom)) + ".xlsx"));
                    }
                }
            }
        }
        return out;
    }

    /** {@code toCompetitionTypeSlug}: a slug or display name to its slug, anything else {@code competition_1}. */
    private static String slug(@Nullable Object type) {
        for (CompetitionType t : CompetitionType.values()) {
            if (t.display().equals(type) || t.wire().equals(type)) {
                return t.wire();
            }
        }
        return CompetitionType.COMPETITION_1.wire();
    }

    private record LotRows(String lotHeader, List<List<Object>> rows, boolean drawn) {}

    private record Item(@Nullable Double lot, String name) {}

    static LotRows buildLotRows(Map<String, Object> roster) {
        boolean playerWise = Boolean.TRUE.equals(roster.get("playerWise"));
        List<Item> items = new ArrayList<>();
        for (Object o : list(roster.get(playerWise ? "athletes" : "teams"))) {
            Object name = playerWise ? JsValues.get(JsValues.get(o, "team"), "name") : JsValues.get(o, "name");
            Object lot = JsValues.get(o, "lotNo");
            items.add(new Item(
                    lot instanceof Number n ? n.doubleValue() : null,
                    JsValues.truthy(name) ? JsValues.string(name) : ""));
        }
        items.sort((a, b) -> {
            Double x = a.lot();
            Double y = b.lot();
            if (x != null && y != null) {
                return Double.compare(x, y);
            }
            if ((x != null) != (y != null)) {
                return x != null ? -1 : 1;
            }
            return LocaleCompare.compare(a.name(), b.name());
        });
        List<List<Object>> rows = new ArrayList<>();
        boolean drawn = false;
        for (Item i : items) {
            drawn |= i.lot() != null;
            List<Object> row = new ArrayList<>();
            row.add(i.lot() != null ? i.lot() : "");
            row.add(i.name());
            rows.add(row);
        }
        return new LotRows(playerWise ? "Lot" : "Team Lot", rows, drawn);
    }

    /** {@code streamLotsZip(competitionId, res)}: the ZIP's bytes, one workbook per category that has entries. */
    public Download lots(Object competitionId) {
        Rulebook r = rulebooks.current();
        Document meet = meet(competitionId, false);
        Object custom = Eligibility.customAgeGroupsOf(meet);
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                ZipOutputStream zip = new ZipOutputStream(bytes)) {
            List<String> names = new ArrayList<>();
            List<byte[]> files = new ArrayList<>();
            for (Category cat : lotCategories(r, meet)) {
                Map<String, Object> filters = new LinkedHashMap<>();
                filters.put("competitionType", cat.competitionType());
                filters.put("gender", cat.gender());
                filters.put("ageGroup", cat.ageGroup());
                Map<String, Object> roster = orders.roster(competitionId, filters);
                LotRows built = buildLotRows(roster);
                if (built.rows().isEmpty()) {
                    continue;
                }
                try (XSSFWorkbook wb = new XSSFWorkbook()) {
                    XSSFSheet ws = wb.createSheet("Lots");
                    Styles styles = new Styles(wb);
                    List<String> lines = meetLines(
                            meet,
                            ("Male".equals(cat.gender()) ? "Boys" : "Girls") + " "
                                    + Eligibility.ageGroupLabel(cat.ageGroup(), custom) + " \u2014 " + cat.folder());
                    Object at = roster.get("lotsDrawnAt");
                    lines.add(
                            built.drawn()
                                    ? ("Lots drawn "
                                                    + (JsValues.truthy(at) && at instanceof Date d
                                                            ? STAMP.format(d.toInstant()) + " UTC"
                                                            : ""))
                                            .strip()
                                    : "LOTS NOT DRAWN");
                    int start = titleRows(ws, styles, lines);
                    if (!built.drawn()) {
                        ws.getRow(lines.size() - 1).getCell(0).setCellStyle(styles.red);
                    }
                    table(ws, styles, start, List.of(built.lotHeader(), "Team"), built.rows(), null);
                    names.add(cat.folder() + "/" + cat.file());
                    files.add(write(wb));
                }
            }
            if (files.isEmpty()) {
                entry(
                        zip,
                        "README.txt",
                        "No category of this competition has any entries yet.\n".getBytes(StandardCharsets.UTF_8));
            }
            for (int i = 0; i < files.size(); i++) {
                entry(zip, names.get(i), files.get(i));
            }
            zip.finish();
            return new Download(
                    bytes.toByteArray(),
                    "application/zip",
                    "lots-" + safeName(meet.get("name")) + "-" + today() + ".zip");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void entry(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    // ---- the sheets

    private static byte[] write(XSSFWorkbook wb) throws IOException {
        wb.getProperties().getCoreProperties().setCreator("Unknown"); // ExcelJS's default
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        return out.toByteArray();
    }

    private static final class Styles {
        final XSSFCellStyle bold;
        final XSSFCellStyle header;
        final XSSFCellStyle title;
        final XSSFCellStyle red;

        Styles(XSSFWorkbook wb) {
            XSSFFont boldFont = wb.createFont();
            boldFont.setBold(true);
            bold = wb.createCellStyle();
            bold.setFont(boldFont);
            header = wb.createCellStyle();
            header.setFont(boldFont);
            header.setFillForegroundColor(new XSSFColor(new byte[] {(byte) 0xE7, (byte) 0xE2, (byte) 0xDA}, null));
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            XSSFFont big = wb.createFont();
            big.setBold(true);
            big.setFontHeightInPoints((short) 14);
            title = wb.createCellStyle();
            title.setFont(big);
            XSSFFont redFont = wb.createFont();
            redFont.setBold(true);
            redFont.setColor(new XSSFColor(new byte[] {(byte) 0xC0, 0, 0}, null));
            red = wb.createCellStyle();
            red.setFont(redFont);
        }
    }

    /** {@code titleRows}: the lines in column A, the first big and bold; the table starts after a blank row. */
    private static int titleRows(XSSFSheet ws, Styles styles, List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            Cell c = ws.createRow(i).createCell(0);
            c.setCellValue(lines.get(i));
            if (i == 0) {
                c.setCellStyle(styles.title);
            }
        }
        return lines.size() + 2;
    }

    private static void put(Cell cell, @Nullable Object value) {
        if (value instanceof Number n) {
            cell.setCellValue(n.doubleValue());
        } else {
            cell.setCellValue(JsValues.string(value));
        }
    }

    /** {@code table}: header on {@code startRow} (1-based), rows, an optional bold totals row, frozen above the rows. */
    private static void table(
            XSSFSheet ws,
            Styles styles,
            int startRow,
            List<String> header,
            List<List<Object>> rows,
            @Nullable List<Object> totals) {
        Row head = ws.createRow(startRow - 1);
        for (int i = 0; i < header.size(); i++) {
            Cell c = head.createCell(i);
            c.setCellValue(header.get(i));
            c.setCellStyle(styles.header);
        }
        for (int n = 0; n < rows.size(); n++) {
            Row row = ws.createRow(startRow + n);
            for (int i = 0; i < rows.get(n).size(); i++) {
                put(row.createCell(i), rows.get(n).get(i));
            }
        }
        if (totals != null) {
            Row row = ws.createRow(startRow + rows.size());
            for (int i = 0; i < totals.size(); i++) {
                Cell c = row.createCell(i);
                put(c, totals.get(i));
                c.setCellStyle(styles.bold);
            }
        }
        ws.createFreezePane(0, startRow);
        for (int i = 0; i < header.size(); i++) {
            int widest = header.get(i).length();
            for (List<Object> row : rows) {
                Object v = i < row.size() ? row.get(i) : null;
                widest = Math.max(widest, v == null ? 0 : JsValues.string(v).length());
            }
            ws.setColumnWidth(i, Math.min(Math.max(widest + 2, 6), 40) * 256);
        }
    }
}
