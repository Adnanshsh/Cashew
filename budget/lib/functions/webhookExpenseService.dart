import 'dart:async';
import 'dart:convert';

import 'package:budget/database/tables.dart';
import 'package:budget/struct/databaseGlobal.dart';
import 'package:budget/struct/settings.dart';
import 'package:crypto/crypto.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:http/http.dart' as http;

const defaultWebhookUrl = String.fromEnvironment(
  'CASHEW_EXPENSE_WEBHOOK_URL',
  defaultValue:
      'https://script.google.com/macros/s/AKfycbyNRGP5yPM-imL86xGqkuc5KCbPZbANZs8E0BI8eTmS4iXOc1H1ruL6zPkMKTmUNIle/exec',
);
const _storage = FlutterSecureStorage();
const _connectionKey = 'cashew_expense_webhook_connection';

class WebhookExpenseException implements Exception {
  const WebhookExpenseException(this.code);

  final String code;
}

class WebhookConnection {
  const WebhookConnection(this.url, this.token);

  final String url;
  final String token;

  static Future<WebhookConnection> load() async {
    final stored = await _storage.read(key: _connectionKey);
    if (stored == null) return const WebhookConnection(defaultWebhookUrl, '');
    final values = jsonDecode(stored) as Map<String, dynamic>;
    return WebhookConnection(
        values['url'] as String, values['token'] as String);
  }

  Future<void> save() async {
    if (url.isEmpty && token.isEmpty) {
      await _storage.delete(key: _connectionKey);
      return;
    }
    _endpoint();
    if (token.length < 32 || !RegExp(r'^[a-zA-Z0-9_-]+$').hasMatch(token)) {
      throw const WebhookExpenseException('missing_token');
    }
    await _storage.write(
      key: _connectionKey,
      value: jsonEncode({'url': url, 'token': token}),
    );
  }

  Uri _endpoint() {
    final uri = Uri.tryParse(url);
    if (uri == null ||
        uri.scheme != 'https' ||
        uri.host != 'script.google.com' ||
        uri.userInfo.isNotEmpty ||
        uri.hasPort ||
        uri.hasQuery ||
        uri.hasFragment ||
        !RegExp(r'^/macros/s/[a-zA-Z0-9_-]+/exec$').hasMatch(uri.path)) {
      throw const WebhookExpenseException('invalid_url');
    }
    return uri;
  }
}

class WebhookExpense {
  WebhookExpense._(
      this.id, this.date, this.amount, this.currency, this.category, this.note);

  final String id;
  final DateTime date;
  final double amount;
  final String currency;
  final String category;
  final String note;

  factory WebhookExpense.fromJson(Object? value) {
    if (value is! Map<String, dynamic>) {
      throw const WebhookExpenseException('invalid_response');
    }
    final id = value['id'];
    final timestamp = value['timestamp'];
    final date = timestamp is String ? DateTime.tryParse(timestamp) : null;
    final amount = value['amount'];
    final currency = value['currency'];
    final category = value['category'];
    final note = value['note'];
    if (id is! String ||
        !RegExp(r'^[a-zA-Z0-9_-]{16,100}$').hasMatch(id) ||
        date == null ||
        amount is! num ||
        !amount.isFinite ||
        amount <= 0 ||
        amount > 999999999999 ||
        currency is! String ||
        !RegExp(r'^[A-Z]{3}$').hasMatch(currency) ||
        category is! String ||
        category.trim().isEmpty ||
        category.length > 80 ||
        note is! String ||
        note.trim().isEmpty ||
        note.length > 250) {
      throw const WebhookExpenseException('invalid_response');
    }
    return WebhookExpense._(id, date.toLocal(), amount.toDouble(), currency,
        category.trim(), note.trim());
  }
}

enum WebhookImport { inserted, alreadyImported, missingWallet }

typedef WebhookSyncResult = ({int imported, int waitingForWallet});

Future<WebhookImport> sendExpenseTextToWebhook(String text) async {
  final connection = await WebhookConnection.load();
  return _withClient(connection, (api) async {
    final expense = await api.send(text);
    final result = await importWebhookExpense(database, expense,
        preferredWallet: appStateSettings['selectedWalletPk'] as String?);
    await sharedPreferences.remove(api._pendingKey(text));
    return result;
  });
}

Future<WebhookSyncResult> syncPendingWebhookExpenses() async {
  final connection = await WebhookConnection.load();
  return _withClient(connection, (api) async {
    var imported = 0;
    var waitingForWallet = 0;
    await for (final expense in api.expenses()) {
      final result = await importWebhookExpense(database, expense,
          preferredWallet: appStateSettings['selectedWalletPk'] as String?);
      if (result == WebhookImport.inserted) imported++;
      if (result == WebhookImport.missingWallet) waitingForWallet++;
    }
    return (imported: imported, waitingForWallet: waitingForWallet);
  });
}

Future<T> _withClient<T>(
    WebhookConnection connection, Future<T> Function(WebhookApi) action) async {
  final client = http.Client();
  try {
    return await action(WebhookApi(connection, client));
  } finally {
    client.close();
  }
}

class WebhookApi {
  WebhookApi(this.connection, this.client);

  final WebhookConnection connection;
  final http.Client client;

