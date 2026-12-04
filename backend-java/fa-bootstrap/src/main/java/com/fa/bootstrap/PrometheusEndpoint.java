package com.fa.bootstrap;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.distribution.HistogramSnapshot;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.stereotype.Component;

/**
 * 零外部依赖的 Prometheus exposition（0.0.4）端点，暴露在 {@code /actuator/prometheus}。
 *
 * <p>为什么不引入 micrometer-registry-prometheus：在离线构建环境下无需拉新包，
 * 直接遍历已有的 {@link MeterRegistry} 就能输出标准 Counter / Gauge / Timer / Summary，
 * 供容器内网 Prometheus 抓取（nginx 不转发 /actuator/**，不会暴露到公网）。
 */
@Component
@Endpoint(id = "prometheus")
public class PrometheusEndpoint {

    private final MeterRegistry registry;

    public PrometheusEndpoint(MeterRegistry registry) {
        this.registry = registry;
    }

    @ReadOperation(produces = "text/plain; version=0.0.4; charset=utf-8")
    public String scrape() {
        StringBuilder sb = new StringBuilder(4096);
        Set<String> declared = new HashSet<>();
        for (Meter m : registry.getMeters()) {
            String baseName = sanitizeName(m.getId().getName());
            List<Tag> tags = m.getId().getTags();
            if (m instanceof Counter c) {
                emitType(sb, declared, baseName, "counter", m.getId().getDescription());
                sb.append(baseName).append(formatTags(tags)).append(' ')
                        .append(formatNum(c.count())).append('\n');
            } else if (m instanceof Gauge g) {
                double val = g.value();
                if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                    emitType(sb, declared, baseName, "gauge", m.getId().getDescription());
                    sb.append(baseName).append(formatTags(tags)).append(' ')
                            .append(formatNum(val)).append('\n');
                }
            } else if (m instanceof Timer t) {
                String name = baseName.endsWith("_seconds") ? baseName : baseName + "_seconds";
                HistogramSnapshot snap = t.takeSnapshot();
                emitType(sb, declared, name, "summary", m.getId().getDescription());
                for (CountAtBucket b : snap.histogramCounts()) {
                    sb.append(name).append("_bucket")
                            .append(formatTagsWithLe(tags, formatNum(b.bucket(TimeUnit.SECONDS))))
                            .append(' ').append(formatNum(b.count())).append('\n');
                }
                sb.append(name).append("_count").append(formatTags(tags)).append(' ')
                        .append(snap.count()).append('\n');
                sb.append(name).append("_sum").append(formatTags(tags)).append(' ')
                        .append(formatNum(snap.total(TimeUnit.SECONDS))).append('\n');
                sb.append(name).append("_max").append(formatTags(tags)).append(' ')
                        .append(formatNum(snap.max(TimeUnit.SECONDS))).append('\n');
            } else if (m instanceof DistributionSummary s) {
                emitType(sb, declared, baseName, "summary", m.getId().getDescription());
                sb.append(baseName).append("_count").append(formatTags(tags)).append(' ')
                        .append(s.count()).append('\n');
                sb.append(baseName).append("_sum").append(formatTags(tags)).append(' ')
                        .append(formatNum(s.totalAmount())).append('\n');
                sb.append(baseName).append("_max").append(formatTags(tags)).append(' ')
                        .append(formatNum(s.max())).append('\n');
            }
        }
        return sb.toString();
    }

    private static void emitType(StringBuilder sb, Set<String> declared,
                                 String name, String type, String help) {
        if (!declared.add(name)) {
            return;
        }
        if (help != null && !help.isBlank()) {
            sb.append("# HELP ").append(name).append(' ')
                    .append(help.replace('\n', ' ')).append('\n');
        }
        sb.append("# TYPE ").append(name).append(' ').append(type).append('\n');
    }

    private static String sanitizeName(String raw) {
        String s = raw.replaceAll("[^a-zA-Z0-9_:]", "_");
        if (!s.isEmpty() && Character.isDigit(s.charAt(0))) {
            return "_" + s;
        }
        return s;
    }

    private static String formatTags(List<Tag> tags) {
        if (tags.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < tags.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            Tag t = tags.get(i);
            sb.append(sanitizeName(t.getKey())).append("=\"")
                    .append(escapeVal(t.getValue())).append('"');
        }
        return sb.append('}').toString();
    }

    private static String formatTagsWithLe(List<Tag> tags, String le) {
        StringBuilder sb = new StringBuilder("{");
        for (Tag t : tags) {
            sb.append(sanitizeName(t.getKey())).append("=\"")
                    .append(escapeVal(t.getValue())).append("\",");
        }
        return sb.append("le=\"").append(le).append("\"}").toString();
    }

    private static String escapeVal(String v) {
        return v.replace("\\", "\\\\").replace("\n", "\\n").replace("\"", "\\\"");
    }

    private static String formatNum(double v) {
        if (v == (long) v) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }
}
