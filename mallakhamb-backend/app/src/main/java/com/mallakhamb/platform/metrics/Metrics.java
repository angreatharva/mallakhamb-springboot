package com.mallakhamb.platform.metrics;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.config.NodeEnv;
import io.prometheus.metrics.core.metrics.Counter;
import io.prometheus.metrics.core.metrics.Histogram;
import io.prometheus.metrics.expositionformats.PrometheusTextFormatWriter;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import io.prometheus.metrics.model.snapshots.ClassicHistogramBucket;
import io.prometheus.metrics.model.snapshots.CounterSnapshot;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;
import io.prometheus.metrics.model.snapshots.Labels;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * infrastructure/prometheus/registry.js: the application metrics ({@link MetricNames}) with Node's label values, and the
 * JVM's runtime series in place of Node's {@code nodejs_*}. One per application context, never the global registry. A
 * scrape reads memory only: it never touches the database.
 */
@Component
public class Metrics {

    private static final Set<String> MONGO_COMMANDS = Set.of(
            "find",
            "insert",
            "update",
            "delete",
            "aggregate",
            "count",
            "distinct",
            "findAndModify",
            "getMore",
            "createIndexes");
    private static final int MAX_COLLECTIONS = 60;
    private static final Set<String> LOGIN_ROLES = Set.of("admin", "coach", "judge", "player");
    private static final Set<String> LOGIN_OUTCOMES = Set.of("success", "failure", "locked");
    private static final Set<String> WEBHOOK_EVENTS = Set.of("payment.captured", "payment.failed", "order.paid");
    private static final Set<String> WEBHOOK_OUTCOMES = Set.of("processed", "ignored", "rejected_signature", "error");
    private static final Set<String> EMAIL_PROVIDERS = Set.of("resend", "nodemailer", "gmail-api", "none");
    private static final Set<String> CHECKOUT_FAILURES = Set.of("timeout", "poolClosed", "connectionError");

    private final Map<MetricNames, Counter> counters = new EnumMap<>(MetricNames.class);
    private final Map<MetricNames, Histogram> histograms = new EnumMap<>(MetricNames.class);
    private final Map<MetricNames, AtomicLong> levels = new EnumMap<>(MetricNames.class);
    private final Set<String> collections = ConcurrentHashMap.newKeySet();
    private final PrometheusRegistry runtime = new PrometheusRegistry();
    private final List<String> appInfo;
    private volatile IntSupplier rooms = () -> 0;

    public Metrics(NodeEnv env) {
        String commit = env.getString("GIT_COMMIT", "");
        if (commit.isEmpty()) {
            commit = env.getString("RENDER_GIT_COMMIT", "");
        }
        if (commit.isEmpty()) {
            commit = "dev";
        }
        String service = env.getString("RENDER_SERVICE_NAME", "");
        // `node` is process.version there, the Java runtime version here
        appInfo = List.of(
                commit.substring(0, Math.min(7, commit.length())),
                service.isEmpty() ? "mallakhamb-api" : service,
                System.getProperty("java.runtime.version"));
        for (MetricNames m : MetricNames.values()) {
            String[] labels = m.labels().toArray(String[]::new);
            switch (m.type()) {
                case "counter" ->
                    counters.put(
                            m,
                            Counter.builder()
                                    .name(m.metric())
                                    .labelNames(labels)
                                    .build());
                case "histogram" ->
                    histograms.put(
                            m,
                            Histogram.builder()
                                    .name(m.metric())
                                    .labelNames(labels)
                                    .classicOnly()
                                    .classicUpperBounds(m.buckets().stream()
                                            .mapToDouble(Double::doubleValue)
                                            .toArray())
                                    .build());
                default -> levels.put(m, new AtomicLong());
            }
        }
        JvmMetrics.builder().register(runtime);
    }

    private static String pick(Set<String> allowed, @Nullable Object value) {
        return value instanceof String s && allowed.contains(s) ? s : "other";
    }

