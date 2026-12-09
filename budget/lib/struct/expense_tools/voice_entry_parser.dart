enum VoiceEntryKind { expense, borrowed, lent }

class VoiceEntryDraft {
  const VoiceEntryDraft({
    required this.kind,
    required this.amount,
    required this.title,
    required this.walletPk,
    required this.needsWallet,
    required this.categoryPk,
    this.currencyCode,
    this.isSupported = true,
  });

  // A debt command without a clear direction needs a choice before review.
  final VoiceEntryKind? kind;
  final double? amount;
  final String title;
  final String? walletPk;
  final bool needsWallet;
  final String? categoryPk;
  final String? currencyCode;
  final bool isSupported;
}

VoiceEntryDraft parseVoiceEntry(
  String transcript, {
  Map<String, String> wallets = const {},
  Map<String, String> expenseCategories = const {},
  Map<String, String> incomeCategories = const {},
  VoiceEntryKind? chosenKind,
  bool automatic = false,
}) {
  final tokens = _words.allMatches(transcript).toList();
  final words = tokens.map((m) => _normalize(m[0]!)).toList();
  final used = <int>{};
  var start = 0;
  while (start < words.length && _commands.contains(words[start])) {
    used.add(start++);
  }

  final categoryMarkers = [
    for (var i = start; i < words.length; i++)
      if (_categoryMarkers.contains(words[i])) i,
  ];
  final categoryMarker = categoryMarkers.isEmpty ? null : categoryMarkers.first;
  final directionWords =
      categoryMarker == null ? words : words.sublist(0, categoryMarker);
  final amount =
      _findAmount(words, tokens, transcript, start, automatic: automatic);
  String? currencyCode;
  var conflictingCurrency = false;
  if (amount != null) {
    used.addAll(List.generate(amount.length, (i) => amount.start + i));
    for (var i = amount.start + amount.length;
        i < words.length &&
            (_currencyWords.contains(words[i]) ||
                _currencyCodes.containsKey(words[i]));
        i++) {
      used.add(i);
      final code = _currencyCodes[words[i]];
      if (code != null) {
        conflictingCurrency |= currencyCode != null && currencyCode != code;
        currencyCode = code;
      }
    }
  }

  final borrowed = _findPhrases(directionWords, _borrowedPhrases, used);
  final lent = _findPhrases(directionWords, _lentPhrases, used);
  if (amount?.start == start + 1) {
    if (words[start] == 'علي') borrowed.add(start);
    if (words[start] == 'لي') lent.add(start);
  }
  final kind = chosenKind ??
      (borrowed.isNotEmpty && lent.isEmpty
          ? VoiceEntryKind.borrowed
          : lent.isNotEmpty && borrowed.isEmpty
              ? VoiceEntryKind.lent
              : borrowed.isNotEmpty ||
                      lent.isNotEmpty ||
                      directionWords.any(_debtWords.contains)
                  ? null
                  : VoiceEntryKind.expense);
  used.addAll(borrowed);
  used.addAll(lent);
  if (kind != VoiceEntryKind.expense) {
    used.addAll(Iterable<int>.generate(directionWords.length)
        .where((i) => _debtWords.contains(words[i])));
  }

  final accountPosition = _accountStart(words, used, kind);
  var account =
      accountPosition == null && !(automatic && kind == VoiceEntryKind.expense)
          ? null
          : _findLabel(words, wallets, used,
              aliases: _accountAliases,
              start: accountPosition?.first,
              rejectSeparateMatches: automatic);
  if (account == null &&
      accountPosition != null &&
      _accountLabels.contains(words[accountPosition.markers.last])) {
    // A wallet can itself be called "Bank" (the default name) or "المصرف".
    account = _findLabel(words, wallets, used,
        aliases: _accountAliases, start: accountPosition.markers.last);
  }
  final matchedAccount = account;
  if (matchedAccount != null) {
    used.addAll(
        List.generate(matchedAccount.length, (i) => matchedAccount.start + i));
  }
  if (accountPosition != null && account != null) {
    used.addAll(accountPosition.markers);
  }

  final category = kind == null || (automatic && categoryMarkers.length > 1)
      ? null
      : _findLabel(
          words,
          kind == VoiceEntryKind.borrowed
              ? incomeCategories
              : expenseCategories,
          used,
          aliases: _categoryAliases,
          start: categoryMarker == null ? null : categoryMarker + 1,
          rejectSeparateMatches: automatic,
        );
  if (categoryMarker != null) used.add(categoryMarker);
  if (automatic && category != null) {
    used.addAll(List.generate(category.length, (i) => category.start + i));
  }
  final title = [
    for (var i = start; i < words.length; i++)
      if (!used.contains(i)) tokens[i][0]!,
  ];
  if (kind != VoiceEntryKind.expense &&
      title.isNotEmpty &&
      _personMarkers.contains(_normalize(title.first))) {
    title.removeAt(0);
  }
  return VoiceEntryDraft(
    kind: kind,
    amount: amount?.value,
    title: title.join(' '),
    walletPk: account?.id,
    needsWallet: accountPosition != null && account == null,
    categoryPk: category?.id,
    currencyCode: currencyCode,
    isSupported: !automatic ||
        (!conflictingCurrency &&
            !words.any(_cancelOrAlternative.contains) &&
            !Iterable<int>.generate(words.length).any((i) =>
                !used.contains(i) &&
                _otherTransactionTypes.contains(words[i]))),
  );
}

