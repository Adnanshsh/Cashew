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
  String? _wallet;
  String? _category;
  bool _enabled = false;
  bool _busy = false;

  Future<void> _load() async {
    final config = await ExpenseTools.channel.invokeMapMethod<String, dynamic>('voiceExpenseConfig');
    _wallets = (await database.getAllWallets()).where((w) => (w.currency ?? '').isNotEmpty).toList();
    _categories = (await database.getAllCategories())
        .where((c) => !c.income && c.categoryPk != '0' && c.mainCategoryPk == null)
        .toList();
    _enabled = config?['enabled'] == true;
    final wallet = config?['wallet'];
    final category = config?['category'];
    _wallet = _wallets.any((w) => w.walletPk == wallet) ? wallet as String :
        (_wallets.length == 1 ? _wallets.single.walletPk : null);
    _category = _categories.any((c) => c.categoryPk == category) ? category as String :
        (_categories.length == 1 ? _categories.single.categoryPk : null);
  }

  String label(String arabic, String english) => expenseText(context, arabic, english);

  Future<void> _configure(bool enable) async {
    setState(() => _busy = true);
    try {
      final ar = context.locale.languageCode == 'ar';
      final allowed = !enable || await checkNotificationsPermissionAndroid();
      final saved = allowed && await ExpenseTools.channel.invokeMethod<bool>('configureVoiceExpense', {
        'wallet': enable ? _wallet : null,
        'category': enable ? _category : null,
        'arabic': ar,
      }) == true;
      if (!mounted) return;
      if (saved) {
        setState(() => _enabled = enable);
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
          Text(label('اختر الحساب والفئة الاحتياطية. يستخدم كاشيو الفئة المطابقة للوصف عند وجود تطابق واحد.',
              'Choose the account and fallback category. Cashew uses a uniquely matching category or saved title when available.')),
          const SizedBox(height: 16),
          DropdownButtonFormField<String>(
            value: _wallet, isExpanded: true,
            decoration: InputDecoration(labelText: label('الحساب', 'Account')),
            items: [for (final w in _wallets) DropdownMenuItem(value: w.walletPk, child: Text('${w.name} (${w.currency})'))],
            onChanged: _enabled || _busy ? null : (id) => setState(() => _wallet = id),
          ),
          DropdownButtonFormField<String>(
            value: _category, isExpanded: true,
            decoration: InputDecoration(labelText: label('الفئة الاحتياطية', 'Fallback category')),
            items: [for (final c in _categories) DropdownMenuItem(value: c.categoryPk, child: Text(c.name))],
            onChanged: _enabled || _busy ? null : (id) => setState(() => _category = id),
          ),
          if (_wallets.isEmpty || _categories.isEmpty)
            Text(label('أضف حسابًا وفئة مصروفات في كاشيو أولًا.', 'First add an account and an expense category in Cashew.')),
          const SizedBox(height: 12),
          SwitchListTile(contentPadding: EdgeInsets.zero,
            title: Text(label('إشعار مصروفات كاشيو', 'Cashew expenses notification')),
            value: _enabled,
            onChanged: _busy || (!_enabled && (_wallet == null || _category == null)) ? null : _configure,
          ),
          Text(label('في جيميناي قل «ردّ على إشعار مصروفات كاشيو بـ 25 بنزين». إذا طلب جيميناي تحديد الإشعار، قل «اقرأ إشعار مصروفات كاشيو» ثم أمْلِ الرد. يظهر تأكيد الحفظ في نفس الإشعار.',
              'Tell Gemini “Reply to the Cashew expenses notification with 25 fuel”. If prompted, first ask it to read the Cashew expenses notification, then dictate your reply. The notification confirms when the expense is saved.')),
          const SizedBox(height: 12),
          Text(label('للردّ بالصوت، يحتاج تطبيق Google إلى إذن الوصول للإشعارات من إعدادات أندرويد. تقدر تردّ على الإشعار بنفسك أيضًا.',
              'Voice replies require notification access for the Google app in Android settings. You can also reply to the notification yourself.')),
        ]);
      },
    ),
  );
}