    private void count(MetricNames metric, double by, String... labels) {
        Counter counter = java.util.Objects.requireNonNull(counters.get(metric));
        if (labels.length == 0) {
            counter.inc(by);
        } else {
            counter.labelValues(labels).inc(by);
        }
    }

    private void observe(MetricNames metric, double seconds, String... labels) {
        java.util.Objects.requireNonNull(histograms.get(metric))
                .labelValues(labels)
                .observe(seconds);
    }

    /** levelGauge: +1/-1 events, never below zero. */
    private void level(MetricNames metric, int by) {
        java.util.Objects.requireNonNull(levels.get(metric)).updateAndGet(v -> Math.max(0, v + by));
    }

    // ---- HTTP

    /** {@code status} is the status code, or 499 for a request the client abandoned. */
    public void httpRequest(String method, String uri, int status, double seconds) {
        observe(
                MetricNames.HTTP_SERVER_REQUESTS_SECONDS,
                seconds,
                method.toUpperCase(java.util.Locale.ROOT),
                uri,
                String.valueOf(status),
                outcome(status));
    }

    /** Micrometer's {@code outcome}. */
    static String outcome(int status) {
        if (status == 499 || status < 100 || status >= 600) {
            return "UNKNOWN";
        }
        return switch (status / 100) {
            case 1 -> "INFORMATIONAL";
            case 2 -> "SUCCESS";
            case 3 -> "REDIRECTION";
            case 4 -> "CLIENT_ERROR";
            default -> "SERVER_ERROR";
        };
    }

    // ---- MongoDB (MongoMetrics feeds these)

    void poolConnection(int by) {
        level(MetricNames.MONGODB_DRIVER_POOL_SIZE, by);
    }

    void poolCheckedOut(int by) {
        level(MetricNames.MONGODB_DRIVER_POOL_CHECKEDOUT, by);
    }

    void poolWaiting(int by) {
        level(MetricNames.MONGODB_DRIVER_POOL_WAITQUEUESIZE, by);
    }

    void poolCheckoutFailed(String reason) {
        count(MetricNames.MONGODB_DRIVER_POOL_CHECKOUT_FAILED_TOTAL, 1, pick(CHECKOUT_FAILURES, reason));
    }

    void mongoCommand(String command, String collection, boolean ok, double seconds) {
        String label = collection;
        if (!collections.contains(collection)) {
            if (collections.size() >= MAX_COLLECTIONS) {
                label = "other";
            } else {
                collections.add(collection);
            }
        }
        observe(
                MetricNames.MONGODB_DRIVER_COMMANDS_SECONDS,
                seconds,
                pick(MONGO_COMMANDS, command),
                label,
                ok ? "SUCCESS" : "FAILED");
    }

    // ---- Socket.IO

    public void socketConnected() {
        level(MetricNames.SOCKETIO_CONNECTED_CLIENTS, 1);
    }

    public void socketDisconnected() {
        level(MetricNames.SOCKETIO_CONNECTED_CLIENTS, -1);
    }

    /**
     * Counts an event and times its handler. {@code event} is one of the server's registered names, never a client's
     * string. Call the result once, with whether the handler threw.
     */
    public Consumer<Boolean> socketEvent(String event) {
        count(MetricNames.SOCKETIO_EVENTS_RECEIVED_TOTAL, 1, event);
        long start = System.nanoTime();
        return failed -> {
            observe(MetricNames.SOCKETIO_EVENT_HANDLER_SECONDS, (System.nanoTime() - start) / 1e9, event);
            if (failed) {
                count(MetricNames.SOCKETIO_EVENT_ERRORS_TOTAL, 1, event);
            }
        };
    }

    /** Read at scrape time: no I/O. */
    public void socketRooms(IntSupplier source) {
        rooms = source;
    }

    // ---- business

    public void scoreSubmitted(boolean accepted) {
        count(MetricNames.MALLAKHAMB_SCORES_SUBMITTED_TOTAL, 1, accepted ? "accepted" : "rejected");
    }

    public void login(String role, String outcome) {
        count(MetricNames.MALLAKHAMB_AUTH_LOGINS_TOTAL, 1, pick(LOGIN_ROLES, role), pick(LOGIN_OUTCOMES, outcome));
    }