final _words = RegExp(
    r'[0-9٠-٩۰-۹]+(?:[.,٫٬،][0-9٠-٩۰-۹]+)*|[^\s0-9٠-٩۰-۹.,،٫٬!?؟:؛…()\-+/"«»]+');
final _arabicMarks = RegExp(
    r'[\u0610-\u061a\u064b-\u065f\u0670\u0640\u200b-\u200f\u202a-\u202e\u2066-\u2069]');
final _digits = RegExp('[٠-٩۰-۹]');

String _normalize(String word) => word
        .toLowerCase()
        .replaceAll(_arabicMarks, '')
        .replaceAll(RegExp('[أإآٱ]'), 'ا')
        .replaceAll('ة', 'ه')
        .replaceAllMapped(_digits, (m) {
      final code = m[0]!.codeUnitAt(0);
      return (code >= 0x06f0 ? code - 0x06f0 : code - 0x0660).toString();
    });

const _commands = {
  'سجل',
  'سجر',
  'سجلي',
  'اضف',
  'ضيف',
  'دون',
  'احسب',
  'مصروف',
  'مصروفات',
  'عملية',
  'عمليه',
  'صرفت',
  'دفعت',
  'شريت',
  'اشتريت',
  'انفق',
  'اطرح',
  'record',
  'add',
  'expense',
  'spent',
};
const _currencyWords = {
  'دينار',
  'دينارا',
  'دينارات',
  'دنانير',
  'جنيه',
  'جني',
  'جنيها',
  'جنيهات',
};
const _currencyCodes = {
  'ليبي': 'LYD',
  'lyd': 'LYD',
  'مصري': 'EGP',
  'egp': 'EGP',
  'دولار': 'USD',
  'دولارات': 'USD',
  'امريكي': 'USD',
  'usd': 'USD',
  'يورو': 'EUR',
  'eur': 'EUR',
  'تونسي': 'TND',
  'tnd': 'TND',
  'جزائري': 'DZD',
  'dzd': 'DZD',
  'سعودي': 'SAR',
  'sar': 'SAR',
};
const _categoryMarkers = {'فئه', 'الفئه', 'تصنيف', 'التصنيف', 'category'};
const _cancelOrAlternative = {
  'او',
  'لا',
  'ما',
  'مش',
  'تسجلش',
  'تسجليش',
  'الغ',
  'الغي',
  'احذف',
  'امسح',
  'cancel',
  'undo',
};
const _otherTransactionTypes = {
  'عدل',
  'تعديل',
  'تحويل',
  'حول',
  'دخل',
  'ايراد',
  'سداد',
  'سددت',
  'transfer',
  'income',
};
const _debtWords = {'دين', 'ديون', 'قرض', 'سلفه', 'debt', 'loan'};
const _personMarkers = {'من', 'ل', 'عند', 'على', 'الي', 'for', 'from', 'to'};
const _borrowedPhrases = [
  ['دين', 'علي'],
  ['دين', 'عليا'],
  ['علي', 'دين'],
  ['عليا', 'دين'],
  ['عليا'],
  ['استلفت'],
  ['تسلفت'],
  ['اقترضت'],
  ['اخذت', 'سلفه'],
  ['علي', 'دفع'],
  ['borrowed'],
];
const _lentPhrases = [
  ['دين', 'لي'],
  ['دين', 'ليا'],
  ['لي', 'دين'],
  ['ليا', 'دين'],
  ['ليا'],
  ['سلفت'],
  ['اقرضت'],
  ['اعطيت', 'سلفه'],
  ['لي', 'عند'],
  ['lent'],
];

