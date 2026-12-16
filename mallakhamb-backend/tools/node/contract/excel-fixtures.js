#!/usr/bin/env node
'use strict';
/**
 * The filled workbooks the walk-in Excel oracle uploads (contract/walkinexcel.js), written once into
 * contract/excel/ and committed: a workbook's zip carries the time it was written, so rebuilding them on every
 * recording would change the bytes. Each starts from Node's own template (WalkInExcelService.template()).
 *
 *   node contract/excel-fixtures.js
 */
const fs = require('node:fs');
const path = require('node:path');
const ExcelJS = require('../../../../Server/node_modules/exceljs');
const WalkInExcelService = require('../../../../Server/src/services/walk-in/excel.service');

const DIR = path.join(__dirname, '..', '..', '..', 'contract', 'excel');

async function fromTemplate(edit) {
  const wb = new ExcelJS.Workbook();
  await wb.xlsx.load(await new WalkInExcelService().template());
  await edit(wb, wb.getWorksheet('Players'), wb.getWorksheet('Coach'));
  return Buffer.from(await wb.xlsx.writeBuffer());
}

const coach = (sheet, values) => values.forEach((v, i) => { sheet.getRow(i + 1).getCell(2).value = v; });
const player = (sheet, r, values) => values.forEach((v, i) => { if (v !== undefined) sheet.getRow(r).getCell(i + 1).value = v; });

const FILES = {
  // every kind of cell the reader turns into text, and every per-cell refusal
  'good.xlsx': () => fromTemplate((wb, players, c) => {
    coach(c, ['  Cy ', 'Coach', ' COACH@X.TEST ', '9000000001', 'Tigers']);
    player(players, 2, ['aarav', 'sharma', new Date(Date.UTC(2014, 7, 5)), 'Male', '', 'Yes', 'no', 'x']);
    player(players, 3, ['  priya   devi ', 'kumar', '05/08/2015', 'f', 'Under 12', 'YES', 'y', '']);
    player(players, 4, [{ richText: [{ text: 'ri' }, { text: 'ya' }] }, { formula: '"PA"&"TIL"', result: 'PATIL' }, '2013-02-30', 'boy', 'under10', 'maybe', '', '']);
    player(players, 6, ['', '', '', '', 'Over 99']);
    player(players, 7, [12345, 'nair', '1-1-2016', 'GIRLS', 'Under14', 'TRUE', '1', '-']);
    player(players, 8, ['asha', 'rao', '2014-02-03', 'Female', 'Under14', 'no', 'yes', 'no']);
    player(players, 9, ['kai', 'lee', '04.04.2014', 'm', '', 'yes', '', '']);
    player(players, 10, ['dev', 'joshi', 'yesterday', '', 'Under 16', '', 'false', 'n']);
  }),
  // the same coach, one player already on the form and one new
  'again.xlsx': () => fromTemplate((wb, players, c) => {
    coach(c, ['New', 'Coach', 'nobody@x.test', '', '']);
    player(players, 2, ['ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', 'No', 'Yes', 'No']);
    player(players, 3, ['zara', 'khan', '2015-03-03', 'Female', '', 'Yes', '', '']);
    player(players, 4, ['zara', 'khan', '2015-03-03', 'Female', '', 'Yes', '', '']);
  }),
  // real boolean cells (ExcelJS reads them as true / false)
  'booleans.xlsx': () => fromTemplate((wb, players) => {
    player(players, 2, ['bool', 'kid', '2014-01-01', true, '', true, false, true]);
  }),
  'blank.xlsx': () => fromTemplate(() => {}),
  'old-version.xlsx': () => fromTemplate((wb, players) => { players.getCell('Z1').value = 'MKXL0'; }),
  'columns-changed.xlsx': () => fromTemplate((wb, players) => { players.getCell('B1').value = 'Surname'; }),
  'too-many.xlsx': () => fromTemplate((wb, players) => {
    for (let r = 2; r <= 202; r += 1) player(players, r, [`kid${r}`, 'many', '2014-01-01', 'Male', '', 'Yes', '', '']);
  }),
  'forty.xlsx': () => fromTemplate((wb, players) => {
    for (let r = 2; r <= 41; r += 1) player(players, r, [`row${r}`, 'forty', '2014-01-01', 'Male', '', 'Yes', '', '']);
  }),
  'no-sheets.xlsx': async () => {
    const wb = new ExcelJS.Workbook();
    wb.addWorksheet('Sheet1').getCell('A1').value = 'hello';
    return Buffer.from(await wb.xlsx.writeBuffer());
  },
};

(async () => {
  fs.mkdirSync(DIR, { recursive: true });
  for (const [name, make] of Object.entries(FILES)) {
    fs.writeFileSync(path.join(DIR, name), await make());
    console.log(name);
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
