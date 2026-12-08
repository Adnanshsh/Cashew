const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');

const source = fs.readFileSync(path.join(__dirname, 'Code.gs'), 'utf8');
const token = 'test-token-owned-by-this-webhook-0001';
const requestId = 'request-1726312345001';
const sample = {amount: 25, currency: 'LYD', category: 'مواصلات', note: '=بنزين'};

function fixture() {
  const rows = [[]];
  const props = new Map([['WEBHOOK_TOKEN', token], ['GEMINI_API_KEY', 'fake-key']]);
  const calls = [];
  const api = {
    ContentService: {
      MimeType: {JSON: 'json'},
      createTextOutput: text => ({setMimeType: () => JSON.parse(text)}),
    },
    PropertiesService: {
      getScriptProperties: () => ({
        getProperty: key => props.get(key),
        setProperty: (key, value) => props.set(key, value),
      }),
    },
    Sheets: {
      Spreadsheets: {
        create: () => ({spreadsheetId: 'test-ledger'}),
        get: () => ({sheets: [{properties: {title: 'Expenses', gridProperties: {rowCount: 1000}}}]}),
        Values: {
          update: ({values}) => { rows[0] = [...values[0]]; },
          append: ({values}, id, range, options) => {
            assert.equal(id, 'test-ledger');
            assert.equal(options.valueInputOption, 'RAW');
            rows.push([...values[0]]);
          },
          get: (id, range) => {
            assert.equal(id, 'test-ledger');
            const [, first, last] = range.match(/![AG](\d+):G(\d*)$/);
            const values = rows.slice(Number(first) - 1, last ? Number(last) : undefined);
            return {values: range.includes('!G') ? values.map(row => [row[6]]) : values};
          },
        },
      },
    },
    LockService: {getScriptLock: () => ({waitLock() {}, releaseLock() {}})},
    UrlFetchApp: {
      fetch: (url, request) => {
        const payload = JSON.parse(request.payload);
        calls.push([url, payload.contents[0].parts[0].text]);
        assert.equal(request.headers['x-goog-api-key'], 'fake-key');
        assert.equal(payload.generationConfig.responseMimeType, 'application/json');
        return {
          getResponseCode: () => 200,
          getContentText: () => JSON.stringify({
            candidates: [{content: {parts: [{text: JSON.stringify(sample)}]}}],
          }),
        };
      },
    },
    Utilities: {
      getUuid: () => crypto.randomUUID(),
      computeHmacSha256Signature: (message, key) => [...crypto
        .createHmac('sha256', key).update(message).digest()].map(n => n > 127 ? n - 256 : n),
    },
    console,
  };
  vm.runInNewContext(source, api);
  api.initializeWebhook();
  return {api, rows, calls};
}

function getParameters(cursor, time = String(Date.now())) {
  return {cursor, time, sig: crypto.createHmac('sha256', token)
    .update(['GET', time, cursor].join('\n')).digest('hex')};
}

test('authenticate GET and POST before issuing external requests', () => {
  const {api, rows, calls} = fixture();
  assert.equal(api.doGet({parameter: {}}).error, 'unauthorized');
  assert.equal(api.doGet({parameter: getParameters('0', '1760000000000')}).error, 'unauthorized');
  assert.equal(api.doPost({postData: {contents: '{"text":"25 fuel"}'}}).error, 'unauthorized');
  assert.equal(api.doPost({postData: {contents: '{'}}).error, 'invalid_request');
  assert.equal(rows.length, 1);
  assert.equal(calls.length, 0);
});

test('write Arabic input once and return the same expense in a signed GET', () => {
  const {api, rows, calls} = fixture();
  const post = {postData: {contents: JSON.stringify({text: 'صرفت 25 دينار بنزين', requestId, token})}};
  const result = api.doPost(post);
  assert.equal(result.ok, true);
  assert.deepEqual(result.expense, {...sample, id: result.expense.id, timestamp: result.expense.timestamp});
  assert.deepEqual(api.doPost(post), result);
  assert.equal(calls.length, 1);
  assert.equal(rows.length, 2);
  const list = api.doGet({parameter: getParameters('0')});
  assert.deepEqual(list.expenses, [result.expense]);
  assert.equal(list.nextCursor, null);
});

test('sync pages use the last returned cursor', () => {
  const {api, rows} = fixture();
  for (let i = 0; i < 101; i++) {
    rows.push(['id-' + i, new Date().toISOString(), 1, 'LYD', 'Food', 'Tea', 'r' + i]);
  }
  const first = api.doGet({parameter: getParameters('0')});
  assert.equal(first.expenses.length, 100);
  assert.equal(first.nextCursor, 100);
  const next = api.doGet({parameter: getParameters(String(first.nextCursor))});
  assert.equal(next.expenses[0].id, 'id-100');
  assert.equal(next.nextCursor, null);
});
