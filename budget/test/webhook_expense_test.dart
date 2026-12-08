import 'dart:convert';

import 'package:budget/database/tables.dart';
import 'package:budget/functions/webhookExpenseService.dart';
import 'package:budget/struct/databaseGlobal.dart';
import 'package:budget/struct/settings.dart';
import 'package:crypto/crypto.dart';
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences/shared_preferences.dart';

const _url = 'https://script.google.com/macros/s/test-endpoint/exec';
const _token = 'a-very-long-non-secret-token-for-testing';
const _entry = <String, dynamic>{
  'id': '72ad47bf-4c54-4ee7-8e83-89da36d6c25d',
  'timestamp': '2026-11-23T10:30:00Z',
  'amount': 25,
  'currency': 'LYD',
  'category': 'مواصلات',
  'note': 'بنزين',
};

http.Response _response(Map<String, dynamic> value) => http.Response(
      jsonEncode(value),
      200,
      headers: {'content-type': 'application/json; charset=utf-8'},
    );

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('POST follows the Apps Script content redirect without the token',
      () async {
    SharedPreferences.setMockInitialValues({});
    sharedPreferences = await SharedPreferences.getInstance();
    var calls = 0;
    final client = MockClient((request) async {
      calls++;
      if (calls == 1) {
        expect(request.method, 'POST');
        expect(request.url.toString(), _url);
        final body = jsonDecode(request.body);
        expect(body['text'], 'صرفت 25 دينار بنزين');
        expect(body['token'], _token);
        expect(body['requestId'], isA<String>());
        return http.Response('', 302, headers: {
          'location': 'https://script.googleusercontent.com/macros/echo?test=1',
        });
      }
      expect(request.method, 'GET');
      expect(request.body, isEmpty);
      expect(request.url.toString(), isNot(contains(_token)));
      return _response({'ok': true, 'expense': _entry});
    });
    final api = WebhookApi(const WebhookConnection(_url, _token), client);
    expect((await api.send('صرفت 25 دينار بنزين')).amount, 25);
    expect(calls, 2);
  });

  test('GET signs the cursor and yields all pages', () async {
    final seen = <String>[];
    final api = WebhookApi(const WebhookConnection(_url, _token),
        MockClient((request) async {
      expect(request.method, 'GET');
      final query = request.url.queryParameters;
      final cursor = query['cursor']!;
      seen.add(cursor);
      final signature = Hmac(sha256, utf8.encode(_token))
          .convert(utf8.encode('GET\n${query['time']}\n$cursor'));
      expect(query['sig'], signature.toString());
      expect(request.url.toString(), isNot(contains(_token)));
      return _response({
        'ok': true,
        'expenses': [_entry],
        'nextCursor': cursor == '0' ? 1 : null,
      });
    }));
    expect((await api.expenses().toList()).length, 2);
    expect(seen, ['0', '1']);
  });

  test('imports once, uses an existing category, and respects local deletion',
      () async {
    final db = FinanceDatabase(NativeDatabase.memory());
    addTearDown(db.close);
    database = db;
    appStateSettings = {'sharedBudgets': false};
    final expense = WebhookExpense.fromJson(_entry);
    expect(
        await importWebhookExpense(db, expense), WebhookImport.missingWallet);
    await db.into(db.wallets).insert(TransactionWallet(
          walletPk: 'cash',
          currency: 'LYD',
          name: 'Cash',
          order: 0,
          decimals: 3,
          dateCreated: DateTime(2025),
        ));
    await db.into(db.categories).insert(TransactionCategory(
          categoryPk: 'transport',
          name: 'مواصلات',
          order: 0,
          income: false,
          dateCreated: DateTime(2025),
        ));
    expect(await importWebhookExpense(db, expense), WebhookImport.inserted);
    expect(
        await importWebhookExpense(db, expense), WebhookImport.alreadyImported);
    final row = await db.select(db.transactions).getSingle();
    expect(row.amount, -25);
    expect(row.categoryFk, 'transport');
    expect(row.walletFk, 'cash');
    expect(row.paid, isTrue);
    expect(row.income, isFalse);
    await db.deleteTransaction(row.transactionPk, updateSharedEntry: false);
    expect(
        await importWebhookExpense(db, expense), WebhookImport.alreadyImported);
    expect(await db.select(db.transactions).get(), isEmpty);
  });
}
