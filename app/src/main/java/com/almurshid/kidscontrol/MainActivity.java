package com.almurshid.kidscontrol;

import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** الواجهة الرئيسية: محمية برقم سري + بصمة، ومنها تُضبط المدد والصلاحيات. */
public class MainActivity extends AppCompatActivity {

    /** مدة «وضع ولي الأمر» بعد آخر استخدام للتطبيق: تُسمح فيها صفحات التطبيق في الإعدادات. */
    private static final long PARENT_MODE_MS = 5 * 60_000L;

    private static final int PICK_VIDEO = 1, PICK_GAMES = 2, PICK_ALLOWED = 3;

    private Prefs prefs;
    private boolean authed = false;      // تم فتح قسم الإعدادات

    private EditText etYt, etGame, etCooldown, etNightLimit, etNightScreen, etBreakThreshold, etBreakMinutes, etResume, etRevert, etRelaxLimit;
    private CheckBox cbYt, cbGame, cbSchedule, cbNight, cbRevert, cbRelax, cbExcludeFb, cbExcludeIg;
    private java.util.Set<String> relaxDays;
    private java.util.Set<String> schedDays;
    private CheckBox cbScreen;
    private EditText etScreenMin;
    private TextView tvDefaultStatus;
    private Button btnSchedFrom, btnSchedTo, btnNightFrom, btnNightTo;
    private TextView tvUsage, tvOverlay, tvA11y, tvNotif, tvAdmin, tvStatus;
    private TextView tvHomeStatus, tvHomeSub;
    private Button btnStart, btnStop;
    private int schedFrom, schedTo, nightFrom, nightTo;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = new Prefs(this);
        setContentView(R.layout.activity_main);
        setupHome();
        showCrashIfAny();
        if (prefs.isChild()) { RemoteSync.registerDevice(this); RemoteSync.pull(this, false); } // الطفل: سجّل واسحب
        if (getIntent() != null && getIntent().getBooleanExtra("stop_request", false)) {
            getIntent().removeExtra("stop_request");
            tvHomeStatus.post(this::confirmStop);   // طلب الإيقاف من الإشعار
        } else if (b == null) {
            tvHomeStatus.post(this::focusLogin);   // شاشة الدخول: ركّز خانة الرقم السري
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("stop_request", false)) {
            intent.removeExtra("stop_request");
            confirmStop();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // عند العودة للتطبيق (من الخلفية أيضاً) نعود دائماً للشاشة الرئيسية
        // ونُغلق قسم الإعدادات، فلا يصل إليه الطفل بلا رقم سري.
        if (authed && !prefs.parentModeActive()) closeSettingsSection();
        refreshHome();
        updateLoginForm();
        if (authed) refreshPermissionStatus();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // خرجت من التطبيق: تبقى الجلسة 90 ثانية فقط (تكفي للعودة من صفحة البطارية/الأذونات)
        if (authed) {
            long now = System.currentTimeMillis();
            prefs.setParentUntil(Math.min(now + 90_000L, now + PARENT_MODE_MS));
        }
    }

    @Override
    protected void onDestroy() {
        // الخروج من التطبيق ينهي وضع ولي الأمر فوراً
        if (authed && isFinishing()) prefs.setParentUntil(0L);
        super.onDestroy();
    }