Set<int> _findPhrases(
    List<String> words, List<List<String>> phrases, Set<int> used) {
  final found = <int>{};
  for (var i = 0; i < words.length; i++) {
    for (final phrase in phrases) {
      if (_matches(words, phrase, i, used)) {
        found.addAll(List.generate(phrase.length, (j) => i + j));
      }
    }
  }
  return found;
}

const _accountLabels = {
  'المصرف',
  'مصرف',
  'البنك',
  'بنك',
  'الحساب',
  'حساب',
  'بحساب',
  'البطاقه',
  'بطاقه',
  'ببطاقه',
  'المحفظه',
  'محفظه',
  'كرت',
  'account',
  'bank',
  'card',
};

({int first, List<int> markers})? _accountStart(
    List<String> words, Set<int> used, VoiceEntryKind? kind) {
  for (var i = 0; i < words.length; i++) {
    if (used.contains(i)) continue;
    final word = words[i];
    final next = i + 1 < words.length ? words[i + 1] : '';
    if ({'من', 'عبر', 'على', 'from'}.contains(word) &&
        _accountLabels.contains(next)) {
      return (first: i + 2, markers: [i, i + 1]);
    }
    if (_accountLabels.contains(word) ||
        {'عبر', 'بواسطه'}.contains(word) ||
        (kind == VoiceEntryKind.expense && {'من', 'from'}.contains(word))) {
      return (first: i + 1, markers: [i]);
    }
  }
  return null;
}

List<List<String>> _accountAliases(List<String> label) => [
      label,
      if (label.length > 1 && _accountLabels.contains(label.first))
        label.sublist(1),
    ];

const _groceryNames = [
  ['بقاله'],
  ['سوبر', 'ماركت'],
  ['سوبرماركت'],
  ['مواد', 'غذائيه'],
  ['groceries'],
  ['grocery'],
];

List<List<String>> _categoryAliases(List<String> label) => [
      label,
      if (_groceryNames.any((name) => name.join(' ') == label.join(' ')))
        ..._groceryNames,
    ];

String _withoutArticle(String word) {
  if (word.length > 4 && word.startsWith('لل')) return word.substring(2);
  if (word.length > 4 && word.startsWith('بال')) return word.substring(3);
  if (word.length > 3 && word.startsWith('ال')) return word.substring(2);
  return word;
}

bool _matches(List<String> words, List<String> label, int start, Set<int> used,
    {bool ignoreArticle = false, bool allowConjunction = false}) {
  if (start + label.length > words.length) return false;
  for (var i = 0; i < label.length; i++) {
    if (used.contains(start + i)) return false;
    final word = words[start + i];
    if (word == label[i]) continue;
    if (!ignoreArticle) return false;
    final name = _withoutArticle(label[i]);
    if (_withoutArticle(word) == name) continue;
    if (allowConjunction &&
        word.startsWith('و') &&
        _withoutArticle(word.substring(1)) == name) continue;
    return false;
  }
  return true;
}

