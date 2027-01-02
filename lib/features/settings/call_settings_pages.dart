import 'package:device_info_plus/device_info_plus.dart';
import 'package:flutter/material.dart';

import '../../core/prefs/dialer_prefs.dart';
import '../../core/telecom/telecom_bridge.dart';
import '../../widgets/choice_row.dart';
import '../../widgets/cos_subpage.dart';
import '../../theme/one_ui_theme.dart';
import '../../widgets/one_ui_group_card.dart';
import '../../widgets/one_ui_radio.dart';
import '../../widgets/one_ui_switch.dart';
import '../../widgets/one_ui_toast.dart';
import '../../widgets/select_mark.dart';
import '../../widgets/showcase_picker.dart';
import '../in_call/call_background.dart';
import '../in_call/call_controls.dart' show answerGreen, declineRed;
import '../in_call/incoming_controls.dart' show ArcHint, oneButtonWhite;
import 'call_background_screen.dart';
import 'quick_replies_screen.dart';
import '../../l10n/l10n.dart';

/// The native call settings (`CallPrefs.kt`) as notifiers, read once when a page opens.
class _CallSettings {
  _CallSettings() {
    TelecomBridge.instance.getCallSettings().then((s) {
      // The page may have closed before the settings arrived.
      if (_disposed) return;
      if (s['incomingStyle'] case final String v) incomingStyle.value = v;
      if (s['answerInBanner'] case final bool v) answerInBanner.value = v;
      if (s['vibrateAnswerEnd'] case final bool v) vibrate.value = v;
      if (s['speakerDefault'] case final bool v) speaker.value = v;
      if (s['proximitySensor'] case final bool v) proximity.value = v;
      if (s['autoAnswer'] case final bool v) autoAnswer.value = v;
      if (s['autoAnswerDelay'] case final int v) delay.value = '$v';
      // "headset" (Only with headphones) was Custom with both boxes ticked.
      if (s['announceCalls'] case final String v) announce.value = v == 'headset' ? 'custom' : v;
      if (s['announceBluetooth'] case final bool v) announceBluetooth.value = v;
      if (s['announceWired'] case final bool v) announceWired.value = v;
      if (s['flashOnCall'] case final bool v) flash.value = v;
      if (s['floatingCallPill'] case final bool v) floatingPill.value = v;
      if (s['floatingPillOffsetDp'] case final int v) floatingPillOffsetDp.value = v.clamp(-48, 120);
      if (s['floatingPillOffsetYDp'] case final int v) floatingPillOffsetYDp.value = v.clamp(-12, 12);
      if (s['floatingPillLiveColorMelt'] case final bool v) floatingPillLiveColorMelt.value = v;
    });
  }

  final incomingStyle = ValueNotifier('banner');
  final answerInBanner = ValueNotifier(true);
  final vibrate = ValueNotifier(true);
  final speaker = ValueNotifier(false);
  final proximity = ValueNotifier(true);
  final autoAnswer = ValueNotifier(false);
  final delay = ValueNotifier<String?>('5');
  final announce = ValueNotifier('off');
  final announceBluetooth = ValueNotifier(true);
  final announceWired = ValueNotifier(true);
  final flash = ValueNotifier(false);
  final floatingPill = ValueNotifier(false);
  final floatingPillOffsetDp = ValueNotifier(0);
  final floatingPillOffsetYDp = ValueNotifier(0);
  final floatingPillLiveColorMelt = ValueNotifier(false);

  bool _disposed = false;

  void dispose() {
    _disposed = true;
    for (final n in [
      incomingStyle,
      answerInBanner,
      vibrate,
      speaker,
      proximity,
      autoAnswer,
      delay,
      announce,
      announceBluetooth,
      announceWired,
      flash,
      floatingPill,
      floatingPillOffsetDp,
      floatingPillOffsetYDp,
      floatingPillLiveColorMelt,
    ]) {
      n.dispose();
    }
  }

