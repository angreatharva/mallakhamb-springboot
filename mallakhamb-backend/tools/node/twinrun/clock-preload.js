'use strict';
/**
 * Preloaded into the Node server the twin-run starts: `Date` begins at TWINRUN_CLOCK_START (an ISO instant) and
 * advances with real time, so every run (and later the Java side, through its Clock bean) starts at the same
 * instant. Only Date is faked: faking timers deadlocks the Mongo driver (04 §2).
 */
const FakeTimers = require('@sinonjs/fake-timers');

const start = process.env.TWINRUN_CLOCK_START;
if (!start || Number.isNaN(Date.parse(start))) {
  throw new Error('twinrun clock: TWINRUN_CLOCK_START must be an ISO instant');
}
// TWINRUN_CLOCK_FROZEN=true (contract oracles): the clock never moves, so tokens and cookie dates are the same on
// every run; the twin-run itself leaves it unset.
const frozen = process.env.TWINRUN_CLOCK_FROZEN === 'true';
const clock = FakeTimers.install({ now: Date.parse(start), toFake: ['Date'], shouldAdvanceTime: !frozen, advanceTimeDelta: 5 });
// The interval that moves the clock must not keep a finished script alive.
clock.attachedInterval?.unref?.();