    // ===== الشاشة الرئيسية (بلا رقم سري) =====
    private void setupHome() {
        tvHomeStatus = findViewById(R.id.tv_home_status);
        tvHomeSub = findViewById(R.id.tv_home_sub);
        findViewById(R.id.btn_home_start).setOnClickListener(v -> startMonitoring()); // تشغيل بضغطة
        findViewById(R.id.btn_home_stop).setOnClickListener(v -> confirmStop());      // إيقاف برقم سري
        findViewById(R.id.btn_home_close).setOnClickListener(v -> confirmFullClose()); // إغلاق تام برقم سري
        applyHomeRoleLock(prefs.isChild()); // إخفاء الإيقاف/الإغلاق على جهاز الطفل
        View.OnClickListener batt = v -> {
            prefs.setParentUntil(System.currentTimeMillis() + PARENT_MODE_MS);   // صفحة النظام لا تُحجب
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable t) {
                try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
                catch (Throwable ignored) { }
            }
        };
        findViewById(R.id.btn_home_battery).setOnClickListener(batt);
        findViewById(R.id.btn_app_battery).setOnClickListener(batt);
        // شاشة الدخول: خانة الرقم السري + زر دخول (بلا نوافذ منبثقة)
        final EditText loginPin = findViewById(R.id.et_login_pin);
        findViewById(R.id.btn_open_settings).setOnClickListener(v -> doLogin());
        findViewById(R.id.btn_login_forgot).setOnClickListener(v -> startResetPin());
        loginPin.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) { doLogin(); return true; }
            return false;
        });
        updateLoginForm();
        findViewById(R.id.btn_download_latest).setOnClickListener(v -> UpdateChecker.check(this, true));
        TextView ver = findViewById(R.id.tv_version);
        try {
            ver.setText(getString(R.string.version_fmt,
                    getPackageManager().getPackageInfo(getPackageName(), 0).versionName));
        } catch (Exception ignored) { }
        refreshHome();
    }

    private void refreshHome() {
        if (tvHomeStatus == null) return;
        refreshHomeWarnings();
        if (authed && mScreen == SCREEN_DEVICE) { try { renderDeviceScreen(); } catch (Throwable ignored) { } }
        boolean on = prefs.enabled();
        if (on && prefs.remoteOff()) {                 // موقوف من جوال ولي الأمر
            tvHomeStatus.setText(R.string.home_remote_off);
            tvHomeSub.setText(R.string.home_remote_off_sub);
            return;
        }
        if (on && prefs.locked()) {
            tvHomeStatus.setText(R.string.home_locked);
            tvHomeSub.setText(R.string.home_on_sub);
        } else if (on && prefs.inPauseWindow()) {
            tvHomeStatus.setText(R.string.home_paused);
            tvHomeSub.setText(R.string.home_on_sub);
        } else if (on) {
            tvHomeStatus.setText(R.string.home_on);
            tvHomeSub.setText(R.string.home_on_sub);
        } else {
            tvHomeStatus.setText(R.string.home_off);
            long rAt = prefs.resumeAt();
            if (rAt > System.currentTimeMillis()) {
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.setTimeInMillis(rAt);
                String t = String.format(Locale.US, "%02d:%02d",
                        c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE));
                tvHomeSub.setText(getString(R.string.home_resume_sub, t));
            } else {
                tvHomeSub.setText(R.string.home_off_sub);
            }
        }
    }

    /** إيقاف المراقبة يتطلب الرقم السري. */
    private void confirmStop() {
        if (!prefs.enabled() && !MonitorService.isActive()) {
            Toast.makeText(this, R.string.already_off, Toast.LENGTH_SHORT).show(); return;
        }
        if (!prefs.hasPin()) { stopMonitoring(); refreshHome(); return; }
        final EditText in = pinInput();
        new AlertDialog.Builder(this)
                .setTitle(R.string.stop_monitor)
                .setMessage(R.string.enter_pin_title)
                .setView(in)
                .setPositiveButton(R.string.ok, (d, w) -> {
                    if (prefs.checkPin(in.getText().toString().trim())) {
                        stopMonitoring();
                        refreshHome();
                    } else {
                        Toast.makeText(this, prefs.pinLocked() ? getString(R.string.pin_locked_fmt, (int) ((prefs.pinLockedSec() + 59) / 60)) : getString(R.string.pin_wrong), Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton(R.string.forgot_pin, (d, w) -> startResetPin())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** إغلاق التطبيق تماماً — يتطلب الرقم السري. */
    private void confirmFullClose() {
        if (!prefs.hasPin()) { fullClose(); return; }
        final EditText in = pinInput();
        new AlertDialog.Builder(this)
                .setTitle(R.string.close_app)
                .setMessage(R.string.close_confirm)
                .setView(in)
                .setPositiveButton(R.string.ok, (d, w) -> {
                    if (prefs.checkPin(in.getText().toString().trim())) fullClose();
                    else Toast.makeText(this, prefs.pinLocked() ? getString(R.string.pin_locked_fmt, (int) ((prefs.pinLockedSec() + 59) / 60)) : getString(R.string.pin_wrong), Toast.LENGTH_LONG).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void fullClose() {
        prefs.setEnabled(false);
        prefs.setResumeAt(0);
        prefs.setLocked(false, 0);
        Intent svc = new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_FULL_STOP);
        startService(svc);
        Toast.makeText(this, R.string.closed_fully, Toast.LENGTH_SHORT).show();
        refreshHome();
    }

    /** فتح الإعدادات: رقم سري ثم بصمة. */
    /** شاشة الدخول: بلا رقم سري بعد → زر إنشاء؛ وإلا خانة الرقم + دخول. */
    private void updateLoginForm() {
        boolean has = prefs.hasPin();
        View pin = findViewById(R.id.et_login_pin);
        if (pin != null) pin.setVisibility(has ? View.VISIBLE : View.GONE);
        View forgot = findViewById(R.id.btn_login_forgot);
        if (forgot != null) forgot.setVisibility(has ? View.VISIBLE : View.GONE);
        Button go = findViewById(R.id.btn_open_settings);
        if (go != null) go.setText(has ? R.string.login_btn : R.string.login_create_btn);
    }

    private void focusLogin() {
        EditText in = findViewById(R.id.et_login_pin);
        if (in == null || in.getVisibility() != View.VISIBLE) return;
        in.requestFocus();
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(in, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        } catch (Throwable ignored) { }
    }

    private void doLogin() {
        if (!prefs.hasPin()) { promptCreatePin(); return; }
        EditText in = findViewById(R.id.et_login_pin);
        String pin = in.getText().toString().trim();
        if (prefs.pinLocked()) {
            Toast.makeText(this, getString(R.string.pin_locked_fmt, (int) ((prefs.pinLockedSec() + 59) / 60)), Toast.LENGTH_LONG).show();
            return;
        }
        if (prefs.checkPin(pin)) {
            in.setText("");
            try {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(in.getWindowToken(), 0);
            } catch (Throwable ignored) { }
            reveal();
        } else {
            in.setText("");
            Toast.makeText(this, prefs.pinLocked() ? getString(R.string.pin_locked_fmt, (int) ((prefs.pinLockedSec() + 59) / 60)) : getString(R.string.pin_wrong), Toast.LENGTH_LONG).show();
        }
    }

    /** أي لمسة داخل الإعدادات تمدّد جلسة ولي الأمر 5 دقائق (خمول 5 دقائق = خروج). */
    private long lastTouchExtend = 0L;
    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        if (authed) {
            long now = System.currentTimeMillis();
            if (now - lastTouchExtend > 20_000L) {
                lastTouchExtend = now;
                prefs.setParentUntil(now + PARENT_MODE_MS);
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void openSettings() {
        if (!prefs.hasPin()) {
            promptCreatePin();   // أول مرة: أنشئ الرقم السري ثم افتح الإعدادات
        } else {
            promptPin();
        }
    }

    /** يعرض آخر انهيار محفوظ (إن وُجد) مع خيار النسخ والمسح. */
    private void showCrashIfAny() {
        final SharedPreferences sp = getSharedPreferences(KidsApp.CRASH_PREFS, MODE_PRIVATE);
        final String crash = sp.getString(KidsApp.K_CRASH, null);
        if (crash == null) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.crash_title)
                .setMessage(crash)
                .setPositiveButton(R.string.crash_copy, (d, w) -> {
                    try {
                        android.content.ClipboardManager cm =
                                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(
                                android.content.ClipData.newPlainText("crash", crash));
                        Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) { }
                })
                .setNegativeButton(R.string.crash_clear, (d, w) ->
                        sp.edit().remove(KidsApp.K_CRASH).apply())
                .show();
    }

    private void closeSettingsSection() {
        authed = false;
        prefs.setParentUntil(0L);
        findViewById(R.id.settings_root).setVisibility(View.GONE);
        findViewById(R.id.home_root).setVisibility(View.VISIBLE);
        EditText in = findViewById(R.id.et_login_pin);
        if (in != null) in.setText("");
        updateLoginForm();
    }

    private void promptCreatePin() {
        final EditText in = pinInput();
        new AlertDialog.Builder(this)
                .setTitle(R.string.set_pin_title)
                .setMessage(R.string.set_pin_msg)
                .setView(in)
                .setCancelable(false)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String p = in.getText().toString().trim();
                    if (p.length() < 4) {
                        Toast.makeText(this, R.string.pin_too_short, Toast.LENGTH_LONG).show();
                        promptCreatePin();
                    } else {
                        prefs.setPin(p);
                        if (!authed) reveal();
                        else Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void promptPin() {
        final EditText in = pinInput();
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.enter_pin_title)
                .setView(in)
                .setPositiveButton(R.string.ok, (d, w) -> {
                    if (prefs.checkPin(in.getText().toString().trim())) {
                        reveal();   // الرقم السري يكفي — بلا بصمة
                    } else {
                        Toast.makeText(this, prefs.pinLocked() ? getString(R.string.pin_locked_fmt, (int) ((prefs.pinLockedSec() + 59) / 60)) : getString(R.string.pin_wrong), Toast.LENGTH_LONG).show();
                    }
                })
                .setNeutralButton(R.string.forgot_pin, (d, w) -> startResetPin())
                .setNegativeButton(R.string.cancel, null)
                .create();
        showWithKeyboard(dlg, in);
    }

    /** يعرض النافذة ويفتح لوحة الأرقام مباشرة، وزر «تم» في اللوحة يضغط موافق. */
    private void showWithKeyboard(final AlertDialog dlg, final EditText in) {
        if (dlg.getWindow() != null)
            dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        in.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        in.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                android.widget.Button ok = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
                if (ok != null) ok.performClick();
                return true;
            }
            return false;
        });
        dlg.show();
        in.requestFocus();
    }

    // ===== استرجاع الرقم السري عبر قفل الجهاز =====
    private static final int REQ_RESET_PIN = 9101;

    private void startResetPin() {
        if (prefs.isChild()) {   // على جهاز الطفل رمز قفل الجوال معروف للطفل، فلا يُقبل لإعادة الضبط
            Toast.makeText(this, R.string.reset_child_blocked, Toast.LENGTH_LONG).show();
            return;
        }
        android.app.KeyguardManager km =
                (android.app.KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null || !km.isDeviceSecure()) {
            Toast.makeText(this, R.string.reset_no_lock, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent i = km.createConfirmDeviceCredentialIntent(
                    getString(R.string.reset_pin_title), getString(R.string.reset_pin_sub));
            if (i != null) { startActivityForResult(i, REQ_RESET_PIN); return; }
        } catch (Throwable ignored) { }
        Toast.makeText(this, R.string.reset_no_lock, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_RESET_PIN && resultCode == RESULT_OK) {
            createNewPinAfterReset();
        }
    }

    /** بعد التحقق بقفل الجهاز: أنشئ رقماً سرياً جديداً ثم افتح الإعدادات. */
    private void createNewPinAfterReset() {
        final EditText in = pinInput();
        new AlertDialog.Builder(this)
                .setTitle(R.string.set_pin_title)
                .setMessage(R.string.set_pin_msg)
                .setView(in)
                .setCancelable(false)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String p = in.getText().toString().trim();
                    if (p.length() < 4) {
                        Toast.makeText(this, R.string.pin_too_short, Toast.LENGTH_LONG).show();
                        createNewPinAfterReset();
                    } else {
                        prefs.setPin(p);
                        Toast.makeText(this, R.string.pin_reset_done, Toast.LENGTH_SHORT).show();
                        reveal();   // تم التحقق بقفل الجهاز، فادخل الإعدادات مباشرة
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private EditText pinInput() {
        EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        in.setPadding(pad, pad, pad, pad);
        return in;
    }

    // ===== الإعدادات بعد التحقق =====
    private void reveal() {
        try {
            revealInner();
            UpdateChecker.autoCheck(this);   // بعد الدخول فقط: نافذة التثبيت لا تُفتح للطفل
        } catch (Throwable t) {
            // لا ننهار: نعود للرئيسية ونعرض رسالة بدل الإغلاق المفاجئ
            closeSettingsSection();
            Toast.makeText(this, "تعذّر فتح الإعدادات: " + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void revealInner() {
        authed = true;
        prefs.setParentUntil(System.currentTimeMillis() + PARENT_MODE_MS);
        findViewById(R.id.home_root).setVisibility(View.GONE);
        findViewById(R.id.settings_root).setVisibility(View.VISIBLE);

        // الإعدادات كمجموعات: كل زر يفتح/يطوي مجموعته (كلها مطويّة افتراضياً)
        wireGroup(R.id.hdr_limits,  R.id.box_limits);
        wireGroup(R.id.hdr_exclude, R.id.box_exclude);
        wireGroup(R.id.hdr_times,   R.id.box_times);
        wireGroup(R.id.hdr_break,   R.id.box_break);
        wireGroup(R.id.hdr_auto,    R.id.box_auto);
        wireGroup(R.id.hdr_perms,   R.id.box_perms);
        wireGroup(R.id.hdr_protect, R.id.box_protect);
        wireGroup(R.id.hdr_bank,    R.id.box_bank);
        wireGroup(R.id.hdr_run,     R.id.box_run);
        wireGroup(R.id.hdr_remote,  R.id.box_remote);
        setupRemoteControls();

        etYt = findViewById(R.id.et_yt);
        etGame = findViewById(R.id.et_game);
        etCooldown = findViewById(R.id.et_cooldown);
        cbYt = findViewById(R.id.cb_yt);
        cbGame = findViewById(R.id.cb_game);
        cbSchedule = findViewById(R.id.cb_schedule);
        btnSchedFrom = findViewById(R.id.btn_sched_from);
        btnSchedTo = findViewById(R.id.btn_sched_to);
        tvUsage = findViewById(R.id.tv_usage_status);
        tvOverlay = findViewById(R.id.tv_overlay_status);
        tvA11y = findViewById(R.id.tv_a11y_status);
        tvNotif = findViewById(R.id.tv_notif_status);
        tvAdmin = findViewById(R.id.tv_admin_status);
        tvStatus = findViewById(R.id.tv_service_status);
        btnStart = findViewById(R.id.btn_start);
        btnStop = findViewById(R.id.btn_stop);

        etYt.setText(String.valueOf(prefs.ytLimit()));
        etGame.setText(String.valueOf(prefs.gameLimit()));
        etCooldown.setText(String.valueOf(Math.max(1, prefs.cooldownSec() / 60)));
        cbYt.setChecked(prefs.ytOn());
        cbGame.setChecked(prefs.gameOn());
        cbSchedule.setChecked(prefs.schedOn());
        schedFrom = prefs.schedFrom();
        schedTo = prefs.schedTo();
        updateSchedButtons();
        btnSchedFrom.setOnClickListener(v -> pickTime(true));
        btnSchedTo.setOnClickListener(v -> pickTime(false));

        cbNight = findViewById(R.id.cb_night);
        btnNightFrom = findViewById(R.id.btn_night_from);
        btnNightTo = findViewById(R.id.btn_night_to);
        etNightLimit = findViewById(R.id.et_night_limit);
        cbScreen = findViewById(R.id.cb_screen);
        etScreenMin = findViewById(R.id.et_screen_min);
        cbScreen.setChecked(prefs.screenOn());
        etScreenMin.setText(String.valueOf(prefs.screenMin()));
        schedDays = prefs.schedDays();
        updateSchedDaysButton();
        findViewById(R.id.btn_sched_days).setOnClickListener(v -> pickSchedDays());
        etBreakThreshold = findViewById(R.id.et_break_threshold);
        etBreakMinutes = findViewById(R.id.et_break_minutes);
        cbNight.setChecked(prefs.nightOn());
        nightFrom = prefs.nightFrom();
        nightTo = prefs.nightTo();
        etNightLimit.setText(String.valueOf(prefs.nightLimit()));
        etBreakThreshold.setText(String.valueOf(prefs.breakThreshold()));
        etBreakMinutes.setText(String.valueOf(prefs.breakMinutes()));
        etResume = findViewById(R.id.et_resume);
        etResume.setText(String.valueOf(prefs.resumeMinutes()));

        // أيام مفتوحة
        cbRelax = findViewById(R.id.cb_relax);
        etRelaxLimit = findViewById(R.id.et_relax_limit);
        cbRelax.setChecked(prefs.relaxOn());
        etRelaxLimit.setText(String.valueOf(prefs.relaxLimit()));
        relaxDays = prefs.relaxDays();
        findViewById(R.id.btn_relax_days).setOnClickListener(v -> pickRelaxDays());
        // استثناء فيسبوك/إنستاجرام
        cbExcludeFb = findViewById(R.id.cb_exclude_fb);
        cbExcludeIg = findViewById(R.id.cb_exclude_ig);
        cbExcludeFb.setChecked(prefs.excludeFb());
        cbExcludeIg.setChecked(prefs.excludeIg());
        cbRevert = findViewById(R.id.cb_revert);
        etRevert = findViewById(R.id.et_revert);
        tvDefaultStatus = findViewById(R.id.tv_default_status);
        cbRevert.setChecked(prefs.revertOn());
        etRevert.setText(String.valueOf(prefs.revertMinutes()));
        tvDefaultStatus.setText(prefs.hasDefaults()
                ? R.string.default_status_set : R.string.default_status_none);
        findViewById(R.id.btn_save_default).setOnClickListener(v -> {
            // احفظ القيم المكتوبة أولاً ثم خذها كإعداد افتراضي
            applyFieldsTo(prefs);
            prefs.saveDefaultsFromCurrent();
            tvDefaultStatus.setText(R.string.default_status_set);
            Toast.makeText(this, R.string.default_saved, Toast.LENGTH_SHORT).show();
        });
        updateNightButtons();
        btnNightFrom.setOnClickListener(v -> pickNightTime(true));
        btnNightTo.setOnClickListener(v -> pickNightTime(false));

        findViewById(R.id.btn_save).setOnClickListener(v -> saveAndSend());           // يبقى في الإعدادات
        findViewById(R.id.btn_close_settings).setOnClickListener(v -> closeSettings());
        findViewById(R.id.btn_usage).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
        findViewById(R.id.btn_overlay).setOnClickListener(v -> {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        });
        findViewById(R.id.btn_a11y).setOnClickListener(v -> {
            Toast.makeText(this, R.string.a11y_howto, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        });
        findViewById(R.id.btn_notif).setOnClickListener(v ->
                startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")));
        findViewById(R.id.btn_bank_mode).setOnClickListener(v -> toggleBankMode());
        findViewById(R.id.btn_admin).setOnClickListener(v -> requestAdmin());
        findViewById(R.id.btn_restricted).setOnClickListener(v -> {
            Toast.makeText(this, R.string.restricted_howto, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        });

        findViewById(R.id.btn_pick_video).setOnClickListener(v -> pickApps(PICK_VIDEO));
        findViewById(R.id.btn_pick_games).setOnClickListener(v -> pickApps(PICK_GAMES));
        findViewById(R.id.btn_pick_allowed).setOnClickListener(v -> pickApps(PICK_ALLOWED));

        findViewById(R.id.btn_change_pin).setOnClickListener(v -> promptCreatePin());
        btnStart.setOnClickListener(v -> startMonitoring());
        btnStop.setOnClickListener(v -> stopMonitoring());

        maybeRequestNotifications();
        if (prefs.enabled()) startMonitoring();   // تأكد أن الخدمة تعمل فعلاً (مثلاً بعد تحديث التطبيق)
        refreshPermissionStatus();
        setupTargetBar();                         // ١) الجهاز المستهدف: يبدأ بإعدادات هذا الجهاز في مسودّة
        applyRoleLock();
    }

    /** يكتب كل قيم الواجهة إلى الإعدادات (دون إغلاق). */
    private void applyFieldsTo(Prefs dst) {
        dst.setYtLimit(Math.max(1, parseInt(etYt.getText().toString(), 30)));
        dst.setGameLimit(Math.max(1, parseInt(etGame.getText().toString(), 30)));
        dst.setCooldownSec(Math.max(1, parseInt(etCooldown.getText().toString(), 10)) * 60);
        dst.setYtOn(cbYt.isChecked());
        dst.setGameOn(cbGame.isChecked());
        dst.setSchedOn(cbSchedule.isChecked());
        dst.setSchedFrom(schedFrom);
        dst.setSchedTo(schedTo);
        dst.setNightOn(cbNight.isChecked());
        dst.setNightFrom(nightFrom);
        dst.setNightTo(nightTo);
        dst.setNightLimit(Math.max(1, parseInt(etNightLimit.getText().toString(), 1)));
        dst.setScreenOn(cbScreen.isChecked());
        dst.setScreenMin(Math.max(1, parseInt(etScreenMin.getText().toString(), 60)));
        if (schedDays != null) dst.setSchedDays(schedDays);
        dst.setBreakThreshold(Math.max(1, parseInt(etBreakThreshold.getText().toString(), 20)));
        dst.setBreakMinutes(Math.max(1, parseInt(etBreakMinutes.getText().toString(), 60)));
        dst.setResumeMinutes(Math.max(1, parseInt(etResume.getText().toString(), 30)));
        dst.setRevertOn(cbRevert.isChecked());
        dst.setRevertMinutes(Math.max(1, parseInt(etRevert.getText().toString(), 30)));
        if (dst.revertOn()) dst.setRevertAt(0L); // يُعاد ضبط المؤقّت في الخدمة
        dst.setRelaxOn(cbRelax.isChecked());
        dst.setRelaxLimit(Math.max(1, parseInt(etRelaxLimit.getText().toString(), 60)));
        if (relaxDays != null) dst.setRelaxDays(relaxDays);
        dst.setExcludeFb(cbExcludeFb.isChecked());
        dst.setExcludeIg(cbExcludeIg.isChecked());
    }

    private static final String[] DAY_NAMES = {"الأحد","الاثنين","الثلاثاء","الأربعاء","الخميس","الجمعة","السبت"};

    /** نص مختصر للأيام المختارة: «الأحد–الخميس» أو «الأحد، الثلاثاء». */
    private String daysText(java.util.Set<String> days) {
        if (days == null || days.isEmpty()) return getString(R.string.days_none);
        if (days.size() == 7) return getString(R.string.days_all);
        java.util.List<String> n = new java.util.ArrayList<>();
        for (int i = 1; i <= 7; i++) if (days.contains(String.valueOf(i))) n.add(DAY_NAMES[i - 1]);
        if (days.size() == 5 && n.get(0).equals(DAY_NAMES[0]) && n.get(4).equals(DAY_NAMES[4])) return DAY_NAMES[0] + "–" + DAY_NAMES[4];
        return android.text.TextUtils.join("، ", n);
    }

    private void updateSchedDaysButton() {
        android.widget.Button b = findViewById(R.id.btn_sched_days);
        if (b != null) b.setText(getString(R.string.sched_days_btn, daysText(schedDays)));
    }

    // اختيار أيام الدوام (الأحد=1 .. السبت=7)
    private void pickSchedDays() {
        final boolean[] checked = new boolean[7];
        for (int i = 0; i < 7; i++) checked[i] = schedDays.contains(String.valueOf(i + 1));
        new AlertDialog.Builder(this)
                .setTitle(R.string.sched_days_title)
                .setMultiChoiceItems(DAY_NAMES, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.save, (d, w) -> {
                    java.util.Set<String> s = new java.util.HashSet<>();
                    for (int i = 0; i < 7; i++) if (checked[i]) s.add(String.valueOf(i + 1));
                    schedDays = s;
                    updateSchedDaysButton();
                    if (!cbSchedule.isChecked()) cbSchedule.setChecked(true);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // اختيار الأيام المفتوحة (الأحد=1 .. السبت=7)
    private void pickRelaxDays() {
        final String[] names = {"الأحد","الاثنين","الثلاثاء","الأربعاء","الخميس","الجمعة","السبت"};
        final boolean[] checked = new boolean[7];
        for (int i = 0; i < 7; i++) checked[i] = relaxDays.contains(String.valueOf(i + 1));
        new AlertDialog.Builder(this)
                .setTitle(R.string.relax_days_title)
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.save, (d, w) -> {
                    java.util.Set<String> s = new java.util.HashSet<>();
                    for (int i = 0; i < 7; i++) if (checked[i]) s.add(String.valueOf(i + 1));
                    relaxDays = s;
                    if (!cbRelax.isChecked()) cbRelax.setChecked(true);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** إغلاق الإعدادات والتطبيق وإزالته من المهام (حتى لا يجده الطفل مفتوحاً). */
    private void closeSettings() {
        Toast.makeText(this, R.string.closing, Toast.LENGTH_SHORT).show();
        prefs.setParentUntil(0L);
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) finishAndRemoveTask();
            else finish();
        }, 900L);
    }

    // ===== جدول التعطيل =====
    private void updateSchedButtons() {
        btnSchedFrom.setText(getString(R.string.sched_from, hhmm(schedFrom)));
        btnSchedTo.setText(getString(R.string.sched_to, hhmm(schedTo)));
    }

    private String hhmm(int m) {
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60);
    }

    private void pickTime(final boolean isFrom) {
        int cur = isFrom ? schedFrom : schedTo;
        new android.app.TimePickerDialog(this, (view, h, min) -> {
            int v = h * 60 + min;
            if (isFrom) schedFrom = v; else schedTo = v;
            if (!cbSchedule.isChecked()) cbSchedule.setChecked(true);
            updateSchedButtons();
        }, cur / 60, cur % 60, true).show();
    }

    private void updateNightButtons() {
        btnNightFrom.setText(getString(R.string.night_from, hhmm(nightFrom)));
        btnNightTo.setText(getString(R.string.night_to, hhmm(nightTo)));
    }

    private void pickNightTime(final boolean isFrom) {
        int cur = isFrom ? nightFrom : nightTo;
        new android.app.TimePickerDialog(this, (view, h, min) -> {
            int v = h * 60 + min;
            if (isFrom) nightFrom = v; else nightTo = v;
            if (!cbNight.isChecked()) cbNight.setChecked(true);
            updateNightButtons();
        }, cur / 60, cur % 60, true).show();
    }

    private void startMonitoring() {
        if (prefs.remoteClosed()) {
            // مغلق تماماً من جوال ولي الأمر: لا يُشغَّل محلياً، لكن نتفقد فوراً إن طلب ولي الأمر إعادة التشغيل
            Toast.makeText(this, R.string.closed_by_parent, Toast.LENGTH_LONG).show();
            final Context app = getApplicationContext();
            new Thread(() -> { if (RemoteSync.checkReopenBlocking(app)) MonitorService.ensureRunning(app); }).start();
            return;
        }
        if (!hasUsageAccess()) {
            Toast.makeText(this, R.string.need_usage, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.need_overlay, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        prefs.setEnabled(true);
        prefs.setResumeAt(0);
        Intent svc = new Intent(this, MonitorService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
        else startService(svc);
        Toast.makeText(this, R.string.started, Toast.LENGTH_SHORT).show();
        refreshPermissionStatus();
    }

    private void stopMonitoring() {
        prefs.setEnabled(false);
        prefs.setLocked(false, 0);
        // العودة التلقائية بعد المدة المحددة (الإيقاف المؤقت)
        long resumeAt = System.currentTimeMillis() + prefs.resumeMinutes() * 60_000L;
        prefs.setResumeAt(resumeAt);
        Intent svc = new Intent(this, MonitorService.class);
        svc.setAction(MonitorService.ACTION_STOP);
        startService(svc);
        Toast.makeText(this, getString(R.string.stopped_resume, prefs.resumeMinutes()),
                Toast.LENGTH_LONG).show();
        refreshPermissionStatus();
    }

    // ===== منع الحذف =====
    private ComponentName adminComponent() {
        return new ComponentName(this, KidsAdminReceiver.class);
    }

    private boolean isAdminActive() {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isAdminActive(adminComponent());
        } catch (Throwable t) {
            return false;
        }
    }

    private void requestAdmin() {
        if (isAdminActive()) {
            Toast.makeText(this, R.string.admin_already, Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
        i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent());
        i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, getString(R.string.admin_explain));
        try { startActivity(i); } catch (Throwable t) {
            Toast.makeText(this, R.string.admin_failed, Toast.LENGTH_LONG).show();
        }
    }

    // ===== اختيار التطبيقات يدوياً =====
    private static class AppItem {
        final String pkg; final String label;
        AppItem(String p, String l) { pkg = p; label = l; }
    }

    private void pickApps(final int mode) {
        Toast.makeText(this, R.string.loading_apps, Toast.LENGTH_SHORT).show();
        final AppClassifier cls = new AppClassifier(this);
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent li = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(li, 0);
            Set<String> seen = new HashSet<>();
            final List<AppItem> items = new ArrayList<>();
            for (ResolveInfo r : ris) {
                String p = r.activityInfo.packageName;
                if (p.equals(getPackageName()) || !seen.add(p)) continue;
                CharSequence l = r.loadLabel(pm);
                items.add(new AppItem(p, l == null ? p : l.toString()));
            }
            Collections.sort(items, (a, b) -> a.label.compareToIgnoreCase(b.label));

            final boolean[] checked = new boolean[items.size()];
            final boolean[] auto = new boolean[items.size()];
            Set<String> allowed = (draft != null ? draft : prefs).getSet(Prefs.K_ALLOWED);
            for (int i = 0; i < items.size(); i++) {
                String p = items.get(i).pkg;
                if (mode == PICK_VIDEO) { auto[i] = cls.autoVideo(p); checked[i] = cls.isVideoApp(p); }
                else if (mode == PICK_GAMES) { auto[i] = cls.autoGame(p); checked[i] = cls.isGame(p); }
                else { checked[i] = allowed.contains(p); }
            }
            runOnUiThread(() -> showPicker(mode, items, checked, auto));
        }).start();
    }

    private void showPicker(final int mode, final List<AppItem> items,
                            final boolean[] checked, final boolean[] auto) {
        if (isFinishing()) return;
        CharSequence[] labels = new CharSequence[items.size()];
        for (int i = 0; i < items.size(); i++) labels[i] = items.get(i).label;

        int title = mode == PICK_VIDEO ? R.string.pick_video_title
                : mode == PICK_GAMES ? R.string.pick_games_title : R.string.pick_allowed_title;

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.save, (d, w) -> {
                    if (mode == PICK_ALLOWED) {
                        Set<String> s = new HashSet<>();
                        for (int i = 0; i < items.size(); i++) if (checked[i]) s.add(items.get(i).pkg);
                        (draft != null ? draft : prefs).putSet(Prefs.K_ALLOWED, s);
                    } else {
                        Set<String> inc = new HashSet<>(), exc = new HashSet<>();
                        for (int i = 0; i < items.size(); i++) {
                            if (checked[i] && !auto[i]) inc.add(items.get(i).pkg);
                            if (!checked[i] && auto[i]) exc.add(items.get(i).pkg);
                        }
                        if (mode == PICK_VIDEO) {
                            prefs.putSet(Prefs.K_INC_VIDEO, inc);
                            prefs.putSet(Prefs.K_EXC_VIDEO, exc);
                        } else {
                            prefs.putSet(Prefs.K_INC_GAME, inc);
                            prefs.putSet(Prefs.K_EXC_GAME, exc);
                        }
                    }
                    Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    // ===== حالة الصلاحيات =====
    private void refreshPermissionStatus() {
        refreshHome();
        if (tvUsage == null) return;   // قسم الإعدادات غير مفتوح؛ عناصره غير مهيّأة
        tvUsage.setText(getString(R.string.usage_status, yesNo(hasUsageAccess())));
        tvOverlay.setText(getString(R.string.overlay_status, yesNo(Settings.canDrawOverlays(this))));
        tvA11y.setText(getString(R.string.a11y_status, yesNo(isA11yEnabled())));
        tvNotif.setText(getString(R.string.notif_status, yesNo(isNotifListenerEnabled())));
        tvAdmin.setText(getString(R.string.admin_status, yesNo(isAdminActive())));
        android.widget.TextView tvBank = findViewById(R.id.tv_bank_status);
        android.widget.Button btnBank = findViewById(R.id.btn_bank_mode);
        boolean a11yRunning = KidsAccessibilityService.isRunning();
        if (tvBank != null) tvBank.setText(a11yRunning ? R.string.bank_status_on : R.string.bank_status_off);
        if (btnBank != null) btnBank.setText(a11yRunning ? R.string.bank_pause : R.string.bank_resume);
        tvStatus.setText(getString(R.string.service_status,
                getString(prefs.enabled() ? R.string.running : R.string.off)));
        btnStart.setEnabled(true);
        btnStop.setEnabled(prefs.enabled());
    }

    private String yesNo(boolean b) {
        return getString(b ? R.string.granted : R.string.not_granted);
    }

    /** يهيّئ مجموعة التحكّم عن بُعد: الدور، الرابط، رمز العائلة، النشر/المزامنة. */
    private void setupRemoteControls() {
        final EditText etUrl = findViewById(R.id.et_sync_url);
        final EditText etFam = findViewById(R.id.et_family);
        final android.widget.RadioGroup rg = findViewById(R.id.rg_role);
        final android.widget.RadioButton rbParent = findViewById(R.id.rb_parent);
        final android.widget.RadioButton rbChild = findViewById(R.id.rb_child);
        if (etUrl == null) return;

        etUrl.setText(prefs.syncUrl());
        etFam.setText(prefs.familyCode());
        if (prefs.isChild()) rbChild.setChecked(true);
        else if (prefs.isParent()) rbParent.setChecked(true);

        rg.setOnCheckedChangeListener((group, id) -> {
            prefs.setRole(id == R.id.rb_child ? Prefs.ROLE_CHILD
                    : id == R.id.rb_parent ? Prefs.ROLE_PARENT : Prefs.ROLE_NONE);
            applyRoleLock();
            if (draft != null) refreshTargets(false);
        });

        final EditText etName = findViewById(R.id.et_device_name);
        etName.setText(prefs.deviceName());

        findViewById(R.id.btn_gen_code).setOnClickListener(v -> {
            String code = genCode();
            etFam.setText(code);
            Toast.makeText(this, R.string.gen_code, Toast.LENGTH_SHORT).show();
        });

        findViewById(R.id.btn_save_remote).setOnClickListener(v -> {
            saveRemote(etUrl, etFam, etName);
            applyRoleLock();
            if (prefs.isChild()) {            // جهاز الطفل: سجّل نفسه واسحب إعداده
                RemoteSync.registerDevice(this);
                RemoteSync.pull(this, true);
            } else {
                Toast.makeText(this, R.string.save_settings, Toast.LENGTH_SHORT).show();
                if (draft != null) refreshTargets(false);
            }
        });

        findViewById(R.id.btn_sync_now).setOnClickListener(v -> {
            saveRemote(etUrl, etFam, etName);
            RemoteSync.pull(this, true);
        });

        findViewById(R.id.btn_refresh_devices).setOnClickListener(v -> {
            saveRemote(etUrl, etFam, etName);
            refreshTargets(true);
        });

        applyRoleLock();
    }

    private void saveRemote(EditText etUrl, EditText etFam, EditText etName) {
        prefs.setSyncUrl(etUrl.getText().toString());
        prefs.setFamilyCode(etFam.getText().toString());
        prefs.setDeviceName(etName.getText().toString());
    }

    // ===================== ١) شريط الجهاز المستهدف =====================
    private Prefs draft;                       // مسودّة التحرير — لا تمسّ إعدادات أي جهاز حتى «حفظ وإرسال»
    private String mTarget = "";               // "" = هذا الجهاز، غير ذلك = معرّف جهاز طفل
    private String mLoadedTarget = null;
    private final java.util.List<RemoteSync.Device> mTargets = new java.util.ArrayList<>();

    /** يهيّئ شريط الجهاز المستهدف ونوع الإعداد والباقات، ويبدأ بإعدادات هذا الجهاز. */
    private void setupTargetBar() {
        if (draft == null) draft = Prefs.draft(this);
        final View instantRow = findViewById(R.id.instant_row);
        ((android.widget.RadioButton) findViewById(R.id.rb_type_default)).setChecked(true);
        ((android.widget.RadioGroup) findViewById(R.id.rg_type)).setOnCheckedChangeListener((g, id) ->
                instantRow.setVisibility(id == R.id.rb_type_instant ? View.VISIBLE : View.GONE));
        ((EditText) findViewById(R.id.et_instant_dur)).setText("60");

        // الباقات: تضبط مدة الفيديو والألعاب معاً (ميزانية موحّدة)
        findViewById(R.id.btn_p1).setOnClickListener(v -> applyPreset(1));
        findViewById(R.id.btn_p10).setOnClickListener(v -> applyPreset(10));
        findViewById(R.id.btn_p30).setOnClickListener(v -> applyPreset(30));

        findViewById(R.id.btn_remote_unlock).setOnClickListener(v -> {
            if (!mTarget.isEmpty()) RemoteSync.unlockTarget(this, mTarget, true);
        });
        findViewById(R.id.btn_remote_stop).setOnClickListener(v -> {
            if (mTarget.isEmpty()) return;
            final String id = mTarget;
            RemoteSync.Device d = findTarget(id);
            new AlertDialog.Builder(this)
                    .setMessage(getString(R.string.remote_stop_confirm, d != null ? d.name : id))
                    .setPositiveButton(R.string.remote_stop_yes, (dlg, w) -> {
                        RemoteSync.setPower(this, id, false, true);
                        markTargetOff(id, true);
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show();
        });
        findViewById(R.id.btn_remote_resume).setOnClickListener(v -> {
            if (mTarget.isEmpty()) return;
            RemoteSync.setPower(this, mTarget, true, true);
            markTargetOff(mTarget, false);
        });

        // التنقل بين الشاشات الثلاث
        findViewById(R.id.btn_gear).setOnClickListener(v -> showScreen(SCREEN_APP));
        View.OnClickListener back = v -> { showScreen(SCREEN_DEVICES); refreshTargets(false); };
        findViewById(R.id.btn_back_devices).setOnClickListener(back);
        findViewById(R.id.btn_back_devices2).setOnClickListener(back);
        View.OnClickListener backDev = v -> { showScreen(SCREEN_DEVICE); renderDeviceScreen(); };
        findViewById(R.id.btn_back_device).setOnClickListener(backDev);
        findViewById(R.id.btn_back_device2).setOnClickListener(backDev);
        findViewById(R.id.btn_back_app).setOnClickListener(back);
        findViewById(R.id.btn_logout_app).setOnClickListener(v -> closeSettings());
        findViewById(R.id.btn_update_app).setOnClickListener(v -> UpdateChecker.check(this, true));

        renderDeviceList();      // «هذا الجهاز» مبدئياً
        refreshTargets(false);   // ثم أضف أجهزة الأطفال
        if (prefs.isChild()) {   // جهاز الطفل: لا قائمة أجهزة، فقط إعدادات التطبيق
            showScreen(SCREEN_APP);
            findViewById(R.id.btn_back_app).setVisibility(View.GONE);
        } else {
            findViewById(R.id.btn_back_app).setVisibility(View.VISIBLE);
            showScreen(SCREEN_DEVICES);
        }
    }

    private static final int SCREEN_DEVICES = 0, SCREEN_DEVICE = 1, SCREEN_APP = 2, SCREEN_EDIT = 3;
    private int mScreen = SCREEN_DEVICES;
    private boolean mDraftReady = false;

    /** يعرض إحدى شاشات ما بعد الدخول: قائمة الأجهزة، إعدادات جهاز، أو إعدادات التطبيق. */
    private void showScreen(int s) {
        findViewById(R.id.devices_root).setVisibility(s == SCREEN_DEVICES ? View.VISIBLE : View.GONE);
        findViewById(R.id.device_root).setVisibility(s == SCREEN_DEVICE ? View.VISIBLE : View.GONE);
        findViewById(R.id.app_root).setVisibility(s == SCREEN_APP ? View.VISIBLE : View.GONE);
        findViewById(R.id.edit_root).setVisibility(s == SCREEN_EDIT ? View.VISIBLE : View.GONE);
        mScreen = s;
        View sc = findViewById(R.id.settings_root).getParent() instanceof View
                ? (View) findViewById(R.id.settings_root).getParent().getParent() : null;
        if (sc instanceof android.widget.ScrollView) ((android.widget.ScrollView) sc).scrollTo(0, 0);
        if (s == SCREEN_APP) refreshPermissionStatus();
    }

    /** يفتح شاشة جهاز من القائمة ("" = هذا الجوال): ملخص إعداده وبطاقات الإجراءات. */
    private void openDevice(String id) {
        RemoteSync.Device d = findTarget(id);
        ((TextView) findViewById(R.id.tv_device_title)).setText(
                id.isEmpty() ? getString(R.string.target_this_phone) : "👦 " + (d != null ? d.name : id));
        showScreen(SCREEN_DEVICE);
        loadTarget(id);
        renderDeviceScreen();
    }

    private String targetName() {
        if (mTarget.isEmpty()) return getString(R.string.target_this_phone);
        RemoteSync.Device d = findTarget(mTarget);
        return d != null ? d.name : mTarget;
    }

    /** يفتح محرّر الإعداد للجهاز الحالي: افتراضي أو لحظي. */
    private void openEditor(boolean instant) {
        if (!mDraftReady) { Toast.makeText(this, R.string.wait_loading, Toast.LENGTH_SHORT).show(); return; }
        loadFieldsFrom(draft);   // ابدأ دائماً من الإعداد المحفوظ، لا من تعديلات سابقة غير مرسلة
        instant = false;   // المحرّر صار للإعداد الافتراضي فقط؛ اللحظي = خانة مدة واحدة
        ((android.widget.RadioButton) findViewById(R.id.rb_type_default)).setChecked(true);
        View tb = findViewById(R.id.target_bar);
        if (tb != null) tb.setVisibility(View.GONE);
        renderEditActions();
        ((TextView) findViewById(R.id.tv_edit_title)).setText(getString(
                instant ? R.string.edit_title_instant : R.string.edit_title_default, targetName()));
        int[][] groups = {{R.id.hdr_limits, R.id.box_limits}, {R.id.hdr_exclude, R.id.box_exclude},
                {R.id.hdr_times, R.id.box_times}, {R.id.hdr_break, R.id.box_break}, {R.id.hdr_auto, R.id.box_auto}};
        for (int[] g : groups) {   // اطوِ ما كان مفتوحاً، وافتح «المدد» مباشرة
            View bx = findViewById(g[1]), hdr = findViewById(g[0]);
            boolean open = bx != null && bx.getVisibility() == View.VISIBLE;
            boolean want = g[1] == R.id.box_limits;
            if (hdr != null && open != want) hdr.performClick();
        }
        showScreen(SCREEN_EDIT);
    }

    /** بطاقة «وقت جديد الآن»: إعداد لحظي بحد min دقيقة فوق الإعداد الافتراضي للجهاز. */
    private void quickGrant(int min) {
        if (!mDraftReady) { Toast.makeText(this, R.string.wait_loading, Toast.LENGTH_SHORT).show(); return; }
        if (min <= 0) { blockNow(); return; }
        org.json.JSONObject cfg = draft.exportConfig();
        try {
            cfg.put("yt", min); cfg.put("game", min);
            cfg.put("yt_on", true); cfg.put("game_on", true);
        } catch (Exception ignored) { }
        final int dur = Math.max(120, min * 2);   // ينتهي غالباً قبل ذلك: عند انتهاء الدقائق يعود الافتراضي
        if (mTarget.isEmpty()) {
            ConfigApplier.applyInstant(this, prefs, cfg, System.currentTimeMillis() + dur * 60_000L, true);
            Toast.makeText(this, R.string.saved_local_instant, Toast.LENGTH_LONG).show();
            nudgeService();
            renderDeviceScreen();
        } else {
            RemoteSync.sendInstant(this, mTarget, cfg, dur, true);
            scheduleAckCheck();
        }
    }

    /** لحظي = 0: منع استخدام الجوال الآن (استراحة بمدة الإعداد الافتراضي)، ثم يعود الافتراضي. */
    private void blockNow() {
        if (mTarget.isEmpty()) {
            if (!prefs.enabled()) { Toast.makeText(this, R.string.block_need_on, Toast.LENGTH_LONG).show(); return; }
            try {
                startService(new Intent(this, MonitorService.class).setAction(MonitorService.ACTION_FORCE_BREAK));
            } catch (Throwable ignored) { }
            Toast.makeText(this, R.string.block_local_done, Toast.LENGTH_LONG).show();
            return;
        }
        org.json.JSONObject cfg = draft.exportConfig();
        try { cfg.put("block", true); } catch (Exception ignored) { }
        RemoteSync.sendInstant(this, mTarget, cfg, 1, true);
        scheduleAckCheck();
    }

    /** ملخص إعداد بلغة مقروءة. full=false لسطر البطاقة في القائمة. */
    private String summarize(org.json.JSONObject c, boolean full) {
        if (c == null) return getString(R.string.sum_none);
        java.util.List<String> parts = new java.util.ArrayList<>();
        boolean yOn = c.optBoolean("yt_on", true), gOn = c.optBoolean("game_on", true);
        int y = c.optInt("yt", 30), g = c.optInt("game", 30);
        if (yOn && gOn && y == g) parts.add(getString(R.string.sum_limit_fmt, y));
        else parts.add(getString(R.string.sum_limit2_fmt,
                yOn ? getString(R.string.sum_min_fmt, y) : getString(R.string.sum_nolimit),
                gOn ? getString(R.string.sum_min_fmt, g) : getString(R.string.sum_nolimit)));
        if (c.optBoolean("screen_on", false))
            parts.add(getString(R.string.sum_screen_fmt, c.optInt("screen_min", 60)));
        if (c.optBoolean("night_on", true))
            parts.add(getString(R.string.sum_night_fmt, hhmm(c.optInt("night_from", 0)), hhmm(c.optInt("night_to", 360)),
                    c.optInt("night_limit", 1), ""));
        if (c.optBoolean("sched_on", false)) {
            java.util.Set<String> sd = new java.util.HashSet<>();
            org.json.JSONArray da = c.optJSONArray("sched_days");
            if (da != null) for (int i = 0; i < da.length(); i++) sd.add(da.optString(i));
            else for (int d = 1; d <= 7; d++) sd.add(String.valueOf(d));
            parts.add(getString(R.string.sum_sched_fmt, daysText(sd), hhmm(c.optInt("sched_from", 480)), hhmm(c.optInt("sched_to", 900))));
        }
        if (full) {
            parts.add(getString(R.string.sum_cooldown_fmt, Math.max(1, c.optInt("cooldown", 600) / 60)));
            parts.add(getString(R.string.sum_break_fmt, c.optInt("break_min", 60)));
            if (c.optBoolean("relax_on", false)) parts.add(getString(R.string.sum_relax_fmt, c.optInt("relax_limit", 60)));
            if (c.optBoolean("exc_fb", false)) parts.add(getString(R.string.sum_exc_fb));
            if (c.optBoolean("exc_ig", false)) parts.add(getString(R.string.sum_exc_ig));
        }
        return android.text.TextUtils.join(full ? "\n" : " · ", parts);
    }

    /** ملخص الإعداد الساري الآن على جهاز ("" = هذا الجوال)، مع بيان اللحظي إن كان سارياً. */
    private String deviceSummary(String id, boolean full) {
        if (id.isEmpty()) {
            boolean ins = prefs.instantUntil() > System.currentTimeMillis();
            return (ins ? getString(R.string.sum_instant_prefix) + (full ? "\n" : "") : "") + summarize(prefs.exportConfig(), full);
        }
        RemoteSync.Device d = findTarget(id);
        if (d == null || d.cfg == null) return getString(R.string.sum_none);
        long until = d.meta != null ? d.meta.optLong("instantUntil", 0L) : 0L;
        org.json.JSONObject ins = d.cfg.optJSONObject("instant");
        if (ins != null && until > System.currentTimeMillis() + RemoteSync.serverOffsetMs)
            return getString(R.string.sum_instant_prefix) + (full ? "\n" : "") + summarize(ins, full);
        return summarize(d.cfg, full);
    }

    private View actionCard(int title, int sub, final Runnable r) {
        return actionCard(getString(title), sub == 0 ? "" : getString(sub), r);
    }
    private View actionCard(String title, String sub, final Runnable r) {
        View v = deviceCard(title, sub, "");
        v.setOnClickListener(x -> r.run());
        return v;
    }

    /** يبني شاشة الجهاز: الملخص وبطاقات الإجراءات الجاهزة. */
    private void renderDeviceScreen() {
        android.widget.LinearLayout box = findViewById(R.id.ll_actions);
        TextView sum = findViewById(R.id.tv_device_summary);
        if (box == null || sum == null) return;
        sum.setText(deviceSummary(mTarget, true));
        box.removeAllViews();
        final boolean self = mTarget.isEmpty();
        final String id = mTarget;
        final RemoteSync.Device d = findTarget(id);
        box.addView(actionCard(R.string.act_default, R.string.act_default_sub, () -> openEditor(false)));
        box.addView(actionCard(R.string.act_instant, R.string.act_instant_sub, this::promptInstant));
    }

    /** أزرار التحكم بالجهاز (إيقاف/تشغيل المراقبة، إغلاق التطبيق) — ضمن شاشة الإعداد الافتراضي. */
    private void renderEditActions() {
        android.widget.LinearLayout box = findViewById(R.id.ll_edit_actions);
        if (box == null) return;
        box.removeAllViews();
        final boolean self = mTarget.isEmpty();
        final String id = mTarget;
        final RemoteSync.Device d = findTarget(id);
        if (self) {
            if (prefs.enabled()) box.addView(actionCard(R.string.act_stop, R.string.act_stop_sub, this::confirmStop));
            else box.addView(actionCard(R.string.act_resume, R.string.act_resume_sub,
                    () -> { startMonitoring(); renderEditActions(); }));
            box.addView(actionCard(R.string.act_close, R.string.act_close_sub, this::confirmFullClose));
        } else if (d != null && d.closed) {
            box.addView(actionCard(R.string.act_reopen, R.string.act_reopen_sub, () -> {
                RemoteSync.setPower(this, id, true, false, true);
                markTargetClosed(id, false);
            }));
        } else {
            if (d != null && d.off) {
                box.addView(actionCard(R.string.act_resume, R.string.act_resume_sub, () -> {
                    RemoteSync.setPower(this, id, true, true);
                    markTargetOff(id, false);
                }));
            } else {
                box.addView(actionCard(R.string.act_stop, R.string.act_stop_sub, () ->
                        new AlertDialog.Builder(this)
                                .setMessage(getString(R.string.remote_stop_confirm, d != null ? d.name : id))
                                .setPositiveButton(R.string.remote_stop_yes, (dlg, w) -> {
                                    RemoteSync.setPower(this, id, false, true);
                                    markTargetOff(id, true);
                                })
                                .setNegativeButton(R.string.cancel, null)
                                .show()));
            }
            // إغلاق تام عن بُعد (يعاد تشغيله من هنا خلال ~5 دقائق)
            box.addView(actionCard(R.string.act_close, R.string.act_close_remote_sub, () ->
                    new AlertDialog.Builder(this)
                            .setMessage(getString(R.string.remote_close_confirm, d != null ? d.name : id))
                            .setPositiveButton(R.string.remote_close_yes, (dlg, w) -> {
                                RemoteSync.setPower(this, id, false, true, true);
                                markTargetClosed(id, true);
                            })
                            .setNegativeButton(R.string.cancel, null)
                            .show()));
        }
    }

    private void markTargetClosed(String id, boolean closed) {
        RemoteSync.Device d = findTarget(id);
        if (d != null) d.closed = closed;
        markTargetOff(id, closed);
    }

    /** الإعداد اللحظي: خانة واحدة للمدة بالدقائق ثم إرسال. 0 = منع الجوال الآن. */
    private void promptInstant() {
        if (!mDraftReady) { Toast.makeText(this, R.string.wait_loading, Toast.LENGTH_SHORT).show(); return; }
        final EditText in = new EditText(this);
        in.setInputType(InputType.TYPE_CLASS_NUMBER);
        in.setHint("0 – 600");
        in.setTextSize(22f);
        in.setGravity(android.view.Gravity.CENTER);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        in.setPadding(pad, pad, pad, pad);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.instant_dialog_title, targetName()))
                .setMessage(R.string.instant_dialog_msg)
                .setView(in)
                .setPositiveButton(R.string.instant_send, (x, w) -> {
                    String t = in.getText().toString().trim();
                    if (t.isEmpty()) { Toast.makeText(this, R.string.instant_need_min, Toast.LENGTH_SHORT).show(); return; }
                    quickGrant(Math.min(600, Math.max(0, parseInt(t, 0))));
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        showWithKeyboard(dlg, in);
    }

    /** سطر مختصر لحالة جهاز طفل في بطاقة القائمة. */
    private String cardSummary(RemoteSync.Device d) {
        StringBuilder sb = new StringBuilder(seenText(d.lastSeen));
        if (d.closed) sb.append("  ·  ").append(getString(R.string.dev_closed_tag));
        else if (d.off) sb.append("  ·  ").append(getString(R.string.dev_off_tag));
        org.json.JSONObject m = d.meta;
        if (m == null || !m.has("ver")) return sb.append("  ·  ").append(getString(R.string.card_old)).toString();
        if (d.cfgRev != 0L) sb.append("  ·  ").append(getString(
                m.optLong("appliedRev", 0L) == d.cfgRev ? R.string.card_ok : R.string.card_pending));
        int w = 0;
        if (!d.off) {
            if (!m.optBoolean("enabled", true) || !m.optBoolean("svc", true)) w++;
            if (!m.optBoolean("usage", true)) w++;
            if (!m.optBoolean("overlay", true)) w++;
            if (!m.optBoolean("a11y", true)) w++;
            if (!m.optBoolean("batt", true)) w++;
            if (m.has("err")) w++;
        }
        if (w > 0) sb.append("  ·  ").append(getString(R.string.card_warn_fmt, w));
        return sb.toString();
    }

    private View deviceCard(String title, String sub, final String id) {
        TextView tv = new TextView(this);
        android.text.SpannableString ss = new android.text.SpannableString(title + "\n" + sub);
        ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, title.length(), 0);
        ss.setSpan(new android.text.style.RelativeSizeSpan(0.8f), title.length(), ss.length(), 0);
        tv.setText(ss);
        tv.setTextSize(18f);
        tv.setTextColor(getColor(R.color.text));
        tv.setBackgroundResource(R.drawable.field_bg);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        tv.setLineSpacing(pad / 4f, 1f);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = pad * 5 / 8;
        tv.setLayoutParams(lp);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> openDevice(id));
        return tv;
    }

    private void applyPreset(int min) {
        etYt.setText(String.valueOf(min));
        etGame.setText(String.valueOf(min));
        cbYt.setChecked(true);
        cbGame.setChecked(true);
        Toast.makeText(this, getString(R.string.preset_applied_fmt, min), Toast.LENGTH_SHORT).show();
    }

    /** يجلب أجهزة الأطفال المسجّلة ويضيفها للقائمة (على جهاز ولي الأمر). */
    private void refreshTargets(boolean showToast) {
        if (!prefs.isParent() || !prefs.syncConfigured()) {
            mTargets.clear();
            renderDeviceList();
            if (showToast) Toast.makeText(this, R.string.target_no_sync, Toast.LENGTH_LONG).show();
            return;
        }
        if (showToast) Toast.makeText(this, R.string.refresh_devices, Toast.LENGTH_SHORT).show();
        RemoteSync.listDevices(this, (devices, ok) -> {
            mTargets.clear();
            if (devices != null) {
                for (RemoteSync.Device d : devices)
                    if (!d.id.equals(prefs.deviceId())) mTargets.add(d);   // جوالك يظهر مرة واحدة فقط
            }
            renderDeviceList();
            updateTargetStatus();
            if (mScreen == SCREEN_DEVICE) renderDeviceScreen();
            if (showToast && !ok) Toast.makeText(this, R.string.sync_failed, Toast.LENGTH_LONG).show();
        });
    }

    /** يبني قائمة الأجهزة: «هذا الجوال» ثم أجهزة الأطفال، كل جهاز بطاقة تُفتح بالضغط. */
    private void renderDeviceList() {
        android.widget.LinearLayout box = findViewById(R.id.ll_device_list);
        if (box == null) return;
        box.removeAllViews();
        box.addView(deviceCard(getString(R.string.target_this_phone),
                getString(prefs.enabled() ? R.string.self_running : R.string.self_stopped)
                        + "\n" + deviceSummary("", false), ""));
        for (RemoteSync.Device d : mTargets) {
            box.addView(deviceCard((d.closed ? "✖ " : d.off ? "⏸ " : "👦 ") + d.name,
                    cardSummary(d) + "\n" + deviceSummary(d.id, false), d.id));
        }
        if (mTargets.isEmpty() && prefs.isParent() && prefs.syncConfigured()) {
            TextView tv = new TextView(this);
            tv.setText(R.string.dev_none);
            tv.setTextColor(getColor(R.color.hint));
            tv.setPadding(0, 24, 0, 8);
            box.addView(tv);
        }
    }

    private String seenText(long ts) {
        if (ts <= 0) return getString(R.string.seen_never);
        long min = Math.max(0, (System.currentTimeMillis() + RemoteSync.serverOffsetMs - ts) / 60_000L);
        if (min < 2) return getString(R.string.seen_now);
        if (min < 60) return getString(R.string.seen_min_fmt, (int) min);
        if (min < 24 * 60) return getString(R.string.seen_hour_fmt, (int) (min / 60));
        return getString(R.string.seen_day_fmt, (int) (min / (24 * 60)));
    }

    private RemoteSync.Device findTarget(String id) {
        for (RemoteSync.Device d : mTargets) if (d.id.equals(id)) return d;
        return null;
    }

    private String hhmmTs(long ts) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ts);
        return String.format(Locale.US, "%02d:%02d",
                c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE));
    }

    /** يحمّل إعداد الجهاز المختار في المسودّة ثم في الحقول — دون تغيير إعدادات أي جهاز. */
    private void loadTarget(final String target) {
        if (draft == null) draft = Prefs.draft(this);
        mTarget = target;
        mLoadedTarget = target;
        mDraftReady = false;
        final TextView status = findViewById(R.id.tv_target_status);
        final boolean self = target.isEmpty();
        updateTargetActions();
        int pv = self ? View.VISIBLE : View.GONE;   // اختيار التطبيقات يعتمد على تطبيقات هذا الجهاز نفسه
        findViewById(R.id.btn_pick_video).setVisibility(pv);
        findViewById(R.id.btn_pick_games).setVisibility(pv);
        findViewById(R.id.btn_pick_allowed).setVisibility(pv);

        if (self) {
            draft.clearAll();
            draft.applyConfig(ConfigApplier.editableDefault(prefs));
            loadFieldsFrom(draft);
            mDraftReady = true;
            long u = prefs.instantUntil();
            if (status != null) status.setText(u > System.currentTimeMillis()
                    ? getString(R.string.target_status_instant_active, hhmmTs(u))
                    : getString(R.string.target_status_this));
            return;
        }
        if (status != null) status.setText(R.string.loading_target);
        RemoteSync.fetchTargetConfig(this, target, (config, ok) -> {
            if (!target.equals(mTarget)) return;            // تغيّر الاختيار أثناء التحميل
            draft.clearAll();
            if (config != null) draft.applyConfig(config);  // جهاز لم يُضبط بعد ← القيم الافتراضية
            loadFieldsFrom(draft);
            mDraftReady = ok;
            if (status != null && !ok) status.setText(R.string.sync_failed);
            else updateTargetStatus();
        });
    }

    private boolean batteryExempt() {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) { return true; }
    }

    /** تحذيرات هذا الجهاز في الشاشة الرئيسية: ما قد يوقف المراقبة دون علمك. */
    private void refreshHomeWarnings() {
        TextView w = findViewById(R.id.tv_home_warn);
        View fix = findViewById(R.id.btn_home_battery);
        if (w == null || fix == null) return;
        boolean batt = batteryExempt();
        fix.setVisibility(batt ? View.GONE : View.VISIBLE);
        StringBuilder sb = new StringBuilder();
        if (prefs.enabled()) {
            if (!batt) sb.append(getString(R.string.st_w_batt)).append('\n');
            if (!hasUsageAccess()) sb.append(getString(R.string.st_w_usage)).append('\n');
            if (!Settings.canDrawOverlays(this)) sb.append(getString(R.string.st_w_overlay)).append('\n');
            if (!KidsAccessibilityService.isRunning()) sb.append(getString(R.string.st_w_a11y)).append('\n');
            if (MonitorService.lastError != null)
                sb.append(getString(R.string.st_w_err, MonitorService.lastError)).append('\n');
        } else if (!batt) {
            sb.append(getString(R.string.st_w_batt)).append('\n');
        }
        w.setText(sb.toString().trim());
        w.setVisibility(sb.length() > 0 ? View.VISIBLE : View.GONE);
        TextView w2 = findViewById(R.id.tv_app_warn);
        View fix2 = findViewById(R.id.btn_app_battery);
        if (w2 != null) { w2.setText(sb.toString().trim()); w2.setVisibility(sb.length() > 0 ? View.VISIBLE : View.GONE); }
        if (fix2 != null) fix2.setVisibility(batt ? View.GONE : View.VISIBLE);
    }

    /** أزرار الفتح والإيقاف والتشغيل عن بُعد: تظهر لولي الأمر عند اختيار جهاز طفل فقط. */
    private void updateTargetActions() {
        int v = View.GONE;   // استُبدلت ببطاقات الإجراءات في شاشة الجهاز
        for (int id : new int[]{R.id.btn_remote_unlock, R.id.btn_remote_stop, R.id.btn_remote_resume}) {
            View b = findViewById(id);
            if (b != null) b.setVisibility(v);
        }
    }

    /** يحدّث حالة «متوقف» للجهاز في القائمة والسطر التوضيحي فور إرسال الأمر. */
    private void markTargetOff(String id, boolean off) {
        for (int i = 0; i < mTargets.size(); i++) {
            RemoteSync.Device d = mTargets.get(i);
            if (d.id.equals(id)) d.off = off;
        }
        renderDeviceList();
        if (mScreen == SCREEN_DEVICE) renderDeviceScreen();
        if (mScreen == SCREEN_EDIT) renderEditActions();
        TextView status = findViewById(R.id.tv_target_status);
        RemoteSync.Device d = findTarget(id);
        if (status != null && id.equals(mTarget)) {
            status.setText(off ? getString(R.string.target_status_off)
                    : getString(R.string.target_loaded_fmt, d != null ? d.name : id));
        }
    }

    /** ٧) حفظ وإرسال: يطبّق الحقول على الجهاز المحدَّد فقط، ويبقى في الإعدادات. */
    private void saveAndSend() {
        if (draft == null) draft = Prefs.draft(this);
        applyFieldsTo(draft);
        draft.setRevertOn(false);   // آلية «العودة الدورية» القديمة استُبدلت بنظام الافتراضي/اللحظي
        org.json.JSONObject cfg = draft.exportConfig();
        boolean instant = ((android.widget.RadioButton) findViewById(R.id.rb_type_instant)).isChecked();
        int dur = Math.max(1, parseInt(((EditText) findViewById(R.id.et_instant_dur)).getText().toString(), 60));
        if (mTarget.isEmpty()) {
            if (instant) {
                ConfigApplier.applyInstant(this, prefs, cfg, System.currentTimeMillis() + dur * 60_000L, true);
                Toast.makeText(this, R.string.saved_local_instant, Toast.LENGTH_LONG).show();
            } else {
                ConfigApplier.applyDefault(prefs, cfg);
                Toast.makeText(this, R.string.saved_local, Toast.LENGTH_LONG).show();
            }
            nudgeService();
            loadTarget("");
        } else {
            if (instant) RemoteSync.sendInstant(this, mTarget, cfg, dur, true);
            else RemoteSync.publishConfigToTarget(this, mTarget, cfg, true);
            scheduleAckCheck();
        }
    }

    /** بعد الإرسال: أعِد قراءة حالة الأجهزة عدة مرات لإظهار «تم التطبيق ✓» حين يستلم الجهاز. */
    private void scheduleAckCheck() {
        final View root = getWindow().getDecorView();
        for (long delay : new long[]{4_000L, 35_000L, 75_000L, 150_000L}) {
            root.postDelayed(() -> { if (!isFinishing() && prefs.isParent()) refreshTargets(false); }, delay);
        }
    }

    /** سطر حالة الجهاز المحدَّد: آخر اتصال، هل طُبّق الإعداد، وأي مشكلة في الجهاز. */
    private void updateTargetStatus() {
        TextView status = findViewById(R.id.tv_target_status);
        if (status == null || mTarget.isEmpty()) return;
        RemoteSync.Device d = findTarget(mTarget);
        if (d == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(d.name).append("  ·  ").append(seenText(d.lastSeen));
        org.json.JSONObject m = d.meta;
        if (d.closed) sb.append('\n').append(getString(R.string.target_status_closed));
        else if (d.off) sb.append('\n').append(getString(R.string.target_status_off));
        if (m == null || !m.has("ver")) {
            sb.append('\n').append(getString(R.string.st_old_version));
        } else {
            if (d.cfgRev == 0L) sb.append('\n').append(getString(R.string.st_never_set));
            else sb.append('\n').append(getString(m.optLong("appliedRev", 0L) == d.cfgRev
                    ? R.string.st_default_ok : R.string.st_default_pending));
            if (d.instantTs != 0L && m.optLong("instantTs", 0L) != d.instantTs)
                sb.append('\n').append(getString(R.string.st_instant_pending));
            if (!d.off) {
                if (!m.optBoolean("enabled", true) || !m.optBoolean("svc", true))
                    sb.append('\n').append(getString(R.string.st_w_stopped));
                if (!m.optBoolean("usage", true)) sb.append('\n').append(getString(R.string.st_w_usage));
                if (!m.optBoolean("overlay", true)) sb.append('\n').append(getString(R.string.st_w_overlay));
                if (!m.optBoolean("a11y", true)) sb.append('\n').append(getString(R.string.st_w_a11y));
                if (!m.optBoolean("batt", true)) sb.append('\n').append(getString(R.string.st_w_batt));
                if (m.has("err")) sb.append('\n').append(getString(R.string.st_w_err, m.optString("err")));
            }
            sb.append('\n').append(getString(R.string.st_version, m.optString("ver")));
        }
        status.setText(sb.toString());
    }

    /** يوقظ خدمة المراقبة لتقرأ الإعدادات الجديدة فوراً (إن كانت مفعّلة) — دون رسائل. */
    private void nudgeService() {
        if (!prefs.enabled()) return;
        try {
            Intent svc = new Intent(this, MonitorService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
            else startService(svc);
        } catch (Throwable ignored) { }
    }

    /** يعرض قيم إعداد (المسودّة) في كل الحقول. */
    private void loadFieldsFrom(Prefs src) {
        if (etYt == null) return;
        etYt.setText(String.valueOf(src.ytLimit()));
        etGame.setText(String.valueOf(src.gameLimit()));
        etCooldown.setText(String.valueOf(Math.max(1, src.cooldownSec() / 60)));
        cbYt.setChecked(src.ytOn());
        cbGame.setChecked(src.gameOn());
        cbSchedule.setChecked(src.schedOn());
        schedFrom = src.schedFrom(); schedTo = src.schedTo(); updateSchedButtons();
        cbNight.setChecked(src.nightOn());
        nightFrom = src.nightFrom(); nightTo = src.nightTo(); updateNightButtons();
        etNightLimit.setText(String.valueOf(src.nightLimit()));
        cbScreen.setChecked(src.screenOn());
        etScreenMin.setText(String.valueOf(src.screenMin()));
        schedDays = src.schedDays(); updateSchedDaysButton();
        etBreakThreshold.setText(String.valueOf(src.breakThreshold()));
        etBreakMinutes.setText(String.valueOf(src.breakMinutes()));
        etResume.setText(String.valueOf(src.resumeMinutes()));
        cbRelax.setChecked(src.relaxOn());
        etRelaxLimit.setText(String.valueOf(src.relaxLimit()));
        relaxDays = src.relaxDays();
        cbExcludeFb.setChecked(src.excludeFb());
        cbExcludeIg.setChecked(src.excludeIg());
        cbRevert.setChecked(src.revertOn());
        etRevert.setText(String.valueOf(src.revertMinutes()));
    }

    private static String genCode() {
        final String a = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        java.security.SecureRandom r = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder("kc-");
        for (int i = 0; i < 20; i++) sb.append(a.charAt(r.nextInt(a.length())));
        return sb.toString();
    }

    /** على جهاز الطفل: تُخفى مجموعات تعديل الحدود ويظهر إشعار؛ على ولي الأمر تظهر كلها. */
    private void applyRoleLock() {
        boolean child = prefs.isChild();
        int vis = child ? View.GONE : View.VISIBLE;
        int[] ids = {
                R.id.hdr_limits, R.id.box_limits, R.id.hdr_exclude, R.id.box_exclude,
                R.id.hdr_times, R.id.box_times, R.id.hdr_break, R.id.box_break,
                R.id.hdr_auto, R.id.box_auto, R.id.btn_save, R.id.btn_change_pin,
                R.id.hdr_run, R.id.box_run,  // مجموعة التشغيل (فيها الإيقاف) تُخفى على جهاز الطفل
                R.id.target_bar              // اختيار الجهاز المستهدف لولي الأمر فقط
        };
        for (int id : ids) { View v = findViewById(id); if (v != null) v.setVisibility(vis); }
        View notice = findViewById(R.id.tv_child_notice);
        if (notice != null) notice.setVisibility(child ? View.VISIBLE : View.GONE);
        // «فتح القفل عن بُعد» يظهر فقط عند اختيار جهاز طفل
        updateTargetActions();
        // أزرار الإيقاف/الإغلاق في الشاشة الرئيسية تُخفى على جهاز الطفل
        applyHomeRoleLock(child);
    }

    /** على جهاز الطفل: تُخفى أزرار الإيقاف/الإغلاق التام من الشاشة الرئيسية. */
    private void applyHomeRoleLock(boolean child) {
        int v = child ? View.GONE : View.VISIBLE;
        View stop = findViewById(R.id.btn_home_stop);
        View close = findViewById(R.id.btn_home_close);
        if (stop != null) stop.setVisibility(v);
        if (close != null) close.setVisibility(v);
    }

    /** يربط زر مجموعة بمحتواها: الضغط يفتح/يطوي المجموعة. تُطوى كل المجموعات مبدئياً. */
    private void wireGroup(int headerId, int boxId) {
        final android.widget.Button header = findViewById(headerId);
        final View box = findViewById(boxId);
        if (header == null || box == null) return;
        final CharSequence base = header.getText();
        box.setVisibility(View.GONE);
        header.setText("▸  " + base);
        header.setOnClickListener(v -> {
            boolean show = box.getVisibility() != View.VISIBLE;
            box.setVisibility(show ? View.VISIBLE : View.GONE);
            header.setText((show ? "▾  " : "▸  ") + base);
        });
    }

    /**
     * وضع البنوك: يوقف خدمة الحماية مؤقتاً (تطبيقات البنوك ترفض العمل معها)،
     * أو — إن كانت متوقفة — يفتح إعدادات إمكانية الوصول لإعادة تفعيلها بضغطة.
     * حدود الوقت والقفل تبقى شغّالة في الحالتين.
     */
    private void toggleBankMode() {
        if (KidsAccessibilityService.isRunning()) {
            boolean ok = KidsAccessibilityService.pauseForBanking();
            Toast.makeText(this, ok ? R.string.bank_paused_toast : R.string.a11y_howto,
                    Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, R.string.bank_resume_toast, Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
        // disableSelf غير فوري؛ حدّث الحالة بعد لحظة
        getWindow().getDecorView().postDelayed(this::refreshPermissionStatus, 900L);
    }

    private boolean isA11yEnabled() {
        if (KidsAccessibilityService.isRunning()) return true;
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(s)) return false;
            String me = new ComponentName(this, KidsAccessibilityService.class).flattenToString();
            String meShort = new ComponentName(this, KidsAccessibilityService.class).flattenToShortString();
            String low = s.toLowerCase(Locale.US);
            return low.contains(me.toLowerCase(Locale.US)) || low.contains(meShort.toLowerCase(Locale.US));
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isNotifListenerEnabled() {
        try {
            return NotificationManagerCompat.getEnabledListenerPackages(this).contains(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean hasUsageAccess() {
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(), getPackageName());
            } else {
                mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(), getPackageName());
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void maybeRequestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 42);
            }
        }
    }

    private int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
