import 'dart:async';

import 'package:budget/database/tables.dart';
import 'package:budget/functions.dart';
import 'package:budget/pages/addTransactionPage.dart';
import 'package:budget/struct/databaseGlobal.dart';
import 'package:budget/struct/expense_tools/expense_tools.dart';
import 'package:budget/struct/expense_tools/voice_entry_parser.dart';
import 'package:easy_localization/easy_localization.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

class VoiceEntryPage extends StatefulWidget {
  const VoiceEntryPage({super.key});

  @override
  State<VoiceEntryPage> createState() => _VoiceEntryPageState();
}

class _VoiceEntryPageState extends State<VoiceEntryPage> {
  final _command = TextEditingController();
  bool _listening = false;
  bool _working = false;
  String? _problem;
  bool _needsKind = false;
  VoiceEntryKind? _kind;
  List<TransactionWallet>? _walletChoices;
  String? _walletPk;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && ModalRoute.of(context)?.isCurrent == true) {
        unawaited(_listen());
      }
    });
  }

  @override
  void dispose() {
    if (_listening) unawaited(_stopListening());
    _command.dispose();
    super.dispose();
  }

  void _resetChoices() {
    _problem = null;
    _needsKind = false;
    _kind = null;
    _walletChoices = null;
    _walletPk = null;
  }

  Future<void> _stopListening() async {
    try {
      await ExpenseTools.channel.invokeMethod<void>('cancelVoiceEntry');
    } on PlatformException {
      // A stopped activity has already released its recognizer.
    }
  }

  Future<void> _listen() async {
    if (_listening || _working) return;
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() {
      _listening = true;
      _problem = null;
    });
    String? recognized;
    String? error;
    try {
      recognized = await ExpenseTools.channel
          .invokeMethod<String>('listenForVoiceEntry');
    } on PlatformException catch (e) {
      error = e.code;
    }
    if (!mounted) return;
    setState(() {
      _listening = false;
      if (recognized != null) {
        _command.text = recognized;
        _resetChoices();
      }
      _problem = error;
    });
    if (recognized != null && ModalRoute.of(context)?.isCurrent == true) {
      await _review();
    }
  }

  Future<void> _review() async {
    if (_working || _listening || _command.text.trim().isEmpty) return;
    FocusManager.instance.primaryFocus?.unfocus();
    setState(() {
      _working = true;
      _problem = null;
    });
    try {
      final wallets = {
        for (final wallet in await database.getAllWallets())
          wallet.walletPk: wallet,
      };
      final categories = {
        for (final category in await database.getAllCategories())
          if (category.categoryPk != '0') category.categoryPk: category,
      };
      if (!mounted) return;
      final draft = parseVoiceEntry(
        _command.text,
        wallets: wallets.map((pk, wallet) => MapEntry(pk, wallet.name)),
        expenseCategories: {
          for (final category in categories.values)
            if (!category.income) category.categoryPk: category.name,
        },
        incomeCategories: {
          for (final category in categories.values)
            if (category.income) category.categoryPk: category.name,
        },
        chosenKind: _kind,
      );
      final kind = draft.kind;
      final wallet = wallets[_walletPk ?? draft.walletPk];
      final needsWallet = draft.needsWallet && wallet == null;
      if (draft.amount == null || kind == null || needsWallet) {
        setState(() {
          _problem = draft.amount == null ? 'amount' : null;
          _needsKind = kind == null;
          _walletChoices = needsWallet ? wallets.values.toList() : null;
          if (wallet == null) _walletPk = null;
        });
        return;
      }
      final type = switch (kind) {
        VoiceEntryKind.expense => null,
        VoiceEntryKind.borrowed => TransactionSpecialType.debt,
        VoiceEntryKind.lent => TransactionSpecialType.credit,
      };
      var saved = false;
      await pushRoute(
        context,
        AddTransactionPage(
          selectedAmount: draft.amount,
          selectedIncome: kind == VoiceEntryKind.borrowed,
          selectedType: type,
          selectedTitle: draft.title.isEmpty ? null : draft.title,
          selectedCategory: categories[draft.categoryPk],
          selectedWallet: wallet,
          startInitialAddTransactionSequence: false,
          onTransactionSaved: (_) async {
            saved = true;
          },
          routesToPopAfterDelete: RoutesToPopAfterDelete.None,
        ),
      );
      if (mounted && saved) popRoute(context);
    } catch (_) {
      if (mounted) setState(() => _problem = 'review');
    } finally {
      if (mounted) setState(() => _working = false);
    }
  }

  String _kindLabel(VoiceEntryKind kind) => switch (kind) {
        VoiceEntryKind.expense => expenseText(context, 'مصروف', 'Expense'),
        VoiceEntryKind.borrowed =>
          expenseText(context, 'دين عليّ', 'Money I owe'),
        VoiceEntryKind.lent =>
          expenseText(context, 'دين لي', 'Money owed to me'),
      };

  String _problemText(String problem) => switch (problem) {
        'amount' => expenseText(context, 'اكتب مبلغًا واحدًا أكبر من صفر.',
            'Enter one amount greater than zero.'),
        'permission' => expenseText(
            context,
            'اسمح لكاشيو باستخدام الميكروفون في إعدادات الهاتف، أو اكتب الأمر.',
            'Allow microphone access in Android settings, or type the entry.'),
        'locked' => expenseText(context, 'افتح قفل الهاتف ثم أعد المحاولة.',
            'Unlock the phone and try again.'),
        'no_match' => expenseText(
            context,
            'لم أسمع كلامًا واضحًا. حاول مرة أخرى.',
            'No speech was recognized. Try again.'),
        'review' => expenseText(context, 'تعذّر فتح المراجعة. أعد المحاولة.',
            'Could not open the review. Try again.'),
        _ => expenseText(
            context,
            'التعرّف على الصوت غير متاح الآن. جرّب مرة أخرى أو اكتب الأمر.',
            'Speech recognition is unavailable. Try again or type the entry.'),
      };

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final walletChoices = _walletChoices;
    final problem = _problem;
    final canReview =
        !_listening && !_working && _command.text.trim().isNotEmpty;
    return Scaffold(
      appBar: AppBar(
        title: Text(expenseText(context, 'تسجيل بالصوت', 'Voice entry')),
      ),
      body: SafeArea(
        top: false,
        child: Align(
          alignment: Alignment.topCenter,
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 540),
            child: ListView(
              padding: const EdgeInsets.all(16),
              children: [
                if (_listening)
                  Semantics(
                    liveRegion: true,
                    child: Text(expenseText(context, 'نسمع فيك…', 'Listening…'),
                        style: theme.textTheme.titleMedium),
                  ),
                const SizedBox(height: 8),
                TextField(
                  controller: _command,
                  readOnly: _listening || _working,
                  minLines: 2,
                  maxLines: 4,
                  maxLength: 400,
                  onChanged: (_) => setState(_resetChoices),
                  decoration: InputDecoration(
                    border: const OutlineInputBorder(),
                    labelText: expenseText(context, 'الأمر', 'Entry'),
                    hintText: expenseText(
                        context,
                        'سجّل 20 من شمال أفريقيا بقالة',
                        'Record 20 from Cash for groceries'),
                    errorText:
                        problem == 'amount' ? _problemText('amount') : null,
                  ),
                  textDirection: context.locale.languageCode == 'ar'
                      ? TextDirection.rtl
                      : null,
                ),
                if (problem != null && problem != 'amount')
                  Semantics(
                    liveRegion: true,
                    child: Text(_problemText(problem),
                        style: TextStyle(color: theme.colorScheme.error)),
                  ),
                if (_needsKind) ...[
                  Text(expenseText(context, 'شن نوع العملية؟', 'Entry type')),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 4,
                    children: [
                      for (final kind in VoiceEntryKind.values)
                        ChoiceChip(
                          label: Text(_kindLabel(kind)),
                          selected: _kind == kind,
                          onSelected: _working
                              ? null
                              : (_) => setState(() => _kind = kind),
                        ),
                    ],
                  ),
                  const SizedBox(height: 16),
                ],
                if (walletChoices != null) ...[
                  DropdownButtonFormField<String>(
                    value: _walletPk,
                    isExpanded: true,
                    decoration: InputDecoration(
                      border: const OutlineInputBorder(),
                      labelText: expenseText(context, 'اختَر الحساب المقصود',
                          'Choose the account'),
                    ),
                    items: [
                      for (final wallet in walletChoices)
                        DropdownMenuItem(
                          value: wallet.walletPk,
                          child: Text(
                            [wallet.name, wallet.currency]
                                .whereType<String>()
                                .join(' · '),
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                    ],
                    onChanged: _working
                        ? null
                        : (pk) => setState(() => _walletPk = pk),
                  ),
                  const SizedBox(height: 16),
                ],
                OutlinedButton.icon(
                  onPressed: _working
                      ? null
                      : _listening
                          ? _stopListening
                          : _listen,
                  icon: Icon(
                      _listening ? Icons.stop_rounded : Icons.mic_none_rounded),
                  label: Text(_listening
                      ? expenseText(context, 'إيقاف الاستماع', 'Stop listening')
                      : expenseText(context, 'استمع', 'Listen')),
                ),
                const SizedBox(height: 8),
                FilledButton(
                  onPressed: canReview ? _review : null,
                  child: Text(
                      expenseText(context, 'راجع العملية', 'Review entry')),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
