#!/usr/bin/env node
'use strict';
/**
 * The MKXL2 (flat, many teams in one sheet) workbooks the desk Excel oracles upload (contract/walkinexcel.js,
 * contract/deskexcel.js), written once into contract/excel/ and committed (a workbook's zip carries the time it was
 * written). Each starts from Node's own template; the header row and the column order are the template's unless a file
 * says otherwise.
 *
 *   node contract/excel-flat-fixtures.js
 */
const fs = require('node:fs');
const path = require('node:path');
const ExcelJS = require('../../../../Server/node_modules/exceljs');
const WalkInExcelService = require('../../../../Server/src/services/walk-in/excel.service');

const DIR = path.join(__dirname, '..', '..', '..', 'contract', 'excel');
const COLS = ['number', 'team', 'coachName', 'email', 'phone', 'coachPw', 'playerPw', 'player', 'dob', 'gender', 'group', 'apparatus'];

async function template(edit) {
  const wb = new ExcelJS.Workbook();
  await wb.xlsx.load(await new WalkInExcelService().template());
  await edit(wb, wb.getWorksheet('Players'));
  return Buffer.from(await wb.xlsx.writeBuffer());
}

/** One row of the flat sheet: values by COLS position; undefined leaves the cell empty; { v, fmt } sets a number format. */
function put(ws, r, values) {
  values.forEach((v, i) => {
    if (v === undefined) return;
    const cell = ws.getRow(r).getCell(i + 1);
    if (v && typeof v === 'object' && 'fmt' in v) {
      cell.value = v.v;
      cell.numFmt = v.fmt;
    } else cell.value = v;
  });
}

const flat = (rows, startRow = 2) => template((wb, ws) => rows.forEach((row, i) => put(ws, startRow + i, row)));
const d = (y, m, day) => new Date(Date.UTC(y, m - 1, day));