    /** {@code event} comes from the request body: never a label until it has matched the list. */
    public void paymentWebhook(@Nullable Object event, String outcome) {
        count(
                MetricNames.MALLAKHAMB_PAYMENT_WEBHOOKS_TOTAL,
                1,
                pick(WEBHOOK_EVENTS, event),
                pick(WEBHOOK_OUTCOMES, outcome));
    }

    public void emailSent(String provider, boolean sent) {
        count(MetricNames.MALLAKHAMB_EMAILS_SENT_TOTAL, 1, pick(EMAIL_PROVIDERS, provider), sent ? "sent" : "failed");
    }

    public void certificatesIssued(int n) {
        count(MetricNames.MALLAKHAMB_CERTIFICATES_ISSUED_TOTAL, Math.max(0, n));
    }

    public void certificateDownloaded(boolean zip) {
        count(MetricNames.MALLAKHAMB_CERTIFICATE_DOWNLOADS_TOTAL, 1, zip ? "zip" : "pdf");
    }

    // ---- exposition (text format 0.0.4, as prom-client writes it)

    public byte[] scrape() {
        StringBuilder out = new StringBuilder();
        for (MetricNames m : MetricNames.values()) {
            out.append("# HELP ")
                    .append(m.metric())
                    .append(' ')
                    .append(m.help())
                    .append('\n');
            out.append("# TYPE ")
                    .append(m.metric())
                    .append(' ')
                    .append(m.type())
                    .append('\n');
            write(out, m);
            out.append('\n');
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            bytes.write(out.toString().getBytes(StandardCharsets.UTF_8));
            PrometheusTextFormatWriter.create().write(bytes, runtime.scrape());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private void write(StringBuilder out, MetricNames m) {
        String name = m.metric();
        Counter counter = counters.get(m);
        Histogram histogram = histograms.get(m);
        if (counter != null) {
            for (CounterSnapshot.CounterDataPointSnapshot p : counter.collect().getDataPoints()) {
                line(out, name, labels(p.getLabels()), p.getValue());
            }
        } else if (histogram != null) {
            for (HistogramSnapshot.HistogramDataPointSnapshot p :
                    histogram.collect().getDataPoints()) {
                List<String> labels = labels(p.getLabels());
                long cumulative = 0;
                for (ClassicHistogramBucket bucket : p.getClassicBuckets()) {
                    cumulative += bucket.getCount();
                    List<String> withLe = new ArrayList<>();
                    double le = bucket.getUpperBound();
                    withLe.add("le=\"" + (Double.isInfinite(le) ? "+Inf" : JsNumber.toString(le)) + "\"");
                    withLe.addAll(labels);
                    line(out, name + "_bucket", withLe, cumulative);
                }
                line(out, name + "_sum", labels, p.getSum());
                line(out, name + "_count", labels, cumulative);
            }
        } else if (m == MetricNames.APP_INFO) {
            List<String> labels = new ArrayList<>();
            for (int i = 0; i < appInfo.size(); i++) {
                labels.add(label(m.labels().get(i), appInfo.get(i)));
            }
            line(out, name, labels, 1);
        } else if (m == MetricNames.SOCKETIO_ROOMS) {
            line(out, name, List.of(), roomCount());
        } else {
            line(
                    out,
                    name,
                    List.of(),
                    java.util.Objects.requireNonNull(levels.get(m)).get());
        }
    }

    private int roomCount() {
        try {
            return rooms.getAsInt();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static List<String> labels(Labels labels) {
        List<String> out = new ArrayList<>();
        labels.forEach(l -> out.add(label(l.getName(), l.getValue())));
        return out;
    }

    private static String label(String name, String value) {
        return name + "=\"" + value.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"") + "\"";
    }

    private static void line(StringBuilder out, String name, List<String> labels, double value) {
        out.append(name);
        if (!labels.isEmpty()) {
            out.append('{').append(String.join(",", labels)).append('}');
        }
        out.append(' ').append(JsNumber.toString(value)).append('\n');
    }
}
