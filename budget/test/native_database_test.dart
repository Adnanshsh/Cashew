import 'package:budget/struct/expense_tools/bank_sms_parser.dart';
import 'package:budget/struct/expense_tools/pasted_bank_transactions.dart';
import 'dart:async';
import 'package:budget/struct/expense_tools/spending_transactions.dart';
import 'package:budget/struct/expense_tools/spending_cycle.dart';
import 'package:budget/struct/expense_tools/voice_capture.dart';
import 'dart:io';

import 'package:budget/database/platform/native.dart' as native;
import 'package:budget/database/tables.dart';
import 'package:drift/drift.dart' hide isNull;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:path_provider_platform_interface/path_provider_platform_interface.dart';

class _TemporaryDocumentsProvider extends PathProviderPlatform {
  _TemporaryDocumentsProvider(this.directory);

  final String directory;

  @override
  Future<String?> getApplicationDocumentsPath() async => directory;
}

Future<void> _storeSetting(FinanceDatabase database, String value) async {
  await database.into(database.appSettings).insertOnConflictUpdate(
        AppSettingsCompanion(
          settingsPk: const Value(0),
          settingsJSON: Value(value),
          dateUpdated: Value(DateTime(2026, 1, 1)),
        ),
      );
}

Future<int> _schemaVersion(FinanceDatabase database) async {
  final row = await database.customSelect('PRAGMA user_version').getSingle();
  return row.read<int>('user_version');
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  late Directory directory;
  late PathProviderPlatform originalPathProvider;
  final openDatabases = <FinanceDatabase>{};

  Future<FinanceDatabase> openDatabase(String name) async {
    final database = await native.constructDb(name);
    openDatabases.add(database);
    return database;
  }

  Future<void> closeDatabase(FinanceDatabase database) async {
    await database.close();
    openDatabases.remove(database);
  }

  setUp(() async {
    directory = await Directory.systemTemp.createTemp('cashew-native-test-');
    originalPathProvider = PathProviderPlatform.instance;
    PathProviderPlatform.instance = _TemporaryDocumentsProvider(directory.path);
  });

  tearDown(() async {
    try {
      for (final database in openDatabases.toList().reversed) {
        await closeDatabase(database);
      }
    } finally {
      PathProviderPlatform.instance = originalPathProvider;
      await directory.delete(recursive: true);
    }
  });

  test('native connection reads writes and notifies watched queries', () async {
    final database = await openDatabase('watched');
    await _storeSetting(database, '{"probe":1}');
    expect((await database.getSettings()).settingsJSON, '{"probe":1}');

    final rows = StreamIterator(database.select(database.appSettings).watch());
    try {
      expect(await rows.moveNext().timeout(const Duration(seconds: 5)), isTrue);
      expect(rows.current.single.settingsJSON, '{"probe":1}');

      await _storeSetting(database, '{"probe":2}');
      expect(await rows.moveNext().timeout(const Duration(seconds: 5)), isTrue);
      expect(rows.current.single.settingsJSON, '{"probe":2}');
      expect((await database.getSettings()).settingsJSON, '{"probe":2}');
    } finally {
      await rows.cancel();
    }
  });

  Future<void> addVoiceAccountsAndCategories(FinanceDatabase db) async {
    final now = DateTime(2026, 12, 1);
    for (final wallet in [
      ('ncb', 'مصرف شمال أفريقيا'),
      ('bank', 'Bank'),
    ]) {
      await db.into(db.wallets).insert(TransactionWallet(
          walletPk: wallet.$1,
          name: wallet.$2,
          dateCreated: now,
          order: 0,
          currency: 'LYD',
          decimals: 3));
    }
    for (final category in [
      ('food', 'البقالة', false),
      ('dining', 'مطاعم', false),
      ('lent', 'قرض', false),
      ('borrowed', 'الدخل', true),
    ]) {
      await db.into(db.categories).insert(TransactionCategory(
          categoryPk: category.$1,
          name: category.$2,
          dateCreated: now,
          order: 0,
          income: category.$3));
    }
  }

  test('voice captures persist the explicit fields and are safe to retry',
      () async {
    final db = await openDatabase('voice-captures');
    await addVoiceAccountsAndCategories(db);
    final command = 'سجّل 20 جني من شمال أفريقيا بقالة';
    final saves = await Future.wait([
      saveVoiceCapture(db, 'voice-1', command),
      saveVoiceCapture(db, 'voice-1', command),
      saveVoiceCapture(db, 'voice-2', '٢٠ Bank بقالة'),
    ]);
    expect(saves, everyElement(VoiceCaptureResult.saved));
    await closeDatabase(db);
    final reopened = await openDatabase('voice-captures');
    final rows = await reopened.select(reopened.transactions).get();
    expect(
        rows.map((row) =>
            (row.transactionPk, row.amount, row.walletFk, row.categoryFk)),
        unorderedEquals([
          ('voice-1', -20.0, 'ncb', 'food'),
          ('voice-2', -20.0, 'bank', 'food'),
        ]));
    expect(rows.every((row) => row.paid && !row.income && row.type == null),
        isTrue);
  });

  test('voice captures preserve both debt directions', () async {
    final db = await openDatabase('voice-debts');
    await addVoiceAccountsAndCategories(db);
    expect(
        await saveVoiceCapture(db, 'borrowed-1',
            'دين عليّ 50 من محفظة شمال أفريقيا فئة دخل لسالم'),
        VoiceCaptureResult.saved);
    expect(
        await saveVoiceCapture(
            db, 'lent-1', 'دين لي 40 من محفظة شمال أفريقيا فئة قرض لمريم'),
        VoiceCaptureResult.saved);
    final rows = await db.select(db.transactions).get();
    expect(
        rows.map(
            (row) => (row.amount, row.income, row.type, row.name, row.paid)),
        unorderedEquals([
          (50.0, true, TransactionSpecialType.debt, 'لسالم', true),
          (-40.0, false, TransactionSpecialType.credit, 'لمريم', true),
        ]));
  });

  test('automatic captures do not write unclear or contradictory commands',
      () async {
    final db = await openDatabase('voice-rejected');
    await addVoiceAccountsAndCategories(db);
    final cases = {
      '20 بقالة': VoiceCaptureResult.wallet,
      '20 محفظة شمال أفريقيا': VoiceCaptureResult.category,
      '20 من شمال أفريقيا بقالة ومطاعم': VoiceCaptureResult.category,
      '20 دولار من شمال أفريقيا بقالة': VoiceCaptureResult.currency,
      '20 دولار ليبي من شمال أفريقيا بقالة': VoiceCaptureResult.unsupported,
      '−20 من شمال أفريقيا بقالة': VoiceCaptureResult.amount,
      '20 أو 30 من شمال أفريقيا بقالة': VoiceCaptureResult.unsupported,
      'لا تسجل 20 من شمال أفريقيا بقالة': VoiceCaptureResult.unsupported,
      'دين 20 من محفظة شمال أفريقيا فئة قرض': VoiceCaptureResult.unsupported,
      'ثلاثة آلاف من شمال أفريقيا بقالة': VoiceCaptureResult.amount,
      '20,500 من شمال أفريقيا بقالة': VoiceCaptureResult.amount,
    };
    for (final entry in cases.entries) {
      expect(await saveVoiceCapture(db, entry.key, entry.key), entry.value,
          reason: entry.key);
    }
    expect(await db.select(db.transactions).get(), isEmpty);
  });

  test('salary cycle includes unpaid bills and excludes next payday', () async {
    final db = await openDatabase('salary-cycle');
    final cycle = SpendingCycle(DateTime(2026, 11, 12), 10);
    for (final row in [
      ('purchase', cycle.start, true, true, null),
      (
        'bill',
        DateTime(2026, 12, 9),
        false,
        false,
        TransactionSpecialType.subscription
      ),
      (
        'skipped',
        DateTime(2026, 12, 8),
        false,
        true,
        TransactionSpecialType.subscription
      ),
      ('next', cycle.next, false, false, TransactionSpecialType.subscription)
    ]) {
      await db.into(db.transactions).insert(Transaction(
          transactionPk: row.$1,
          name: row.$1,
          amount: -10,
          note: '',
          categoryFk: 'food',
          walletFk: 'cash',
          dateCreated: row.$2,
          income: false,
          paid: row.$3,
          skipPaid: row.$4,
          type: row.$5));
    }
    final rows = await watchSpendingCycle(db, 'cash', cycle).first;
    expect(rows.map((t) => t.transactionPk),
        unorderedEquals(['purchase', 'bill']));
    expect(await watchSpendingCycle(db, 'other', cycle).first, isEmpty);
  });

  test('pasted-bank duplicate cue is scoped to date, wallet and direction',
      () async {
    final db = await openDatabase('bank-paste');
    final day = DateTime(2026, 11, 27);
    await db.into(db.transactions).insert(Transaction(
        transactionPk: 'expense',
        name: 'Review',
        amount: -42.5,
        note: '',
        categoryFk: 'food',
        walletFk: 'cash',
        dateCreated: DateTime(2026, 11, 27, 23, 59),
        income: false,
        paid: true,
        skipPaid: true));
    final debit = parsePastedBankSms('Purchase 42.500 LYD')!;
    final credit = parsePastedBankSms('Credited 42.500 LYD')!;
    expect(
        (await findSimilarBankTransaction(db, 'cash', day, debit))
            ?.transactionPk,
        'expense');
    expect(await findSimilarBankTransaction(db, 'other', day, debit), isNull);
    expect(await findSimilarBankTransaction(db, 'cash', day, credit), isNull);
    expect(
        await findSimilarBankTransaction(
            db, 'cash', DateTime(2026, 11, 28), debit),
        isNull);
  });

  test('failed transaction rolls back and later writes still work', () async {
    final database = await openDatabase('rollback');
    await _storeSetting(database, '{"state":"before"}');

    await expectLater(
      database.transaction(() async {
        await _storeSetting(database, '{"state":"uncommitted"}');
        throw StateError('Cancel the transaction');
      }),
      throwsA(isA<StateError>()),
    );

    expect((await database.getSettings()).settingsJSON, '{"state":"before"}');
    await _storeSetting(database, '{"state":"after"}');
    expect((await database.getSettings()).settingsJSON, '{"state":"after"}');
  });

  test('opens an existing database and preserves data across close and reopen',
      () async {
    // Seed a file with the foreground executor used by earlier app versions.
    final file = File(p.join(directory.path, 'existing.sqlite'));
    final previousDatabase = FinanceDatabase(NativeDatabase(file));
    openDatabases.add(previousDatabase);
    const savedSettings = '{"username":"existing-user","probe":42}';
    await _storeSetting(previousDatabase, savedSettings);
    final existingVersion = await _schemaVersion(previousDatabase);
    expect(existingVersion, schemaVersionGlobal);
    await closeDatabase(previousDatabase);
    expect(await file.exists(), isTrue);

    final database = await openDatabase('existing');
    expect((await database.getSettings()).settingsJSON, savedSettings);
    expect(await _schemaVersion(database), existingVersion);
    await _storeSetting(database, '{"username":"existing-user","probe":43}');
    await closeDatabase(database);

    final reopened = await openDatabase('existing');
    expect((await reopened.getSettings()).settingsJSON,
        '{"username":"existing-user","probe":43}');
    expect(await _schemaVersion(reopened), existingVersion);
    await closeDatabase(reopened);

    // Closing the background connection must release the database file too.
    final renamed = await file.rename(p.join(directory.path, 'closed.sqlite'));
    await renamed.delete();
  });

  test('a heavy SELECT leaves the main isolate event loop responsive',
      () async {
    final database = await openDatabase('responsive');
    // Warm the connection so opening the database cannot provide the only yield.
    await database.customSelect('SELECT 1 AS ready').getSingle();

    var heartbeats = 0;
    var queryFinished = false;
    final heartbeat = Timer.periodic(const Duration(milliseconds: 1), (_) {
      if (!queryFinished) heartbeats++;
    });
    try {
      // A SELECT is important: the former MultiExecutor already put writes in
      // the background, but ran reads synchronously on the main isolate.
      final row = await database.customSelect('''
        WITH RECURSIVE counter(value) AS (
          SELECT 1
          UNION ALL
          SELECT value + 1 FROM counter WHERE value < 1000000
        )
        SELECT SUM(value) AS total FROM counter
      ''').getSingle();
      queryFinished = true;
      expect(row.read<int>('total'), 500000500000);
      expect(heartbeats, greaterThan(0),
          reason: 'The UI isolate must process timer events while SQLite reads '
              'run; this checks event-loop progress, not a device FPS target.');
    } finally {
      queryFinished = true;
      heartbeat.cancel();
    }
  }, timeout: const Timeout(Duration(seconds: 30)));
}
