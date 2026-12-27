package com.mysub.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public class SubtitleService extends Service {
    private static class SpeechItem {
        final String text, speaker, gender;
        final float rate, pitch, volume;
        SpeechItem(String t, String s, String g, float r, float p, float v) {
            text = t; speaker = s; gender = g; rate = r; pitch = p; volume = v;
        }
    }
    private final AtomicInteger pendingSpeechCount = new AtomicInteger(0);
    private volatile SpeechItem overflowSpeechItem = null;
    private volatile int prefMaleIdx = 0;
    private volatile int prefFemaleIdx = 0;

    private final List<Voice> maleVoices = new ArrayList<>();
    private final List<Voice> femaleVoices = new ArrayList<>();
    private final Map<String, Voice> speakerVoiceMap = new HashMap<>();
    private int maleAssignCursor = 0;
    private int femaleAssignCursor = 0;

    private WindowManager windowManager;
    private WindowManager.LayoutParams windowParams;
    private TextView overlayText;
    private GradientDrawable bgDrawable;
    private TextToSpeech tts;
    private boolean isTtsReady = false;

    private OkHttpClient client;
    private WebSocket webSocket;
    private DatagramSocket udpSocket;
    private volatile boolean isRunning = true;
    private String currentPcIp = "";
    private Handler mainHandler;
    private Runnable hideRunnable;
    private int screenWidth = 1920;

    private String prevSubLine = "";
    private long lastSubTimeMs = 0L;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        startForegroundNotification();
        setupOverlay();
        setupTts();
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                android.net.wifi.WifiManager.WifiLock wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MySubWifiLock");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable ignored) {
        }
        client = new OkHttpClient.Builder()
                .pingInterval(10, TimeUnit.SECONDS)
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .socketFactory(new javax.net.SocketFactory() {
                    private final javax.net.SocketFactory def = javax.net.SocketFactory.getDefault();
                    @Override public java.net.Socket createSocket() throws java.io.IOException {
                        java.net.Socket s = def.createSocket(); s.setTcpNoDelay(true); return s;
                    }
                    @Override public java.net.Socket createSocket(String h, int p) throws java.io.IOException {
                        java.net.Socket s = def.createSocket(h, p); s.setTcpNoDelay(true); return s;
                    }
                    @Override public java.net.Socket createSocket(String h, int p, java.net.InetAddress lh, int lp) throws java.io.IOException {
                        java.net.Socket s = def.createSocket(h, p, lh, lp); s.setTcpNoDelay(true); return s;
                    }
                    @Override public java.net.Socket createSocket(java.net.InetAddress h, int p) throws java.io.IOException {
                        java.net.Socket s = def.createSocket(h, p); s.setTcpNoDelay(true); return s;
                    }
                    @Override public java.net.Socket createSocket(java.net.InetAddress a, int p, java.net.InetAddress la, int lp) throws java.io.IOException {
                        java.net.Socket s = def.createSocket(a, p, la, lp); s.setTcpNoDelay(true); return s;
                    }
                })
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String manualIp = intent != null ? intent.getStringExtra("manual_ip") : "";
        if (manualIp != null && !manualIp.isEmpty()) {
            connectWebSocket(manualIp);
        }
        startUdpListener();
        return START_STICKY;
    }

    private void startForegroundNotification() {
        String channelId = "mysub_channel";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    channelId, "MySub TV Service", NotificationManager.IMPORTANCE_LOW);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
        Notification notification = new Notification.Builder(this, channelId)
                .setContentTitle("MySub TV đang hoạt động")
                .setContentText("Đang lắng nghe phụ đề từ PC...")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .build();
        startForeground(1, notification);
    }

    private void setupOverlay() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getMetrics(metrics);
        screenWidth = metrics.widthPixels;

        bgDrawable = new GradientDrawable();
        bgDrawable.setColor(Color.parseColor("#99000000"));
        bgDrawable.setCornerRadius(16f);

        overlayText = new TextView(this);
        overlayText.setTextSize(32);
        overlayText.setTextColor(Color.WHITE);
        overlayText.setBackground(bgDrawable);
        overlayText.setPadding(40, 20, 40, 20);
        overlayText.setGravity(Gravity.CENTER);
        overlayText.setMaxWidth((int) (screenWidth * 0.85));
        overlayText.setShadowLayer(5f, 2f, 2f, Color.BLACK);
        overlayText.setText("MySub TV: Đang tìm PC trong mạng LAN...");

        int layoutType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        windowParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        windowParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        windowParams.y = 70;

       try {
            windowManager.addView(overlayText, windowParams);
        } catch (Throwable ignored) {
        }
        hideRunnable = () -> {
            overlayText.setText("");
            overlayText.setVisibility(View.GONE);
            prevSubLine = "";
        };
    }

    private void applyVoiceForSpeaker(String speaker, String gender) {
        String key = speaker == null ? "" : speaker.trim().toLowerCase();
        if (!key.isEmpty() && speakerVoiceMap.containsKey(key)) {
            Voice locked = speakerVoiceMap.get(key);
            if (locked != null) {
                tts.setVoice(locked);
                return;
            }
        }

        Voice chosen = null;
        if ("male".equals(gender) && !maleVoices.isEmpty()) {
            int idx = (prefMaleIdx > 0) ? ((prefMaleIdx - 1) % maleVoices.size()) : (maleAssignCursor++ % maleVoices.size());
            chosen = maleVoices.get(idx);
        } else if ("female".equals(gender) && !femaleVoices.isEmpty()) {
            int idx = (prefFemaleIdx > 0) ? ((prefFemaleIdx - 1) % femaleVoices.size()) : (femaleAssignCursor++ % femaleVoices.size());
            chosen = femaleVoices.get(idx);
        }

        if (chosen != null) {
            if (!key.isEmpty()) {
                speakerVoiceMap.put(key, chosen);
            }
            tts.setVoice(chosen);
        }
    }

    private void setupTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int res = tts.setLanguage(new Locale("vi", "VN"));
                isTtsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
                if (isTtsReady && tts.getVoices() != null) {
                    maleVoices.clear();
                    femaleVoices.clear();
                    speakerVoiceMap.clear();
                    for (Voice v : tts.getVoices()) {
                        if (v.getLocale() != null && "vi".equalsIgnoreCase(v.getLocale().getLanguage()) && !v.isNetworkConnectionRequired()) {
                            String vName = v.getName().toLowerCase();
                            if (vName.contains("vim") || vName.contains("vid") || vName.contains("male")) {
                                maleVoices.add(v);
                            } else if (vName.contains("gft") || vName.contains("vif") || vName.contains("vie") || vName.contains("vic") || vName.contains("female")) {
                                femaleVoices.add(v);
                            }
                        }
                    }
                    java.util.Collections.sort(maleVoices, (a, b) -> a.getName().compareTo(b.getName()));
                    java.util.Collections.sort(femaleVoices, (a, b) -> a.getName().compareTo(b.getName()));

                    if (maleVoices.isEmpty() && femaleVoices.size() > 1) {
                        maleVoices.add(femaleVoices.remove(femaleVoices.size() - 1));
                    } else if (femaleVoices.isEmpty() && maleVoices.size() > 1) {
                        femaleVoices.add(maleVoices.remove(maleVoices.size() - 1));
                    }
                }
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {}

                    @Override
                    public void onDone(String utteranceId) {
                        int left = pendingSpeechCount.updateAndGet(c -> Math.max(0, c - 1));
                        SpeechItem next = overflowSpeechItem;
                        if (left == 0 && next != null) {
                            overflowSpeechItem = null;
                            applyVoiceForSpeaker(next.speaker, next.gender);
                            tts.setSpeechRate(Math.min(1.85f, next.rate * 1.35f));
                            tts.setPitch(next.pitch);

                            Bundle params = new Bundle();
                            params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, next.volume);
                            pendingSpeechCount.incrementAndGet();
                            tts.speak(next.text, TextToSpeech.QUEUE_ADD, params, "mysub_ovf_" + System.currentTimeMillis());
                        }
                    }

                    @Override
                    public void onError(String utteranceId) {
                        pendingSpeechCount.updateAndGet(c -> Math.max(0, c - 1));
                    }
                });
            }
        });
    }

    private void startUdpListener() {
        new Thread(() -> {
            try {
                udpSocket = new DatagramSocket(8766);
                byte[] buffer = new byte[256];
                while (isRunning) {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    udpSocket.receive(packet);
                    String msg = new String(packet.getData(), 0, packet.getLength()).trim();
                    if ("MYSUB_PC_HERE".equals(msg)) {
                        String detectedIp = packet.getAddress().getHostAddress();
                        if (detectedIp != null && !detectedIp.equals(currentPcIp)) {
                            connectWebSocket(detectedIp);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }).start();
    }

    private synchronized void connectWebSocket(String ip) {
        if (ip.equals(currentPcIp) && webSocket != null) return;
        currentPcIp = ip;
        if (webSocket != null) {
            webSocket.close(1000, "Reconnect");
        }

        Request request = new Request.Builder().url("ws://" + ip + ":8765").build();
        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                updateOverlaySimple("Đã kết nối PC: " + ip, Color.GREEN, 3000);
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                handleJsonMessage(text);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                currentPcIp = "";
                updateOverlaySimple("Mất kết nối PC, đang tìm lại...", Color.RED, 4000);
            }
        });
    }

    private void updateOverlaySimple(String msg, int color, long autoHideMs) {
        mainHandler.post(() -> {
            mainHandler.removeCallbacks(hideRunnable);
            overlayText.setVisibility(View.VISIBLE);
            overlayText.setTextColor(color);
            overlayText.setText(msg);
            if (autoHideMs > 0) mainHandler.postDelayed(hideRunnable, autoHideMs);
        });
    }

    private void handleJsonMessage(String jsonStr) {
        try {
            JSONObject obj = new JSONObject(jsonStr);
            String fullText = obj.optString("text", "").trim();
            String ttsText = obj.optString("tts_text", "").trim();
            String gender = obj.optString("gender", "auto");
            String speaker = obj.optString("speaker", "").trim();
            int mChoice = obj.optInt("male_voice", 0);
            int fChoice = obj.optInt("female_voice", 0);
            float volume = (float) obj.optDouble("volume", 1.0);

            if (mChoice != prefMaleIdx || fChoice != prefFemaleIdx) {
                prefMaleIdx = mChoice;
                prefFemaleIdx = fChoice;
                speakerVoiceMap.clear();
            }

            String colorHex = obj.optString("color", "#FFD700");
            String nameColorHex = obj.optString("name_color", "#00FFFF");
            float size = (float) obj.optDouble("size", 32.0);
            String font = obj.optString("font", "sans-serif");
            boolean isBold = obj.optBoolean("bold", false);
            String bgColorHex = obj.optString("bg_color", "#000000");
            double bgOpacity = obj.optDouble("bg_opacity", 0.6);
            int posY = obj.optInt("pos_y", 70);
            int maxWidthPercent = obj.optInt("max_width", 85);
            double keepTimeSec = obj.optDouble("keep_time", 4.0);

            float rate = (float) obj.optDouble("rate", 1.15);
            float pitch = (float) obj.optDouble("pitch", 1.0);
            boolean shouldTts = obj.optBoolean("tts", true);

            mainHandler.post(() -> {
                mainHandler.removeCallbacks(hideRunnable);

                if (fullText.isEmpty()) {
                    overlayText.setText("");
                    overlayText.setVisibility(View.GONE);
                    prevSubLine = "";
                    overflowSpeechItem = null;
                    return;
                }

                overlayText.setVisibility(View.VISIBLE);
                overlayText.setTextSize(size);
                int style = isBold ? Typeface.BOLD : Typeface.NORMAL;
                overlayText.setTypeface(Typeface.create(font, style));

                int baseBg = parseSafeColor(bgColorHex, Color.BLACK);
                int alpha = (int) Math.max(0, Math.min(255, Math.round(bgOpacity * 255)));
                int finalBg = Color.argb(alpha, Color.red(baseBg), Color.green(baseBg), Color.blue(baseBg));
                bgDrawable.setColor(finalBg);

                int boxHeight = obj.optInt("box_height", 90);
                int targetWidth = (int) (screenWidth * (maxWidthPercent / 100.0));

                overlayText.setWidth(targetWidth);
                overlayText.setMinHeight(boxHeight);
                if (windowParams.y != posY) {
                    windowParams.y = posY;
                    windowManager.updateViewLayout(overlayText, windowParams);
                }

                int mainColor = parseSafeColor(colorHex, Color.YELLOW);
                int nameColor = parseSafeColor(nameColorHex, Color.CYAN);
                long nowMs = System.currentTimeMillis();

                SpannableStringBuilder builder = new SpannableStringBuilder();
                if (!prevSubLine.isEmpty() && !prevSubLine.equals(fullText) && (nowMs - lastSubTimeMs) < 3000) {
                    builder.append(prevSubLine).append("\n");
                    builder.setSpan(new ForegroundColorSpan(Color.parseColor("#B0B0B0")), 0, prevSubLine.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    builder.setSpan(new RelativeSizeSpan(0.85f), 0, prevSubLine.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }

                int startCur = builder.length();
                builder.append(fullText);
                int colonIndex = fullText.indexOf(':');
                if (colonIndex > 0) {
                    builder.setSpan(new ForegroundColorSpan(nameColor), startCur, startCur + colonIndex + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    builder.setSpan(new StyleSpan(Typeface.BOLD), startCur, startCur + colonIndex + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    builder.setSpan(new ForegroundColorSpan(mainColor), startCur + colonIndex + 1, builder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                } else {
                    builder.setSpan(new ForegroundColorSpan(mainColor), startCur, builder.length(), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }

                overlayText.setText(builder);
                prevSubLine = fullText;
                lastSubTimeMs = nowMs;

                long hideDelayMs = (long) Math.max(1500, keepTimeSec * 1000);
                mainHandler.postDelayed(hideRunnable, hideDelayMs);
            });

            if (shouldTts && isTtsReady && !ttsText.isEmpty()) {
                float safeVol = Math.max(0.0f, Math.min(1.0f, volume));
                int queued = pendingSpeechCount.get();

                if (queued >= 2) {
                    overflowSpeechItem = new SpeechItem(ttsText, speaker, gender, rate, pitch, safeVol);
                } else {
                    applyVoiceForSpeaker(speaker, gender);
                    float adaptiveRate = (queued == 1) ? Math.min(1.85f, rate * 1.30f) : rate;
                    tts.setSpeechRate(adaptiveRate);
                    tts.setPitch(pitch);

                    Bundle params = new Bundle();
                    params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, safeVol);
                    pendingSpeechCount.incrementAndGet();
                    tts.speak(ttsText, TextToSpeech.QUEUE_ADD, params, "mysub_" + System.currentTimeMillis());
                }
            }
        } catch (Exception ignored) {
        }
    }

    private int parseSafeColor(String hex, int fallback) {
        try {
            return Color.parseColor(hex);
        } catch (Exception e) {
            return fallback;
        }
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        if (udpSocket != null) udpSocket.close();
        if (webSocket != null) webSocket.close(1000, "Service stopped");
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        if (overlayText != null && windowManager != null) {
            windowManager.removeView(overlayText);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