  void set<T extends Object>(ValueNotifier<T> notifier, String key, T value) {
    notifier.value = value;
    TelecomBridge.instance.setCallSetting(key, value);
  }
}

/// Settings' effect levels, for Reduce visual effects and Call screen effects.
Map<String, String> edgeGlowLabels(AppLocalizations l10n) => {
  'classic': l10n.edgeGlowClassic,
  'soft': l10n.edgeGlowSoft,
  'bold': l10n.edgeGlowBold,
};

Map<String, String> effectsLabels(AppLocalizations l10n) => {
  'full': l10n.effectsFull,
  'reduced': l10n.effectsReduced,
  'off': l10n.effectsOff,
};

/// Decline and Answer at the bottom of a [PhonePreview], each under its swipe arc.
const previewCallButtons = Positioned(
  left: 0,
  right: 0,
  bottom: 30,
  child: Row(
    mainAxisAlignment: MainAxisAlignment.spaceEvenly,
    children: [
      _Hinted(
        PreviewCallButton(color: declineRed, icon: Icons.call_end_rounded),
        up: declineRed,
      ),
      _Hinted(
        PreviewCallButton(color: answerGreen, icon: Icons.call_rounded),
        up: answerGreen,
      ),
    ],
  ),
);

/// A preview button with the call screen's swipe arcs, small: [up] above it, [down] below.
class _Hinted extends StatelessWidget {
  const _Hinted(this.button, {required this.up, this.down});

  final Widget button;
  final Color up;
  final Color? down;

  @override
  Widget build(BuildContext context) {
    Widget arc(Color c) {
      // As round as the 20 px preview ball, and as short against it as on the call screen.
      final hint = ArcHint(c, radius: 10, stroke: 1.2, sweep: .6);
      return CustomPaint(size: hint.size, painter: hint);
    }

    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        arc(up),
        const SizedBox(height: 3),
        button,
        if (down case final d?) ...[const SizedBox(height: 3), RotatedBox(quarterTurns: 2, child: arc(d))],
      ],
    );
  }
}

/// Settings › Incoming call reminders: how a call rings while the phone is unlocked.
class IncomingCallRemindersScreen extends StatefulWidget {
  const IncomingCallRemindersScreen({super.key});

  @override
  State<IncomingCallRemindersScreen> createState() => _IncomingCallRemindersScreenState();
}

class _IncomingCallRemindersScreenState extends State<IncomingCallRemindersScreen> with WidgetsBindingObserver {
  final _settings = _CallSettings();

  /// Skins with their own flash notification, where ours would blink on top of it.
  static const _ownFlash = ['vivo', 'iqoo', 'oppo', 'oneplus', 'realme', 'samsung', 'xiaomi', 'honor', 'huawei'];
  bool _systemFlash = false;

  /// A vivo keeps an answered call in its island or its notification, ColorOS's Live Alerts (from
  /// Android 16) in the capsule, as CallNotifications' `vivo` / `oplusCapsule` decide.
  bool _keepsAnswered = false;

  /// A vivo below Android 16 has no island: the row says the call stays in the notifications (opt-in, off by default).
  bool _noIsland = false;

  /// Only some realme models' Live Alerts take other apps, so there the row says so (opt-in, off by default).
  bool _realme = false;

