#!/usr/bin/env node
'use strict';
/**
 * gen-email: Node's email templates (services/email/templates) as skeletons for Java, rendered by Node itself with
 * sentinel values so every space and line is Node's. A sentinel carries an '&', which the templates' esc() turns into
 * '&amp;': that tells an escaped place ({{field.html}}) from a raw one ({{field}}). Only the branches the senders use
 * are produced (no action link, no reset link): otp.service.js passes neither.
 *
 *   node gen/email.js [--check]
 */
const path = require('node:path');
const { requireServer } = require('../lib/server');
const { BACKEND, writeOrCheck } = require('./output');

const OUT = path.join(BACKEND, 'app', 'src', 'main', 'resources', 'email');
const MARKER = 'tools/node/gen/email.js';
const T = 'src/services/email/templates';
const { generateOTPEmail } = requireServer(`${T}/otp.template`);
const { generatePasswordResetEmail } = requireServer(`${T}/password-reset.template`);
const { generateNotificationEmail } = requireServer(`${T}/notification.template`);

const sentinel = (field) => `\u0001${field}&\u0001`;
const FIELDS = ['otp', 'userName', 'expiryMinutes', 'title', 'message'];

/** Each sentinel back to a token: escaped (and, for the message, newlines as <br>) or raw. */
function skeleton(text) {
  let out = text;
  for (const f of FIELDS) {
    out = out.split(sentinel(f).replace('&', '&amp;')).join(`{{${f}.html}}`).split(sentinel(f)).join(`{{${f}}}`);
  }
  if (out.includes('\u0001')) throw new Error(`gen-email: a sentinel was changed in a way not ported:\n${out}`);
  return out;
}

function build() {
  const data = Object.fromEntries(FIELDS.map((f) => [f, sentinel(f)]));
  const templates = {
    otp: generateOTPEmail(data),
    'password-reset': generatePasswordResetEmail(data),
    notification: generateNotificationEmail(data),
  };
  const out = { generatedBy: `${MARKER} from Node's services/email/templates; do not edit` };
  for (const [name, t] of Object.entries(templates)) {
    out[name] = { subject: skeleton(t.subject), text: skeleton(t.text), html: skeleton(t.html) };
  }
  return { [path.join(OUT, 'templates.json')]: `${JSON.stringify(out, null, 1)}\n` };
}

if (require.main === module) {
  const check = process.argv.includes('--check');
  process.exitCode = writeOrCheck('gen-email', build(), [OUT], MARKER, check) ? 1 : 0;
}
module.exports = { build };
