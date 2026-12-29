import 'package:dialer/core/prefs/dialer_prefs.dart';
import 'package:dialer/features/settings/call_settings_pages.dart';
import 'package:dialer/l10n/app_localizations.dart';
import 'package:dialer/theme/one_ui_theme.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final calls = <MethodCall>[];
  var overlayAllowed = false;
  var savedPill = false;

  setUp(() {
    calls.clear();
    overlayAllowed = false;
    savedPill = false;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(const MethodChannel('com.syedarhamraza.dialer/telecom'), (call) async {
      calls.add(call);
      switch (call.method) {
        case 'getCallSettings':
          return <String, Object?>{'floatingCallPill': savedPill};
        case 'canDrawOverlays':
          return overlayAllowed;
        case 'setCallSetting':
          final args = call.arguments as Map<Object?, Object?>;
          if (args['key'] == 'floatingCallPill') savedPill = args['value'] == true;
          return null;
        case 'openSystemSettings':
          return null;
        default:
          return null;
      }
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
      const MethodChannel('com.syedarhamraza.dialer/telecom'),
      null,
    );
    DialerPrefs.instance.visualEffects.value = 'full';
    DialerPrefs.instance.callEffects.value = 'full';
    DialerPrefs.instance.callGlass.value = 'soft';
    DialerPrefs.instance.callAnimations.value = true;
  });

  Future<void> openIncomingSettings(WidgetTester tester) async {
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        theme: OneUITheme.darkTheme,
        home: const IncomingCallRemindersScreen(),
      ),
    );
    await tester.pumpAndSettle();
  }

  testWidgets('toggling Floating call pill requests overlay permission and turns on after grant', (tester) async {
    await openIncomingSettings(tester);
    expect(find.text('Floating call pill'), findsOneWidget);
    expect(find.text('Requires Display over other apps permission'), findsOneWidget);

    await tester.tap(find.text('Floating call pill'));
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'openSystemSettings' && c.arguments['page'] == 'overlay'), isTrue);
    expect(savedPill, isFalse);

    overlayAllowed = true;
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(savedPill, isTrue);
    expect(find.text('Show a floating pill when the call screen is minimized'), findsOneWidget);

    await tester.tap(find.text('Floating call pill'));
    await tester.pumpAndSettle();
    expect(savedPill, isFalse);
  });

  testWidgets('returning without overlay permission keeps Floating call pill off and shows notice', (tester) async {
    await openIncomingSettings(tester);
    await tester.tap(find.text('Floating call pill'));
    await tester.pumpAndSettle();

    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(savedPill, isFalse);
    expect(find.text('Allow Display over other apps to turn this on'), findsOneWidget);
  });

  test('DialerPrefs mirrors visual effects settings to native CallPrefs', () async {
    await DialerPrefs.instance.setVisualEffects('reduced');
    await DialerPrefs.instance.setCallEffects('off');
    await DialerPrefs.instance.setCallGlass('bold');
    await DialerPrefs.instance.setCallAnimations(false);
    await Future<void>.delayed(Duration.zero);

    final mirrored = {
      for (final c in calls.where((c) => c.method == 'setCallSetting'))
        (c.arguments as Map<Object?, Object?>)['key']: (c.arguments as Map<Object?, Object?>)['value'],
    };
    expect(mirrored['visualEffects'], 'reduced');
    expect(mirrored['callEffects'], 'off');
    expect(mirrored['callGlass'], 'bold');
    expect(mirrored['callAnimations'], false);
  });
}
