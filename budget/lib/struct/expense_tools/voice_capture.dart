import 'dart:async';
import 'dart:convert';

import 'package:budget/database/platform/shared.dart';
import 'package:budget/database/tables.dart';
import 'package:budget/struct/databaseGlobal.dart';
import 'package:budget/struct/expense_tools/voice_entry_parser.dart';
import 'package:budget/struct/settings.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';
import 'package:shared_preferences/shared_preferences.dart';

enum VoiceCaptureResult {
  saved,
  amount,
  wallet,
  category,
  currency,
  unsupported,
  appLocked,
  unavailable,
}

/// A capture ID belongs to one invocation, so a retry cannot create a second
/// transaction while two separate purchases with the same details still can.
Future<VoiceCaptureResult> saveVoiceCapture(
    FinanceDatabase db, String captureId, String command) {
  return db.transaction(() async {
    final existing = await (db.select(db.transactions)
          ..where((row) => row.transactionPk.equals(captureId)))
        .getSingleOrNull();
    if (existing != null) return VoiceCaptureResult.saved;

    final wallets = {
      for (final wallet in await db.getAllWallets()) wallet.walletPk: wallet,
    };
    final categories = await db.getAllCategories();
    final draft = parseVoiceEntry(
      command,
      automatic: true,
      wallets: wallets.map((pk, wallet) => MapEntry(pk, wallet.name)),
      expenseCategories: {
        for (final category in categories)
          if (!category.income && category.categoryPk != '0')
            category.categoryPk: category.name,
      },
      incomeCategories: {
        for (final category in categories)
          if (category.income && category.categoryPk != '0')
            category.categoryPk: category.name,
      },
    );

    final kind = draft.kind;
    if (!draft.isSupported || kind == null)
      return VoiceCaptureResult.unsupported;
    final amount = draft.amount;
    if (amount == null || amount > maxTransactionAmount) {
      return VoiceCaptureResult.amount;
    }
    final wallet = wallets[draft.walletPk];
    if (wallet == null) return VoiceCaptureResult.wallet;
    final categoryPk = draft.categoryPk;
    if (categoryPk == null) return VoiceCaptureResult.category;
    if (draft.currencyCode != null &&
        draft.currencyCode != wallet.currency?.toUpperCase()) {
      return VoiceCaptureResult.currency;
    }
    if (draft.title.length > NAME_LIMIT) return VoiceCaptureResult.unsupported;

    final income = kind == VoiceEntryKind.borrowed;
    final saved = await db.createOrUpdateTransaction(
      Transaction(
        transactionPk: captureId,
        name: draft.title,
        amount: income ? amount : -amount,
        note: '',
        categoryFk: categoryPk,
        walletFk: wallet.walletPk,
        dateCreated: DateTime.now(),
        income: income,
        paid: true,
        skipPaid: false,
        type: switch (kind) {
          VoiceEntryKind.expense => null,
          VoiceEntryKind.borrowed => TransactionSpecialType.debt,
          VoiceEntryKind.lent => TransactionSpecialType.credit,
        },
      ),
      updateSharedEntry: false,
    );
    return saved == null
        ? VoiceCaptureResult.unavailable
        : VoiceCaptureResult.saved;
  });
}

class VoiceCaptureChannel {
  static const _channel = MethodChannel('cashew/voice_capture');
  static bool get _isAndroid =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  static Future<void> waitForBackgroundWriter() async {
    if (_isAndroid) await _channel.invokeMethod<void>('awaitWriter');
  }

  static void useOpenAppDatabase() {
    if (!_isAndroid) return;
    _register((id, command) async {
      if (appStateSettings['requireAuth'] == true)
        return VoiceCaptureResult.appLocked;
      if (isDatabaseCorrupted || !_configured(appStateSettings)) {
        return VoiceCaptureResult.unavailable;
      }
      return saveVoiceCapture(database, id, command);
    });
  }

  static void useBackgroundDatabase() {
    WidgetsFlutterBinding.ensureInitialized();
    _register((id, command) async {
      sharedPreferences = await SharedPreferences.getInstance();
      final stored = sharedPreferences.getString('userSettings');
      if (stored == null) return VoiceCaptureResult.unavailable;
      final settings = jsonDecode(stored) as Map<String, dynamic>;
      if (settings['requireAuth'] == true) return VoiceCaptureResult.appLocked;
      if (!_configured(settings)) return VoiceCaptureResult.unavailable;
      appStateSettings = settings;
      final db = await constructDb('db');
      database = db;
      try {
        return await saveVoiceCapture(db, id, command);
      } finally {
        await db.close();
      }
    });
  }

  static bool _configured(Map<String, dynamic> settings) =>
      settings['hasOnboarded'] == true &&
      settings['databaseJustImported'] != true;

  static void _register(
      Future<VoiceCaptureResult> Function(String id, String command) save) {
    _channel.setMethodCallHandler((call) async {
      if (call.method != 'save') throw MissingPluginException();
      final args = call.arguments as Map<Object?, Object?>;
      final id = args['id'];
      final command = args['command'];
      if (id is! String ||
          id.isEmpty ||
          command is! String ||
          command.length > 400 ||
          command.trim().isEmpty) {
        return VoiceCaptureResult.unsupported.name;
      }
      try {
        return (await save(id, command)).name;
      } catch (_) {
        return VoiceCaptureResult.unavailable.name;
      }
    });
    unawaited(_channel.invokeMethod<void>('ready'));
  }
}