({String id, int start, int length})? _findLabel(
  List<String> words,
  Map<String, String> labels,
  Set<int> used, {
  required List<List<String>> Function(List<String>) aliases,
  int? start,
  bool rejectSeparateMatches = false,
}) {
  var bestScore = 0;
  final matches = <String, ({String id, int start, int length})>{};
  final occurrences = <({String id, int start, int length})>[];
  for (final entry in labels.entries) {
    final name =
        _words.allMatches(entry.value).map((m) => _normalize(m[0]!)).toList();
    if (name.isEmpty) continue;
    for (final label in aliases(name)) {
      for (var i = start ?? 0;
          i < (start == null ? words.length : start + 1);
          i++) {
        if (!_matches(words, label, i, used,
            ignoreArticle: true,
            allowConjunction: rejectSeparateMatches)) continue;
        final exact = _matches(words, label, i, used);
        final occurrence = (id: entry.key, start: i, length: label.length);
        if (rejectSeparateMatches) occurrences.add(occurrence);
        final score =
            label.length * 4 + (label == name ? 2 : 0) + (exact ? 1 : 0);
        if (score < bestScore) continue;
        if (score > bestScore) matches.clear();
        bestScore = score;
        matches.putIfAbsent(entry.key, () => occurrence);
      }
    }
  }
  if (matches.length != 1) return null;
  final match = matches.values.single;
  if (occurrences.any((other) =>
      other.id != match.id &&
      (other.start >= match.start + match.length ||
          match.start >= other.start + other.length))) {
    return null;
  }
  return match;
}

const _units = {
  'صفر': 0,
  'واحد': 1,
  'واحده': 1,
  'اثنين': 2,
  'اثنان': 2,
  'اتنين': 2,
  'ثنين': 2,
  'تنين': 2,
  'ثلاث': 3,
  'ثلاثه': 3,
  'تلاته': 3,
  'اربع': 4,
  'اربعه': 4,
  'خمس': 5,
  'خمسه': 5,
  'ست': 6,
  'سته': 6,
  'سبع': 7,
  'سبعه': 7,
  'ثمان': 8,
  'ثمانيه': 8,
  'تمانيه': 8,
  'تسع': 9,
  'تسعه': 9,
};
const _tens = {
  'عشر': 10,
  'عشره': 10,
  'عشرين': 20,
  'عشرون': 20,
  'ثلاثين': 30,
  'ثلاثون': 30,
  'تلاتين': 30,
  'اربعين': 40,
  'اربعون': 40,
  'خمسين': 50,
  'خمسون': 50,
  'ستين': 60,
  'ستون': 60,
  'سبعين': 70,
  'سبعون': 70,
  'ثمانين': 80,
  'ثمانون': 80,
  'تمانين': 80,
  'تسعين': 90,
  'تسعون': 90,
};
const _teens = {
  'احدعشر': 11,
  'حداش': 11,
  'اتناش': 12,
  'اثناش': 12,
  'ثلاثتاش': 13,
  'تلتاش': 13,
  'اربعتاش': 14,
  'خمستاش': 15,
  'ستاش': 16,
  'سبعتاش': 17,
  'ثمنتاش': 18,
  'تمنتاش': 18,
  'تسعتاش': 19,
};
const _hundreds = {
  'ميه': 100,
  'مئه': 100,
  'مائه': 100,
  'ميتين': 200,
  'مئتين': 200,
  'مئتان': 200,
  'مائتين': 200,
  'ثلاثميه': 300,
  'ثلاثمئه': 300,
  'اربعمئه': 400,
  'اربعميه': 400,
  'خمسمئه': 500,
  'خمسميه': 500,
  'ستمئه': 600,
  'ستميه': 600,
  'سبعمئه': 700,
  'سبعميه': 700,
  'ثمانمئه': 800,
  'ثمانميه': 800,
  'تسعمئه': 900,
  'تسعميه': 900,
  'الف': 1000,
  'الفين': 2000,
};

