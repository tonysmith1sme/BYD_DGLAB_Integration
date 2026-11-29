package com.byd.dglab.integration;

import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.Button;
import android.widget.LinearLayout;
import androidx.core.widget.NestedScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import android.util.Log;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import android.widget.EditText;
import android.view.Gravity;
import android.graphics.Typeface;
import androidx.appcompat.app.AlertDialog;
import com.byd.dglab.integration.bydspeed.BydSpeedReader;
import com.byd.dglab.integration.bydspeed.ReadConfig;
import java.util.Locale;

/**
 * 权限检查和授予活动
 * 显示应用所需的权限，检查授予状态，并允许用户请求权限
 */
public class PermissionActivity extends AppCompatActivity {

    private static final String TAG = Constants.LOG_TAG + "_Permission";
    private static final int PERMISSION_REQUEST_CODE = 200;

    private TextView titleTextView;
    private LinearLayout permissionItemsContainer;
    private TextView statusTextView;
    private Button requestPermissionsButton;
    private Button returnButton;
    private NestedScrollView permissionScrollView;

    private BydSpeedReader bydReader;
    private TextView bydReadStatus;
    private TextView bydReadLog;
    private Button bydReadButton, bydStopButton;
    private final StringBuilder readerLog = new StringBuilder();

    // 标准Android权限
    private static final String[] STANDARD_PERMISSIONS = {
            "android.permission.INTERNET",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.CAMERA",
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_permission);

        bydReader = new BydSpeedReader(this, new BydSpeedReader.Listener() {
            @Override public void onSpeed(double kmh) {
                bydReadStatus.setText(String.format(Locale.getDefault(), "BYD 实测车速：%.1f km/h", kmh));
            }
            @Override public void onStatus(String message) {
                bydReadStatus.setText(message);
                appendReaderLog(message);
            }
            @Override public void onUnavailable(String message) {
                bydReadStatus.setText("—  " + message);
                appendReaderLog(message);
                bydReadButton.setEnabled(true);
            }
        });

