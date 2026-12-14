package com.safeway.app;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

public class GuardianActivity extends AppCompatActivity {
    private static final int REQUEST_PUSH_NOTIFICATION = 60;
    private static final String MODE_ADD_GUARDIAN = "add_guardian";
    private static final String MODE_BE_GUARDIAN = "be_guardian";

    private SharedPreferences prefs;
    private TextView connectionStatusBadge;
    private TextView connectionStatusTitle;
    private TextView connectionStatusDetail;
    private TextView myProfileInitialText;
    private TextView myProfileNameText;
    private TextView myProfilePhoneText;
    private TextView currentGuardianText;
    private TextView currentGuardianPhoneText;
    private TextView guardianProfileInitialText;
    private TextView guardianProfileRelationText;
    private TextView guardianProfileTokenText;
    private TextView pushConnectionStatusText;
    private TextView generatedPairingCodeText;
    private TextView pairingStatusText;
    private TextView shareScopeSummaryText;
    private TextView themePinkButton;
    private TextView themeBlueButton;
    private TextView addGuardianModeButton;
    private TextView beGuardianModeButton;
    private TextView guardianEditTitleText;
    private TextView guardianEditDescriptionText;
    private View guardianActions;
    private View pairingRoleCard;
    private View pairingCard;
    private View myProfileCard;
    private View guardianProfileCard;
    private View guardianProfileEditCard;
    private View shareScopeCard;
    private View addGuardianPanel;
    private View beGuardianPanel;
    private View unlinkGuardianButton;
    private EditText myNameInput;
    private EditText myPhoneInput;
    private EditText nameInput;
    private EditText phoneInput;
    private EditText pairingCodeInput;
    private EditText pushServerUrlInput;
    private SwitchCompat shareLiveLocationSwitch;
    private SwitchCompat shareRouteDetailsSwitch;
    private SwitchCompat shareAiExcerptSwitch;
    private RadioGroup relationGroup;
    private RadioButton relationParent;
    private RadioButton relationFriend;
    private RadioButton relationGuardian;
    private String latestPairingCode = "";
    private String pairingMode = MODE_ADD_GUARDIAN;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SafeWayTheme.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_guardian);
        BottomNav.bind(this, GuardianActivity.class);
        prefs = SafeWayPrefs.get(this);
        SafeWayNotificationChannels.ensureGuardianAlertChannel(this);
        FcmTokenManager.refreshDeviceToken(this);

        connectionStatusBadge = findViewById(R.id.connectionStatusBadge);
        connectionStatusTitle = findViewById(R.id.connectionStatusTitle);
        connectionStatusDetail = findViewById(R.id.connectionStatusDetail);
        myProfileInitialText = findViewById(R.id.myProfileInitialText);
        myProfileNameText = findViewById(R.id.myProfileNameText);
        myProfilePhoneText = findViewById(R.id.myProfilePhoneText);
        currentGuardianText = findViewById(R.id.currentGuardianText);
        currentGuardianPhoneText = findViewById(R.id.currentGuardianPhoneText);
        guardianProfileInitialText = findViewById(R.id.guardianProfileInitialText);
        guardianProfileRelationText = findViewById(R.id.guardianProfileRelationText);
        guardianProfileTokenText = findViewById(R.id.guardianProfileTokenText);
        pushConnectionStatusText = findViewById(R.id.pushConnectionStatusText);
        generatedPairingCodeText = findViewById(R.id.generatedPairingCodeText);
        pairingStatusText = findViewById(R.id.pairingStatusText);
        shareScopeSummaryText = findViewById(R.id.shareScopeSummaryText);
        themePinkButton = findViewById(R.id.themePinkButton);
        themeBlueButton = findViewById(R.id.themeBlueButton);
        addGuardianModeButton = findViewById(R.id.addGuardianModeButton);
        beGuardianModeButton = findViewById(R.id.beGuardianModeButton);
        guardianEditTitleText = findViewById(R.id.guardianEditTitleText);
        guardianEditDescriptionText = findViewById(R.id.guardianEditDescriptionText);
        guardianActions = findViewById(R.id.guardianActions);
        pairingRoleCard = findViewById(R.id.pairingRoleCard);
        pairingCard = findViewById(R.id.pairingCard);
        myProfileCard = findViewById(R.id.myProfileCard);
        guardianProfileCard = findViewById(R.id.guardianProfileCard);
        guardianProfileEditCard = findViewById(R.id.guardianProfileEditCard);
        shareScopeCard = findViewById(R.id.shareScopeCard);
        addGuardianPanel = findViewById(R.id.addGuardianPanel);
        beGuardianPanel = findViewById(R.id.beGuardianPanel);
        unlinkGuardianButton = findViewById(R.id.unlinkGuardianButton);
        myNameInput = findViewById(R.id.myNameInput);
        myPhoneInput = findViewById(R.id.myPhoneInput);
        nameInput = findViewById(R.id.guardianNameInput);
        phoneInput = findViewById(R.id.guardianPhoneInput);
        pairingCodeInput = findViewById(R.id.pairingCodeInput);
        pushServerUrlInput = findViewById(R.id.pushServerUrlInput);
        shareLiveLocationSwitch = findViewById(R.id.shareLiveLocationSwitch);
        shareRouteDetailsSwitch = findViewById(R.id.shareRouteDetailsSwitch);
        shareAiExcerptSwitch = findViewById(R.id.shareAiExcerptSwitch);
        relationGroup = findViewById(R.id.relationGroup);
        relationParent = findViewById(R.id.relationParent);
        relationFriend = findViewById(R.id.relationFriend);
        relationGuardian = findViewById(R.id.relationGuardian);

        loadGuardian();
        updateRelationChips();
        relationGroup.setOnCheckedChangeListener((group, checkedId) -> updateRelationChips());
        themePinkButton.setOnClickListener(v -> selectTheme(SafeWayTheme.THEME_PINK));
        themeBlueButton.setOnClickListener(v -> selectTheme(SafeWayTheme.THEME_BLUE));
        addGuardianModeButton.setOnClickListener(v -> selectPairingMode(MODE_ADD_GUARDIAN));
        beGuardianModeButton.setOnClickListener(v -> selectPairingMode(MODE_BE_GUARDIAN));
        findViewById(R.id.saveMyProfileButton).setOnClickListener(v -> saveMyProfile());
        findViewById(R.id.saveGuardianButton).setOnClickListener(v -> saveGuardian());
        findViewById(R.id.openGuardianMonitorButton).setOnClickListener(v -> startActivity(new Intent(this, GuardianMonitorActivity.class)));
        findViewById(R.id.createPairingCodeButton).setOnClickListener(v -> createPairingCode());
        findViewById(R.id.copyPairingCodeButton).setOnClickListener(v -> copyPairingCode());
        findViewById(R.id.claimPairingCodeButton).setOnClickListener(v -> claimPairingCode());
        findViewById(R.id.checkPushServerButton).setOnClickListener(v -> checkPushServer());
        findViewById(R.id.sendTestPushButton).setOnClickListener(v -> sendTestPush());
        findViewById(R.id.saveShareScopeButton).setOnClickListener(v -> saveShareScope());
        unlinkGuardianButton.setOnClickListener(v -> confirmUnlinkGuardian());
        ensurePushNotificationPermission();
        updateThemeButtons();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderMyProfile();
        renderGuardianProfile();
        updatePairingStatus();
        updateShareScopeSummary();
    }

    private void loadGuardian() {
        String myName = prefs.getString(SafeWayPrefs.MY_NAME, "");
        String myPhone = prefs.getString(SafeWayPrefs.MY_PHONE, "");
        String name = prefs.getString(SafeWayPrefs.GUARDIAN_NAME, "");
        String phone = prefs.getString(SafeWayPrefs.GUARDIAN_PHONE, "");
        String relation = prefs.getString(SafeWayPrefs.GUARDIAN_RELATION, "부모님");
        String pushServerUrl = prefs.getString(SafeWayPrefs.PUSH_SERVER_URL, "");

        myNameInput.setText(myName);
        myPhoneInput.setText(myPhone);
        if (!name.isEmpty()) {
            nameInput.setText(name);
            phoneInput.setText(phone);
        }
        pushServerUrlInput.setText(pushServerUrl);
        shareLiveLocationSwitch.setChecked(prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true));
        shareRouteDetailsSwitch.setChecked(prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_ROUTE_DETAILS, true));
        shareAiExcerptSwitch.setChecked(prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_AI_EXCERPT, false));
        renderMyProfile();
        renderGuardianProfile();
        updateShareScopeSummary();
        updatePushStatus("서버 연결과 테스트 알림을 확인해주세요.", false);
        updatePairingStatus();

        if ("친구".equals(relation)) relationFriend.setChecked(true);
        else if ("보호자".equals(relation)) relationGuardian.setChecked(true);
        else relationParent.setChecked(true);
    }

    private void saveMyProfile() {
        String myName = myNameInput.getText().toString().trim();
        String myPhone = myPhoneInput.getText().toString().trim();
        if (myName.isEmpty()) {
            Toast.makeText(this, "내 이름을 입력해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit()
                .putString(SafeWayPrefs.MY_NAME, myName)
                .putString(SafeWayPrefs.MY_PHONE, myPhone)
                .apply();
        renderMyProfile();
        Toast.makeText(this, "내 프로필이 저장되었습니다.", Toast.LENGTH_SHORT).show();
    }

    private void saveGuardian() {
        String name = nameInput.getText().toString().trim();
        String phone = phoneInput.getText().toString().trim();
        if (name.isEmpty() || phone.isEmpty()) {
            Toast.makeText(this, "이름과 전화번호를 모두 입력해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        String relation = getSelectedRelation();
        String pushServerUrl = pushServerUrlInput.getText().toString().trim();
        prefs.edit()
                .putString(SafeWayPrefs.GUARDIAN_NAME, name)
                .putString(SafeWayPrefs.GUARDIAN_PHONE, phone)
                .putString(SafeWayPrefs.GUARDIAN_RELATION, relation)
                .putString(SafeWayPrefs.PUSH_SERVER_URL, pushServerUrl)
                .apply();
        renderGuardianProfile();
        updatePairingStatus();
        Toast.makeText(this, "보호자 프로필이 저장되었습니다.", Toast.LENGTH_SHORT).show();
    }

    private void checkPushServer() {
        String pushServerUrl = pushServerUrlInput.getText().toString().trim();
        prefs.edit().putString(SafeWayPrefs.PUSH_SERVER_URL, pushServerUrl).apply();
        updatePushStatus("서버 연결을 확인하는 중입니다.", false);
        PushAlertClient.checkServerHealth(pushServerUrl, (ok, message) -> {
            updatePushStatus(message, ok);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
    }

    private void sendTestPush() {
        updatePushStatus("테스트 알림을 보내는 중입니다.", false);
        PushAlertClient.sendTestAlert(prefs, (ok, message) -> {
            updatePushStatus(message, ok);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void createPairingCode() {
        String pushServerUrl = pushServerUrlInput.getText().toString().trim();
        String name = nameInput.getText().toString().trim();
        String phone = phoneInput.getText().toString().trim();
        String relation = getSelectedRelation();
        if (name.isEmpty() || phone.isEmpty()) {
            Toast.makeText(this, "먼저 보호자 이름과 전화번호를 입력해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit()
                .putString(SafeWayPrefs.GUARDIAN_NAME, name)
                .putString(SafeWayPrefs.GUARDIAN_PHONE, phone)
                .putString(SafeWayPrefs.GUARDIAN_RELATION, relation)
                .putString(SafeWayPrefs.PUSH_SERVER_URL, pushServerUrl)
                .apply();
        renderGuardianProfile();

        String devicePushToken = prefs.getString(SafeWayPrefs.DEVICE_PUSH_TOKEN, "");
        if (devicePushToken == null || devicePushToken.trim().isEmpty()) {
            FcmTokenManager.refreshDeviceToken(this);
            updatePushStatus("이 기기의 푸시 토큰을 준비하는 중입니다. 잠시 후 다시 시도해주세요.", false);
            Toast.makeText(this, "푸시 토큰 준비 후 다시 시도해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }

        updatePushStatus("연동 코드를 만드는 중입니다.", false);
        String monitorKey = prefs.getString(SafeWayPrefs.MONITOR_KEY, "");
        if (monitorKey.isEmpty()) {
            monitorKey = java.util.UUID.randomUUID().toString();
            prefs.edit().putString(SafeWayPrefs.MONITOR_KEY, monitorKey).apply();
        }
        PushAlertClient.createGuardianPairingCode(
                pushServerUrl,
                name,
                phone,
                relation,
                devicePushToken, monitorKey,
                (ok, result, message) -> {
                    if (ok && result != null && !result.code.isEmpty()) {
                        latestPairingCode = result.code;
                        int minutes = Math.max(1, result.expiresInSeconds / 60);
                        generatedPairingCodeText.setText(result.code + "\n" + minutes + "분 안에 입력");
                        pairingStatusText.setText("코드 생성 완료. 자녀 기기에서 " + result.code + "을 입력하면 연결됩니다.");
                        pairingStatusText.setTextColor(getColor(R.color.safeway_primary));
                        pairingStatusText.setBackgroundResource(R.drawable.bg_primary_soft);
                        updateConnectionHeader(false, "연동 코드 대기 중", "자녀 기기에서 " + result.code + "을 입력하면 이 보호자 프로필과 연결됩니다.");
                    }
                    updatePushStatus(message, ok);
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
                }
        );
    }

    private void copyPairingCode() {
        if (latestPairingCode == null || latestPairingCode.trim().isEmpty()) {
            Toast.makeText(this, "먼저 연동 코드를 만들어주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("SafeWay Pairing Code", latestPairingCode));
            Toast.makeText(this, "연동 코드를 복사했습니다.", Toast.LENGTH_SHORT).show();
        }
    }

    private void claimPairingCode() {
        String pushServerUrl = pushServerUrlInput.getText().toString().trim();
        String code = pairingCodeInput.getText().toString().trim();
        if (code.length() != 6) {
            Toast.makeText(this, "보호자에게 받은 6자리 코드를 입력해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit().putString(SafeWayPrefs.PUSH_SERVER_URL, pushServerUrl).apply();

        updatePushStatus("보호자 연동을 확인하는 중입니다.", false);
        PushAlertClient.claimGuardianPairingCode(pushServerUrl, code, (ok, result, message) -> {
            if (ok && result != null) {
                String name = result.guardianName.isEmpty() ? "보호자" : result.guardianName;
                String relation = result.guardianRelation.isEmpty() ? "보호자" : result.guardianRelation;
                prefs.edit()
                        .putString(SafeWayPrefs.GUARDIAN_NAME, name)
                        .putString(SafeWayPrefs.GUARDIAN_PHONE, result.guardianPhone)
                        .putString(SafeWayPrefs.GUARDIAN_RELATION, relation)
                        .putString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, result.guardianToken)
                        .putString(SafeWayPrefs.PUSH_SERVER_URL, pushServerUrl)
                        .putString(SafeWayPrefs.GUARDIAN_LINK_ID, result.linkId)
                        .remove(SafeWayPrefs.DELIVERY_QUEUE)
                        .remove(SafeWayPrefs.DELIVERY_RESULT)
                        .apply();
                nameInput.setText(name);
                phoneInput.setText(result.guardianPhone);
                selectRelation(relation);
                renderGuardianProfile();
                updatePairingStatus();
                pairingCodeInput.setText("");
            }
            updatePushStatus(message, ok);
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void updatePushStatus(String message, boolean ok) {
        pushConnectionStatusText.setText(message);
        pushConnectionStatusText.setTextColor(getColor(ok ? R.color.safeway_teal : R.color.safeway_warning));
        pushConnectionStatusText.setBackgroundResource(ok ? R.drawable.bg_teal_soft : R.drawable.bg_warning_soft);
    }

    private void updatePairingStatus() {
        String token = prefs.getString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, "");
        String name = prefs.getString(SafeWayPrefs.GUARDIAN_NAME, "");
        String relation = prefs.getString(SafeWayPrefs.GUARDIAN_RELATION, "보호자");
        if (token != null && !token.trim().isEmpty() && prefs.getString(SafeWayPrefs.GUARDIAN_LINK_ID, "").isEmpty()) {
            guardianActions.setVisibility(View.GONE);
            renderPairingMode();
            updateConnectionHeader(false, "보호자 재연결 필요", "양쪽 앱을 업데이트하고 새 6자리 코드로 다시 연결해주세요.");
            return;
        }
        if (token != null && !token.trim().isEmpty()) {
            String label = name == null || name.trim().isEmpty() ? "보호자" : name.trim();
            updateConnectionHeader(true, "보호자 알림 연결됨", label + "에게 알림을 요청합니다. 발송 결과와 보호자 확인 여부는 홈에서 확인하세요.");
            pairingStatusText.setText("연동 완료\n" + label + " · " + relation + " 프로필로 보호자 모니터가 연결되어 있습니다.");
            pairingStatusText.setTextColor(getColor(R.color.safeway_teal));
            pairingStatusText.setBackgroundResource(R.drawable.bg_teal_soft);
            pairingRoleCard.setVisibility(View.GONE);
            pairingCard.setVisibility(View.GONE);
            myProfileCard.setVisibility(View.VISIBLE);
            guardianProfileCard.setVisibility(View.VISIBLE);
            guardianProfileEditCard.setVisibility(View.VISIBLE);
            shareScopeCard.setVisibility(View.VISIBLE);
            guardianActions.setVisibility(View.VISIBLE);
            guardianEditTitleText.setText("보호자 정보 수정");
            guardianEditDescriptionText.setText("연결된 보호자의 표시 정보를 관리합니다.");
            renderGuardianProfile();
            return;
        }
        guardianActions.setVisibility(View.GONE);
        renderPairingMode();
        renderGuardianProfile();
    }

    private void selectPairingMode(String mode) {
        pairingMode = MODE_BE_GUARDIAN.equals(mode) ? MODE_BE_GUARDIAN : MODE_ADD_GUARDIAN;
        renderPairingMode();
    }

    private void renderPairingMode() {
        boolean beGuardian = MODE_BE_GUARDIAN.equals(pairingMode);
        stylePairingModeButton(addGuardianModeButton, !beGuardian);
        stylePairingModeButton(beGuardianModeButton, beGuardian);
        addGuardianModeButton.setContentDescription("보호자를 추가할게요" + (!beGuardian ? ", 선택됨" : ""));
        beGuardianModeButton.setContentDescription("내가 보호자로 연결할게요" + (beGuardian ? ", 선택됨" : ""));

        pairingRoleCard.setVisibility(View.VISIBLE);
        pairingCard.setVisibility(View.VISIBLE);
        guardianProfileCard.setVisibility(View.GONE);
        myProfileCard.setVisibility(beGuardian ? View.GONE : View.VISIBLE);
        shareScopeCard.setVisibility(beGuardian ? View.GONE : View.VISIBLE);
        guardianProfileEditCard.setVisibility(beGuardian ? View.VISIBLE : View.GONE);
        addGuardianPanel.setVisibility(beGuardian ? View.GONE : View.VISIBLE);
        beGuardianPanel.setVisibility(beGuardian ? View.VISIBLE : View.GONE);

        pairingStatusText.setTextColor(getColor(beGuardian && !latestPairingCode.isEmpty()
                ? R.color.safeway_primary
                : R.color.safeway_warning));
        pairingStatusText.setBackgroundResource(beGuardian && !latestPairingCode.isEmpty()
                ? R.drawable.bg_primary_soft
                : R.drawable.bg_warning_soft);

        if (beGuardian) {
            guardianEditTitleText.setText("내 보호자 프로필");
            guardianEditDescriptionText.setText("자녀 기기에 표시될 이름과 연락처를 입력해주세요.");
            if (latestPairingCode.isEmpty()) {
                pairingStatusText.setText("내 보호자 프로필을 입력한 뒤 연동 코드를 만들어 자녀에게 전달하세요.");
                updateConnectionHeader(false, "보호자 연결 코드를 만들어요", "내 프로필을 저장하고 코드를 만든 뒤 자녀 기기에서 입력하면 됩니다.");
            } else {
                pairingStatusText.setText("코드 생성 완료. 자녀 기기에서 " + latestPairingCode + "을 입력해주세요.");
                updateConnectionHeader(false, "연동 코드 대기 중", "자녀 기기에서 " + latestPairingCode + "을 입력하면 이 보호자 프로필과 연결됩니다.");
            }
        } else {
            pairingStatusText.setText("보호자 폰에서 만든 6자리 코드를 입력하면 바로 연결됩니다.");
            updateConnectionHeader(false, "보호자를 추가할 준비가 됐어요", "보호자 폰에서 연동 코드를 만든 뒤, 아래에 6자리 코드를 입력해주세요.");
        }
    }

    private void stylePairingModeButton(TextView button, boolean selected) {
        button.setSelected(selected);
        button.setBackgroundResource(selected ? R.drawable.bg_primary : R.drawable.bg_outline);
        button.setTextColor(getColor(selected ? R.color.white : R.color.safeway_muted));
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void saveShareScope() {
        prefs.edit()
                .putBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, shareLiveLocationSwitch.isChecked())
                .putBoolean(SafeWayPrefs.GUARDIAN_SHARE_ROUTE_DETAILS, shareRouteDetailsSwitch.isChecked())
                .putBoolean(SafeWayPrefs.GUARDIAN_SHARE_AI_EXCERPT, shareAiExcerptSwitch.isChecked())
                .apply();
        updateShareScopeSummary();
        if (prefs.getBoolean(SafeWayPrefs.RETURNING, false)) PushAlertClient.sendRouteUpdate(this, null);
        Toast.makeText(this, "보호자 공유 범위를 저장했습니다.", Toast.LENGTH_SHORT).show();
    }

    private void updateShareScopeSummary() {
        boolean liveLocation = prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_LIVE_LOCATION, true);
        boolean routeDetails = prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_ROUTE_DETAILS, true);
        boolean aiExcerpt = prefs.getBoolean(SafeWayPrefs.GUARDIAN_SHARE_AI_EXCERPT, false);
        shareScopeSummaryText.setText(
                "기본 알림 · 귀가 시작과 완료, 경로 이탈, 위험 감지\n"
                        + "예상 시간 초과 알림은 시작 시 경로 공유가 켜져 있을 때 동작합니다.\n상세 정보: 위치 " + onOff(liveLocation)
                        + " · 목적지/경로 " + onOff(routeDetails)
                        + " · AI 발화 일부 " + onOff(aiExcerpt)
        );
    }

    private String onOff(boolean enabled) {
        return enabled ? "켬" : "끔";
    }

    private void confirmUnlinkGuardian() {
        String name = prefs.getString(SafeWayPrefs.GUARDIAN_NAME, "보호자");
        String label = name == null || name.trim().isEmpty() ? "보호자" : name.trim();
        new AlertDialog.Builder(this)
                .setTitle("보호자 연동을 해제할까요?")
                .setMessage(label + " 기기에서 더 이상 귀가 상태를 볼 수 없고, 새 알림도 전송되지 않습니다.")
                .setNegativeButton("취소", null)
                .setPositiveButton("연동 해제", (dialog, which) -> unlinkGuardian())
                .show();
    }

    private void unlinkGuardian() {
        unlinkGuardianButton.setEnabled(false);
        guardianProfileTokenText.setText("서버에서 보호자 접근 권한을 해제하는 중입니다.");
        PushAlertClient.unlinkGuardian(this, (ok, message) -> {
            unlinkGuardianButton.setEnabled(true);
            if (ok) {
                clearGuardianLink();
                updatePushStatus(message, true);
            } else {
                renderGuardianProfile();
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    private void clearGuardianLink() {
        prefs.edit()
                .remove(SafeWayPrefs.GUARDIAN_NAME)
                .remove(SafeWayPrefs.GUARDIAN_PHONE)
                .remove(SafeWayPrefs.GUARDIAN_RELATION)
                .remove(SafeWayPrefs.GUARDIAN_PUSH_TOKEN)
                .remove(SafeWayPrefs.GUARDIAN_LINK_ID)
                .remove(SafeWayPrefs.DELIVERY_RESULT)
                .remove(SafeWayPrefs.DELIVERY_QUEUE)
                .remove(SafeWayPrefs.LOCATION_SYNC_FAILURE)
                .apply();
        nameInput.setText("");
        phoneInput.setText("");
        selectRelation("부모님");
        pairingCodeInput.setText("");
        latestPairingCode = "";
        pairingMode = MODE_ADD_GUARDIAN;
        generatedPairingCodeText.setText("연동 코드 없음");
        renderGuardianProfile();
        updatePairingStatus();
    }

    private void updateConnectionHeader(boolean linked, String title, String detail) {
        connectionStatusBadge.setText(linked ? "연동 완료" : "연동 전");
        connectionStatusBadge.setTextColor(getColor(linked ? R.color.safeway_teal : R.color.safeway_warning));
        connectionStatusBadge.setBackgroundResource(linked ? R.drawable.bg_teal_soft : R.drawable.bg_warning_soft);
        connectionStatusTitle.setText(title);
        connectionStatusDetail.setText(detail);
    }

    private void renderMyProfile() {
        String myName = prefs.getString(SafeWayPrefs.MY_NAME, "");
        String myPhone = prefs.getString(SafeWayPrefs.MY_PHONE, "");
        String label = myName == null || myName.trim().isEmpty() ? "내 프로필 없음" : myName.trim();
        myProfileNameText.setText(label);
        myProfilePhoneText.setText(myPhone == null || myPhone.trim().isEmpty() ? "전화번호 미등록" : formatPhone(myPhone));
        myProfileInitialText.setText(profileInitial(myName, "나"));
    }

    private void renderGuardianProfile() {
        String token = prefs.getString(SafeWayPrefs.GUARDIAN_PUSH_TOKEN, "");
        String name = prefs.getString(SafeWayPrefs.GUARDIAN_NAME, "");
        String phone = prefs.getString(SafeWayPrefs.GUARDIAN_PHONE, "");
        String relation = prefs.getString(SafeWayPrefs.GUARDIAN_RELATION, "보호자");
        boolean linked = token != null && !token.trim().isEmpty();
        String label = name == null || name.trim().isEmpty() ? "보호자 프로필 없음" : name.trim();
        String relationLabel = relation == null || relation.trim().isEmpty() ? "보호자" : relation.trim();

        currentGuardianText.setText(label);
        currentGuardianPhoneText.setText(phone == null || phone.trim().isEmpty() ? "전화번호 미등록" : formatPhone(phone));
        guardianProfileInitialText.setText(profileInitial(name, relationLabel));
        guardianProfileInitialText.setBackgroundResource(linked ? R.drawable.bg_teal : R.drawable.bg_primary);
        guardianProfileRelationText.setText(linked ? relationLabel + " · 연동 완료" : relationLabel + " · 연동 전");
        guardianProfileRelationText.setTextColor(getColor(linked ? R.color.safeway_teal : R.color.safeway_primary));
        guardianProfileTokenText.setText(linked
                ? "알림 수신 준비 완료. 안심귀가 상태가 이 보호자 기기로 전달됩니다."
                : "연동 코드를 만들거나 입력하면 알림 수신 상태가 표시됩니다.");
        guardianProfileTokenText.setTextColor(getColor(linked ? R.color.safeway_teal : R.color.safeway_primary));
        guardianProfileTokenText.setBackgroundResource(linked ? R.drawable.bg_teal_soft : R.drawable.bg_primary_soft);
    }

    private String profileInitial(String name, String relation) {
        String source = name == null || name.trim().isEmpty() ? relation : name.trim();
        if (source == null || source.trim().isEmpty()) {
            return "?";
        }
        return source.trim().substring(0, 1);
    }

    private void selectTheme(String theme) {
        SafeWayTheme.select(this, theme);
        updateThemeButtons();
    }

    private void updateThemeButtons() {
        SafeWayTheme.styleChoice(this, themePinkButton, themeBlueButton);
    }

    private String getSelectedRelation() {
        int checked = relationGroup.getCheckedRadioButtonId();
        if (checked == R.id.relationFriend) return "친구";
        if (checked == R.id.relationGuardian) return "보호자";
        return "부모님";
    }

    private void selectRelation(String relation) {
        if ("친구".equals(relation)) {
            relationFriend.setChecked(true);
        } else if ("보호자".equals(relation)) {
            relationGuardian.setChecked(true);
        } else {
            relationParent.setChecked(true);
        }
        updateRelationChips();
    }

    private void updateRelationChips() {
        updateChip(relationParent, relationParent.isChecked());
        updateChip(relationFriend, relationFriend.isChecked());
        updateChip(relationGuardian, relationGuardian.isChecked());
    }

    private void updateChip(RadioButton button, boolean selected) {
        button.setBackgroundResource(selected ? R.drawable.bg_primary : R.drawable.bg_outline);
        button.setTextColor(getColor(selected ? R.color.white : R.color.safeway_muted));
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    private String formatPhone(String phone) {
        if (phone == null || phone.length() < 10) return phone == null ? "" : phone;
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.length() == 11) {
            return digits.substring(0, 3) + "-" + digits.substring(3, 7) + "-" + digits.substring(7);
        }
        return phone;
    }

    private void ensurePushNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_PUSH_NOTIFICATION);
        }
    }
}