const _unparsedAmountWords = {
  'الاف',
  'ملايين',
  'مليون',
  'مليار',
  'مئات',
  'فاصله',
  'فاصلهعشريه',
  'ربع',
  'ثلث',
  'نص',
  'نصف',
  'قرش',
  'قروش',
};
final _possibleThousands = RegExp(r'^\d{1,3}[,،]\d{3}$');
final _minusSign = RegExp(r'[-−]\s*$');

double? _decimal(String word) {
  if (!RegExp(r'^\d').hasMatch(word)) return null;
  final standardized =
      word.replaceAll('٬', '').replaceAll('٫', '.').replaceAll('،', ',');
  if (RegExp(r'^\d{1,3}(,\d{3})+(\.\d+)?$').hasMatch(standardized)) {
    return double.tryParse(standardized.replaceAll(',', ''));
  }
  return double.tryParse(standardized.replaceAll(',', '.'));
}

({double value, int length})? _spokenNumber(List<String> words, int start) {
  final unit = _units[words[start]];
  if (start + 1 < words.length) {
    final next = words[start + 1];
    if ((unit != null || {'احد', 'اثنا', 'اثني'}.contains(words[start])) &&
        {'عشر', 'عشره'}.contains(next)) {
      return (
        value: 10.0 + (unit ?? (words[start] == 'احد' ? 1 : 2)),
        length: 2
      );
    }
    final joinLength = next == 'و' ? 2 : (next.startsWith('و') ? 1 : 0);
    if (joinLength > 0 && start + joinLength < words.length) {
      final joined = joinLength == 2 ? words[start + 2] : next.substring(1);
      final ten = _tens[joined];
      if (unit != null && ten != null && ten >= 20) {
        return (value: (unit + ten).toDouble(), length: joinLength + 1);
      }
      final hundred = _hundreds[words[start]];
      if (hundred != null && joinLength == 2) {
        final rest = _spokenNumber(words, start + 2);
        if (rest != null && rest.value < 100) {
          return (value: hundred + rest.value, length: 2 + rest.length);
        }
      } else if (hundred != null && (_units[joined] ?? ten) != null) {
        return (
          value: (hundred + (_units[joined] ?? ten!)).toDouble(),
          length: 2
        );
      }
    }
  }
  final value = unit ??
      _tens[words[start]] ??
      _teens[words[start]] ??
      _hundreds[words[start]];
  return value == null ? null : (value: value.toDouble(), length: 1);
}

({double value, int start, int length})? _findAmount(
    List<String> words, List<RegExpMatch> tokens, String transcript, int start,
    {bool automatic = false}) {
  ({double value, int start, int length})? amount;
  for (var i = start; i < words.length; i++) {
    final numeric = _decimal(words[i]);
    final number =
        numeric == null ? _spokenNumber(words, i) : (value: numeric, length: 1);
    if (automatic && number == null) {
      final word = words[i];
      final remainder = word.startsWith('و') ? word.substring(1) : word;
      if (_unparsedAmountWords.contains(remainder) ||
          _units.containsKey(remainder) ||
          _teens.containsKey(remainder) ||
          _tens.containsKey(remainder) ||
          _hundreds.containsKey(remainder) ||
          RegExp(r'^\d').hasMatch(word)) {
        return null;
      }
    }
    if (number == null) continue;
    if (automatic && _possibleThousands.hasMatch(words[i])) return null;
    if (amount != null || (i > 0 && {'ناقص', 'سالب'}.contains(words[i - 1])))
      return null;
    final offset = tokens[i].start;
    if (offset > 0 && _minusSign.hasMatch(transcript.substring(0, offset))) {
      return null;
    }
    var value = number.value;
    var length = number.length;
    final next = i + length;
    if (next < words.length && {'ونص', 'ونصف'}.contains(words[next])) {
      value += 0.5;
      length++;
    } else if (next + 1 < words.length &&
        words[next] == 'و' &&
        {'نص', 'نصف'}.contains(words[next + 1])) {
      value += 0.5;
      length += 2;
    }
    if (!value.isFinite || value <= 0) return null;
    amount = (value: value, start: i, length: length);
    i += length - 1;
  }
  return amount;
}
