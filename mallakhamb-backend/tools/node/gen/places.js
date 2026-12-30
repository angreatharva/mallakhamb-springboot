#!/usr/bin/env node
'use strict';
/**
 * gen-places: Node's India town list ("competitions near me", GeoNames, CC BY 4.0) for PlaceLookup.java, copied as is.
 *
 *   node gen/places.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { SERVER } = require('../lib/server');
const { BACKEND, writeOrCheck } = require('./output');

const OUT = path.join(BACKEND, 'app', 'src', 'main', 'resources', 'places', 'india-towns.json');

const build = () => ({ [OUT]: fs.readFileSync(path.join(SERVER, 'src', 'services', 'competition', 'india-towns.json'), 'utf8').replace(/\r\n/g, '\n') });

if (require.main === module) process.exitCode = writeOrCheck('gen-places', build(), [], '', process.argv.includes('--check')) ? 1 : 0;
module.exports = { build };
