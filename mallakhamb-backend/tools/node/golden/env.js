'use strict';
/**
 * The fixed environment every golden vector is computed in. Required first by
 * generate.js and verify.js, before any engine module loads.
 *
 * - TZ=UTC: `new Date('2026-12-12T00:00')` (no zone) is read in local time by
 *   JS. Production's systemd units don't set TZ, so Node uses the VM's zone;
 *   that is an open question (MIGRATION-STATUS). Vectors pin UTC.
 * - A frozen clock: engines that default `at = new Date()` or read
 *   `Date.now()` see this instant, so vectors don't depend on the day they
 *   were generated. Java engines take a Clock and are tested at the same instant.
 */
const FIXED_NOW = '2026-11-24T06:30:00.000Z';

process.env.TZ = 'UTC';

const RealDate = Date;
const fixedMs = RealDate.parse(FIXED_NOW);

class FrozenDate extends RealDate {
  constructor(...args) {
    if (args.length === 0) super(fixedMs);
    else super(...args);
  }
  static now() {
    return fixedMs;
  }
}
// Date(...) called without `new` returns a string of "now"; keep that frozen too.
const FrozenDateFn = new Proxy(FrozenDate, {
  apply: () => new RealDate(fixedMs).toString(),
});
globalThis.Date = FrozenDateFn;

module.exports = { FIXED_NOW, TZ: 'UTC', RealDate };