        initializeUI();
        refreshPermissionStatus();
    }

    /**
     * 初始化UI组件
     */
    private void initializeUI() {
        titleTextView = findViewById(R.id.permission_title);
        permissionItemsContainer = findViewById(R.id.permission_items_container);
        statusTextView = findViewById(R.id.permission_status_text);
        requestPermissionsButton = findViewById(R.id.request_permissions_button);
        returnButton = findViewById(R.id.return_button);
        permissionScrollView = findViewById(R.id.permission_scroll_view);

        if (titleTextView != null) {
            titleTextView.setText(R.string.permission_title);
        }

        if (requestPermissionsButton != null) {
            requestPermissionsButton.setOnClickListener(v -> requestAllPermissions());
        }

        if (returnButton != null) {
            returnButton.setOnClickListener(v -> finish());
        }
    }

    /**
     * 刷新权限状态显示
     */
    private void refreshPermissionStatus() {
        if (permissionItemsContainer != null) {
            permissionItemsContainer.removeAllViews();
        }

        LinearLayout readerContainer = findViewById(R.id.byd_reader_container);
        if (readerContainer != null) readerContainer.removeAllViews();
        addBydReaderCard();

        // 添加标准Android权限
        addPermissionSection(getString(R.string.permission_section_standard), STANDARD_PERMISSIONS);

        // 更新整体状态
        updateOverallStatus();
    }

    /**
     * 添加权限组
     */
    private void addPermissionSection(String sectionTitle, String[] permissions) {
        TextView sectionTitleView = new TextView(this);
        sectionTitleView.setText(sectionTitle);
        sectionTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sectionTitleView.setTypeface(null, android.graphics.Typeface.BOLD);
        sectionTitleView.setPadding(0, 16, 0, 8);
        sectionTitleView.setTextColor(MaterialColors.getColor(sectionTitleView, com.google.android.material.R.attr.colorOnSurface));
        permissionItemsContainer.addView(sectionTitleView);

        for (String permission : permissions) {
            addPermissionItem(permission);
        }
    }

    /**
     * 添加单个权限项
     */
    private void addPermissionItem(String permission) {
        MaterialCardView itemCard = new MaterialCardView(this);
        itemCard.setCardBackgroundColor(MaterialColors.getColor(itemCard, com.google.android.material.R.attr.colorSurfaceBright));
        itemCard.setStrokeColor(MaterialColors.getColor(itemCard, com.google.android.material.R.attr.colorOutlineVariant));
        itemCard.setStrokeWidth(dpToPx(1));
        itemCard.setRadius(dpToPx(20));

        LinearLayout itemLayout = new LinearLayout(this);
        itemLayout.setOrientation(LinearLayout.HORIZONTAL);
        itemLayout.setPadding(dpToPx(16), dpToPx(14), dpToPx(16), dpToPx(14));

        TextView permissionView = new TextView(this);
        String description = PermissionUtils.getPermissionDescription(permission);
        boolean isGranted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
        String statusText = isGranted ? "✓ " : "✗ ";
        permissionView.setText(statusText + description);
        permissionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        permissionView.setTextColor(MaterialColors.getColor(permissionView,
            isGranted ? com.google.android.material.R.attr.colorPrimary : com.google.android.material.R.attr.colorError));

        TextView chipView = new TextView(this);
        chipView.setText(isGranted ? "已授权" : "待授权");
        chipView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        chipView.setTypeface(null, android.graphics.Typeface.BOLD);
        chipView.setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6));
        if (isGranted) {
            chipView.setBackgroundTintList(ColorStateList.valueOf(
                MaterialColors.getColor(chipView, com.google.android.material.R.attr.colorPrimaryContainer)));
            chipView.setTextColor(MaterialColors.getColor(chipView, com.google.android.material.R.attr.colorOnPrimaryContainer));
        } else {
            chipView.setBackgroundTintList(ColorStateList.valueOf(
                MaterialColors.getColor(chipView, com.google.android.material.R.attr.colorErrorContainer)));
            chipView.setTextColor(MaterialColors.getColor(chipView, com.google.android.material.R.attr.colorOnErrorContainer));
        }
        chipView.setBackgroundResource(R.drawable.shape_status_badge_rounded);

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            0,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        params.weight = 1f;
        itemLayout.addView(permissionView, params);
        itemLayout.addView(chipView);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        cardParams.setMargins(0, 0, 0, dpToPx(12));
        itemCard.addView(itemLayout);

        permissionItemsContainer.addView(itemCard, cardParams);
    }

    /**
     * 更新整体权限状态
     */
    private void updateOverallStatus() {
        boolean allStandardGranted = PermissionUtils.allPermissionsGranted(this, STANDARD_PERMISSIONS);

        String status;
        int backgroundColor;
        int textColor;
        if (allStandardGranted) {
            status = getString(R.string.permission_all_granted);
            backgroundColor = MaterialColors.getColor(statusTextView, com.google.android.material.R.attr.colorPrimaryContainer);
            textColor = MaterialColors.getColor(statusTextView, com.google.android.material.R.attr.colorOnPrimaryContainer);
        } else {
            status = getString(R.string.permission_partial_missing);
            backgroundColor = MaterialColors.getColor(statusTextView, com.google.android.material.R.attr.colorErrorContainer);
            textColor = MaterialColors.getColor(statusTextView, com.google.android.material.R.attr.colorOnErrorContainer);
        }

        if (statusTextView != null) {
            statusTextView.setText(status);
            statusTextView.setBackgroundTintList(ColorStateList.valueOf(backgroundColor));
            statusTextView.setTextColor(textColor);
        }

        if (requestPermissionsButton != null) {
            if (allStandardGranted) {
                requestPermissionsButton.setText(R.string.permission_check_complete);
                requestPermissionsButton.setEnabled(false);
            } else {
                requestPermissionsButton.setText(R.string.permission_request_now);
                requestPermissionsButton.setEnabled(true);
            }
        }

        Log.d(TAG, "标准权限: " + (allStandardGranted ? "已授予" : "未授予"));
    }

    /**
     * 请求所有权限
     */
    private void requestAllPermissions() {
        // ADB 授权由“连接并测试车速”单独发起；此处只处理标准权限。
        String[] notGrantedStandardPermissions = PermissionUtils.getNotGrantedPermissions(this, STANDARD_PERMISSIONS);
        if (notGrantedStandardPermissions.length > 0) {
            Log.d(TAG, "请求标准权限: " + notGrantedStandardPermissions.length + "个");
            ActivityCompat.requestPermissions(this, notGrantedStandardPermissions, PERMISSION_REQUEST_CODE);
            return;
        }

        // 所有权限都已授予
        Toast.makeText(this, "所有权限都已授予", Toast.LENGTH_SHORT).show();
        Log.d(TAG, "所有权限已授予");
    }

    @Override
    protected void onStop() {
        bydReader.stop();
        bydReadStatus.setText("已停止；返回主界面后按所选数据源读取");
        bydReadButton.setEnabled(true);
        bydStopButton.setEnabled(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        bydReader.close();
        super.onDestroy();
    }

    /**
     * 处理权限请求结果
     */
    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == PERMISSION_REQUEST_CODE) {
            int grantedCount = 0;
            int deniedCount = 0;

            for (int result : grantResults) {
                if (result == PackageManager.PERMISSION_GRANTED) {
                    grantedCount++;
                } else {
                    deniedCount++;
                }
            }

            String message = String.format("已授予 %d 个权限, 拒绝 %d 个权限", grantedCount, deniedCount);
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            Log.d(TAG, message);

            // 刷新权限状态显示
            refreshPermissionStatus();

            // 如果还有权限未授予，继续请求
            if (deniedCount > 0) {
                String[] notGrantedPermissions = PermissionUtils.getNotGrantedPermissions(
                        this,
                        getAllPermissions()
                );
                if (notGrantedPermissions.length > 0) {
                    Toast.makeText(this, "部分权限被拒绝，请在系统设置中手动授予", Toast.LENGTH_LONG).show();
                    Log.w(TAG, "部分权限被拒绝: " + notGrantedPermissions.length + "个");
                }
            }
        }
    }

    /**
     * 获取所有权限列表
     */
    private String[] getAllPermissions() {
        java.util.List<String> allPermissions = new java.util.ArrayList<>();
        for (String perm : STANDARD_PERMISSIONS) {
            allPermissions.add(perm);
        }
        return allPermissions.toArray(new String[0]);
    }

    private void addBydReaderCard() {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dpToPx(20));
        card.setCardBackgroundColor(MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurfaceBright));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dpToPx(16), dpToPx(16), dpToPx(16), dpToPx(16));
        TextView title = new TextView(this);
        title.setText(R.string.byd_reader_title);
        title.setTextSize(18);
        content.addView(title);
        TextView help = new TextView(this);
        help.setText(R.string.byd_reader_summary);
        content.addView(help);
        bydReadStatus = new TextView(this);
        bydReadStatus.setText("尚未测试 ADB 车速读取");
        bydReadStatus.setTextSize(18);
        bydReadStatus.setPadding(0, dpToPx(12), 0, dpToPx(12));
        content.addView(bydReadStatus);
        LinearLayout actions = new LinearLayout(this);
        bydReadButton = readerButton("连接并测试车速", actions);
        bydStopButton = readerButton("停止测试", actions);
        Button settings = readerButton("读取设置", actions);
        bydStopButton.setEnabled(false);
        content.addView(actions);
        bydReadLog = new TextView(this);
        bydReadLog.setTypeface(Typeface.MONOSPACE);
        bydReadLog.setTextSize(12);
        bydReadLog.setTextIsSelectable(true);
        content.addView(bydReadLog);
        bydReadButton.setOnClickListener(v -> {
            bydReader.stop();
            readerLog.setLength(0);
            bydReadLog.setText("");
            bydReadButton.setEnabled(false);
            bydStopButton.setEnabled(true);
            bydReader.start();
        });
        bydStopButton.setOnClickListener(v -> {
            bydReader.stop();
            bydReadStatus.setText("已停止测试");
            bydReadButton.setEnabled(true);
            bydStopButton.setEnabled(false);
        });
        settings.setOnClickListener(v -> showReaderSettings());
        card.addView(content);
        LinearLayout readerContainer = findViewById(R.id.byd_reader_container);
        (readerContainer != null ? readerContainer : permissionItemsContainer).addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private Button readerButton(String text, LinearLayout row) {
        com.google.android.material.button.MaterialButton button =
                new com.google.android.material.button.MaterialButton(this);
        button.setText(text);
        row.addView(button, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return button;
    }

    private void appendReaderLog(String message) {
        readerLog.append(message).append('\n');
        if (readerLog.length() > 8000) readerLog.delete(0, readerLog.length() - 6000);
        bydReadLog.setText(readerLog.toString());
    }

    private void showReaderSettings() {
        bydReader.stop();
        bydReadStatus.setText("已停止，保存后请重新测试");
        bydReadButton.setEnabled(true);
        bydStopButton.setEnabled(false);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dpToPx(20), dpToPx(12), dpToPx(20), dpToPx(12));
        scroll.addView(form);
        EditText port = new EditText(this);
        port.setHint("车机本机 ADB 端口（默认 5555）");
        port.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(BydSpeedReader.port(this)));
        form.addView(port);
        EditText config = new EditText(this);
        config.setTypeface(Typeface.MONOSPACE);
        config.setTextSize(13);
        config.setGravity(Gravity.TOP);
        config.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        config.setMinLines(10);
        config.setText(BydSpeedReader.config(this));
        form.addView(config);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("BYD 车速读取设置")
                .setView(scroll).setPositiveButton("保存", null).setNegativeButton("取消", null)
                .setNeutralButton("SDK 自动探测", null).create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> config.setText(ReadConfig.defaults()));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    BydSpeedReader.saveConfig(this, Integer.parseInt(port.getText().toString()), config.getText().toString());
                    dialog.dismiss();
                    bydReadStatus.setText("设置已保存；可测试读取，或返回主界面选择 BYD 数据源");
                } catch (Exception e) { config.setError(e.getMessage()); }
            });
        });
        dialog.show();
    }

    private int dpToPx(int dp) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                dp,
                getResources().getDisplayMetrics()
        ));
    }
}
