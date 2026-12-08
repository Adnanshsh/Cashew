import 'package:budget/struct/expense_tools/voice_entry_parser.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  const wallets = {'ncb': 'مصرف شمال أفريقيا', 'cash': 'نقدي'};
  const expenseCategories = {'groceries': 'Groceries', 'food': 'مطاعم'};

  test('parses the Libyan expense command and matches the bank and groceries',
      () {
    final draft = parseVoiceEntry(
      'سجر 20 جني من شمال افريقيا بقالة',
      wallets: wallets,
      expenseCategories: expenseCategories,
    );
    expect(draft.kind, VoiceEntryKind.expense);
    expect(draft.amount, 20);
    expect(draft.title, 'بقالة');
    expect(draft.walletPk, 'ncb');
    expect(draft.needsWallet, isFalse);
    expect(draft.categoryPk, 'groceries');
  });

  test('recognizes Arabic digits and spoken amounts', () {
    expect(parseVoiceEntry('دفعت ٣٧٫٥ دينار للبقالة').amount, 37.5);
    expect(parseVoiceEntry('دفعت خمسة وعشرين دينار').amount, 25);
    expect(parseVoiceEntry('صرفت ۱٬۲۵۰٫۵ دينار').amount, 1250.5);
    expect(parseVoiceEntry('سجّل عشرين ونص').amount, 20.5);
  });

  test('distinguishes amounts borrowed and lent and retains the contact', () {
    final borrowed =
        parseVoiceEntry('سجّل دين عليّ 50 لسالم', wallets: wallets);
    final lent = parseVoiceEntry('سلفت مريم أربعين دينار من حساب نقدي',
        wallets: wallets);
    final fromPerson = parseVoiceEntry('استلفت 25 من مازن', wallets: wallets);
    expect(borrowed.kind, VoiceEntryKind.borrowed);
    expect(borrowed.title, 'لسالم');
    expect(lent.kind, VoiceEntryKind.lent);
    expect(lent.title, 'مريم');
    expect(lent.walletPk, 'cash');
    expect(fromPerson.kind, VoiceEntryKind.borrowed);
    expect(fromPerson.title, 'مازن');
    expect(fromPerson.needsWallet, isFalse);
  });

  test('requires a choice for ambiguous debt or a named account', () {
    final unknown = parseVoiceEntry('دين 50 باسم سالم');
    final chosen =
        parseVoiceEntry('دين 50 باسم سالم', chosenKind: VoiceEntryKind.lent);
    final ambiguous = parseVoiceEntry(
      'سجل 20 من شمال أفريقيا بقالة',
      wallets: {...wallets, 'second': 'بنك شمال أفريقيا'},
    );
    expect(unknown.kind, isNull);
    expect(chosen.kind, VoiceEntryKind.lent);
    expect(ambiguous.walletPk, isNull);
    expect(ambiguous.needsWallet, isTrue);
    expect(parseVoiceEntry('دفعت 20 من حساب غير موجود').needsWallet, isTrue);
    expect(parseVoiceEntry('صرفت 20 بقالة').needsWallet, isFalse);
  });

  test('does not guess between several amounts or accept invalid amounts', () {
    expect(parseVoiceEntry('صرفت 20 أو 30 من المصرف').amount, isNull);
    expect(parseVoiceEntry('سجّل -10 بقالة').amount, isNull);
    expect(parseVoiceEntry('سجّل 0 بقالة').amount, isNull);
    expect(parseVoiceEntry('سجّل بقالة').amount, isNull);
  });
}
