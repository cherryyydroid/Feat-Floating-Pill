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
  var a11yEnabled = false;
  var savedPill = false;
  var savedOffset = 0;
  var savedOffsetY = 0;
  var liveMeltActive = false;
  var liveMeltGrant = false;

  setUp(() {
    calls.clear();
    overlayAllowed = false;
    a11yEnabled = false;
    savedPill = false;
    savedOffset = 0;
    savedOffsetY = 0;
    liveMeltActive = false;
    liveMeltGrant = false;
    SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(const MethodChannel('com.syedarhamraza.dialer/telecom'), (call) async {
      calls.add(call);
      switch (call.method) {
        case 'getCallSettings':
          return <String, Object?>{
            'floatingCallPill': savedPill,
            'floatingPillOffsetDp': savedOffset,
            'floatingPillOffsetYDp': savedOffsetY,
            'floatingPillLiveColorMelt': liveMeltActive,
          };
        case 'canDrawOverlays':
          return overlayAllowed;
        case 'isPillAccessibilityEnabled':
          return a11yEnabled;
        case 'requestLiveColorMelt':
          liveMeltActive = liveMeltGrant;
          return liveMeltGrant;
        case 'stopLiveColorMelt':
          liveMeltActive = false;
          return null;
        case 'setCallSetting':
          final args = call.arguments as Map<Object?, Object?>;
          if (args['key'] == 'floatingCallPill') savedPill = args['value'] == true;
          if (args['key'] == 'floatingPillOffsetDp') savedOffset = (args['value']! as num).toInt();
          if (args['key'] == 'floatingPillOffsetYDp') savedOffsetY = (args['value']! as num).toInt();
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

  testWidgets('toggling Floating call pill requests overlay fallback and shows fallback subtitle after grant', (
    tester,
  ) async {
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
    expect(
      find.text('Showing below the status bar (enable Accessibility for status bar placement)'),
      findsOneWidget,
    );

    await tester.tap(find.text('Floating call pill'));
    await tester.pumpAndSettle();
    expect(savedPill, isFalse);
  });

  testWidgets('Accessibility enabled turns pill on without overlay permission and shows status bar placement active', (
    tester,
  ) async {
    a11yEnabled = true;
    await openIncomingSettings(tester);
    expect(find.text('Enabled beside the clock'), findsOneWidget);

    await tester.tap(find.text('Floating call pill'));
    await tester.pumpAndSettle();
    expect(savedPill, isTrue);
    expect(calls.any((c) => c.method == 'openSystemSettings' && c.arguments['page'] == 'overlay'), isFalse);
    expect(find.text('Show a floating pill when the call screen is minimized'), findsOneWidget);
  });

  testWidgets('Status bar placement row shows Android 14 restricted-settings note and opens Accessibility settings', (
    tester,
  ) async {
    await openIncomingSettings(tester);
    expect(find.textContaining('Allow restricted settings'), findsOneWidget);

    await tester.tap(find.text('Status bar placement'));
    await tester.pumpAndSettle();
    expect(
      calls.any((c) => c.method == 'openSystemSettings' && c.arguments['page'] == 'accessibility'),
      isTrue,
    );
  });

  testWidgets('Horizontal and Vertical offset sliders update live and persist dp offsets', (tester) async {
    await openIncomingSettings(tester);
    expect(find.text('Horizontal offset'), findsOneWidget);
    expect(find.text('Vertical offset'), findsOneWidget);

    final xSlider = find.byKey(const Key('pill_offset_x_slider'));
    await tester.ensureVisible(xSlider);
    await tester.pumpAndSettle();
    await tester.drag(xSlider, const Offset(80, 0));
    await tester.pumpAndSettle();
    expect(savedOffset, isNot(0));
    expect(
      calls.any((c) => c.method == 'setCallSetting' && c.arguments['key'] == 'floatingPillOffsetDp'),
      isTrue,
    );

    final ySlider = find.byKey(const Key('pill_offset_y_slider'));
    final yWidget = tester.widget<Slider>(ySlider);
    expect(yWidget.min, -12);
    expect(yWidget.max, 12);
    expect(yWidget.divisions, 24);
    await tester.ensureVisible(ySlider);
    await tester.pumpAndSettle();
    await tester.drag(ySlider, const Offset(60, 0));
    await tester.pumpAndSettle();
    expect(savedOffsetY, inInclusiveRange(-12, 12));
    expect(savedOffsetY, isNot(0));
    expect(
      calls.any((c) => c.method == 'setCallSetting' && c.arguments['key'] == 'floatingPillOffsetYDp'),
      isTrue,
    );
  });

  testWidgets('Live screen/video color melt defaults off, handles denial fallback, and cleans up on toggle off/revoke', (
    tester,
  ) async {
    await openIncomingSettings(tester);
    final row = find.text('Live screen/video color melt');
    await tester.ensureVisible(row);
    await tester.pumpAndSettle();

    // Denied consent stays off with wallpaper fallback notice.
    liveMeltGrant = false;
    await tester.tap(row);
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'requestLiveColorMelt'), isTrue);
    expect(liveMeltActive, isFalse);
    expect(find.text('Live color melt stayed off; using wallpaper colors'), findsOneWidget);

    // Granted consent enables live session.
    liveMeltGrant = true;
    await tester.tap(row);
    await tester.pumpAndSettle();
    expect(liveMeltActive, isTrue);

    // Toggle off calls stopLiveColorMelt cleanup.
    await tester.tap(row);
    await tester.pumpAndSettle();
    expect(calls.any((c) => c.method == 'stopLiveColorMelt'), isTrue);
    expect(liveMeltActive, isFalse);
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