  Future<WebhookExpense> send(String input) async {
    final text = input.trim();
    if (text.isEmpty || text.length > 500) {
      throw const WebhookExpenseException('invalid_request');
    }
    final endpoint = connection._endpoint();
    final token = _token();
    // Keep the same request ID on retries after a timeout or interrupted app session.
    final pendingKey = _pendingKey(text);
    final requestId = sharedPreferences.getString(pendingKey) ?? uuid.v4();
    await sharedPreferences.setString(pendingKey, requestId);
    final request = http.Request('POST', endpoint)
      ..headers['Content-Type'] = 'application/json'
      ..body =
          jsonEncode({'text': text, 'requestId': requestId, 'token': token});
    final data = await _request(request);
    return WebhookExpense.fromJson(data['expense']);
  }

  String _pendingKey(String text) {
    final digest =
        sha256.convert(utf8.encode('${connection.url}\n${text.trim()}'));
    return 'webhook_pending_$digest';
  }

  Stream<WebhookExpense> expenses() async* {
    final endpoint = connection._endpoint();
    final token = _token();
    var cursor = 0;
    while (true) {
      final time = DateTime.now().millisecondsSinceEpoch.toString();
      final signature = Hmac(sha256, utf8.encode(token))
          .convert(utf8.encode('GET\n$time\n$cursor'))
          .toString();
      final data = await _request(http.Request(
        'GET',
        endpoint.replace(queryParameters: {
          'cursor': '$cursor',
          'time': time,
          'sig': signature,
        }),
      ));
      final entries = data['expenses'];
      if (entries is! List || entries.length > 100) {
        throw const WebhookExpenseException('invalid_response');
      }
      for (final entry in entries) {
        yield WebhookExpense.fromJson(entry);
      }
      final next = data['nextCursor'];
      if (next == null) return;
      if (next is! int || next <= cursor || next > cursor + 100) {
        throw const WebhookExpenseException('invalid_response');
      }
      cursor = next;
    }
  }

  String _token() {
    if (connection.token.isEmpty) {
      throw const WebhookExpenseException('missing_token');
    }
    return connection.token;
  }

  Future<Map<String, dynamic>> _request(http.Request request) async {
    try {
      var response = await _send(request);
      if (response.statusCode == 302 || response.statusCode == 303) {
        final redirected = Uri.tryParse(response.headers['location'] ?? '');
        if (redirected == null ||
            redirected.scheme != 'https' ||
            redirected.host != 'script.googleusercontent.com' ||
            redirected.userInfo.isNotEmpty ||
            redirected.hasPort ||
            redirected.path != '/macros/echo') {
          throw const WebhookExpenseException('invalid_response');
        }
        // Apps Script ContentService redirects to a one-time GET response URL.
        response = await _send(http.Request('GET', redirected));
      }
      if (response.statusCode != 200) {
        throw const WebhookExpenseException('webhook_http_error');
      }
      final json = jsonDecode(utf8.decode(response.bodyBytes));
      if (json is! Map<String, dynamic>) {
        throw const WebhookExpenseException('invalid_response');
      }
      if (json['ok'] != true) {
        final code = json['error'];
        throw WebhookExpenseException(
            code is String ? code : 'invalid_response');
      }
      return json;
    } on FormatException {
      throw const WebhookExpenseException('invalid_response');
    } on TimeoutException {
      throw const WebhookExpenseException('timeout');
    } on http.ClientException {
      throw const WebhookExpenseException('network_error');
    }
  }

  Future<http.Response> _send(http.Request request) {
    request.followRedirects = false;
    return client.send(request).then(http.Response.fromStream).timeout(
          const Duration(seconds: 45),
        );
  }
}

Future<WebhookImport> importWebhookExpense(
    FinanceDatabase db, WebhookExpense expense,
    {String? preferredWallet}) {
  return db.transaction(() async {
    final transactionPk = 'webhook-${expense.id}';
    final existing = await (db.select(db.transactions)
          ..where((row) => row.transactionPk.equals(transactionPk)))
        .getSingleOrNull();
    final deleted = await (db.select(db.deleteLogs)
          ..where((row) => row.entryPk.equals(transactionPk))
          ..limit(1))
        .getSingleOrNull();
    if (existing != null || deleted != null) {
      return WebhookImport.alreadyImported;
    }

    final wallets = (await db.getAllWallets())
        .where((wallet) => wallet.currency?.toUpperCase() == expense.currency)
        .toList();
    final preferred =
        wallets.where((wallet) => wallet.walletPk == preferredWallet);
    if (preferred.isEmpty && wallets.length != 1) {
      return WebhookImport.missingWallet;
    }
    final wallet = preferred.isEmpty ? wallets.single : preferred.first;
    final categories = await db.getAllCategories();
    final categoryMatch = categories.where((category) =>
        !category.income &&
        category.categoryPk != '0' &&
        category.name.trim().toLowerCase() == expense.category.toLowerCase());
    final String categoryPk;
    if (categoryMatch.isNotEmpty) {
      categoryPk = categoryMatch.first.categoryPk;
    } else {
      categoryPk = uuid.v4();
      await db.createOrUpdateCategory(
        TransactionCategory(
          categoryPk: categoryPk,
          name: expense.category,
          order: categories.isEmpty ? 0 : categories.last.order + 1,
          income: false,
          dateCreated: DateTime.now(),
        ),
        updateSharedEntry: false,
      );
    }
    final saved = await db.createOrUpdateTransaction(
      Transaction(
        transactionPk: transactionPk,
        name: expense.note,
        amount: -expense.amount,
        note: '',
        categoryFk: categoryPk,
        walletFk: wallet.walletPk,
        dateCreated: expense.date,
        income: false,
        paid: true,
        skipPaid: false,
      ),
      updateSharedEntry: false,
    );
    if (saved == null) throw const WebhookExpenseException('local_save_failed');
    return WebhookImport.inserted;
  });
}
