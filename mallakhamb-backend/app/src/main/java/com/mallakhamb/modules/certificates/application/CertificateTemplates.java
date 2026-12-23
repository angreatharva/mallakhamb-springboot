package com.mallakhamb.modules.certificates.application;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateAlign;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateCase;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateDetectedBy;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateKind;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateMode;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateStatus;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateType;
import com.mallakhamb.kernel.vocabulary.CertificateTemplateWhenNoMatch;
import com.mallakhamb.modules.certificates.domain.CertificateBindings;
import com.mallakhamb.modules.certificates.domain.CertificateField;
import com.mallakhamb.modules.certificates.infrastructure.CertificateDetector;
import com.mallakhamb.modules.certificates.infrastructure.CertificateFonts;
import com.mallakhamb.modules.certificates.infrastructure.CertificateRenderer;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.mongo.fields.CertificateMeetFields;
import com.mallakhamb.platform.mongo.fields.CertificateTemplateFields;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.CountOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * certificate-template.service.js: the certificate template library. An upload (PDF, PNG or JPEG) becomes a canonical
 * one-page PDF plus proposed fields; the Super Admin adjusts the boxes, looks at sample certificates and verifies
 * (which locks it); meets can then use it. Changing a verified template means Duplicate (a new draft). Everything is
 * the Super Admin's; the routes see to that.
 */
@Service
public class CertificateTemplates {

    private static final Logger log = LoggerFactory.getLogger(CertificateTemplates.class);
    private static final String MODEL = "CertificateTemplate";

    /** The route's body limit is this plus 1 KB. */
    public static final int MAX_BYTES = 8 * 1024 * 1024;

    private static final int WARN_BYTES = 2 * 1024 * 1024;
    private static final double A4_WIDTH_PT = 595.28;
    private static final String LOCKED = "This template is verified and locked. Use \"Duplicate & edit\" to change it.";
    private static final String PLAYER_NAME_BIND = "player.fullName";
    private static final String CORRECTION_ENTITY = "certificate_template";
    private static final String CORRECTION_VERIFIED = "CERTIFICATE_TEMPLATE_VERIFIED";
    private static final String WS = "[\\s\\u00a0\\u1680\\u2000-\\u200a\\u2028\\u2029\\u202f\\u205f\\u3000\\ufeff]";
    private static final Pattern VERSION_SUFFIX = Pattern.compile(WS + "*\\(v\\d+\\)\\z");
    private static final Pattern FILE_EXTENSION = Pattern.compile("(?i)\\.(pdf|png|jpe?g)\\z");
    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Pattern KEY_JUNK = Pattern.compile("[^A-Za-z0-9_.\\-]");

    /** What Node's {@code actorOf(req)} gives the template service: who, and the History row's actor type. */
    public record Actor(String id, @Nullable String name, String type) {
        Corrections.Actor forCorrections() {
            return new Corrections.Actor(id, name, type);
        }
    }

    /** A stored template with its one-page PDF (for the PDF route, and for part 3b's issue renders). */
    public record WithPdf(Document template, byte[] pdf) {}

    /** The sample certificates, as ONE PDF. */
    public record Preview(byte[] bytes, List<String> warnings) {}

    private record Sample(String label, Map<String, Object> snapshot) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final Corrections corrections;
    private final CertificateFonts fonts;
    private final CertificateRenderer renderer;
    private final CertificateDetector detector;

    public CertificateTemplates(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            Corrections corrections,
            CertificateFonts fonts,
            CertificateRenderer renderer,
            CertificateDetector detector) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.corrections = corrections;
        this.fonts = fonts;
        this.renderer = renderer;
        this.detector = detector;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    private static ApiException notFound(String id) {
        return ApiException.of(ErrorCode.NOT_FOUND, "Certificate template with id '" + id + "' not found", Map.of());
    }

    // ---- the catalogue ----------------------------------------------------------------------------------------------