  /// Whether Android allows `SYSTEM_ALERT_WINDOW` for the floating call pill fallback.
  bool _overlayAllowed = false;
  /// Whether the privacy-locked AccessibilityService is enabled for in-status-bar placement.
  bool _a11yEnabled = false;
  bool _waitingForOverlay = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _checkOverlay();
    DeviceInfoPlugin().androidInfo.then((info) {
      final brand = '${info.manufacturer} ${info.brand}'.toLowerCase();
      final maker = info.manufacturer.toLowerCase();
      if (mounted) {
        setState(() {
          _systemFlash = _ownFlash.any(brand.contains);
          final android16 = info.version.sdkInt >= 36;
          _keepsAnswered = maker == 'vivo' || (['oppo', 'oneplus', 'realme'].contains(maker) && android16);
          _noIsland = maker == 'vivo' && !android16;
          _realme = brand.contains('realme');
        });
      }
    }, onError: (_) {}); // not on Android (tests)
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _checkOverlay(fromSettings: _waitingForOverlay);
  }

  Future<void> _checkOverlay({bool fromSettings = false}) async {
    final results = await Future.wait([
      TelecomBridge.instance.canDrawOverlays(),
      TelecomBridge.instance.isPillAccessibilityEnabled(),
      TelecomBridge.instance.getCallSettings(),
    ]);
    final allowed = results[0] as bool;
    final a11y = results[1] as bool;
    final settings = results[2] as Map<Object?, Object?>;
    if (!mounted) return;
    if (settings['floatingPillLiveColorMelt'] case final bool live) {
      _settings.floatingPillLiveColorMelt.value = live;
    }
    setState(() {
      _overlayAllowed = allowed;
      _a11yEnabled = a11y;
      _waitingForOverlay = false;
    });
    if (fromSettings) {
      if (allowed || a11y) {
        _settings.set(_settings.floatingPill, 'floatingCallPill', true);
      } else {
        OneUIToast.show(context, context.l10n.floatingCallPillPermissionDenied);
      }
    }
  }

  Future<void> _toggleFloatingPill(bool on) async {
    if (!on) {
      _settings.set(_settings.floatingPill, 'floatingCallPill', false);
      return;
    }
    final results = await Future.wait([
      TelecomBridge.instance.canDrawOverlays(),
      TelecomBridge.instance.isPillAccessibilityEnabled(),
    ]);
    final allowed = results[0];
    final a11y = results[1];
    if (!mounted) return;
    if (allowed || a11y) {
      setState(() {
        _overlayAllowed = allowed;
        _a11yEnabled = a11y;
      });
      _settings.set(_settings.floatingPill, 'floatingCallPill', true);
      return;
    }
    setState(() {
      _overlayAllowed = false;
      _a11yEnabled = false;
      _waitingForOverlay = true;
    });
    try {
      await TelecomBridge.instance.openSystemSettings('overlay');
    } catch (_) {
      if (mounted) {
        setState(() => _waitingForOverlay = false);
        OneUIToast.show(context, context.l10n.settingNotAvailable);
      }
    }
  }

  Future<void> _openAccessibilitySettings() async {
    try {
      await TelecomBridge.instance.openSystemSettings('accessibility');
    } catch (_) {
      if (mounted) OneUIToast.show(context, context.l10n.settingNotAvailable);
    }
  }

  Future<void> _toggleLiveColorMelt(bool on) async {
    if (!on) {
      _settings.floatingPillLiveColorMelt.value = false;
      await TelecomBridge.instance.stopLiveColorMelt();
      return;
    }
    bool granted = false;
    try {
      granted = await TelecomBridge.instance.requestLiveColorMelt();
    } catch (_) {
      granted = false;
    }
    if (!mounted) return;
    _settings.floatingPillLiveColorMelt.value = granted;
    if (!granted) {
      OneUIToast.show(context, context.l10n.floatingCallPillLiveMeltDenied);
    }
  }

  static Map<String, String> _announce(AppLocalizations l10n) => {
    'off': l10n.off,
    'always': l10n.always,
    'custom': l10n.custom,
  };

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _settings.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return CosSubpage(
      title: context.l10n.incomingCallReminders,
      children: [
        ShowcasePicker(
          value: _settings.incomingStyle,
          onPick: (v) => _settings.set(_settings.incomingStyle, 'incomingStyle', v),
          footnote: context.l10n.incomingFootnote,
          options: [
            ShowcaseOption(
              value: 'banner',
              label: context.l10n.banner,
              preview: PhonePreview(
                showCaller: false,
                child: Align(
                  alignment: Alignment.topCenter,
                  child: Container(
                    margin: const EdgeInsets.fromLTRB(6, 10, 6, 0),
                    padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 7),
                    decoration: BoxDecoration(color: const Color(0xFF333333), borderRadius: BorderRadius.circular(8)),
                    child: const Row(
                      children: [
                        Expanded(
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              SizedBox(width: 40, height: 4, child: ColoredBox(color: Colors.white54)),
                              SizedBox(height: 4),
                              SizedBox(width: 28, height: 3, child: ColoredBox(color: Colors.white30)),
                            ],
                          ),
                        ),
                        PreviewCallButton(color: declineRed, icon: Icons.call_end_rounded, size: 13),
                        SizedBox(width: 4),
                        PreviewCallButton(color: answerGreen, icon: Icons.call_rounded, size: 13),
                      ],
                    ),
                  ),
                ),
              ),
            ),
            ShowcaseOption(
              value: 'full',
              label: context.l10n.fullScreen,
              preview: const PhonePreview(child: Stack(children: [previewCallButtons])),
            ),
          ],
        ),
        if (_keepsAnswered)
          OneUIGroupCard(
            items: [
              OneUIGroupItem(
                title: context.l10n.answerInBanner,
                subtitle: _realme
                    ? context.l10n.answerInBannerRealme
                    : _noIsland
                    ? context.l10n.answerInBannerNoIsland
                    : context.l10n.answerInBannerSubtitle,
                onTap: () => _settings.set(_settings.answerInBanner, 'answerInBanner', !_settings.answerInBanner.value),
                trailing: ValueListenableBuilder(
                  valueListenable: _settings.answerInBanner,
                  builder: (context, on, _) => OneUISwitch(
                    value: on,
                    onChanged: (v) => _settings.set(_settings.answerInBanner, 'answerInBanner', v),
                  ),
                ),
              ),
            ],
          ),
        ListenableBuilder(
          listenable: Listenable.merge([
            _settings.floatingPill,
            _settings.floatingPillOffsetDp,
            _settings.floatingPillOffsetYDp,
            _settings.floatingPillLiveColorMelt,
          ]),
          builder: (context, _) {
            final on = _settings.floatingPill.value;
            final offset = _settings.floatingPillOffsetDp.value;
            final offsetY = _settings.floatingPillOffsetYDp.value;
            final liveMelt = _settings.floatingPillLiveColorMelt.value;
            final active = on && (_a11yEnabled || _overlayAllowed);
            final palette = context.palette;
            final offsetLabel = offset == 0 ? '0 dp' : '${offset > 0 ? '+' : ''}$offset dp';
            final offsetYLabel = offsetY == 0 ? '0 dp' : '${offsetY > 0 ? '+' : ''}$offsetY dp';
            final sliderTheme = SliderTheme.of(context).copyWith(
              trackHeight: 4,
              activeTrackColor: palette.accent,
              inactiveTrackColor: palette.divider,
              thumbColor: Colors.white,
              overlayShape: const RoundSliderOverlayShape(overlayRadius: 16),
              thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 9),
            );
            return OneUIGroupCard(
              items: [
                OneUIGroupItem(
                  title: context.l10n.floatingCallPill,
                  subtitle: _a11yEnabled
                      ? context.l10n.floatingCallPillSubtitle
                      : _overlayAllowed
                      ? context.l10n.floatingCallPillFallbackActive
                      : context.l10n.floatingCallPillPermission,
                  onTap: () => _toggleFloatingPill(!active),
                  trailing: OneUISwitch(
                    value: active,
                    onChanged: _toggleFloatingPill,
                  ),
                ),
                OneUIGroupItem(
                  title: context.l10n.floatingCallPillStatusBarTitle,
                  subtitle: _a11yEnabled
                      ? context.l10n.floatingCallPillStatusBarOn
                      : context.l10n.floatingCallPillStatusBarHint,
                  onTap: _openAccessibilitySettings,
                ),
                OneUIGroupItem(
                  title: context.l10n.floatingCallPillOffset,
                  value: offsetLabel,
                  valueBesideTitle: true,
                  customSubtitle: Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: SliderTheme(
                      data: sliderTheme,
                      child: Semantics(
                        label: context.l10n.floatingCallPillOffset,
                        child: Slider(
                          key: const Key('pill_offset_x_slider'),
                          value: offset.toDouble(),
                          min: -48,
                          max: 120,
                          divisions: 84,
                          onChanged: (v) {
                            final next = v.round();
                            if (next != _settings.floatingPillOffsetDp.value) {
                              _settings.set(_settings.floatingPillOffsetDp, 'floatingPillOffsetDp', next);
                            }
                          },
                          onChangeEnd: (v) => _settings.set(
                            _settings.floatingPillOffsetDp,
                            'floatingPillOffsetDp',
                            v.round(),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
                OneUIGroupItem(
                  title: context.l10n.floatingCallPillOffsetY,
                  value: offsetYLabel,
                  valueBesideTitle: true,
                  customSubtitle: Padding(
                    padding: const EdgeInsets.only(top: 6),
                    child: SliderTheme(
                      data: sliderTheme,
                      child: Semantics(
                        label: context.l10n.floatingCallPillOffsetY,
                        child: Slider(
                          key: const Key('pill_offset_y_slider'),
                          value: offsetY.toDouble(),
                          min: -12,
                          max: 12,
                          divisions: 24,
                          onChanged: (v) {
                            final next = v.round();
                            if (next != _settings.floatingPillOffsetYDp.value) {
                              _settings.set(_settings.floatingPillOffsetYDp, 'floatingPillOffsetYDp', next);
                            }
                          },
                          onChangeEnd: (v) => _settings.set(
                            _settings.floatingPillOffsetYDp,
                            'floatingPillOffsetYDp',
                            v.round(),
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
                OneUIGroupItem(
                  title: context.l10n.floatingCallPillLiveMelt,
                  subtitle: context.l10n.floatingCallPillLiveMeltSubtitle,
                  onTap: () => _toggleLiveColorMelt(!liveMelt),
                  trailing: OneUISwitch(
                    value: liveMelt,
                    onChanged: _toggleLiveColorMelt,
                  ),
                ),
              ],
            );
          },
        ),
        ValueListenableBuilder(
          valueListenable: _settings.announce,
          builder: (context, announce, _) => OneUIGroupCard(
            items: [
              OneUIGroupItem(
                title: context.l10n.announceCalls,
                subtitle: context.l10n.announceCallsSubtitle,
                value: _announce(context.l10n)[announce],
                onTap: () async {
                  await Navigator.of(context)
                      .push(MaterialPageRoute<void>(builder: (_) => const AnnounceCallsScreen()));
                  // The page saved its own choices; show them here.
                  final s = await TelecomBridge.instance.getCallSettings();
                  if (!mounted) return;
                  if (s['announceCalls'] case final String v) {
                    _settings.announce.value = v == 'headset' ? 'custom' : v;
                  }
                },
              ),
            ],
          ),
        ),
        OneUIGroupCard(
          items: [
            OneUIGroupItem(
              title: context.l10n.flashOnCall,
              subtitle: context.l10n.flashOnCallSubtitle,
              onTap: () => _settings.set(_settings.flash, 'flashOnCall', !_settings.flash.value),
              trailing: ValueListenableBuilder(
                valueListenable: _settings.flash,
                builder: (context, on, _) =>
                    OneUISwitch(value: on, onChanged: (v) => _settings.set(_settings.flash, 'flashOnCall', v)),
              ),
            ),
            if (_systemFlash)
              OneUIGroupItem(
                title: context.l10n.systemFlash,
                subtitle: context.l10n.systemFlashSubtitle,
                onTap: () => TelecomBridge.instance.openSystemSettings('systemSettings'),
              ),
          ],
        ),
      ],
    );
  }
}

/// Settings › Incoming call reminders › Announce incoming calls, ColorOS 17's page: a switch, then
/// Always or Custom (when Bluetooth audio is connected, when headphones are plugged in).
/// `CallAnnouncer.kt` speaks.
class AnnounceCallsScreen extends StatefulWidget {
  const AnnounceCallsScreen({super.key});

  @override
  State<AnnounceCallsScreen> createState() => _AnnounceCallsScreenState();
}

class _AnnounceCallsScreenState extends State<AnnounceCallsScreen> {
  final _settings = _CallSettings();

  @override
  void dispose() {
    _settings.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = _settings;
    final l10n = context.l10n;
    return ListenableBuilder(
      listenable: Listenable.merge([s.announce, s.announceBluetooth, s.announceWired]),
      builder: (context, _) {
        final mode = s.announce.value;
        final on = mode != 'off';
        void pick(String v) => s.set(s.announce, 'announceCalls', v);
        OneUIGroupItem radio(String value, String title) => OneUIGroupItem(
          title: title,
          onTap: () => pick(value),
          trailing: OneUIRadio(isSelected: mode == value),
        );
        OneUIGroupItem check(IconData icon, String title, ValueNotifier<bool> box, String key) => OneUIGroupItem(
          leading: Icon(icon, color: context.palette.textPrimary),
          title: title,
          onTap: () => s.set(box, key, !box.value),
          trailing: SelectMark(selected: box.value, gap: 0),
        );
        return CosSubpage(
          title: l10n.announceCalls,
          children: [
            OneUIGroupCard(
              items: [
                OneUIGroupItem(
                  title: l10n.announceCalls,
                  onTap: () => pick(on ? 'off' : 'always'),
                  trailing: OneUISwitch(value: on, onChanged: (v) => pick(v ? 'always' : 'off')),
                ),
              ],
            ),
            if (on)
              OneUIGroupCard(
                headerTitle: l10n.whenToAnnounce,
                items: [
                  radio('always', l10n.always),
                  radio('custom', l10n.custom),
                  if (mode == 'custom') ...[
                    check(Icons.bluetooth_rounded, l10n.announceOnBluetooth, s.announceBluetooth, 'announceBluetooth'),
                    check(Icons.headphones_rounded, l10n.announceOnHeadphones, s.announceWired, 'announceWired'),
                  ],
                ],
              ),
          ],
        );
      },
    );
  }
}

/// Settings › Answer buttons: whether the call screen answers with two buttons or one.
/// Settings › Answer buttons' 2 buttons / 1 button picker, also on the first-run onboarding.
class AnswerStylePicker extends StatelessWidget {
  const AnswerStylePicker({super.key});

  @override
  Widget build(BuildContext context) {
    final prefs = DialerPrefs.instance;
    return ShowcasePicker(
      value: DialerPrefs.instance.answerStyle,
      onPick: DialerPrefs.instance.setAnswerStyle,
      options: [
        ShowcaseOption(
          value: 'two',
          label: context.l10n.twoButtons,
          preview: const PhonePreview(child: Stack(children: [previewCallButtons])),
        ),
        ShowcaseOption(
          value: 'one',
          label: context.l10n.oneButton,
          // Follows Answer call: the green arc is on the answering side.
          preview: PhonePreview(
            child: ValueListenableBuilder(
              valueListenable: prefs.answerDirection,
              builder: (context, direction, _) => Stack(
                children: [
                  Positioned(
                    left: 0,
                    right: 0,
                    bottom: 22,
                    child: _Hinted(
                      const PreviewCallButton(color: oneButtonWhite, icon: Icons.call_rounded, size: 22),
                      up: direction == 'down' ? declineRed : answerGreen,
                      down: direction == 'down' ? answerGreen : declineRed,
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ],
    );
  }
}

Map<String, String> answerDirectionLabels(AppLocalizations l10n) => {
  'up': l10n.swipeUpToAnswer,
  'down': l10n.swipeDownToAnswer,
};

class AnswerButtonsScreen extends StatefulWidget {
  const AnswerButtonsScreen({super.key});

  @override
  State<AnswerButtonsScreen> createState() => _AnswerButtonsScreenState();
}

class _AnswerButtonsScreenState extends State<AnswerButtonsScreen> {
  final _directionKey = GlobalKey();
  final _effectsKey = GlobalKey();
  final _callerLayoutKey = GlobalKey();
  final _glassKey = GlobalKey();

  @override
  void initState() {
    super.initState();
    CallBackgrounds.instance.load('all');
  }

  static Map<String, String> _callerLayouts(AppLocalizations l10n) => {
    'side': l10n.callerPhotoSide,
    'stacked': l10n.callerPhotoStacked,
  };

  @override
  Widget build(BuildContext context) {
    final prefs = DialerPrefs.instance;
    return CosSubpage(
      title: context.l10n.answerButtons,
      children: [
        const AnswerStylePicker(),
        ListenableBuilder(
          listenable: Listenable.merge([
            prefs.answerStyle,
            prefs.callEffects,
            prefs.callAnimations,
            prefs.hideContactNumbers,
            prefs.callButtonLabels,
            prefs.callDetails,
            prefs.callerLayout,
            CallBackgrounds.instance,
          ]),
          // Three small cards: how it looks, what it shows, and the photo and background.
          builder: (context, _) => Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              OneUIGroupCard(
                items: [
                  // Only 1 button has a direction to choose.
                  if (prefs.answerStyle.value == 'one')
                    choiceRow(
                      context,
                      title: context.l10n.answerCall,
                      anchor: _directionKey,
                      value: prefs.answerDirection,
                      labels: answerDirectionLabels(context.l10n),
                      onPick: prefs.setAnswerDirection,
                    ),
                  choiceRow(
                    context,
                    title: context.l10n.callScreenEffects,
                    subtitle: context.l10n.callScreenEffectsSubtitle,
                    anchor: _effectsKey,
                    value: prefs.callEffects,
                    labels: effectsLabels(context.l10n),
                    onPick: prefs.setCallEffects,
                  ),
                  // Styles the full-effects glass only.
                  if (prefs.callEffects.value == 'full')
                    choiceRow(
                      context,
                      title: context.l10n.callScreenEdgeGlow,
                      subtitle: context.l10n.callScreenEdgeGlowSubtitle,
                      anchor: _glassKey,
                      value: prefs.callGlass,
                      labels: edgeGlowLabels(context.l10n),
                      onPick: prefs.setCallGlass,
                    ),
                  OneUIGroupItem(
                    title: context.l10n.callScreenAnimations,
                    subtitle: context.l10n.callScreenAnimationsSubtitle,
                    onTap: () => prefs.setCallAnimations(!prefs.callAnimations.value),
                    trailing: OneUISwitch(value: prefs.callAnimations.value, onChanged: prefs.setCallAnimations),
                  ),
                ],
              ),
              OneUIGroupCard(
                items: [
                  OneUIGroupItem(
                    title: context.l10n.hideContactNumbers,
                    subtitle: context.l10n.hideContactNumbersSubtitle,
                    onTap: () => prefs.setHideContactNumbers(!prefs.hideContactNumbers.value),
                    trailing: OneUISwitch(
                      value: prefs.hideContactNumbers.value,
                      onChanged: prefs.setHideContactNumbers,
                    ),
                  ),
                  OneUIGroupItem(
                    title: context.l10n.callButtonLabels,
                    subtitle: context.l10n.callButtonLabelsSubtitle,
                    onTap: () => prefs.setCallButtonLabels(!prefs.callButtonLabels.value),
                    trailing: OneUISwitch(value: prefs.callButtonLabels.value, onChanged: prefs.setCallButtonLabels),
                  ),
                  OneUIGroupItem(
                    title: context.l10n.callScreenDetails,
                    subtitle: context.l10n.callScreenDetailsSubtitle,
                    onTap: () => prefs.setCallDetails(!prefs.callDetails.value),
                    trailing: OneUISwitch(value: prefs.callDetails.value, onChanged: prefs.setCallDetails),
                  ),
                ],
              ),
              OneUIGroupCard(
                items: [
                  choiceRow(
                    context,
                    title: context.l10n.callerPhoto,
                    subtitle: context.l10n.callerPhotoSubtitle,
                    anchor: _callerLayoutKey,
                    value: prefs.callerLayout,
                    labels: _callerLayouts(context.l10n),
                    onPick: prefs.setCallerLayout,
                  ),
                  OneUIGroupItem(
                    title: context.l10n.callBackground,
                    subtitle: context.l10n.callBackgroundAllSubtitle,
                    value: CallBackgroundScreen.label(context.l10n, CallBackgrounds.instance.stored('all')),
                    onTap: () => Navigator.of(context).push(CallBackgroundScreen.route()),
                  ),
                ],
              ),
            ],
          ),
        ),
      ],
    );
  }
}

/// Settings › Answer/End calls, ColorOS's page.
class AnswerEndCallsScreen extends StatefulWidget {
  const AnswerEndCallsScreen({super.key});

  @override
  State<AnswerEndCallsScreen> createState() => _AnswerEndCallsScreenState();
}

class _AnswerEndCallsScreenState extends State<AnswerEndCallsScreen> {
  final _settings = _CallSettings();
  final _delayKey = GlobalKey();

  static Map<String, String> _delays(AppLocalizations l10n) => {
    for (final s in [3, 5, 10]) '$s': l10n.secondsCount(s),
  };

  @override
  void dispose() {
    _settings.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = _settings;
    return CosSubpage(
      title: context.l10n.answerEndCalls,
      children: [
        OneUIGroupCard(
          items: [switchRow(context.l10n.vibrateAnswerEnd, s.vibrate, (v) => s.set(s.vibrate, 'vibrateAnswerEnd', v))],
        ),
        // Delay only matters while auto-answer is on, so it shows only then.
        ValueListenableBuilder(
          valueListenable: s.autoAnswer,
          builder: (context, auto, _) => OneUIGroupCard(
            items: [
              switchRow(
                context.l10n.autoAnswer,
                s.autoAnswer,
                (v) => s.set(s.autoAnswer, 'autoAnswer', v),
                subtitle: context.l10n.autoAnswerSubtitle,
              ),
              if (auto)
                choiceRow(
                  context,
                  title: context.l10n.autoAnswerDelay,
                  anchor: _delayKey,
                  value: s.delay,
                  labels: _delays(context.l10n),
                  onPick: (v) {
                    s.delay.value = v;
                    TelecomBridge.instance.setCallSetting('autoAnswerDelay', int.parse(v));
                  },
                ),
            ],
          ),
        ),
        OneUIGroupCard(
          items: [
            OneUIGroupItem(
              title: context.l10n.replyWithSms,
              onTap: () =>
                  Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => const QuickRepliesScreen())),
            ),
            switchRow(
              context.l10n.speakerDefault,
              s.speaker,
              (v) => s.set(s.speaker, 'speakerDefault', v),
              subtitle: context.l10n.speakerDefaultSubtitle,
            ),
            switchRow(
              context.l10n.proximitySensor,
              s.proximity,
              (v) => s.set(s.proximity, 'proximitySensor', v),
              subtitle: context.l10n.proximitySensorSubtitle,
            ),
          ],
        ),
      ],
    );
  }
}
