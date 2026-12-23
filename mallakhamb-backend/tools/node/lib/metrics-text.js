'use strict';
/**
 * A /metrics body as the metrics oracle compares it (mirrored by StepsContractTestBase.metricsText): the runtime series
 * (process_*, nodejs_*, jvm_*) left out, the application's lines sorted, their labels sorted, and every value that
 * depends on timing or on the driver (sums, buckets below +Inf, pool gauges, app_info's version and runtime) masked.
 */
function normalizeMetrics(body) {
  const out = [];
  for (const line of body.split('\n')) {
    if (!line) continue;
    const comment = /^# (?:HELP|TYPE) (\S+)/.exec(line);
    const sample = /^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{(.*)\})? (\S+)$/.exec(line);
    const name = comment ? comment[1] : sample?.[1];
    if (!name || /^(process|nodejs|jvm)_/.test(name)) continue;
    if (comment) {
      out.push(line);
      continue;
    }
    let labels = sample[2] ? sample[2].split(/,(?=[a-z_]+=")/).sort() : [];
    if (name === 'app_info') labels = labels.map((l) => l.replace(/^(version|node)=".*"$/, '$1="<v>"'));
    const timed = name.endsWith('_sum') || name.startsWith('mongodb_driver_pool_') || (name.endsWith('_bucket') && !labels.includes('le="+Inf"'));
    out.push(`${name}${labels.length ? `{${labels.join(',')}}` : ''} ${timed ? '<n>' : sample[3]}`);
  }
  return out.sort().join('\n');
}

module.exports = { normalizeMetrics };