    /** {@code catalogue()}: what a field can print, the fonts, the upload limits. */
    public Map<String, Object> catalogue() {
        List<Map<String, Object>> fontList = new ArrayList<>();
        fonts.labels().forEach((key, label) -> {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("key", key);
            f.put("label", label);
            fontList.add(f);
        });
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("maxBytes", MAX_BYTES);
        limits.put("warnBytes", WARN_BYTES);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bindings", CertificateBindings.catalogue());
        out.put("fonts", fontList);
        out.put("limits", limits);
        return out;
    }

    // ---- reads ------------------------------------------------------------------------------------------------------

    /** {@code list()}: every template but the archived ones, the latest change first, with the meets that use it. */
    public List<Map<String, Object>> list() {
        List<Document> rows = mongo.getDb()
                .getCollection(CertificateTemplateFields.COLLECTION)
                .find(Filters.ne(CertificateTemplateFields.STATUS, CertificateTemplateStatus.ARCHIVED.wire()))
                .projection(Projections.exclude(CertificateTemplateFields.PDF))
                .sort(Sorts.descending(CertificateTemplateFields.UPDATED_AT))
                .into(new ArrayList<>());
        List<Object> ids = new ArrayList<>();
        rows.forEach(r -> ids.add(r.get("_id")));
        Map<String, Integer> usage = new HashMap<>();
        for (Document u : mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .aggregate(List.of(
                        Aggregates.match(Filters.in(CertificateMeetFields.TEMPLATE, ids)),
                        Aggregates.group("$" + CertificateMeetFields.TEMPLATE, Accumulators.sum("meets", 1))))) {
            usage.put(String.valueOf(u.get("_id")), u.getInteger("meets"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document r : rows) {
            Map<String, Object> row = new LinkedHashMap<>(r);
            row.put("meets", usage.getOrDefault(String.valueOf(r.get("_id")), 0));
            out.add(row);
        }
        return out;
    }

    /** {@code get(id)}: the template without its PDF. */
    public Document get(String id) {
        Document t = compat.findById(mongo.getDb(), MODEL, id, null);
        if (t == null) {
            throw notFound(id);
        }
        return t;
    }

    /** {@code withPdf(id)}: the template and its stored one-page PDF. */
    public WithPdf withPdf(String id) {
        Document t = compat.findById(mongo.getDb(), MODEL, id, "+pdf");
        if (t == null) {
            throw notFound(id);
        }
        Object pdf = t.get(CertificateTemplateFields.PDF);
        return new WithPdf(t, pdf instanceof Binary b ? b.getData() : new byte[0]);
    }

    // ---- upload -----------------------------------------------------------------------------------------------------

    /** What an upload is, by its first bytes: PDF, PNG or JPEG; or null. */
    static @Nullable String sniff(byte @Nullable [] b) {
        if (b == null || b.length < 8) {
            return null;
        }
        if (b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-') {
            return "application/pdf";
        }
        if ((b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return "image/png";
        }
        if ((b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8 && (b[2] & 0xff) == 0xff) {
            return "image/jpeg";
        }
        return null;
    }

    /** An upload as one-page PDF bytes: what it was, its page count, and the page size when it was made here. */
    private record Canonical(
            CertificateTemplateKind kind, String contentType, byte[] pdf, int pages, double @Nullable [] page) {}

    private Canonical canonicalPdf(byte[] buffer) {
        String type = sniff(buffer);
        if (type == null) {
            throw invalid("Upload a PDF, PNG or JPEG file");
        }
        try {
            if (type.equals("application/pdf")) {
                // shortcut: a PDF that cannot be read is a 500 here. pdf-lib reads leniently: the text "%PDF-1.4 ..."
                // loads,
                // then fails in getPageCount() (a 500 in Node, recorded); a PDF it refuses outright is a 400 whose
                // message
                // is pdf-lib's own, which PDFBox cannot give. Map PDFBox's refusals to that 400 when one is recorded.
                try (PDDocument src = Loader.loadPDF(buffer)) {
                    int pages = src.getNumberOfPages();
                    if (pages < 1) {
                        throw invalid("That PDF has no pages");
                    }
                    if (pages == 1) {
                        return new Canonical(CertificateTemplateKind.PDF, type, buffer.clone(), 1, null);
                    }
                    try (PDDocument out = new PDDocument()) {
                        out.importPage(src.getPage(0));
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        out.save(bytes);
                        return new Canonical(CertificateTemplateKind.PDF, type, bytes.toByteArray(), pages, null);
                    }
                }
            }
            // An image becomes a page at A4 width, aspect kept.
            try (PDDocument doc = new PDDocument()) {
                PDImageXObject image = type.equals("image/png")
                        ? LosslessFactory.createFromImage(doc, readImage(buffer))
                        : JPEGFactory.createFromByteArray(doc, buffer);
                double scale = A4_WIDTH_PT / image.getWidth();
                double height = image.getHeight() * scale;
                PDPage page = new PDPage(new PDRectangle((float) A4_WIDTH_PT, (float) height));
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(image, 0, 0, (float) A4_WIDTH_PT, (float) height);
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                doc.save(bytes);
                return new Canonical(
                        CertificateTemplateKind.IMAGE, type, bytes.toByteArray(), 1, new double[] {A4_WIDTH_PT, height
                        });
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static BufferedImage readImage(byte[] png) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        if (image == null) {
            throw new IOException("that PNG could not be read");
        }
        return image;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String slice(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    /** {@code upload(actor, buffer, { name, fileName })}: the new draft and notes for the person uploading. */
    public Map<String, Object> upload(
            Actor actor, byte @Nullable [] buffer, @Nullable String name, @Nullable String fileName) {
        if (buffer == null || buffer.length == 0) {
            throw invalid("The file is empty");
        }
        if (buffer.length > MAX_BYTES) {
            throw invalid("The file is larger than 8 MB. Export a smaller PDF and try again.");
        }
        Canonical canon = canonicalPdf(buffer);
        double[] page = canon.page();
        List<Map<String, Object>> proposed = List.of();
        if (page == null) {
            try {
                CertificateDetector.Detected d = detector.detect(canon.pdf());
                page = new double[] {d.width(), d.height()};
                proposed = d.fields();
            } catch (IOException | RuntimeException e) {
                log.warn("Certificate field detection failed: {}", e.getClass().getSimpleName());
                page = pageSize(canon.pdf());
            }
        }
        String baseName = JsValues.truthy(name) ? name : JsValues.truthy(fileName) ? fileName : "Certificate";
        String clean = slice(FILE_EXTENSION.matcher(baseName).replaceFirst(""), 120);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("name", clean.isEmpty() ? "Certificate" : clean);
        input.put("status", CertificateTemplateStatus.DRAFT.wire());
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("kind", canon.kind().wire());
        source.put("fileName", slice(fileName == null ? "" : fileName, 200));
        source.put("contentType", canon.contentType());
        source.put("sha256", sha256(buffer));
        source.put("size", buffer.length);
        input.put("source", source);
        input.put("pdf", canon.pdf());
        Map<String, Object> pageSize = new LinkedHashMap<>();
        pageSize.put("width", page[0]);
        pageSize.put("height", page[1]);
        input.put("page", pageSize);
        input.put(
                "detectedBy",
                (proposed.isEmpty() ? CertificateTemplateDetectedBy.MANUAL : CertificateTemplateDetectedBy.TEXT_LAYER)
                        .wire());
        input.put("fields", proposed);
        input.put("createdBy", actor.id());
        Document doc = insert(input);
        log.info(
                "Certificate template uploaded: id={} fields={} kind={}",
                doc.get("_id"),
                proposed.size(),
                canon.kind().wire());

        List<String> notes = new ArrayList<>();
        if (buffer.length > WARN_BYTES) {
            notes.add(
                    "This file is over 2 MB: every certificate download will be at least this size. A smaller export downloads faster on phones.");
        }
        if (canon.pages() > 1) {
            notes.add("The PDF had " + canon.pages() + " pages; only the first is used.");
        }
        if (proposed.isEmpty()) {
            notes.add(
                    canon.kind() == CertificateTemplateKind.IMAGE
                            ? "Images have no text to read, so no fields were found. Add them with \"Add field\" and drag the boxes into place."
                            : "No fields were recognised. Add them with \"Add field\" and drag the boxes into place.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("template", summary(compat.toObject(MODEL, doc)));
        out.put("notes", notes);
        return out;
    }

    /** {@code CertificateTemplate.create(input)}. */
    private Document insert(Map<String, Object> input) {
        Document doc = withoutEmptyOptions(compat.document(MODEL, input));
        mongo.getDb().getCollection(CertificateTemplateFields.COLLECTION).insertOne(doc);
        return doc;
    }

    private static double[] pageSize(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return CertificateDetector.pageSize(doc.getPage(0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code _summary(t)}: the template as it is answered, without its PDF. */
    private static Map<String, Object> summary(Map<String, Object> toObject) {
        Map<String, Object> out = new LinkedHashMap<>(toObject);
        out.remove(CertificateTemplateFields.PDF);
        return out;
    }

    // ---- fields -----------------------------------------------------------------------------------------------------

    private static double numOr(@Nullable Object v, double fallback) {
        double n = CertificateField.number(v);
        return Double.isNaN(n) || n == 0 ? fallback : n;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** {@code num(r?.x)}: a side the box does not have is undefined, and so NaN (a null is 0). */
    private static double side(Map<?, ?> box, String key) {
        return box.containsKey(key) ? CertificateField.number(box.get(key)) : Double.NaN;
    }

    private static Map<String, Object> rectOf(@Nullable Object r, String where, double pageWidth, double pageHeight) {
        Map<?, ?> m = r instanceof Map<?, ?> mm ? mm : Map.of();
        double x = side(m, "x");
        double y = side(m, "y");
        double w = side(m, "w");
        double h = side(m, "h");
        if (!finite(x) || !finite(y) || !finite(w) || !finite(h)) {
            throw invalid(where + ": box is missing");
        }
        if (w < 1 || h < 1) {
            throw invalid(where + ": box is too small");
        }
        if (x < -1 || y < -1 || x + w > pageWidth + 1 || y + h > pageHeight + 1) {
            throw invalid(where + ": box is outside the page");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("x", JsNumber.round(x * 10) / 10);
        out.put("y", JsNumber.round(y * 10) / 10);
        out.put("w", JsNumber.round(w * 10) / 10);
        out.put("h", JsNumber.round(h * 10) / 10);
        return out;
    }

    /** {@code cleanFields(fields, page)}: check and normalise a field list against the catalogue and the page. */
    List<Map<String, Object>> cleanFields(@Nullable Object fields, double pageWidth, double pageHeight) {
        if (!(fields instanceof List<?> list)) {
            throw invalid("fields must be a list");
        }
        if (list.size() > 30) {
            throw invalid("A template can have at most 30 fields");
        }
        Set<String> keys = new HashSet<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Map<?, ?> f = list.get(i) instanceof Map<?, ?> m ? m : Map.of();
            String where = JsValues.truthy(f.get("label"))
                    ? JsValues.string(f.get("label"))
                    : JsValues.truthy(f.get("key")) ? JsValues.string(f.get("key")) : "Field " + (i + 1);
            CertificateBindings.Binding b = CertificateBindings.bindingOf(f.get("bind"));
            if (b == null) {
                throw invalid(where + ": unknown value \""
                        + (f.containsKey("bind") ? JsValues.string(f.get("bind")) : "undefined") + "\"");
            }
            String bindText = JsValues.string(f.get("bind"));
            String key = slice(
                    KEY_JUNK.matcher(JsValues.truthy(f.get("key")) ? JsValues.string(f.get("key")) : bindText)
                            .replaceAll(""),
                    40);
            if (key.isEmpty()) {
                key = "field" + (i + 1);
            }
            while (keys.contains(key)) {
                key = key + "_" + i;
            }
            keys.add(key);
            Map<String, Object> base = new LinkedHashMap<>();
            base.put("key", key);
            base.put("type", b.kind().wire());
            base.put("bind", bindText);
            base.put("label", slice(JsValues.truthy(f.get("label")) ? JsValues.string(f.get("label")) : b.label(), 60));
            Object color = f.get("color");
            base.put("color", color instanceof String c && HEX_COLOR.matcher(c).matches() ? c : "#2E2A7A");
            if (b.kind() == CertificateTemplateType.TEXT) {
                double size = Math.min(200, Math.max(4, numOr(f.get("size"), 28)));
                Map<String, Object> text = new LinkedHashMap<>(base);
                text.put("rect", rectOf(f.get("rect"), where, pageWidth, pageHeight));
                text.put(
                        "font",
                        f.get("font") instanceof String font && fonts.known(font) ? font : CertificateFonts.DEFAULT);
                text.put("size", size);
                text.put("minSize", Math.min(size, Math.max(4, numOr(f.get("minSize"), JsNumber.round(size * 0.55)))));
                text.put(
                        "align",
                        oneOf(
                                f.get("align"),
                                CertificateTemplateAlign.LEFT.wire(),
                                CertificateTemplateAlign.CENTER.wire(),
                                CertificateTemplateAlign.RIGHT.wire()));
                text.put(
                        "case",
                        oneOf(
                                f.get("case"),
                                CertificateTemplateCase.TITLE.wire(),
                                CertificateTemplateCase.AS_IS.wire(),
                                CertificateTemplateCase.UPPER.wire()));
                out.add(text);
                continue;
            }
            Set<String> allowed = new LinkedHashSet<>();
            b.values().forEach(v -> allowed.add(v.value()));
            List<Map<String, Object>> options = new ArrayList<>();
            List<?> rawOptions = f.get("options") instanceof List<?> l ? l : List.of();
            for (int j = 0; j < rawOptions.size(); j++) {
                Map<?, ?> o = rawOptions.get(j) instanceof Map<?, ?> m ? m : Map.of();
                if (!(o.get("value") instanceof String value) || !allowed.contains(value)) {
                    throw invalid(where + ": option " + (j + 1) + " must be one of " + String.join(", ", allowed));
                }
                String label = JsValues.truthy(o.get("label")) ? JsValues.string(o.get("label")) : value;
                Map<String, Object> option = new LinkedHashMap<>();
                option.put("label", slice(label, 40));
                option.put("value", value);
                option.put("rect", rectOf(o.get("rect"), where + " / " + label, pageWidth, pageHeight));
                options.add(option);
            }
            if (options.isEmpty()) {
                throw invalid(where + ": add at least one option");
            }
            Map<String, Object> choice = new LinkedHashMap<>(base);
            choice.put(
                    "mode",
                    oneOf(
                            f.get("mode"),
                            CertificateTemplateMode.STRIKE.wire(),
                            CertificateTemplateMode.CIRCLE.wire(),
                            CertificateTemplateMode.TICK.wire()));
            choice.put("multi", b.multi());
            choice.put(
                    "whenNoMatch",
                    CertificateTemplateWhenNoMatch.LEAVE.wire().equals(f.get("whenNoMatch"))
                            ? CertificateTemplateWhenNoMatch.LEAVE.wire()
                            : CertificateTemplateWhenNoMatch.STRIKE_ALL.wire());
            choice.put("thickness", Math.min(12, Math.max(0.5, numOr(f.get("thickness"), 2))));
            choice.put("options", options);
            out.add(choice);
        }
        return out;
    }

    /** {@code [first, ...others].includes(v) ? v : first}. */
    private static String oneOf(@Nullable Object v, String first, String... others) {
        if (first.equals(v)) {
            return first;
        }
        for (String o : others) {
            if (o.equals(v)) {
                return o;
            }
        }
        return first;
    }

    // ---- editing ----------------------------------------------------------------------------------------------------

    private Document draft(String id) {
        Document t = compat.findById(mongo.getDb(), MODEL, id, null);
        if (t == null) {
            throw notFound(id);
        }
        if (!CertificateTemplateStatus.DRAFT.wire().equals(t.getString(CertificateTemplateFields.STATUS))) {
            throw rule(LOCKED);
        }
        return t;
    }

    /**
     * A text field has no {@code options} in Mongoose ({@code default: undefined} on the document array); the compat's
     * array default would write an empty one. needs-lead: models.json drops {@code default: undefined}, so MongooseCompat
     * cannot tell; until it does, an empty list on a text field is taken out of what is stored and answered.
     */
    @SuppressWarnings("unchecked")
    private static <T> T withoutEmptyOptions(T doc) {
        Object fields = doc instanceof Map<?, ?> m ? m.get(CertificateTemplateFields.FIELDS) : null;
        if (fields instanceof List<?> list) {
            for (Object f : list) {
                if (f instanceof Map<?, ?> field
                        && field.get("options") instanceof List<?> options
                        && options.isEmpty()) {
                    ((Map<String, Object>) field).remove("options");
                }
            }
        }
        return doc;
    }

    private static double pageDimension(Document t, String side) {
        return t.get("page") instanceof Map<?, ?> p && p.get(side) instanceof Number n ? n.doubleValue() : 0;
    }

    /** {@code deepEqual} as Mongoose compares a document array it is about to set: maps by key, numbers by value. */
    private static boolean same(@Nullable Object a, @Nullable Object b) {
        if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
            return x.keySet().equals(y.keySet()) && x.keySet().stream().allMatch(k -> same(x.get(k), y.get(k)));
        }
        if (a instanceof List<?> x && b instanceof List<?> y) {
            if (x.size() != y.size()) {
                return false;
            }
            for (int i = 0; i < x.size(); i++) {
                if (!same(x.get(i), y.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof Number x && b instanceof Number y) {
            return x.doubleValue() == y.doubleValue();
        }
        return Objects.equals(a, b);
    }

    /** {@code t.save()} of a loaded draft with these changes, answered as {@code _summary(t)} does. */
    private Map<String, Object> save(Document t, Map<String, Object> set) {
        Map<String, Object> after = new LinkedHashMap<>(t);
        if (!set.isEmpty()) {
            set.put(CertificateTemplateFields.UPDATED_AT, Date.from(clock.instant()));
            compat.saveTracked(mongo.getDb(), MODEL, t, set, List.of());
            after.putAll(set);
            if (set.values().stream().anyMatch(x -> x instanceof List<?>)) {
                Object v = t.get(CertificateTemplateFields.VERSION);
                after.put(CertificateTemplateFields.VERSION, (v instanceof Number n ? n.intValue() : 0) + 1);
            }
        }
        return summary(withoutEmptyOptions(compat.hydrated(MODEL, after)));
    }

    /** {@code update(actor, id, { name, fields })}. */
    public Map<String, Object> update(String id, @Nullable Object name, @Nullable Object fields) {
        Document t = draft(id);
        Map<String, Object> set = new LinkedHashMap<>();
        if (name != null) {
            String n = JsStrings.trim(JsValues.truthy(name) ? JsValues.string(name) : "");
            if (n.isEmpty()) {
                throw invalid("Give the template a name");
            }
            String kept = JsStrings.trim(slice(n, 120)); // the schema's trim
            if (!kept.equals(t.getString(CertificateTemplateFields.NAME))) {
                set.put(CertificateTemplateFields.NAME, kept);
            }
        }
        if (fields != null) {
            List<Object> cast = new ArrayList<>();
            for (Map<String, Object> f : cleanFields(fields, pageDimension(t, "width"), pageDimension(t, "height"))) {
                Document entry = compat.castPushedEntry(MODEL, CertificateTemplateFields.FIELDS, f, true);
                if (entry.get("options") instanceof List<?> o && o.isEmpty()) {
                    entry.remove("options");
                }
                cast.add(entry);
            }
            Object prior = withoutEmptyOptions(compat.hydrated(MODEL, t)).get(CertificateTemplateFields.FIELDS);
            if (!same(cast, prior)) {
                set.put(CertificateTemplateFields.FIELDS, cast);
            }
        }
        return save(t, set);
    }

    /** {@code rename(actor, id, name)}: any template, whatever its state. */
    public Document rename(String id, @Nullable Object name) {
        String n = JsStrings.trim(JsValues.truthy(name) ? JsValues.string(name) : "");
        if (n.isEmpty()) {
            throw invalid("Give the template a name");
        }
        return findAndSet(id, CertificateTemplateFields.NAME, JsStrings.trim(slice(n, 120)));
    }

    /** {@code findByIdAndUpdate(id, { $set }, { new: true }).lean()}: Mongoose adds {@code updatedAt}, not the PDF. */
    private Document findAndSet(String id, String field, Object value) {
        Document after = mongo.getDb()
                .getCollection(CertificateTemplateFields.COLLECTION)
                .findOneAndUpdate(
                        Filters.eq("_id", new ObjectId(id)),
                        Updates.combine(
                                Updates.set(field, value),
                                Updates.set(CertificateTemplateFields.UPDATED_AT, Date.from(clock.instant()))),
                        new FindOneAndUpdateOptions()
                                .returnDocument(ReturnDocument.AFTER)
                                .projection(Projections.exclude(CertificateTemplateFields.PDF)));
        if (after == null) {
            throw notFound(id);
        }
        return after;
    }

    // ---- the sample certificates ------------------------------------------------------------------------------------

    private static Map<String, Object> snapshot(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private static final List<Sample> SAMPLES = List.of(
            new Sample(
                    "Boy · Pole",
                    snapshot(
                            "fullName",
                            "Aarav Sanjay Patil",
                            "firstName",
                            "Aarav",
                            "lastName",
                            "Patil",
                            "teamName",
                            "Shree Samarth Vyayam Mandir",
                            "coachName",
                            "Sandeep Kale",
                            "gender",
                            "Male",
                            "ageGroup",
                            "Under12",
                            "ageGroupLabel",
                            "Under 12",
                            "apparatus",
                            List.of(CertificateBindings.POLE))),
            new Sample(
                    "Girl · Rope",
                    snapshot(
                            "fullName",
                            "Sanvi Deshpande",
                            "firstName",
                            "Sanvi",
                            "lastName",
                            "Deshpande",
                            "teamName",
                            "Sane Guruji Arogya Mandir",
                            "coachName",
                            "Neha Joshi",
                            "gender",
                            "Female",
                            "ageGroup",
                            "Under14",
                            "ageGroupLabel",
                            "Under 14",
                            "apparatus",
                            List.of(CertificateBindings.ROPE))),
            new Sample(
                    "Two apparatus",
                    snapshot(
                            "fullName",
                            "Ishaan Kulkarni",
                            "firstName",
                            "Ishaan",
                            "lastName",
                            "Kulkarni",
                            "teamName",
                            "Dadar Mallakhamb Kendra",
                            "coachName",
                            "Rahul Shinde",
                            "gender",
                            "Male",
                            "ageGroup",
                            "Above16",
                            "ageGroupLabel",
                            "Above 16",
                            "apparatus",
                            List.of(CertificateBindings.POLE, CertificateBindings.HANGING))));

    /**
     * {@code preview(id, { fields, outline, longestName })}: sample certificates as ONE PDF (one page per sample).
     * {@code fields} lets the editor preview boxes it has not saved.
     */
    public Preview preview(String id, @Nullable Object fields, boolean outline, @Nullable String longestName) {
        WithPdf t = withPdf(id);
        List<?> useFields = fields != null
                ? cleanFields(fields, pageDimension(t.template(), "width"), pageDimension(t.template(), "height"))
                : t.template().get(CertificateTemplateFields.FIELDS) instanceof List<?> l ? l : List.of();
        List<CertificateField> parsed = new ArrayList<>();
        for (Object f : useFields) {
            if (f instanceof Map<?, ?> m) {
                parsed.add(CertificateField.of(m));
            }
        }
        List<CertificateRenderer.Item> samples = new ArrayList<>();
        SAMPLES.forEach(s -> samples.add(new CertificateRenderer.Item(new LinkedHashMap<>(s.snapshot()))));
        if (longestName != null && !longestName.isEmpty()) {
            Map<String, Object> s = new LinkedHashMap<>(SAMPLES.get(0).snapshot());
            s.put("fullName", longestName);
            s.put("gender", "Female");
            s.put("apparatus", List.of(CertificateBindings.ROPE, CertificateBindings.POLE));
            samples.add(new CertificateRenderer.Item(s));
        }
        Map<String, Object> meet = new LinkedHashMap<>();
        meet.put("name", "Sample Competition");
        meet.put("place", "Mumbai");
        meet.put("startDate", Date.from(Instant.parse("2026-12-12T00:00:00Z")));
        meet.put("endDate", Date.from(Instant.parse("2026-12-13T00:00:00Z")));
        CertificateRenderer.Rendered out =
                renderer.renderCombined(new CertificateRenderer.Template(t.pdf(), parsed), samples, meet, outline);
        return new Preview(out.bytes(), out.warnings());
    }

    // ---- verify, duplicate, archive ---------------------------------------------------------------------------------

    /** {@code verify(actor, id)}: draft to verified, which locks it. */
    public Map<String, Object> verify(Actor actor, String id) {
        Document t = draft(id);
        boolean hasName = t.get(CertificateTemplateFields.FIELDS) instanceof List<?> fields
                && fields.stream().anyMatch(f -> f instanceof Map<?, ?> m && PLAYER_NAME_BIND.equals(m.get("bind")));
        if (!hasName) {
            throw rule("Add a Player name field before verifying");
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put(CertificateTemplateFields.STATUS, CertificateTemplateStatus.VERIFIED.wire());
        set.put(CertificateTemplateFields.VERIFIED_BY, new ObjectId(actor.id()));
        set.put(CertificateTemplateFields.VERIFIED_AT, Date.from(clock.instant()));
        Map<String, Object> saved = save(t, set);
        corrections.record(
                actor.forCorrections(),
                CORRECTION_ENTITY,
                Objects.requireNonNull(t.get("_id")),
                CORRECTION_VERIFIED,
                (String) saved.get(CertificateTemplateFields.NAME),
                "Sample certificates checked",
                null,
                Map.of());
        return saved;
    }

    /** {@code duplicate(actor, id)}: a new draft of any template, its version one more. */
    public Map<String, Object> duplicate(Actor actor, String id) {
        WithPdf src = withPdf(id);
        Document t = src.template();
        Object name = t.get(CertificateTemplateFields.NAME);
        // The version is shown next to the name everywhere; don't bake it in.
        String copyName = slice(
                VERSION_SUFFIX
                        .matcher(JsValues.truthy(name) ? JsValues.string(name) : "Certificate")
                        .replaceFirst(""),
                120);
        Object version = t.get(CertificateTemplateFields.VERSION_FIELD);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("name", copyName);
        input.put("version", (version instanceof Number n && n.doubleValue() != 0 ? n.doubleValue() : 1) + 1);
        input.put("parent", t.get("_id"));
        input.put("status", CertificateTemplateStatus.DRAFT.wire());
        input.put("source", t.get("source"));
        input.put("pdf", src.pdf());
        input.put("page", t.get("page"));
        if (t.get(CertificateTemplateFields.DETECTED_BY) != null) {
            input.put("detectedBy", t.get(CertificateTemplateFields.DETECTED_BY));
        }
        input.put("fields", t.get(CertificateTemplateFields.FIELDS));
        input.put("createdBy", actor.id());
        return summary(compat.toObject(MODEL, insert(input)));
    }

    /** {@code archive(actor, id)}: out of the list, unless a meet with certificates on uses it. */
    public Document archive(String id) {
        long inUse = mongo.getDb()
                .getCollection(CertificateMeetFields.COLLECTION)
                .countDocuments(
                        Filters.and(
                                Filters.eq(CertificateMeetFields.TEMPLATE, new ObjectId(id)),
                                Filters.eq(CertificateMeetFields.ENABLED, true)),
                        new CountOptions().limit(1));
        if (inUse > 0) {
            throw rule("A meet with certificates switched on uses this template. Switch it to another template first.");
        }
        return findAndSet(id, CertificateTemplateFields.STATUS, CertificateTemplateStatus.ARCHIVED.wire());
    }
}