const FILES = {
  // the desk's own coach (coach@x.test, Cy Coach) and another team: every kind of cell, name and apparatus
  'flat-good.xlsx': () => flat([
    [1, 'Tigers', 'Cy Coach', ' COACH@X.TEST ', '9000000001', undefined, undefined, '  zara   khan ', '2015-03-03', 'f', '', 'Rope'],
    [2, undefined, undefined, undefined, undefined, undefined, undefined, 'Atharva Rajesh Angre', '08/09/2014', 'Male', 'U12', 'pole + hanging'],
    ['', undefined, undefined, undefined, undefined, undefined, undefined, 'Meera', '2013-07-07', 'Female', 'Under 14', 'Rope'],
    [4, undefined, undefined, undefined, undefined, undefined, undefined, 'Om Patil', { v: d(2016, 1, 1), fmt: 'dd/mm/yyyy' }, 'boy', 'under10', 'Pole, Rope and Hanging'],
    [5, undefined, undefined, undefined, undefined, undefined, undefined, 'Ravi Kale', { v: d(2015, 5, 12), fmt: 'mm/dd/yyyy' }, 'Male', 'Under 12', 'Ladder'],
    [6, undefined, undefined, undefined, undefined, undefined, undefined, 'Tara Nair', { v: d(2014, 6, 20), fmt: 'mm-dd-yy' }, 'Girls', 'Custom Open', 'Rope; pole'],
    [7, undefined, undefined, undefined, undefined, undefined, undefined, 'Asha Rao', '31/02/2014', 'F', 'Over 99', ''],
    [8, undefined, undefined, undefined, undefined, undefined, undefined, 'Kai Lee', '04/04/14', 'X', 'Under 12', 'Pole'],
    [9, undefined, undefined, undefined, undefined, undefined, undefined, 'Sai Dev', 'yesterday', '', '', 'Pole'],
    [10, undefined, undefined, undefined, undefined, undefined, undefined, 'Neha Shah', '', 'F', '', 'Rope'],
    [11, 'Hawks', 'Dee Other', 'dee@x.test', '9000000002', 'Dee-Pass-123', 'Kids-Pass-2', 'Leo Das', '2014-03-03', 'Male', '', 'Pole'],
    [12, 'Hawks', 'Dee Other', 'dee@x.test', '9000000002', undefined, undefined, 'Max Roy', '2015-02-02', 'Male', '', 'Hanging'],
  ]),
  // no # column, Yes/No apparatus columns instead of one list, the header on the third row, a title above it
  'flat-yesno.xlsx': () => template((wb, ws) => {
    ws.spliceRows(1, 0, ['Registration sheet'], []);
    const header = ['Team', 'Coach', 'Email', 'Mobile', 'Password', 'Player Default Password', 'Athlete', 'DOB (DD/MM/YYYY)', 'Sex', 'Group', 'Pole', 'Rope', 'Hanging'];
    header.forEach((h, i) => { ws.getRow(3).getCell(i + 1).value = h; });
    for (let c = header.length + 1; c <= 12; c += 1) ws.getRow(3).getCell(c).value = null;
    const rows = [
      ['Tigers', 'Cy Coach', 'coach@x.test', '9000000001', '', '', 'Zed One', '2015-03-03', 'Male', '', 'Yes', 'no', 'x'],
      ['Tigers', 'Cy Coach', 'coach@x.test', '9000000001', '', '', 'Zoe Two', '2015-03-04', 'Female', '', '', 'TRUE', ''],
      ['Tigers', 'Cy Coach', 'coach@x.test', '9000000001', '', '', 'Zan Three', '2015-03-05', 'Male', '', 'maybe', 'yes', ''],
      ['Tigers', 'Cy Coach', 'coach@x.test', '9000000001', '', '', 'Zia Four', '2015-03-06', 'Female', '', '', '', ''],
    ];
    rows.forEach((row, i) => row.forEach((v, c) => { ws.getRow(4 + i).getCell(c + 1).value = v; }));
  }),
  // a required column missing (Coach Phone), then the header row found but not the template's
  'flat-missing-phone.xlsx': () => template((wb, ws) => {
    ws.getRow(1).getCell(5).value = 'Telephone';
    put(ws, 2, [1, 'Tigers', 'Cy Coach', 'coach@x.test', '9000000001', '', '', 'Zed One', '2015-03-03', 'Male', '', 'Pole']);
  }),
  // headings only
  'flat-empty.xlsx': () => flat([]),
  // a sheet that is not the first holds the headings
  'flat-second-sheet.xlsx': async () => {
    const wb = new ExcelJS.Workbook();
    wb.addWorksheet('Cover').getCell('A1').value = 'nothing here';
    const ws = wb.addWorksheet('Data');
    ['#', 'Team Name', 'Coach Name', 'Coach Email', 'Coach Phone', 'Player Name', 'Date of Birth', 'Gender', 'Apparatus'].forEach((h, i) => { ws.getRow(2).getCell(i + 1).value = h; });
    [[1, 'Tigers', 'Cy Coach', 'coach@x.test', 9000000001, 'Zed One', '2015-03-03', 'Male', 'Pole']].forEach((row) => row.forEach((v, i) => { ws.getRow(3).getCell(i + 1).value = v; }));
    return Buffer.from(await wb.xlsx.writeBuffer());
  },
  // the bulk import: three teams of new and existing coaches, mapped rows, every kind of row status
  'bulk-teams.xlsx': () => flat([
    // a new coach and a new team: new players, one already registered (no team), one held by another team at this level
    [1, 'SGAM', 'Rajesh Amrale', 'Rajesh@X.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Atharva Angre', '08/09/2014', 'Male', '', 'Pole, Hanging'],
    [2, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Mayur Pashte', '28/11/2014', 'Male', 'Under 14', 'Pole'],
    [3, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Meera Joshi', '07/07/2013', 'Female', '', 'Rope'],
    [4, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Zoe Kim', '05/05/2013', 'Female', '', 'Rope'],
    [5, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Neha Shah', '01/01/2014', 'Female', '', 'Rope'],
    [6, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Bad Date', '31/02/2014', 'Male', '', 'Pole'],
    // an existing coach (Dee, team Lions) written as another team: an entered athlete (mapped), a new one, a different gender
    [7, 'Lions B', 'Dee Coach', 'c2@x.test', '9999999999', 'Whatever-1', 'Kids-Pass-9', 'Om Patil', '01/01/2016', 'Male', 'Under 14', 'Hanging'],
    [8, 'Lions B', 'Dee Coach', 'c2@x.test', '9999999999', 'Whatever-1', 'Kids-Pass-9', 'Ria Mehta', '10/10/2015', 'Female', '', 'Rope'],
    // the same child under two coaches
    [9, 'Lions B', 'Dee Coach', 'c2@x.test', '9999999999', 'Whatever-1', 'Kids-Pass-9', 'Atharva Angre', '08/09/2014', 'Male', '', 'Pole'],
    // a coach with no account, whose name matches an existing coach: the admin chooses
    [10, 'Hawks X', 'Cyra Coach', 'cyra.new@x.io', '9000000003', 'Coach-Pass-3', 'Kids-Pass-3', 'Uma Rao', '02/02/2015', 'Female', '', 'Rope'],
    // a new coach with a weak password
    [11, 'Weak', 'Wanda Weak', 'wanda@x.io', '9111111111', 'weak', 'Kids-Pass-3', 'Wes Weak', '03/03/2015', 'Male', '', 'Pole'],
    // one coach, two team names
    [12, 'Twin A', 'Tom Twin', 'tom@x.io', '9222222222', 'Coach-Pass-4', 'Kids-Pass-4', 'Tim Twin', '04/04/2015', 'Male', '', 'Pole'],
    [13, 'Twin B', 'Tom Twin', 'tom@x.io', '9222222222', 'Coach-Pass-4', 'Kids-Pass-4', 'Tess Twin', '05/05/2015', 'Female', '', 'Rope'],
    // a deactivated coach
    [14, 'Idle', 'Ina Idle', 'inactive.coach@x.test', '9333333333', '', '', 'Ian Idle', '06/06/2015', 'Male', '', 'Pole'],
    // the submitted team (Hawks, coach Cyra): a new athlete needs an unlock; Max Roy is already entered
    [15, 'Hawks', 'Cyra Coach', 'c3@x.test', '9000000003', '', '', 'Max Roy', '02/02/2015', 'Male', '', 'Pole'],
    [16, 'Hawks', 'Cyra Coach', 'c3@x.test', '9000000003', '', '', 'Nia New', '09/09/2015', 'Female', '', 'Rope'],
    // a coach without a team (Noteam): the team is made; the phone and the Player Password are filled
    // a Date cell in a month-first format with the day at most 12: it may have been read the wrong way round
    [19, 'SGAM', 'Rajesh Amrale', 'rajesh@x.io', '9876543210', 'Coach-Pass-1', 'Kids-Pass-1', 'Dina Dhar', { v: d(2015, 8, 5), fmt: 'mm/dd/yyyy' }, 'Female', '', 'Rope'],
    // an existing coach who already has a Player Password: the sheet's passwords are ignored
    [18, 'Eagles', 'Fresh Coach', 'c5@x.test', '9000000005', 'Ignored-2', 'Ignored-3', 'Eli Eight', '08/08/2015', 'Male', '', 'Pole'],
    [17, 'No Team FC', 'Noteam Coach', 'c4@x.test', '9444444444', 'Ignored-1', 'Kids-Pass-5', 'Nat Nine', '07/07/2015', 'Male', '', 'Pole'],
  ]),
  // the sheet again after the import: every row already mapped
  'bulk-again.xlsx': () => flat([
    [1, 'Lions', 'Dee Coach', 'c2@x.test', '9000000002', '', '', 'Om Patil', '01/01/2016', 'Male', '', 'Pole'],
  ]),
  // 21 teams
  'bulk-21-teams.xlsx': () => flat(Array.from({ length: 21 }, (_, i) => [i + 1, `Team ${i}`, `Coach ${i}`, `t${i}@x.test`, '9000000000', 'Coach-Pass-1', 'Kids-Pass-1', `Kid Number${String.fromCharCode(97 + i)}`, '2015-01-01', 'Male', '', 'Pole'])),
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
