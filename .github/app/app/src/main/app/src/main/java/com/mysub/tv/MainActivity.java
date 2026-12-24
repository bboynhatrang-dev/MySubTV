package com.mysub.tv;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private EditText ipInput;
    private TextView statusText;
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("MySubPrefs", MODE_PRIVATE);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER);
        layout.setBackgroundColor(Color.parseColor("#121212"));
        layout.setPadding(80, 60, 80, 60);

        TextView title = new TextView(this);
        title.setText("MYSUB TV - PHỤ ĐỀ GAME LAN");
        title.setTextSize(26);
        title.setTextColor(Color.CYAN);
        title.setGravity(Gravity.CENTER);
        layout.addView(title);

        statusText = new TextView(this);
        statusText.setText("Trạng thái: Chờ bật (Tự động dò PC qua UDP 8766)");
        statusText.setTextSize(16);
        statusText.setTextColor(Color.LTGRAY);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 20, 0, 30);
        layout.addView(statusText);

        ipInput = new EditText(this);
        ipInput.setHint("Nhập IP PC thủ công nếu cần (VD: 192.168.1.10)");
        ipInput.setText(prefs.getString("last_ip", ""));
        ipInput.setTextColor(Color.WHITE);
        ipInput.setHintTextColor(Color.GRAY);
        ipInput.setBackgroundColor(Color.parseColor("#2A2A2A"));
        ipInput.setPadding(30, 25, 30, 25);
        ipInput.setMaxWidth(700);
        layout.addView(ipInput);

        Button btnStart = new Button(this);
        btnStart.setText("BẬT NHẬN PHỤ ĐỀ & ĐỌC GIỌNG NÓI");
        btnStart.setTextSize(18);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(700, 110);
        params.topMargin = 30;
        btnStart.setLayoutParams(params);
        btnStart.setOnClickListener(v -> startSubtitleService());
        layout.addView(btnStart);

        Button btnStop = new Button(this);
        btnStop.setText("TẮT DỊCH VỤ");
        btnStop.setTextSize(18);
        LinearLayout.LayoutParams stopParams = new LinearLayout.LayoutParams(700, 110);
        stopParams.topMargin = 20;
        btnStop.setLayoutParams(stopParams);
        btnStop.setOnClickListener(v -> {
            stopService(new Intent(this, SubtitleService.class));
            statusText.setText("Trạng thái: Đã tắt dịch vụ");
            Toast.makeText(this, "Đã tắt MySub TV", Toast.LENGTH_SHORT).show();
        });
        layout.addView(btnStop);

        setContentView(layout);
        checkOverlayPermission();
    }

    private void checkOverlayPermission() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Vui lòng cấp quyền 'Hiển thị trên ứng dụng khác' cho MySub TV", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, 100);
        }
    }

    private void startSubtitleService() {
        if (!Settings.canDrawOverlays(this)) {
            checkOverlayPermission();
            return;
        }
        String manualIp = ipInput.getText().toString().trim();
        prefs.edit().putString("last_ip", manualIp).apply();

        Intent serviceIntent = new Intent(this, SubtitleService.class);
        serviceIntent.putExtra("manual_ip", manualIp);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent);
        } else {
            startService(serviceIntent);
        }
        statusText.setText("Trạng thái: Đang chạy ngầm! Hãy chuyển sang cổng HDMI PS5.");
        Toast.makeText(this, "Đã bật! Hãy chuyển sang HDMI PS5", Toast.LENGTH_SHORT).show();
    }
}
