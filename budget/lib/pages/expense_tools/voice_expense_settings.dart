import 'package:budget/database/tables.dart';
import 'package:budget/struct/databaseGlobal.dart';
import 'package:budget/struct/expense_tools/expense_tools.dart';
import 'package:budget/widgets/notificationsSettings.dart';
import 'package:easy_localization/easy_localization.dart';
import 'package:flutter/material.dart';

class VoiceExpenseSettings extends StatefulWidget {
  const VoiceExpenseSettings({super.key});

  @override
  State<VoiceExpenseSettings> createState() => _VoiceExpenseSettingsState();
}

class _VoiceExpenseSettingsState extends State<VoiceExpenseSettings> {
  late final Future<void> _loading = _load();
  List<TransactionWallet> _wallets = [];
  List<TransactionCategory> _categories = [];
  String _wallet = '';
  String _category = '';
  bool _enabled = false;
  bool _busy = false;
  bool _changed = false;

  Future<void> _load() async {
    final config = await ExpenseTools.channel.invokeMapMethod<String, dynamic>('voiceExpenseConfig');
    _wallets = (await database.getAllWallets()).where((w) => (w.currency ?? '').isNotEmpty).toList();
    _categories = (await database.getAllCategories())
        .where((c) => !c.income && c.categoryPk != '0' && c.mainCategoryPk == null)
        .toList();
    _enabled = config?['enabled'] == true;
    final wallet = config?['wallet'];
    final category = config?['category'];
    _wallet = _wallets.any((w) => w.walletPk == wallet) ? wallet as String : '';
    _category =
        _categories.any((c) => c.categoryPk == category) ? category as String : '';
  }

  String label(String arabic, String english) => expenseText(context, arabic, english);

  Future<void> _configure(bool enable) async {
    setState(() => _busy = true);
    try {
      final ar = context.locale.languageCode == 'ar';
      final allowed =
          !enable || _enabled || await checkNotificationsPermissionAndroid();
      final saved = allowed && await ExpenseTools.channel.invokeMethod<bool>('configureVoiceExpense', {
        'wallet': enable ? _wallet : null,
        'category': enable ? _category : null,
        'arabic': ar,
      }) == true;
      if (!mounted) return;
      if (saved) {
        setState(() {
          _enabled = enable;
          _changed = false;
        });
      } else {
        _showError();
      }
    } catch (_) {
      if (mounted) _showError();
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  void _showError() {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(label(
        'تعذّر تغيير الإعداد. تأكد من السماح بإشعارات كاشيو وقناة مصروفات كاشيو.',
        'Could not update this setting. Allow notifications for Cashew and the Cashew expenses channel.'))));
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(label('التسجيل الصوتي للمصروفات', 'Voice expense entry'))),
    body: FutureBuilder<void>(
      future: _loading,
      builder: (context, state) {
        if (state.hasError) return Center(child: Text(label('تعذّر تحميل الحسابات والفئات.', 'Could not load accounts and categories.')));
        if (state.connectionState != ConnectionState.done) return const Center(child: CircularProgressIndicator());
        return ListView(padding: const EdgeInsets.all(16), children: [
          Text(label('اذكر الحساب والفئة مع المصروف. تقدر تختار إعدادات افتراضية لو تبي تختصر الأمر.',
              'Name the account and category with each expense. Optional defaults let you use shorter commands.')),
          const SizedBox(height: 16),
          DropdownButtonFormField<String>(
            value: _wallet, isExpanded: true,
            decoration: InputDecoration(labelText: label('الحساب الافتراضي', 'Default account')),
            items: [
              DropdownMenuItem(value: '', child: Text(label('حدّده مع كل مصروف', 'Specify per expense'))),
              for (final w in _wallets) DropdownMenuItem(value: w.walletPk, child: Text('${w.name} (${w.currency})')),
            ],
            onChanged: _busy ? null : (id) => setState(() {
              _wallet = id ?? '';
              _changed = true;
            }),
          ),
          DropdownButtonFormField<String>(
            value: _category, isExpanded: true,
            decoration: InputDecoration(labelText: label('الفئة الاحتياطية', 'Fallback category')),
            items: [
              DropdownMenuItem(value: '', child: Text(label('حسب الوصف أو الفئة المذكورة', 'By description or specified category'))),
              for (final c in _categories) DropdownMenuItem(value: c.categoryPk, child: Text(c.name)),
            ],
            onChanged: _busy ? null : (id) => setState(() {
              _category = id ?? '';
              _changed = true;
            }),
          ),
          if (_enabled && _changed)
            Align(
              alignment: AlignmentDirectional.centerStart,
              child: TextButton(
                onPressed: _busy ? null : () => _configure(true),
                child: Text(label('حفظ التغييرات', 'Save changes')),
              ),
            ),
          if (_wallets.isEmpty || _categories.isEmpty)
            Text(label('أضف حسابًا وفئة مصروفات في كاشيو أولًا.', 'First add an account and an expense category in Cashew.')),
          const SizedBox(height: 12),
          SwitchListTile(contentPadding: EdgeInsets.zero,
            title: Text(label('إشعار مصروفات كاشيو', 'Cashew expenses notification')),
            value: _enabled,
            onChanged: _busy || (!_enabled && (_wallets.isEmpty || _categories.isEmpty)) ? null : _configure,
          ),
          Text(label('في جيميناي قل «اقرأ إشعار مصروفات كاشيو»، وبعدها قل «ردّ بـ 25 بنزين من حساب شمال أفريقيا، فئة سيارة». استخدم أسماء حساباتك وفئاتك في كاشيو. يظهر تأكيد الحفظ في نفس الإشعار.',
              'Ask Gemini to read the Cashew expenses notification, then say “Reply with 25 fuel from account Cash, category Transport”. Use the names shown in Cashew. The notification confirms the save.')),
          const SizedBox(height: 12),
          Text(label('للردّ بالصوت، يحتاج تطبيق Google إلى إذن الوصول للإشعارات من إعدادات أندرويد. تقدر تردّ على الإشعار بنفسك أيضًا.',
              'Voice replies require notification access for the Google app in Android settings. You can also reply to the notification yourself.')),
        ]);
      },
    ),
  );
}
