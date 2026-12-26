package jp.muse.marvelai;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

public class MainActivity extends Activity {
static int BG = 0xFFFFFFFF, BUBBLE = 0xFFF4F4F4, INK = 0xFF0D0D0D,
MUTED = 0xFF8E8EA0, LINE = 0xFFE5E5E5;
static boolean darkMode = false;
void applyTheme(){
darkMode = prefBool("dark_mode", false);
if(darkMode){ BG = 0xFF121212; BUBBLE = 0xFF2A2A2A; INK = 0xFFF2F2F2;
MUTED = 0xFF9A9AA5; LINE = 0xFF333333; }
else { BG = 0xFFFFFFFF; BUBBLE = 0xFFF4F4F4; INK = 0xFF0D0D0D;
MUTED = 0xFF8E8EA0; LINE = 0xFFE5E5E5; }
}
JSONArray kb;
String[] kbTitleN, kbBodyN;
Map<String,Integer> dfCache = new HashMap<>();
LinearLayout messages;
ScrollView scroll;
boolean stickToBottom = true;
boolean programmaticScroll = false;
EditText input;
JSONArray chats;
FrameLayout frame;
LinearLayout drawer;
View scrim;
long currentChatId = -1;
boolean thinking = false;
volatile boolean cancelled = false;
int providerOverride = 0;
boolean denialRetried = false;
long pendingAskChatId = -2;
volatile boolean[] noThinkingParam = new boolean[4];
volatile String lastAttemptErrors = "";
volatile int lastHttpCode = 0;
volatile java.net.HttpURLConnection activeConn;
// 生成スレッドだけがactiveConnを登録する（補助AI通信を中止ボタンで切らない）
final ThreadLocal<Boolean> genThread = new ThreadLocal<>();
void registerConn(java.net.HttpURLConnection c){ if(Boolean.TRUE.equals(genThread.get())) activeConn = c; }
volatile long genDeadlineMs = 0;
void cancelGeneration(){ cancelled = true; try{ java.net.HttpURLConnection c = activeConn; if(c != null) c.disconnect(); }catch(Throwable ignored){} }
boolean kbLoadFailed = false;
boolean chatsCorrupt = false;
TextView sendBtn;
TextView micBtn;
TextView ttsBtnRef;
LinearLayout lastActionRow;
int lastUsedProvider = 0;
Runnable draftSaver;
Map<Long,TextView> drawerRows = new HashMap<>();
java.util.Set<Long> titleGenIds = java.util.Collections.synchronizedSet(new HashSet<>());

int dp(float v){ if(Float.isNaN(v) || Float.isInfinite(v)) v = 0;
return Math.round(TypedValue.applyDimension(
TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));}
GradientDrawable round(int color, float radiusDp){
GradientDrawable g = new GradientDrawable();
if(radiusDp < 0) radiusDp = 0;
g.setColor(color); g.setCornerRadius(dp(radiusDp)); return g;
}

@Override protected void onCreate(Bundle b){
try{ onCreateInner(b); }
catch(Throwable t){ try{ showCrashScreen(t); }catch(Throwable ignored){} }
}
void showCrashScreen(Throwable t){
LinearLayout root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setBackgroundColor(Color.WHITE);
root.setPadding(dp(24), dp(48), dp(24), dp(24));
TextView tv = new TextView(this);
tv.setTextColor(Color.BLACK);
java.io.StringWriter sw = new java.io.StringWriter();
t.printStackTrace(new java.io.PrintWriter(sw));
tv.setText("起動でエラーが起きた。データリセットで直るか試してね。\n\n" + sw.toString());
tv.setTextSize(13); tv.setTextIsSelectable(true);
ScrollView sv = new ScrollView(this); sv.addView(tv);
root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
Button reset = new Button(this);
reset.setText("データをリセットして再起動");
reset.setOnClickListener(v -> {
new AlertDialog.Builder(this).setTitle("データをリセットしますか？")
.setMessage("チャット・メモリ・設定（APIキー含む）が全部消えます。")
.setPositiveButton("リセット", (d, w) -> {
try{ prefs().edit().clear().apply(); }catch(Throwable ignored){}
try{ chatsFile().delete(); }catch(Throwable ignored){}
try{ memoryFile().delete(); }catch(Throwable ignored){}
recreate(); })
.setNegativeButton("キャンセル", null).show();
});
root.addView(reset);
setContentView(root);
}

void applyWindowBars(){
try{
if(getWindow() == null) return;
getWindow().setStatusBarColor(BG);
getWindow().setNavigationBarColor(BG);
if(android.os.Build.VERSION.SDK_INT >= 30){
android.view.WindowInsetsController wic = null;
try{ wic = getWindow().getInsetsController(); }catch(Throwable ignored){}
if(wic != null) wic.setSystemBarsAppearance(
darkMode ? 0 : android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
| android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
| android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
} else if(getWindow().getDecorView() != null) {
getWindow().getDecorView().setSystemUiVisibility(
darkMode ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
| View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
}
}catch(Throwable ignored){}
}
void onCreateInner(Bundle b){
super.onCreate(b);
try{ applyTheme(); }catch(Throwable ignored){}
try{ loadKb(); }catch(Throwable ignored){ kb = new JSONArray(); kbTitleN = new String[0]; kbBodyN = new String[0]; kbLoadFailed = true; }
try{ loadChats(); if(chatsCorrupt) toast("チャットデータが壊れていたので退避して空で起動したよ"); }catch(Throwable ignored){ chats = new JSONArray(); }
try{ loadMemory(); }catch(Throwable ignored){ memory = new JSONArray(); }
if(kb == null) kb = new JSONArray();
if(chats == null) chats = new JSONArray();
if(memory == null) memory = new JSONArray();

LinearLayout root = new LinearLayout(this);
root.setOrientation(LinearLayout.VERTICAL);
root.setBackgroundColor(BG);
root.setFitsSystemWindows(true);
// Window操作はsetContentView後にapplyWindowBars()で行う（DecorView未生成NPE対策）
if(android.os.Build.VERSION.SDK_INT >= 33){
try{ getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
() -> { if(!handleBack()) finish(); }); }catch(Throwable ignored){}
}

// ヘッダー: ☰ MARVEL AI ＋
LinearLayout header = new LinearLayout(this);
header.setGravity(Gravity.CENTER_VERTICAL);
header.setPadding(dp(8), dp(6), dp(8), dp(6));
TextView menu = iconBtn("☰");
menu.setContentDescription("チャット一覧");
menu.setOnClickListener(v -> showChatList());
TextView title = new TextView(this);
title.setText("MARVEL AI");
title.setTextColor(INK); title.setTextSize(17); title.setTypeface(null, Typeface.BOLD);
title.setGravity(Gravity.CENTER);
title.setOnClickListener(v -> new AlertDialog.Builder(this)
.setTitle("MARVEL AI v" + appVersion())
.setMessage("知識ベース " + kbCount() + "件\n" + kbBreakdown()
+ "\nチャット " + chatsCount() + "件・メモリ " + memoryCount() + "件\n\nMCU / FOX X-MEN / Defenders の3世界を収録。\n"
+ "デアデビル：ボーン・アゲインはDefenders枠。\n"
+ "最新作はアベンジャーズ／ドゥームズデイ（2026年12月18日公開）。")
.setPositiveButton("閉じる", null).show());
title.setOnLongClickListener(v -> {
toast("MARVEL AI v" + appVersion() + " / KB " + kbCount() + "件");
return true; });
TextView newBtn = iconBtn("✎");
newBtn.setContentDescription("新しいチャット");
newBtn.setOnClickListener(v -> newChat());
newBtn.setOnLongClickListener(v -> {
toast("新しいチャット"); return true; });
header.addView(menu);
header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
TextView gearBtn = iconBtn("⚙");
gearBtn.setContentDescription("設定");
gearBtn.setOnClickListener(v -> showApiKeyDialog());
header.addView(gearBtn);
header.addView(newBtn);
root.addView(header);
View divider = new View(this); divider.setBackgroundColor(LINE);
root.addView(divider, new LinearLayout.LayoutParams(-1, dp(0.5f)));

scroll = new ScrollView(this);
// 生成中の自動スクロール追従: ユーザーが上にスクロールしたら止め、最下部に戻ったら再開
scroll.setOnTouchListener((v, ev) -> {
if(ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
programmaticScroll = false;
return false; });
scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
if(programmaticScroll){
if(scrollDistanceToBottom() <= dp(4)) programmaticScroll = false;
return; }
stickToBottom = scrollDistanceToBottom() <= dp(48); });
messages = new LinearLayout(this);
messages.setOrientation(LinearLayout.VERTICAL);
messages.setPadding(dp(16), dp(16), dp(16), dp(16));
scroll.addView(messages);
root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

// 入力バー: ピル型フィールド + 32dp円形送信ボタン
LinearLayout bar = new LinearLayout(this);
bar.setGravity(Gravity.BOTTOM);
bar.setPadding(dp(12), dp(8), dp(12), dp(12));
input = new EditText(this);
String[] hints = {"Marvelについて質問する", "ドゥームズデイの結末は？",
"トニーは生きてる？", "キングピンとデアデビルの関係は？",
"最新作を教えて", "ボーン・アゲインのあらすじ"};
final String defaultHint = hints[(int)(System.currentTimeMillis() / 86400000L) % hints.length];
input.setHint(defaultHint);
input.setTextColor(INK); input.setHintTextColor(MUTED);
input.setTextSize(fontSizePref());
input.setBackground(round(BUBBLE, 24));
input.setPadding(dp(18), dp(12), dp(18), dp(12));
input.setMaxLines(5);
input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
| android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND
| android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
input.setOnEditorActionListener((v, actionId, ev) -> {
if(actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND){
String q = inputText().trim();
if(!q.isEmpty() && !thinking){ input.setText(""); ask(q); }
return true; }
return false; });
TextView mic = new TextView(this); micBtn = mic;
mic.setText("🎤"); mic.setTextSize(18); mic.setGravity(Gravity.CENTER);
mic.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(48)));
mic.setContentDescription("音声入力（長押しで入力を消去）");
mic.setBackground(ripple());
mic.setOnClickListener(v -> {
try{
android.content.Intent i = new android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
i.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, "ja-JP");
startActivityForResult(i, 42);
}catch(Exception e){ toast("音声入力が使えません"); }});
mic.setOnLongClickListener(v -> {
if(input.length() == 0) return false;
input.setText("");
toast("入力を消しました");
return true; });
bar.addView(mic);
bar.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
TextView send = new TextView(this); sendBtn = send;
send.setText("↑"); send.setTextColor(darkMode ? Color.BLACK : Color.WHITE); send.setTextSize(18);
send.setGravity(Gravity.CENTER);
GradientDrawable circle = new GradientDrawable();
circle.setShape(GradientDrawable.OVAL); circle.setColor(INK);
send.setBackground(circle);
LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(44), dp(44));
slp.leftMargin = dp(8); slp.bottomMargin = dp(4);
bar.addView(send, slp);
send.setContentDescription("送信");
send.setOnClickListener(v -> {
if(thinking){ cancelGeneration();
toast("中止します"); return; }
String q = inputText().trim();
if(!q.isEmpty()){ input.setText("");
v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
ask(q);}
});
send.setOnLongClickListener(v -> {
if(thinking){ cancelGeneration(); toast("中止します"); return true; }
android.content.ClipboardManager cm =
(android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
if(cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0){
CharSequence clip = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
if(clip != null && clip.length() > 0){
input.setText(clip); input.setSelection(input.length());
toast("貼り付けました");
return true; } }
return false; });
root.addView(bar);
frame = new FrameLayout(this);
frame.addView(root);
setContentView(frame);
applyWindowBars();
if(kbLoadFailed) toastLong("知識ベースの読み込みに失敗しました");

input.setText(prefString("draft"));
input.setSelection(input.length());
send.setAlpha(inputText().trim().isEmpty() ? 0.35f : 1f);
input.addTextChangedListener(new android.text.TextWatcher(){
public void beforeTextChanged(CharSequence s,int a,int b,int c){}
public void onTextChanged(CharSequence s,int a,int b,int c){
final String draftText = s == null ? "" : s.toString();
if(draftSaver != null) input.removeCallbacks(draftSaver);
draftSaver = () -> prefs()
.edit().putString("draft", draftText).apply();
input.postDelayed(draftSaver, 400);
if(sendBtn != null && !thinking){
boolean empty = s == null || s.toString().trim().isEmpty();
input.setHint(s != null && s.length() > 200 ? (s.length() > 9000
? s.length() + "字（10000字で切れます）" : s.length() + "字") : defaultHint);
sendBtn.setAlpha(empty ? 0.35f : 1f);
((GradientDrawable)sendBtn.getBackground()).setColor(empty ? 0xFFB0B0B0 : INK); }}
public void afterTextChanged(android.text.Editable s){}});
long lastId = prefLong("last_chat_id", -2);
boolean restored = false;
if(lastId > 0){
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(c != null && c.optLong("id") == lastId){ openChat(lastId); restored = true; break; }
}
}
if(!restored){
try{
if(lastId == -1 || chats.length() == 0 || chats.optJSONObject(0) == null) newChat();
else openChat(chats.optJSONObject(0).optLong("id"));
}catch(Throwable ignored){ try{ newChat(); }catch(Throwable ignored2){} }
}
}

@Override protected void onPause(){
super.onPause();
try{ prefs().edit().putString("draft", inputText()).apply(); }catch(Exception ignored){}
}
@Override protected void onDestroy(){
cancelled = true;
try{ java.net.HttpURLConnection c = activeConn; if(c != null) c.disconnect(); }catch(Throwable ignored){}
if(input != null && draftSaver != null) input.removeCallbacks(draftSaver);
try{ if(tts != null){ tts.stop(); tts.shutdown(); } }catch(Exception ignored){}
tts = null;
super.onDestroy(); }
@Override protected void onActivityResult(int req, int res, android.content.Intent data){
super.onActivityResult(req, res, data);
if(req == 44 && res == RESULT_OK && data != null && data.getData() != null){
new Thread(() -> {
try{
OutputStream out = getContentResolver().openOutputStream(data.getData());
if(out == null) throw new Exception("保存先を開けません");
String bak = backupJson(); if(bak == null) throw new Exception("バックアップ生成に失敗");
try(OutputStream os = out){ os.write(bak.getBytes(StandardCharsets.UTF_8)); os.flush(); prefs().edit().putLong("last_backup", System.currentTimeMillis()).apply(); }
runOnUiThread(() -> toast("保存しました"));
}catch(Exception e){
runOnUiThread(() -> toastLong("保存失敗: " + e.getMessage())); }
}).start();
}
if(req == 43 && res == RESULT_OK && data != null && data.getData() != null){
new Thread(() -> {
try{
InputStream in = getContentResolver().openInputStream(data.getData());
if(in == null) throw new Exception("ファイルを開けません");
ByteArrayOutputStream out = new ByteArrayOutputStream();
byte[] buf = new byte[8192]; int n;
try(InputStream is = in){
while((n = is.read(buf)) > 0){ out.write(buf, 0, n);
if(out.size() > 5000000) throw new Exception("データが大きすぎます"); } }
String raw = out.toString("UTF-8");
runOnUiThread(() -> new AlertDialog.Builder(this)
.setTitle("取り込み（現在のチャットとメモリを置き換えます）")
.setPositiveButton("取り込む", (d, w) -> importBackup(raw))
.setNegativeButton("キャンセル", null).show());
}catch(Exception e){
runOnUiThread(() -> toastLong("読み込み失敗: " + e.getMessage())); }
}).start();
}
if(req == 42 && res == RESULT_OK && data != null){
java.util.ArrayList<String> r = data.getStringArrayListExtra(
android.speech.RecognizerIntent.EXTRA_RESULTS);
if(r != null && !r.isEmpty()){
String cur = inputText();
String spoken = r.get(0) == null ? "" : r.get(0).trim();
if(!spoken.isEmpty()){
boolean needsSpace = !cur.isEmpty()
&& !Character.isWhitespace(cur.charAt(cur.length() - 1))
&& "。、！？!?".indexOf(cur.charAt(cur.length() - 1)) < 0
&& "。、！？!?".indexOf(spoken.charAt(0)) < 0;
input.setText(cur + (needsSpace ? " " : "") + spoken); }
input.setSelection(input.length()); restoreIme(true);
if(prefBool("voice_auto_send", false) && !thinking){
String q = inputText().trim();
if(!q.isEmpty()){ input.setText(""); ask(q); }
} }
}
}
android.speech.tts.TextToSpeech tts;
boolean ttsReady = false; boolean ttsIniting = false;
void speak(String text){
if(text == null || text.trim().isEmpty()) return;
if(tts != null && tts.isSpeaking()){
tts.stop();
if(ttsBtnRef != null) ttsBtnRef.setText("🔊 読み上げ");
return;
}
Runnable doSpeak = () -> {
if(tts == null) return;
int lang = tts.setLanguage(java.util.Locale.JAPANESE);
tts.setSpeechRate(ttsSpeedPref() / 10.0f);
if(lang == android.speech.tts.TextToSpeech.LANG_MISSING_DATA
|| lang == android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED){
toastLong("日本語の音声データがありません"); return; }
tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener(){
public void onStart(String id){}
public void onDone(String id){ runOnUiThread(() -> {
if(ttsBtnRef != null && (tts == null || !tts.isSpeaking()))
ttsBtnRef.setText("🔊 読み上げ"); }); }
public void onError(String id){ runOnUiThread(() -> {
if(ttsBtnRef != null) ttsBtnRef.setText("🔊 読み上げ"); }); }
public void onError(String id, int code){ onError(id); }
});
String[] sentences = text.split("(?<=[。！？\\n])");
boolean first = true; int idx = 0;
for(String s : sentences){
if(s == null) continue;
String chunk = s.trim();
while(chunk.length() > 500){
String part = chunk.substring(0, 500); chunk = chunk.substring(500);
tts.speak(part, first ? android.speech.tts.TextToSpeech.QUEUE_FLUSH
: android.speech.tts.TextToSpeech.QUEUE_ADD, null, "marvel" + (idx++));
first = false;
}
if(chunk.isEmpty()) continue;
tts.speak(chunk, first ? android.speech.tts.TextToSpeech.QUEUE_FLUSH
: android.speech.tts.TextToSpeech.QUEUE_ADD, null, "marvel" + (idx++));
first = false;
}
if(ttsBtnRef != null) ttsBtnRef.setText("⏹ 停止");
};
if(ttsIniting) return;
if(!ttsReady){ ttsIniting = true; tts = new android.speech.tts.TextToSpeech(this, s -> {
ttsIniting = false;
if(s == android.speech.tts.TextToSpeech.SUCCESS){ ttsReady = true; doSpeak.run(); }
else { tts = null;
if(ttsBtnRef != null) ttsBtnRef.setText("🔊 読み上げ");
toastLong("読み上げが使えません"); } }); }
else doSpeak.run();
}
android.graphics.drawable.Drawable ripple(){
try{
android.util.TypedValue tv = new android.util.TypedValue();
if(getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
&& tv.resourceId != 0) return getDrawable(tv.resourceId);
}catch(Throwable ignored){}
return round(BUBBLE, 12);
}
boolean copyToClipboard(String label, CharSequence text){
try{
android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
if(cm == null) return false;
cm.setPrimaryClip(android.content.ClipData.newPlainText(label == null ? "marvel" : label, text == null ? "" : text));
return true;
}catch(Exception e){ return false; }
}
String inputText(){ return editText(input); }
String editText(EditText et){
if(et == null || et.getText() == null) return "";
return et.getText().toString();
}
String viewText(TextView tv){
if(tv == null || tv.getText() == null) return "";
return tv.getText().toString();
}
int prefInt(String key, int def){
try{ Object v = prefs().getAll().get(key);
if(v instanceof Number) return ((Number) v).intValue();
if(v instanceof String) return Integer.parseInt(((String) v).trim());
}catch(Throwable ignored){}
return def;
}
long prefLong(String key, long def){
try{ Object v = prefs().getAll().get(key);
if(v instanceof Number) return ((Number) v).longValue();
if(v instanceof String) return Long.parseLong(((String) v).trim());
}catch(Throwable ignored){}
return def;
}
int fontSizePref(){
int fs = prefInt("font_size", 16);
if(fs < 10) fs = 10;
if(fs > 30) fs = 30;
return fs;
}
String prefString(android.content.SharedPreferences sp, String key){
if(sp == null || key == null) return "";
try{
Object o = sp.getAll().get(key);
return o == null ? "" : String.valueOf(o);
}catch(Throwable ignored){ return ""; }
}
String prefString(String key){
return prefString(prefs(), key);
}
int ttsSpeedPref(){
int v = prefInt("tts_speed", 10);
if(v < 5) v = 5;
if(v > 15) v = 15;
return v;
}
int providerPref(android.content.SharedPreferences sp){
int v = 0;
try{ Object o = sp == null ? null : sp.getAll().get("provider");
if(o instanceof Number) v = ((Number) o).intValue();
else if(o instanceof String) v = Integer.parseInt(((String) o).trim());
}catch(Throwable ignored){}
return v < 0 || v > 3 ? 0 : v;
}
boolean prefBool(String key, boolean def){
if(key == null) return def;
try{ Object o = prefs().getAll().get(key);
if(o instanceof Boolean) return (Boolean) o;
if(o instanceof String) return Boolean.parseBoolean((String) o);
if(o instanceof Number) return ((Number) o).intValue() != 0;
}catch(Throwable ignored){}
return def;
}
android.content.SharedPreferences prefs(){
return getSharedPreferences("marvelai", MODE_PRIVATE);
}
void toast(String msg){
try{ Toast.makeText(this, msg == null ? "" : msg, Toast.LENGTH_SHORT).show(); }catch(Exception ignored){}
}
void toastLong(String msg){
try{ Toast.makeText(this, msg == null ? "" : msg, Toast.LENGTH_LONG).show(); }catch(Exception ignored){}
}
int chatsCount(){ return chats == null ? 0 : chats.length(); }
int memoryCount(){ return memory == null ? 0 : memory.length(); }
int kbCount(){ return kb == null ? 0 : kb.length(); }
void shareText(String type, String text, String chooserTitle){
if(text == null) text = "";
// Binder上限で共有が無言失敗しないよう、大きすぎるものは案内/切り詰め
if(text.length() > 200000){
if("application/json".equals(type)){
toastLong("データが大きいので「バックアップをファイルに保存」を使ってね");
return; }
text = "（長いので後半だけ共有）\n" + text.substring(text.length() - 200000);
}
try{
android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
send.setType(type == null || type.isEmpty() ? "text/plain" : type);
send.putExtra(android.content.Intent.EXTRA_TEXT, text == null ? "" : text);
startActivity(android.content.Intent.createChooser(send, chooserTitle == null ? "共有" : chooserTitle));
}catch(Exception e){ toast("共有が使えません"); }
}
int scrollDistanceToBottom(){
if(scroll == null || messages == null) return 0;
return messages.getHeight() - (scroll.getScrollY() + scroll.getHeight());
}
void scrollToBottom(){ scrollToBottom(false); }
void scrollToBottom(boolean force){
if(!force && !stickToBottom) return;
if(force) stickToBottom = true;
final ScrollView sc = scroll;
if(sc != null) sc.post(() -> {
if(!stickToBottom) return;
programmaticScroll = true;
sc.fullScroll(View.FOCUS_DOWN); });
}
void addToMessages(View v){
if(messages != null && v != null && v.getParent() == null) messages.addView(v);
}
void removeFromMessages(View v){
if(messages != null && v != null && v.getParent() == messages) messages.removeView(v);
}
void removeFromFrame(View v){
if(frame != null && v != null) frame.removeView(v);
}
int parseProvider(String v, int def){
try{ int n = Integer.parseInt(v == null ? "" : v.trim());
return n >= 1 && n <= 3 ? n : def; }catch(Exception e){ return def; }
}
TextView iconBtn(String s){
TextView tv = new TextView(this);
tv.setText(s == null ? "" : s); tv.setTextColor(INK); tv.setTextSize(20);
tv.setGravity(Gravity.CENTER);
tv.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
tv.setBackground(ripple());
return tv;
}

// ---------- チャット保存 ----------
File chatsFile(){ return new File(getFilesDir(), "chats.json");}
long lastSaveErrorToast = 0;
boolean writeAtomic(File f, String data){
if(f == null) return false;
if(data == null) data = "";
try{
File parent = f.getParentFile();
if(parent == null) parent = getFilesDir();
File tmp = new File(parent, f.getName() + ".tmp");
try(FileOutputStream o = new FileOutputStream(tmp)){
o.write(data.getBytes(StandardCharsets.UTF_8)); o.flush(); o.getFD().sync(); }
if(!tmp.renameTo(f)){
try(FileOutputStream o2 = new FileOutputStream(f)){
o2.write(data.getBytes(StandardCharsets.UTF_8)); o2.flush(); o2.getFD().sync(); }
tmp.delete(); }
return true;
}catch(Exception e){ return false; }
}
void saveOrWarn(File f, String data, String label){
final String warnLabel = label == null ? "データ" : label;
if(!writeAtomic(f, data)){
long now = System.currentTimeMillis();
if(now - lastSaveErrorToast > 30000){
lastSaveErrorToast = now;
runOnUiThread(() -> toastLong(warnLabel + "の保存に失敗しました（空き容量を確認してね）"));
}
}
}
void backupCorrupt(File f){
try{
if(f == null || !f.exists()) return;
File parent = f.getParentFile();
if(parent == null) parent = getFilesDir();
f.renameTo(new File(parent, f.getName() + ".corrupt-" + System.currentTimeMillis()));
}catch(Exception ignored){}
}
void loadChats(){
try{
File f = chatsFile();
if(f.exists()){
ByteArrayOutputStream out = new ByteArrayOutputStream();
try(FileInputStream in = new FileInputStream(f)){
byte[] buf = new byte[8192]; int n;
while((n = in.read(buf)) > 0){ out.write(buf, 0, n);
if(out.size() > 50000000) throw new Exception("chats too large"); } }
chats = sanitizeChats(new JSONArray(out.toString("UTF-8")));
return;
}
}catch(Exception e){ chatsCorrupt = true; backupCorrupt(chatsFile()); }
chats = new JSONArray();
}
void saveChats(){ if(chats == null) chats = new JSONArray();
// 肥大化で次回起動時に読めなくなる前に、古い非ピン留めチャットから落とす
while(chats.length() > 1 && chats.toString().length() > 9000000){
int drop = -1;
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(c != null && !c.optBoolean("pinned") && c.optLong("id") != currentChatId){ drop = i; break; } }
if(drop < 0) break;
chats.remove(drop);
}
saveOrWarn(chatsFile(), chats.toString(), "チャット"); }
// ネット検索ソースの保存形式を整える（http/httpsのURLがあるものだけ、最大6件）
JSONArray sanitizeSources(JSONArray raw){
JSONArray out = new JSONArray();
if(raw == null) return out;
try{
java.util.Set<String> seen = new java.util.HashSet<>();
for(int i = 0; i < raw.length() && out.length() < 6; i++){
JSONObject src = raw.optJSONObject(i);
if(src == null) continue;
String title = src.optString("title").trim();
String url = src.optString("url").trim();
String snippet = src.optString("snippet").trim();
if(title.isEmpty() || url.isEmpty() || url.length() > 2000) continue;
String low = url.toLowerCase();
if(!low.startsWith("https://") && !low.startsWith("http://")) continue;
if(!seen.add(url)) continue;
if(title.length() > 200) title = title.substring(0, 200);
if(snippet.length() > 300) snippet = snippet.substring(0, 300);
out.put(new JSONObject().put("title", title).put("snippet", snippet).put("url", url));
}
}catch(Exception ignored){}
return out;
}
JSONArray sanitizeChats(JSONArray raw){
JSONArray valid = new JSONArray();
if(raw == null) return valid;
java.util.Set<Long> seen = new java.util.HashSet<>();
try{
for(int pass = 0; pass < 2; pass++)
for(int i = 0; i < raw.length() && valid.length() < 500; i++){
JSONObject pc = raw.optJSONObject(i);
if(pc == null || (pass == 0) != pc.optBoolean("pinned")) continue;
JSONObject c = raw.optJSONObject(i);
if(c == null) continue;
long cid = c.optLong("id");
if(cid <= 0 || seen.contains(cid)){
cid = System.currentTimeMillis() + i;
while(seen.contains(cid)) cid++;
}
seen.add(cid);
JSONObject clean = new JSONObject();
clean.put("id", cid);
String title = c.optString("title", "チャット").trim();
clean.put("title", title.isEmpty() ? "チャット"
: title.length() > 80 ? title.substring(0, 80) : title);
clean.put("pinned", c.optBoolean("pinned"));
clean.put("title_manual", c.optBoolean("title_manual"));
clean.put("title_auto", c.optBoolean("title_auto"));
clean.put("title_generated", c.optBoolean("title_generated"));
clean.put("title_retry_after", Math.max(0, c.optLong("title_retry_after", 0)));
JSONArray ms = c.optJSONArray("messages");
JSONArray cleanMs = new JSONArray();
if(ms != null) for(int j = Math.max(0, ms.length() - 1000); j < ms.length() && cleanMs.length() < 1000; j++){
JSONObject m = ms.optJSONObject(j);
if(m == null) continue;
String role = m.optString("role");
String text = m.optString("text");
if(!"user".equals(role) && !"assistant".equals(role) || text.isEmpty()) continue;
JSONObject cm = new JSONObject();
cm.put("role", role);
cm.put("text", text.length() > 20000 ? text.substring(0, 20000) : text);
cm.put("ts", Math.min(System.currentTimeMillis() + 86400000L, Math.max(0, m.optLong("ts"))));
int prov = m.optInt("provider");
cm.put("provider", prov >= 1 && prov <= 3 ? prov : 0);
JSONArray srcs = sanitizeSources(m.optJSONArray("sources"));
if("assistant".equals(role) && srcs.length() > 0) cm.put("sources", srcs);
cleanMs.put(cm);
}
clean.put("messages", cleanMs);
valid.put(clean);
}
}catch(Exception ignored){}
return valid;
}
JSONArray sanitizeMemory(JSONArray raw){
JSONArray valid = new JSONArray();
if(raw == null) return valid;
java.util.Set<String> seen = new java.util.HashSet<>();
for(int i = 0; i < raw.length() && valid.length() < 100; i++){
String mv = raw.optString(i).trim();
if(mv.length() > 500) mv = mv.substring(0, 500);
if(!mv.isEmpty() && seen.add(norm(mv))) valid.put(mv);
}
return valid;
}
JSONObject currentChat(){
if(chats == null) chats = new JSONArray();
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(c!= null && c.optLong("id") == currentChatId) return c;
}
return null;
}
void newChat(){
lastActionRow = null;
currentChatId = -1;
prefs().edit()
.putLong("last_chat_id", -1).apply();
if(messages == null) return;
messages.removeAllViews();
TextView hello = new TextView(this);
hello.setText("何について話す？");
hello.setTextColor(INK); hello.setTextSize(22); hello.setTypeface(null, Typeface.BOLD);
hello.setPadding(dp(4), dp(24), dp(4), dp(16));
messages.addView(hello);
String[][] exampleSets = {
{"ドゥームズデイの結末を教えて", "ドゥームの目的は？", "ソーはどうなった？",
"バトルワールドって何？", "デアデビルの能力は？", "ウルヴァリンの過去を教えて"},
{"トニーは生きてる？", "スティーブの息子はどうなった？", "サイクロップスの最期は？",
"キングピンとデアデビルの関係は？", "マグニートーの能力は？", "最新作を教えて"},
{"ボーン・アゲインのあらすじ", "ロキ シーズン2の結末は？", "サノスの目的は？",
"ジェシカ・ジョーンズの能力は？", "X-MENの映画は何本ある？", "シークレット・ウォーズは公開された？"},
{"デップーとウルビーの関係は？", "アベンジャーズのメンバーは？", "インフィニティ・ストーンは何個？",
"パニッシャーの過去を教えて", "ムジョルニアを持てるのは誰？", "ヤミノテって何？"}};
if(input != null) input.requestFocus();
String[] examples = exampleSets[(int)(System.currentTimeMillis() / 86400000L) % exampleSets.length];
for(String ex : examples){
TextView chip = new TextView(this);
chip.setText(ex); chip.setTextColor(INK); chip.setTextSize(15);
chip.setBackground(round(BUBBLE, 20));
chip.setPadding(dp(16), dp(12), dp(16), dp(12)); chip.setMinHeight(dp(48)); chip.setGravity(Gravity.CENTER_VERTICAL);
LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
clp.bottomMargin = dp(10);
chip.setContentDescription("質問例: " + ex);
chip.setOnClickListener(v -> { if(thinking)
toast("生成中だよ"); else ask(ex); });
messages.addView(chip, clp);
}
}
void openChat(long id){
lastActionRow = null;
currentChatId = id;
prefs().edit()
.putLong("last_chat_id", id).apply();
if(messages != null) messages.removeAllViews();
JSONObject c = currentChat();
if(c == null) return;
JSONArray ms = c.optJSONArray("messages");
if(ms != null && ms.length() > 100){
final int[] shownFrom = {ms.length() - 100};
TextView olderBtn = new TextView(this);
olderBtn.setText("以前のメッセージを表示（あと" + shownFrom[0] + "件）");
olderBtn.setTextColor(MUTED); olderBtn.setTextSize(14);
olderBtn.setGravity(Gravity.CENTER);
olderBtn.setPadding(dp(8), dp(12), dp(8), dp(12));
olderBtn.setBackground(ripple());
olderBtn.setOnClickListener(v -> {
JSONObject cc = chatById(id);
JSONArray mms = cc == null ? null : cc.optJSONArray("messages");
if(mms == null || shownFrom[0] <= 0){ removeFromMessages(olderBtn); return; }
int from = Math.max(0, shownFrom[0] - 100);
int insertIdx = messages.indexOfChild(olderBtn) + 1;
int beforeH = messages.getHeight();
for(int i = from; i < shownFrom[0] && i < mms.length(); i++){
JSONObject m = mms.optJSONObject(i);
if(m == null) continue;
try{ TextView b = bubble(m.optString("text"), "user".equals(m.optString("role")), false, m.optLong("ts"), m.optInt("provider"));
removeFromMessages(b); messages.addView(b, insertIdx++);
if(!"user".equals(m.optString("role"))){
View sv2 = addSourceView(b, m.optJSONArray("sources"));
if(sv2 != null){ removeFromMessages(sv2); messages.addView(sv2, insertIdx++); } } }
catch(Throwable ignored){}
}
shownFrom[0] = from;
if(from <= 0) removeFromMessages(olderBtn);
else olderBtn.setText("以前のメッセージを表示（あと" + from + "件）");
// 読み位置が跳ばないよう、増えた高さ分だけスクロールを戻す
if(scroll != null) scroll.post(() -> {
int delta = messages.getHeight() - beforeH;
if(delta > 0) scroll.scrollBy(0, delta); });
});
messages.addView(olderBtn);
}
if(ms!= null) for(int i = Math.max(0, ms.length() - 100); i < ms.length(); i++){
JSONObject m = ms.optJSONObject(i);
if(m == null) continue;
try{ TextView b = bubble(m.optString("text"), "user".equals(m.optString("role")), false, m.optLong("ts"), m.optInt("provider"));
if(!"user".equals(m.optString("role"))) addSourceView(b, m.optJSONArray("sources")); }
catch(Throwable ignored){}
}
scrollToBottom(true);
maybeGenerateTitle(id);
}
void appendMessage(String role, String text){ appendMessage(role, text, null); }
void appendMessage(String role, String text, JSONArray sources){
if(role == null) role = "assistant";
if(text == null) text = "";
JSONObject c = currentChat();
try{
if(c == null){
c = new JSONObject();
currentChatId = System.currentTimeMillis();
boolean idTaken = true;
while(idTaken){
idTaken = false;
for(int i = 0; chats != null && i < chats.length(); i++){
JSONObject oc = chats.optJSONObject(i);
if(oc != null && oc.optLong("id") == currentChatId){ idTaken = true; break; }
}
if(idTaken) currentChatId++;
}
prefs().edit()
.putLong("last_chat_id", currentChatId).apply();
c.put("id", currentChatId);
c.put("title", !"user".equals(role) || text.trim().isEmpty() ? "チャット"
: fallbackTitleFromText(text));
c.put("title_manual", false);
c.put("title_auto", true);
c.put("title_generated", false);
c.put("messages", new JSONArray());
JSONArray next = new JSONArray();
next.put(c);
for(int i = 0; i < chats.length(); i++) next.put(chats.get(i));
chats = next;
}
JSONArray cms = c.optJSONArray("messages");
if(cms == null){ cms = new JSONArray(); c.put("messages", cms); }
JSONObject msg = new JSONObject().put("role", role).put("text", text)
.put("ts", System.currentTimeMillis())
.put("provider", "assistant".equals(role) && lastUsedProvider >= 1 && lastUsedProvider <= 3 ? lastUsedProvider : 0);
JSONArray srcs = sanitizeSources(sources);
if("assistant".equals(role) && srcs.length() > 0) msg.put("sources", srcs);
cms.put(msg);
while(cms.length() > 1000) cms.remove(0);
JSONArray reordered = new JSONArray(); reordered.put(c);
for(int i = 0; i < chats.length(); i++)
if(chats.optJSONObject(i) != c) reordered.put(chats.optJSONObject(i));
chats = reordered;
// チャット数が増えすぎたら古い未ピン留めから落とす（保存ファイル肥大防止）
while(chats.length() > 500){
boolean removed = false;
for(int i = chats.length() - 1; i >= 0; i--){
JSONObject old = chats.optJSONObject(i);
if(old != null && !old.optBoolean("pinned") && old.optLong("id") != currentChatId){
JSONArray trimmed = new JSONArray();
for(int j = 0; j < chats.length(); j++) if(j != i) trimmed.put(chats.optJSONObject(j));
chats = trimmed; removed = true; break;
}
}
if(!removed) break;
}
}catch(Exception ignored){}
saveChats();
}
void appendMessageTo(long chatId, String role, String text){ appendMessageTo(chatId, role, text, null); }
void appendMessageTo(long chatId, String role, String text, JSONArray sources){
if(role == null) role = "assistant";
if(text == null) text = "";
if(chatId == currentChatId){ appendMessage(role, text, sources); return; }
if(chats == null) return;
for(int i = 0; i < chats.length(); i++){ JSONObject c = chats.optJSONObject(i);
if(c != null && c.optLong("id") == chatId){
try{ JSONArray cms2 = c.optJSONArray("messages");
if(cms2 == null){ cms2 = new JSONArray(); c.put("messages", cms2); }
JSONObject msg2 = new JSONObject().put("role", role).put("text", text)
.put("ts", System.currentTimeMillis())
.put("provider", "assistant".equals(role) && lastUsedProvider >= 1 && lastUsedProvider <= 3 ? lastUsedProvider : 0);
JSONArray srcs2 = sanitizeSources(sources);
if("assistant".equals(role) && srcs2.length() > 0) msg2.put("sources", srcs2);
cms2.put(msg2);
while(cms2.length() > 1000) cms2.remove(0); }catch(Exception ignored){}
saveChats(); return; } }
}

// ---- チャット自動タイトル ----
// 手動で付けたタイトル（title_manual）は上書きしない。
// 旧データはフラグが無いので、最初の質問の切り取りと一致しないタイトルは
// 手動命名とみなして守る。
String fallbackTitleFromText(String text){
if(text == null) return "チャット";
String t = text.replaceAll("\\s+", " ").trim();
String[] suffixes = {"について教えてください", "についておしえて", "について教えて",
"を教えてください", "をおしえて", "を教えて", "について", "とは何ですか",
"とは何", "って何ですか", "って何", "とは", "ですか", "ますか"};
for(String suf : suffixes) if(t.endsWith(suf) && t.length() > suf.length()){
t = t.substring(0, t.length() - suf.length()).trim(); break; }
t = t.replaceAll("[？?。．.！!]+$", "").trim();
if(t.isEmpty()) return "チャット";
if(t.length() > 20) t = t.substring(0, 20).trim();
return t.isEmpty() ? "チャット" : t;
}
String firstUserText(JSONObject c){
JSONArray ms = c == null ? null : c.optJSONArray("messages");
if(ms != null) for(int i = 0; i < ms.length(); i++){
JSONObject m = ms.optJSONObject(i);
if(m != null && "user".equals(m.optString("role"))
&& !m.optString("text").trim().isEmpty()) return m.optString("text");
}
return "";
}
boolean hasExchange(JSONObject c){
JSONArray ms = c == null ? null : c.optJSONArray("messages");
boolean u = false, a = false;
if(ms != null) for(int i = 0; i < ms.length(); i++){
JSONObject m = ms.optJSONObject(i);
if(m == null) continue;
if("user".equals(m.optString("role"))) u = true;
if("assistant".equals(m.optString("role"))) a = true;
}
return u && a;
}
boolean isManualTitle(JSONObject c){
if(c == null) return true;
if(c.optBoolean("title_manual")) return true;
// 旧データ判定: フラグが一切なく、タイトルが最初の質問由来でなければ手動とみなす
if(!c.has("title_manual") && !c.has("title_auto") && !c.has("title_generated")){
String title = c.optString("title", "").trim();
String first = firstUserText(c).trim();
if(title.isEmpty() || "チャット".equals(title)) return false;
String legacy = first.length() > 30 ? first.substring(0, 30) + "…" : first;
return !title.equals(legacy) && !title.equals(first)
&& !title.equals(fallbackTitleFromText(first));
}
return false;
}
boolean needsTitle(JSONObject c){
return c != null && hasExchange(c) && !isManualTitle(c)
&& !c.optBoolean("title_generated")
&& System.currentTimeMillis() >= c.optLong("title_retry_after", 0);
}
boolean hasAnyApiKey(){ return !loadApiKeys().isEmpty(); }
// APIキーは優先順リストで管理（同じプロバイダで複数可）。api_keys_json が正本。
static class ApiKeyEntry{
int provider; String key; String label; String model;
ApiKeyEntry(int provider, String key){ this(provider, key, ""); }
ApiKeyEntry(int provider, String key, String model){
this.provider = provider; this.key = key;
this.model = model == null ? "" : model.trim(); }
}
String builtinModel(int provider){
return provider == 1 ? "openai/gpt-oss-120b"
: provider == 2 ? "openrouter/free" : "gemini-3.5-flash-lite"; }
// プロバイダ既定モデル（設定欄の値。空欄なら組み込み既定）
String providerDefaultModel(int provider){
String m = prefString("model_" + provider).trim();
return m.isEmpty() ? builtinModel(provider) : m; }
// キーごとのモデル優先、未設定ならプロバイダ既定
String resolveModel(ApiKeyEntry e){
if(e != null && e.model != null && !e.model.trim().isEmpty()) return e.model.trim();
return providerDefaultModel(e == null ? 0 : e.provider); }
String maskedKey(String key){
if(key == null || key.length() <= 4) return "••••";
return "••••" + key.substring(key.length() - 4);
}
java.util.List<ApiKeyEntry> loadApiKeys(){
android.content.SharedPreferences sp = prefs();
java.util.List<ApiKeyEntry> out = new ArrayList<>();
if(sp.getAll().containsKey("api_keys_json")){
try{
JSONArray arr = new JSONArray(prefString(sp, "api_keys_json"));
java.util.Set<String> seen = new java.util.HashSet<>();
for(int i = 0; i < arr.length() && out.size() < 20; i++){
JSONObject o = arr.optJSONObject(i);
if(o == null) continue;
int prov = o.optInt("provider");
String key = o.optString("key").trim();
if(prov < 1 || prov > 3 || key.isEmpty()) continue;
if(seen.add(prov + "\n" + key)) out.add(new ApiKeyEntry(prov, key, o.optString("model")));
}
if(!out.isEmpty()){ labelApiKeys(out); return out; }
// 空配列でも旧形式にキーが残っていればそちらを救済する
}catch(Exception ignored){
out.clear();
// 壊れたJSONは上書き前に退避（復旧可能性を残す）
try{ String raw = prefString(sp, "api_keys_json");
if(!raw.isEmpty() && !sp.getAll().containsKey("api_keys_json_corrupt"))
sp.edit().putString("api_keys_json_corrupt", raw).apply(); }catch(Exception ignored2){}
}
}
// 旧形式（api_key_1〜3 / api_key）からの移行: 選択中プロバイダを先頭に、他は番号順
int cur = providerPref(sp);
java.util.List<Integer> order = new ArrayList<>();
if(cur >= 1 && cur <= 3) order.add(cur);
for(int i = 1; i <= 3; i++) if(!order.contains(i)) order.add(i);
for(int prov : order){
String key = prefString(sp, "api_key_" + prov).trim();
if(!key.isEmpty()) out.add(new ApiKeyEntry(prov, key));
}
String legacy = prefString(sp, "api_key").trim();
if(!legacy.isEmpty()){
int prov = cur >= 1 && cur <= 3 ? cur : 1;
boolean dup = false;
for(ApiKeyEntry e : out) if(e.provider == prov && e.key.equals(legacy)) dup = true;
if(!dup){
int insertAt = out.size();
for(int i = 0; i < out.size(); i++) if(out.get(i).provider == prov){ insertAt = i + 1; break; }
out.add(insertAt, new ApiKeyEntry(prov, legacy));
}
}
labelApiKeys(out);
// 読み取りのたびに書き込まない。移行で実際にキーが見つかったときだけ保存する
if(!out.isEmpty()) saveApiKeys(out);
return out;
}
void labelApiKeys(java.util.List<ApiKeyEntry> keys){
int[] total = new int[4];
for(ApiKeyEntry e : keys) if(e.provider >= 1 && e.provider <= 3) total[e.provider]++;
int[] seen = new int[4];
for(ApiKeyEntry e : keys){
seen[e.provider]++;
e.label = providerName(e.provider) + (total[e.provider] > 1 ? "キー" + seen[e.provider] : "");
}
}
void saveApiKeys(java.util.List<ApiKeyEntry> keys){
try{
JSONArray arr = new JSONArray();
String[] first = {"", "", "", ""};
for(ApiKeyEntry e : keys){
arr.put(new JSONObject().put("provider", e.provider).put("key", e.key)
.put("model", e.model == null ? "" : e.model));
if(first[e.provider].isEmpty()) first[e.provider] = e.key;
}
labelApiKeys(keys);
// 旧形式にも同期（ダウングレード時や他箇所の互換用）。旧api_keyは移行済みなので消す
prefs().edit().putString("api_keys_json", arr.toString())
.putString("api_key_1", first[1]).putString("api_key_2", first[2])
.putString("api_key_3", first[3]).remove("api_key").apply();
}catch(Exception ignored){}
}
boolean addApiKey(int provider, String key){ return addApiKey(provider, key, ""); }
boolean addApiKey(int provider, String key, String model){
if(provider < 1 || provider > 3 || key == null) return false;
key = key.trim();
if(key.isEmpty()) return false;
java.util.List<ApiKeyEntry> keys = loadApiKeys();
for(ApiKeyEntry e : keys) if(e.provider == provider && e.key.equals(key)) return false;
if(keys.size() >= 20) return false;
keys.add(new ApiKeyEntry(provider, key, model));
saveApiKeys(keys);
return true;
}
boolean editApiKey(int idx, int provider, String oldKey, String newKey){
java.util.List<ApiKeyEntry> keys = loadApiKeys();
String m = (idx >= 0 && idx < keys.size()) ? keys.get(idx).model : "";
return editApiKey(idx, provider, oldKey, newKey, m);
}
boolean editApiKey(int idx, int provider, String oldKey, String newKey, String newModel){
if(newKey == null) return false;
newKey = newKey.trim();
if(newKey.isEmpty()) return false;
java.util.List<ApiKeyEntry> keys = loadApiKeys();
if(idx < 0 || idx >= keys.size()) return false;
ApiKeyEntry cur = keys.get(idx);
if(cur.provider != provider || !cur.key.equals(oldKey)) return false;
for(int i = 0; i < keys.size(); i++)
if(i != idx && keys.get(i).provider == provider && keys.get(i).key.equals(newKey)) return false;
keys.set(idx, new ApiKeyEntry(provider, newKey, newModel));
saveApiKeys(keys);
return true;
}
int countApiKeys(int provider){
int n = 0;
for(ApiKeyEntry e : loadApiKeys()) if(e.provider == provider) n++;
return n;
}
int firstPriorityProvider(){
java.util.List<ApiKeyEntry> keys = loadApiKeys();
return keys.isEmpty() ? 0 : keys.get(0).provider;
}
// 試行順: primary指定時はそのプロバイダのキーを優先順に先へ、残りは優先順リスト通り
java.util.List<ApiKeyEntry> apiKeyAttempts(int primary){
java.util.List<ApiKeyEntry> keys = loadApiKeys();
if(primary < 1 || primary > 3) return keys;
java.util.List<ApiKeyEntry> out = new ArrayList<>();
for(ApiKeyEntry e : keys) if(e.provider == primary) out.add(e);
for(ApiKeyEntry e : keys) if(e.provider != primary) out.add(e);
return out;
}
String cleanGeneratedTitle(String raw){
if(raw == null) return "";
String t = raw.trim();
int nl = t.indexOf('\n');
if(nl >= 0) t = t.substring(0, nl).trim();
t = t.replaceAll("^[#>*\\-・\\s]+", "")
.replaceAll("^[「『\"'“”]+", "").replaceAll("[」』\"'“”]+$", "")
.replaceAll("[。．.]+$", "").trim();
if(t.length() > 30) t = t.substring(0, 30).trim();
return t;
}
JSONObject chatById(long id){
if(chats == null) return null;
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(c != null && c.optLong("id") == id) return c;
}
return null;
}
void applyChatTitle(long id, String title, boolean aiGenerated){
JSONObject c = chatById(id);
if(c == null || title == null || title.trim().isEmpty()) return;
if(isManualTitle(c)) return;
try{
c.put("title", title.trim());
c.put("title_auto", true);
c.put("title_manual", false);
if(aiGenerated) c.put("title_generated", true);
}catch(Exception ignored){}
saveChats();
TextView row = drawerRows.get(id);
if(row != null){
row.setText((c.optBoolean("pinned") ? "📌 " : "") + c.optString("title", "チャット"));
row.setContentDescription("チャット: " + c.optString("title", "チャット"));
}
}
// AIでタイトル生成。キーなし・失敗時は最初の質問から短く作る。
void maybeGenerateTitle(long id){
JSONObject c = chatById(id);
if(!needsTitle(c)) return;
if(!titleGenIds.add(id)) return;
JSONArray ms = c.optJSONArray("messages");
StringBuilder convo = new StringBuilder();
if(ms != null) for(int i = 0; i < Math.min(6, ms.length()); i++){
JSONObject m = ms.optJSONObject(i);
if(m == null) continue;
String tx = m.optString("text");
if(tx.length() > 300) tx = tx.substring(0, 300);
convo.append("user".equals(m.optString("role")) ? "ユーザー: " : "AI: ")
.append(tx).append("\n");
}
final String convoText = convo.toString();
final String fallback = fallbackTitleFromText(firstUserText(c));
if(!hasAnyApiKey() || providerPref(prefs()) == 0){
titleGenIds.remove(id);
applyChatTitle(id, fallback, false);
return;
}
new Thread(() -> {
String title = "";
try{
int prov = providerPref(prefs());
String prompt = "次の会話の内容を表す短いタイトルを日本語で1つだけ作ってください。"
+ "20文字以内。引用符・句読点・説明は付けず、タイトルだけを答えてください。\n\n"
+ convoText;
String[] r = callAiFallback(prompt, 0, true);
if(r != null && r.length > 0) title = cleanGeneratedTitle(r[0]);
}catch(Exception ignored){}
final String ft = title;
runOnUiThread(() -> {
titleGenIds.remove(id);
if(!ft.isEmpty()) applyChatTitle(id, ft, true);
else { try{ JSONObject cc = chatById(id); if(cc != null) cc.put("title_retry_after", System.currentTimeMillis() + 3600000); }catch(Exception ignored){}
applyChatTitle(id, fallback, false); }
});
}).start();
}
// ドロワー表示時: 未生成タイトルをまとめて生成（順番に処理してAPIを圧迫しない）
void generateMissingTitles(){
if(chats == null) return;
List<Long> ids = new ArrayList<>();
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(needsTitle(c)) ids.add(c.optLong("id"));
}
if(ids.isEmpty()) return;
if(!hasAnyApiKey()){
for(long id : ids) maybeGenerateTitle(id);
return;
}
new Thread(() -> {
for(long id : ids){
final long fid = id;
runOnUiThread(() -> maybeGenerateTitle(fid));
// UI側で登録されるのを待ってから完了を待つ（直列化）
long regStart = System.currentTimeMillis();
while(!titleGenIds.contains(fid)
&& System.currentTimeMillis() - regStart < 2000){
try{ Thread.sleep(50); }catch(Exception ignored){ break; }
}
long waitStart = System.currentTimeMillis();
while(titleGenIds.contains(fid)
&& System.currentTimeMillis() - waitStart < 30000){
try{ Thread.sleep(300); }catch(Exception ignored){ break; }
}
}
}).start();
}
void closeDrawer(){
final View sc = scrim; final LinearLayout dr = drawer;
scrim = null; drawer = null;
if(sc != null) sc.animate().alpha(0f).setDuration(180)
.withEndAction(() -> removeFromFrame(sc)).start();
if(dr != null) dr.animate().translationX(-dr.getWidth()).setDuration(180)
.withEndAction(() -> removeFromFrame(dr)).start();
}
boolean handleBack(){
if(keyEditPanel != null){ closeKeyEditSheet(); return true; }
if(kbPanel != null){ removeFromFrame(kbPanel); kbPanel = null; return true; }
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; return true; }
if(settingsPanel != null){ if(settingsSaveBtn != null) settingsSaveBtn.performClick(); else { removeFromFrame(settingsPanel); settingsPanel = null; } return true; }
if(drawer != null){ closeDrawer(); return true; }
return false;
}
@Override public void onBackPressed(){
if(!handleBack()) super.onBackPressed();
}
void applyFontSize(View v, int fs){
if(v == null) return;
if(fs < 10) fs = 10;
if(fs > 30) fs = 30;
// 本文バブル（行間1.35）だけ対象。見出し・ボタン・出典タブのサイズは壊さない
if(v instanceof TextView && !(v instanceof EditText)
&& Math.abs(((TextView) v).getLineSpacingMultiplier() - 1.35f) < 0.01f)
((TextView) v).setTextSize(fs);
if(v instanceof android.view.ViewGroup){
android.view.ViewGroup vg = (android.view.ViewGroup) v;
for(int i = 0; i < vg.getChildCount(); i++) applyFontSize(vg.getChildAt(i), fs);
}
}
void showChatList(){
if(frame == null) return;
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; return; }
if(settingsPanel != null){ removeFromFrame(settingsPanel); settingsPanel = null; return; }
if(drawer != null){ closeDrawer(); return; }
scrim = new View(this);
scrim.setBackgroundColor(0x66000000);
scrim.setContentDescription("閉じる");
scrim.setOnClickListener(v -> closeDrawer());
frame.addView(scrim, new FrameLayout.LayoutParams(-1, -1));
drawer = new LinearLayout(this);
drawer.setOrientation(LinearLayout.VERTICAL);
drawer.setBackgroundColor(BG);
drawer.setPadding(dp(20), dp(48), dp(20), dp(16));
drawer.setOnClickListener(v -> {});
drawer.setOnTouchListener(new View.OnTouchListener(){
float startX;
public boolean onTouch(View v, android.view.MotionEvent e){
if(e.getAction() == android.view.MotionEvent.ACTION_DOWN) startX = e.getX();
if(e.getAction() == android.view.MotionEvent.ACTION_UP
&& startX - e.getX() > dp(80)) closeDrawer();
return false; }});
TextView head = new TextView(this);
head.setText("MARVEL AI");
head.setTextColor(INK); head.setTextSize(20); head.setTypeface(null, Typeface.BOLD);
drawer.addView(head);
EditText filter = new EditText(this); jaInput(filter);
filter.setHint("チャットを検索");
filter.setTextColor(INK); filter.setHintTextColor(MUTED); filter.setTextSize(15);
filter.setBackground(round(BUBBLE, 20));
filter.setPadding(dp(16), dp(10), dp(16), dp(10));
LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
flp.topMargin = dp(14);
drawer.addView(filter, flp);
ScrollView sv = new ScrollView(this);
LinearLayout list = new LinearLayout(this);
list.setOrientation(LinearLayout.VERTICAL);
list.setPadding(0, dp(12), 0, dp(12));
drawerRows.clear();
if(chats.length() == 0){
TextView empty = new TextView(this);
empty.setText("まだチャットはありません");
empty.setTextColor(MUTED); empty.setTextSize(16);
list.addView(empty);
}
for(int pass = 0; pass < 2; pass++)
for(int i = 0; i < chats.length(); i++){
JSONObject c = chats.optJSONObject(i);
if(c == null) continue;
if((pass == 0) != c.optBoolean("pinned")) continue;
TextView row = new TextView(this);
StringBuilder tagSb = new StringBuilder(c.optString("title", ""));
JSONArray tms = c.optJSONArray("messages");
if(tms != null){ int from = Math.max(0, tms.length() - 3);
for(int j = 0; j < tms.length(); j++){
if(j != 0 && j < from) continue;
JSONObject tm = tms.optJSONObject(j);
if(tm != null){ String tx = tm.optString("text");
tagSb.append(" ").append(tx.length() > 300 ? tx.substring(0, 300) : tx); } } }
row.setTag(norm(tagSb.toString()));
row.setContentDescription("チャット: " + c.optString("title", "チャット"));
row.setText((c.optBoolean("pinned") ? "📌 " : "") + c.optString("title", "チャット"));
row.setTextColor(INK); row.setTextSize(16);
row.setSingleLine(true);
row.setEllipsize(android.text.TextUtils.TruncateAt.END);
row.setGravity(Gravity.CENTER_VERTICAL);
row.setMinHeight(dp(52));
row.setPadding(dp(12), dp(8), dp(12), dp(8));
if(c.optLong("id") == currentChatId) row.setBackground(round(BUBBLE, 14));
drawerRows.put(c.optLong("id"), row);
long id = c.optLong("id");
row.setForeground(ripple());
row.setOnClickListener(v -> { closeDrawer(); openChat(id); });
row.setOnLongClickListener(v -> {
new AlertDialog.Builder(this).setTitle(c.optString("title", "チャット"))
.setItems(new CharSequence[]{"名前を変更", "共有", "Markdownで共有", c.optBoolean("pinned") ? "ピン留め解除" : "ピン留め", "削除"}, (d, which) -> {
if(which == 0){
EditText et = new EditText(this); jaInput(et); et.setText(c.optString("title", ""));
new AlertDialog.Builder(this).setTitle("名前を変更").setView(et)
.setPositiveButton("保存", (d2, w2) -> {
String nt = editText(et).trim();
if(nt.length() > 80) nt = nt.substring(0, 80);
if(nt.isEmpty()){ toast("名前を入力してください"); return; }
try{ c.put("title", nt); c.put("title_manual", true);
c.put("title_auto", false); c.put("title_generated", true); }catch(Exception ignored){}
saveChats(); closeDrawer(); showChatList(); })
.setNegativeButton("キャンセル", null).show();
} else if(which == 1){
StringBuilder sb = new StringBuilder(c.optString("title", "チャット") + "\n\n");
JSONArray ms = c.optJSONArray("messages");
if(ms != null) for(int j = 0; j < ms.length(); j++){
JSONObject m = ms.optJSONObject(j);
if(m == null) continue;
sb.append("user".equals(m.optString("role")) ? "自分: " : "MARVEL AI: ")
.append(m.optString("text")).append("\n\n"); }
shareText("text/plain", sb.toString().trim(), "チャットを共有");
} else if(which == 2){
StringBuilder sb = new StringBuilder("# " + c.optString("title", "チャット") + "\n\n");
JSONArray ms = c.optJSONArray("messages");
if(ms != null) for(int j = 0; j < ms.length(); j++){
JSONObject m = ms.optJSONObject(j);
if(m == null) continue;
sb.append("user".equals(m.optString("role")) ? "## 自分\n\n" : "## MARVEL AI\n\n")
.append(m.optString("text")).append("\n\n"); }
shareText("text/markdown", sb.toString().trim(), "Markdownで共有");
} else if(which == 3){
try{ c.put("pinned", !c.optBoolean("pinned")); }catch(Exception ignored){}
saveChats(); closeDrawer(); showChatList();
} else {
if(thinking){ toast("生成中は削除できません"); return; }
new AlertDialog.Builder(this).setTitle("このチャットを削除しますか？")
.setPositiveButton("削除", (d3, w3) -> {
JSONArray next = new JSONArray();
for(int j = 0; j < chats.length(); j++){
JSONObject cj = chats.optJSONObject(j);
if(cj != null && cj.optLong("id") != id) next.put(cj); }
chats = next; saveChats();
closeDrawer();
if(currentChatId == id) newChat();
showChatList();
}).setNegativeButton("キャンセル", null).show();
}}).show();
return true;
});
list.addView(row);
}
TextView noHit = new TextView(this);
noHit.setText("該当するチャットはありません");
noHit.setTextColor(MUTED); noHit.setTextSize(15);
noHit.setVisibility(View.GONE);
list.addView(noHit);
sv.addView(list);
filter.addTextChangedListener(new android.text.TextWatcher(){
public void beforeTextChanged(CharSequence s,int a,int b,int c){}
public void onTextChanged(CharSequence s,int a,int b,int c){
String f = norm(s == null ? "" : s.toString().trim());
for(int i = 0; i < list.getChildCount(); i++){
View row = list.getChildAt(i);
if(row == noHit) continue;
Object tag = row.getTag();
row.setVisibility(f.isEmpty() || (tag != null && String.valueOf(tag).contains(f))
? View.VISIBLE : View.GONE);
}
boolean anyVisible = false;
for(int i = 0; i < list.getChildCount(); i++)
if(list.getChildAt(i) != noHit && list.getChildAt(i).getTag() != null
&& list.getChildAt(i).getVisibility() == View.VISIBLE) anyVisible = true;
if(f.isEmpty()) anyVisible = true;
noHit.setVisibility(anyVisible ? View.GONE : View.VISIBLE);
}
public void afterTextChanged(android.text.Editable s){}});
LinearLayout subRow = new LinearLayout(this);
subRow.setOrientation(LinearLayout.HORIZONTAL);
subRow.setPadding(0, dp(10), 0, dp(2));
TextView memRow = new TextView(this);
memRow.setText("メモリ");
memRow.setTextColor(MUTED); memRow.setTextSize(15);
memRow.setBackground(round(BUBBLE, 16));
memRow.setPadding(dp(16), dp(10), dp(16), dp(10));
memRow.setMinHeight(dp(48)); memRow.setGravity(Gravity.CENTER);
memRow.setContentDescription("メモリを開く");
memRow.setOnClickListener(v -> { closeDrawer(); showMemory(); });
LinearLayout.LayoutParams memLp = new LinearLayout.LayoutParams(0, -2, 1);
memLp.rightMargin = dp(8);
subRow.addView(memRow, memLp);
TextView kbRow = new TextView(this);
kbRow.setText("知識ベース");
kbRow.setTextColor(MUTED); kbRow.setTextSize(15);
kbRow.setBackground(round(BUBBLE, 16));
kbRow.setPadding(dp(16), dp(10), dp(16), dp(10));
kbRow.setMinHeight(dp(48)); kbRow.setGravity(Gravity.CENTER);
kbRow.setContentDescription("知識ベース検索を開く");
kbRow.setOnClickListener(v -> { closeDrawer(); showKbBrowser(); });
subRow.addView(kbRow, new LinearLayout.LayoutParams(0, -2, 1));
drawer.addView(subRow);
drawer.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
LinearLayout bottom = new LinearLayout(this);
bottom.setGravity(Gravity.CENTER_VERTICAL);
TextView newBtn = new TextView(this);
newBtn.setText("✎  チャット");
newBtn.setTextColor(Color.WHITE); newBtn.setTextSize(16);
newBtn.setGravity(Gravity.CENTER);
newBtn.setBackground(round(0xFF2F6BFF, 28));
newBtn.setPadding(dp(24), dp(14), dp(24), dp(14));
newBtn.setOnClickListener(v -> { closeDrawer(); newChat(); });
bottom.addView(newBtn);
View spacer = new View(this);
bottom.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
TextView gear = iconBtn("⚙");
gear.setOnClickListener(v -> showApiKeyDialog());
bottom.addView(gear);
drawer.addView(bottom);
LinearLayout verRow = new LinearLayout(this);
verRow.setGravity(Gravity.CENTER_VERTICAL);
verRow.setPadding(0, dp(8), 0, 0);
TextView ver = new TextView(this);
ver.setText("v" + appVersion());
ver.setTextColor(MUTED); ver.setTextSize(11);
verRow.addView(ver);
View verSpacer = new View(this);
verRow.addView(verSpacer, new LinearLayout.LayoutParams(0, 1, 1));
if(chats.length() > 0){
TextView clearChats = new TextView(this);
clearChats.setText("全て削除");
clearChats.setTextColor(MUTED); clearChats.setTextSize(12);
clearChats.setPadding(dp(12), dp(8), dp(4), dp(8));
clearChats.setMinHeight(dp(48)); clearChats.setGravity(Gravity.CENTER_VERTICAL);
clearChats.setContentDescription("チャットを全て削除");
clearChats.setOnClickListener(v -> {
if(thinking){ toast("生成中は削除できません"); return; }
new AlertDialog.Builder(this).setTitle("全てのチャットを削除しますか？")
.setMessage(chatsCount() + "件のチャットが消えます。メモリは残ります。")
.setPositiveButton("削除", (d, w) -> {
chats = new JSONArray(); saveChats(); closeDrawer(); newChat();
toast("削除しました"); })
.setNegativeButton("キャンセル", null).show(); });
verRow.addView(clearChats);
}
drawer.addView(verRow);
FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
Math.min(dp(360), (int)(getResources().getDisplayMetrics().widthPixels * 0.82f)), -1);
frame.addView(drawer, lp);
drawer.setTranslationX(-lp.width);
drawer.animate().translationX(0).setDuration(220).start();
scrim.setAlpha(0f);
scrim.animate().alpha(1f).setDuration(220).start();
generateMissingTitles();
}

LinearLayout kbPanel;
void showKbBrowser(){
if(frame == null) return;
if(kbPanel != null){ removeFromFrame(kbPanel); kbPanel = null; return; }
kbPanel = new LinearLayout(this);
kbPanel.setOrientation(LinearLayout.VERTICAL);
kbPanel.setBackgroundColor(BG);
kbPanel.setPadding(dp(20), dp(48), dp(20), dp(20));
kbPanel.setOnClickListener(v -> {});
LinearLayout head = new LinearLayout(this);
head.setGravity(Gravity.CENTER_VERTICAL);
TextView back = iconBtn("‹");
back.setContentDescription("戻る");
back.setOnClickListener(v -> { removeFromFrame(kbPanel); kbPanel = null; });
head.addView(back);
TextView title = new TextView(this);
title.setText("知識ベース（" + kbCount() + "件）");
title.setTextColor(INK); title.setTextSize(22); title.setTypeface(null, Typeface.BOLD);
head.addView(title);
TextView dice = iconBtn("🎲");
dice.setContentDescription("ランダムな記録");
dice.setOnClickListener(v -> {
if(thinking){ toast("生成中だよ"); return; }
if(kb == null || kb.length() == 0) return;
JSONObject r = kb.optJSONObject((int)(Math.random() * kb.length()));
if(r == null) return;
String q = r.optString("title") + "について教えて";
removeFromFrame(kbPanel); kbPanel = null;
ask(q); });
head.addView(dice);
kbPanel.addView(head);
EditText filter = new EditText(this); jaInput(filter);
filter.setHint("キャラ・作品・出来事を検索");
filter.setTextColor(INK); filter.setHintTextColor(MUTED); filter.setTextSize(15);
filter.setBackground(round(BUBBLE, 20));
filter.setPadding(dp(16), dp(10), dp(16), dp(10));
kbPanel.addView(filter);
LinearLayout kindRow = new LinearLayout(this);
kindRow.setOrientation(LinearLayout.HORIZONTAL);
kindRow.setPadding(0, dp(12), 0, dp(4));
HorizontalScrollView kindScroll = new HorizontalScrollView(this);
kindScroll.setHorizontalScrollBarEnabled(false);
kindScroll.addView(kindRow);
kbPanel.addView(kindScroll);
final String[] kindFilter = {""};
final String[] uniFilter = {""};
ScrollView sv = new ScrollView(this);
LinearLayout list = new LinearLayout(this);
list.setOrientation(LinearLayout.VERTICAL);
sv.addView(list);
kbPanel.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
Runnable render = () -> {
list.removeAllViews();
if(kb == null || kbTitleN == null || kbBodyN == null) return;
int kbN = Math.min(kb.length(), Math.min(kbTitleN.length, kbBodyN.length));
String f = norm(editText(filter).trim());
int shown = 0; int total = 0;
java.util.List<Integer> orderIdx = new java.util.ArrayList<>();
for(int pass = 0; pass < 2; pass++)
for(int i = 0; i < kbN; i++){
boolean exact = !f.isEmpty() && f.equals(kbTitleN[i]);
if((pass == 0) != exact) continue;
orderIdx.add(i);
}
for(int oi = 0; oi < orderIdx.size(); oi++){
int i = orderIdx.get(oi);
JSONObject r = kb.optJSONObject(i); if(r == null) continue;
if(!kindFilter[0].isEmpty() && !kindFilter[0].equals(r.optString("kind"))) continue;
if(!uniFilter[0].isEmpty() && !uniFilter[0].equals(r.optString("universe"))) continue;
if(!f.isEmpty() && !(kbTitleN[i] != null && kbTitleN[i].contains(f)) && !(kbBodyN[i] != null && kbBodyN[i].contains(f))) continue;
total++;
if(shown >= 60) continue;
shown++;
TextView row = new TextView(this);
String uni = "mcu".equals(r.optString("universe")) ? "MCU"
: "fox-xmen".equals(r.optString("universe")) ? "FOX X-MEN" : "Defenders";
String kindJa = "character".equals(r.optString("kind")) ? "キャラ"
: "work".equals(r.optString("kind")) ? "作品"
: "event".equals(r.optString("kind")) ? "出来事"
: "relationship".equals(r.optString("kind")) ? "関係"
: "organization".equals(r.optString("kind")) ? "組織" : "アイテム";
String clsJa2 = "FACT".equals(r.optString("classification")) ? "事実"
: "UNKNOWN".equals(r.optString("classification")) ? "不明"
: "EXTERNAL".equals(r.optString("classification")) ? "外部" : "推論/説";
row.setText(r.optString("title") + "\n" + uni + "・" + kindJa + "・" + clsJa2 + "・" + r.optString("source"));
row.setTextColor(INK); row.setTextSize(16);
row.setPadding(0, dp(12), 0, dp(12));
String q = r.optString("title") + "について教えて";
row.setOnClickListener(v -> { if(thinking){
toast("生成中だよ"); return; }
removeFromFrame(kbPanel); kbPanel = null; ask(q); });
row.setOnLongClickListener(v -> {
String cls = r.optString("classification");
String clsJa = "FACT".equals(cls) ? "事実" : "EXTERNAL".equals(cls) ? "外部情報"
: "INFERENCE".equals(cls) ? "推論" : "THEORY".equals(cls) ? "説" : "不明";
new AlertDialog.Builder(this).setTitle(r.optString("title"))
.setMessage(uni + "・" + kindJa + "・" + clsJa + "\n出典: " + r.optString("source")
+ "\n\n" + r.optString("body"))
.setPositiveButton("これについて聞く", (d, w) -> {
if(thinking){ toast("生成中だよ"); return; }
removeFromFrame(kbPanel); kbPanel = null; ask(q); })
.setNeutralButton("コピー", (d, w) -> {
if(copyToClipboard("marvel", r.optString("title") + "\n" + r.optString("body")))
toast("コピーしました"); })
.setNegativeButton("閉じる", null).show();
return true; });
list.addView(row);
}
TextView count = new TextView(this);
count.setText(total + "件中 " + shown + "件表示" + (total > shown ? "（検索で絞り込んでね）" : ""));
count.setTextColor(MUTED); count.setTextSize(12);
count.setPadding(0, dp(8), 0, dp(4));
list.addView(count, 0);
if(shown == 0){
TextView empty = new TextView(this);
empty.setText("見つかりませんでした"); empty.setTextColor(MUTED); empty.setTextSize(15);
empty.setPadding(0, dp(16), 0, dp(12)); list.addView(empty);
TextView clear = new TextView(this);
clear.setText("検索をクリア"); clear.setTextColor(0xFF2F6BFF); clear.setTextSize(15);
clear.setOnClickListener(v -> filter.setText(""));
list.addView(clear);
}};
final Runnable[] pendingRender = {null};
filter.addTextChangedListener(new android.text.TextWatcher(){
public void beforeTextChanged(CharSequence s,int a,int b,int c){}
public void onTextChanged(CharSequence s,int a,int b,int c){
if(pendingRender[0] != null) filter.removeCallbacks(pendingRender[0]);
pendingRender[0] = render;
filter.postDelayed(render, 150); }
public void afterTextChanged(android.text.Editable s){}});
String[][] kinds = {{"全て",""},{"キャラ","character"},{"作品","work"},{"出来事","event"},{"関係","relationship"},{"組織","organization"},{"アイテム","item"}};
java.util.List<TextView> kindChips = new java.util.ArrayList<>();
for(String[] k : kinds){
TextView chip = new TextView(this);
chip.setText(k[0]); chip.setTextSize(13);
chip.setGravity(Gravity.CENTER); chip.setMinHeight(dp(40));
chip.setPadding(dp(14), dp(8), dp(14), dp(8));
LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(-2, -2);
klp.rightMargin = dp(8);
chip.setOnClickListener(v -> { kindFilter[0] = k[1];
for(int ci = 0; ci < kindChips.size(); ci++){
boolean sel = kinds[ci][1].equals(kindFilter[0]);
kindChips.get(ci).setBackground(round(sel ? INK : BUBBLE, 16));
kindChips.get(ci).setTextColor(sel ? BG : INK); }
render.run(); });
kindChips.add(chip);
kindRow.addView(chip, klp);
}
kindChips.get(0).setBackground(round(INK, 16)); kindChips.get(0).setTextColor(BG);
for(int ci = 1; ci < kindChips.size(); ci++){
kindChips.get(ci).setBackground(round(BUBBLE, 16)); kindChips.get(ci).setTextColor(INK); }
LinearLayout uniRow = new LinearLayout(this);
uniRow.setOrientation(LinearLayout.HORIZONTAL);
uniRow.setPadding(0, dp(8), 0, dp(4));
String[][] unis = {{"全世界",""},{"MCU","mcu"},{"FOX","fox-xmen"},{"Defenders","defenders"}};
java.util.List<TextView> uniChips = new java.util.ArrayList<>();
for(String[] u : unis){
TextView chip = new TextView(this);
chip.setText(u[0]); chip.setTextSize(13);
chip.setGravity(Gravity.CENTER); chip.setMinHeight(dp(40));
chip.setPadding(dp(14), dp(8), dp(14), dp(8));
LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-2, -2);
ulp.rightMargin = dp(8);
chip.setOnClickListener(v -> { uniFilter[0] = u[1];
for(int ci = 0; ci < uniChips.size(); ci++){
boolean sel = unis[ci][1].equals(uniFilter[0]);
uniChips.get(ci).setBackground(round(sel ? INK : BUBBLE, 16));
uniChips.get(ci).setTextColor(sel ? BG : INK); }
render.run(); });
uniChips.add(chip);
uniRow.addView(chip, ulp);
}
uniChips.get(0).setBackground(round(INK, 16)); uniChips.get(0).setTextColor(BG);
for(int ci = 1; ci < uniChips.size(); ci++){
uniChips.get(ci).setBackground(round(BUBBLE, 16)); uniChips.get(ci).setTextColor(INK); }
kbPanel.addView(uniRow, kbPanel.indexOfChild(sv));
render.run();
frame.addView(kbPanel, new FrameLayout.LayoutParams(-1, -1));
kbPanel.setTranslationX(getResources().getDisplayMetrics().widthPixels);
kbPanel.animate().translationX(0).setDuration(220).start();
}
LinearLayout memoryPanel;
volatile boolean memoryCompacting = false;
void showMemory(){
if(frame == null) return;
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; return; }
memoryPanel = new LinearLayout(this);
memoryPanel.setOrientation(LinearLayout.VERTICAL);
memoryPanel.setBackgroundColor(BG);
memoryPanel.setPadding(dp(20), dp(48), dp(20), dp(20));
memoryPanel.setOnClickListener(v -> {});
LinearLayout head = new LinearLayout(this);
head.setGravity(Gravity.CENTER_VERTICAL);
TextView back = iconBtn("‹");
back.setContentDescription("戻る");
back.setOnClickListener(v -> { removeFromFrame(memoryPanel); memoryPanel = null; });
head.addView(back);
TextView title = new TextView(this);
title.setText("メモリ（" + memoryCount() + "件）");
title.setTextColor(INK); title.setTextSize(20); title.setTypeface(null, Typeface.BOLD);
head.addView(title);
TextView memShare = iconBtn("⤴");
memShare.setContentDescription("メモリを共有");
memShare.setOnClickListener(v -> {
StringBuilder sb = new StringBuilder("MARVEL AI メモリ\n");
if(memory != null) for(int i = 0; i < memory.length(); i++)
sb.append("・").append(memory.optString(i)).append("\n");
shareText("text/plain", sb.toString().trim(), "メモリを共有"); });
head.addView(memShare);
memoryPanel.addView(head);
TextView note = new TextView(this);
note.setText("会話から自動で覚えたこと（" + memoryCount() + "件）。タップで編集、長押しで削除。増えたら自動で要約・統合します。");
note.setTextColor(MUTED); note.setTextSize(13);
note.setPadding(0, dp(8), 0, dp(12));
memoryPanel.addView(note);
EditText memFilter = new EditText(this); jaInput(memFilter);
memFilter.setHint("メモリを検索");
memFilter.setTextColor(INK); memFilter.setHintTextColor(MUTED); memFilter.setTextSize(15);
memFilter.setBackground(round(BUBBLE, 20));
memFilter.setPadding(dp(16), dp(10), dp(16), dp(10));
memoryPanel.addView(memFilter);
ScrollView sv = new ScrollView(this);
LinearLayout list = new LinearLayout(this);
list.setOrientation(LinearLayout.VERTICAL);
memFilter.addTextChangedListener(new android.text.TextWatcher(){
public void beforeTextChanged(CharSequence s,int a,int b,int c){}
public void onTextChanged(CharSequence s,int a,int b,int c){
String f = norm(s.toString().trim());
boolean anyVisible = false;
for(int i = 0; i < list.getChildCount(); i++){
View row = list.getChildAt(i);
if(row instanceof TextView && !viewText((TextView)row).startsWith("該当するメモリ")){
boolean vis = f.isEmpty() || norm(viewText((TextView)row)).contains(f);
row.setVisibility(vis ? View.VISIBLE : View.GONE);
if(vis) anyVisible = true; } }
for(int i = 0; i < list.getChildCount(); i++){
View row = list.getChildAt(i);
if(row instanceof TextView && viewText((TextView)row).startsWith("該当するメモリ"))
row.setVisibility(anyVisible ? View.GONE : View.VISIBLE); } }
public void afterTextChanged(android.text.Editable s){}});
for(int i = 0; i < memory.length(); i++){
final int idx = i;
final String origMem = memory.optString(i);
TextView row = new TextView(this);
row.setText("・" + memory.optString(i));
row.setTextColor(INK); row.setTextSize(16);
row.setPadding(0, dp(12), 0, dp(12));
row.setOnClickListener(v -> {
EditText et = new EditText(this); jaInput(et);
et.setText(memory.optString(idx));
new AlertDialog.Builder(this).setTitle("メモリを編集").setView(et)
.setPositiveButton("保存", (d, w) -> {
String mv = editText(et).trim();
if(mv.length() > 500) mv = mv.substring(0, 500);
if(mv.isEmpty()){ toast("メモリを入力してください"); return; }
// 表示中に自動メモリ等で並びが変わっても、元の文で対象を特定する
int curIdx = -1;
for(int mi = 0; mi < memory.length(); mi++)
if(origMem.equals(memory.optString(mi))){ curIdx = mi; break; }
if(curIdx < 0){ toast("メモリが変わったので開き直して"); return; }
boolean dup = false;
for(int mi = 0; mi < memory.length(); mi++)
if(mi != curIdx && norm(memory.optString(mi)).equals(norm(mv))) dup = true;
if(dup){ toast("同じメモリがすでにあります"); return; }
try{ memory.put(curIdx, mv); }catch(Exception ignored){}
saveMemory();
removeFromFrame(memoryPanel); memoryPanel = null; showMemory();
})
.setNegativeButton("キャンセル", null).show();
});
row.setOnLongClickListener(v -> {
new AlertDialog.Builder(this).setTitle("このメモリを削除しますか？")
.setPositiveButton("削除", (d, w) -> {
int curIdx = -1;
for(int mi = 0; mi < memory.length(); mi++)
if(origMem.equals(memory.optString(mi))){ curIdx = mi; break; }
if(curIdx < 0){ toast("メモリが変わったので開き直して"); return; }
memory.remove(curIdx); saveMemory();
removeFromFrame(memoryPanel); memoryPanel = null; showMemory();
})
.setNegativeButton("キャンセル", null).show();
return true;
});
list.addView(row);
}
TextView memNoHit = new TextView(this);
memNoHit.setText("該当するメモリはありません");
memNoHit.setTextColor(MUTED); memNoHit.setTextSize(15);
memNoHit.setVisibility(memory.length() == 0 ? View.VISIBLE : View.GONE);
list.addView(memNoHit);
sv.addView(list);
memoryPanel.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
LinearLayout addBar = new LinearLayout(this);
addBar.setGravity(Gravity.CENTER_VERTICAL);
EditText addEt = new EditText(this); jaInput(addEt);
addEt.setHint("覚えてほしいことを書く");
addEt.setTextColor(INK); addEt.setHintTextColor(MUTED); addEt.setTextSize(15);
addEt.setBackground(round(BUBBLE, 20));
addEt.setPadding(dp(16), dp(12), dp(16), dp(12));
addBar.addView(addEt, new LinearLayout.LayoutParams(0, -2, 1));
TextView addBtn = new TextView(this);
addBtn.setText("追加");
addBtn.setTextColor(BG); addBtn.setTextSize(15);
addBtn.setGravity(Gravity.CENTER);
addBtn.setBackground(round(INK, 20));
addBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
alp.leftMargin = dp(8);
addBtn.setOnClickListener(v -> {
if(editText(addEt).trim().isEmpty()){
toast("入力してください"); return; }
if(!addMemory(editText(addEt)))
toast("すでに覚えています");
removeFromFrame(memoryPanel); memoryPanel = null; showMemory();
});
addEt.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
| android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
addEt.setOnEditorActionListener((v, actionId, ev) -> {
if(actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE){
addBtn.performClick(); return true; }
return false; });
addBar.addView(addBtn, alp);
memoryPanel.addView(addBar);
TextView compactBtn = new TextView(this);
compactBtn.setText(memoryCompacting ? "要約して整理中…" : "要約して整理する");
compactBtn.setTextColor(INK); compactBtn.setTextSize(15);
compactBtn.setGravity(Gravity.CENTER);
compactBtn.setBackground(round(BUBBLE, 20));
compactBtn.setPadding(dp(20), dp(12), dp(20), dp(12));
LinearLayout.LayoutParams compactLp = new LinearLayout.LayoutParams(-1, -2);
compactLp.topMargin = dp(12);
compactBtn.setContentDescription("メモリを要約して整理する");
compactBtn.setOnClickListener(v -> confirmCompactMemory());
memoryPanel.addView(compactBtn, compactLp);
TextView clearAll = new TextView(this);
clearAll.setText("メモリを全て消す");
clearAll.setTextColor(0xFFD93025); clearAll.setTextSize(14);
clearAll.setGravity(Gravity.CENTER);
clearAll.setPadding(0, dp(16), 0, dp(4));
clearAll.setOnClickListener(v -> {
new AlertDialog.Builder(this).setTitle("メモリを全て消しますか？")
.setPositiveButton("消す", (d, w) -> {
memory = new JSONArray(); saveMemory();
removeFromFrame(memoryPanel); memoryPanel = null; showMemory(); })
.setNegativeButton("キャンセル", null).show(); });
memoryPanel.addView(clearAll);
frame.addView(memoryPanel, new FrameLayout.LayoutParams(-1, -1));
memoryPanel.setTranslationX(getResources().getDisplayMetrics().widthPixels);
memoryPanel.animate().translationX(0).setDuration(220).start();
}
LinearLayout settingsPanel;
TextView settingsSaveBtn;
JSONArray memory;
File memoryFile(){ return new File(getFilesDir(), "memory.json"); }
void loadMemory(){
try{
File f = memoryFile();
if(f.exists()){
ByteArrayOutputStream out = new ByteArrayOutputStream();
try(FileInputStream in = new FileInputStream(f)){
byte[] buf = new byte[8192]; int n;
while((n = in.read(buf)) > 0){ out.write(buf, 0, n);
if(out.size() > 1000000) throw new Exception("memory too large"); } }
memory = sanitizeMemory(new JSONArray(out.toString("UTF-8")));
return;
}
}catch(Exception e){ backupCorrupt(memoryFile()); }
memory = new JSONArray();
}
void saveMemory(){ if(memory == null) memory = new JSONArray(); saveOrWarn(memoryFile(), memory.toString(), "メモリ"); }
String memoryText(){
if(memory == null || memory.length() == 0) return "";
// 要約メモリを優先し、残りは新しい順に予算内へ入れる（古い順だと最新が切れるため）
java.util.List<String> picked = new ArrayList<>();
int budget = 2500;
for(int i = 0; i < memory.length(); i++){
String m = memory.optString(i);
if(isSummaryMemory(m) && m.length() + 3 <= budget){ picked.add(m); budget -= m.length() + 3; } }
java.util.List<String> recent = new ArrayList<>();
for(int i = memory.length() - 1; i >= 0 && recent.size() < 50; i--){
String m = memory.optString(i);
if(isSummaryMemory(m)) continue;
if(m.length() + 3 > budget) continue;
recent.add(0, m); budget -= m.length() + 3; }
picked.addAll(recent);
if(picked.isEmpty()) return "";
StringBuilder sb = new StringBuilder("〈メモリ（過去の会話から覚えたこと。まずこれを参照する）〉\n");
for(String m : picked) sb.append("- ").append(m).append("\n");
sb.append("〈メモリ終わり〉\n");
return sb.toString();
}
boolean isSummaryMemory(String m){
return m != null && m.trim().startsWith("【要約】");
}
java.util.Set<String> memoryBigrams(String text){
java.util.Set<String> out = new java.util.HashSet<>();
String n = norm(text == null ? "" : text.replace("【要約】", ""));
for(int i = 0; i + 2 <= n.length(); i++) out.add(n.substring(i, i + 2));
return out;
}
double memorySimilarity(String a, String b){
java.util.Set<String> x = memoryBigrams(a), y = memoryBigrams(b);
if(x.isEmpty() || y.isEmpty()) return 0;
int inter = 0;
for(String g : x) if(y.contains(g)) inter++;
return (double) inter / Math.min(x.size(), y.size());
}
// APIなしでできる整理: 完全一致・包含・酷似（類似度0.78以上）を新しい方へ統合
int dedupeMemoryLocal(){
if(memory == null || memory.length() < 2) return 0;
java.util.List<String> kept = new ArrayList<>();
int removed = 0;
for(int i = memory.length() - 1; i >= 0; i--){
String m = memory.optString(i).trim();
if(m.isEmpty()){ removed++; continue; }
boolean dup = false;
for(int j = 0; j < kept.size(); j++){
String k = kept.get(j);
String nm = norm(m.replace("【要約】", "")), nk = norm(k.replace("【要約】", ""));
if(nm.equals(nk) || (nm.length() > 8 && nk.contains(nm))
|| (nk.length() > 8 && nm.contains(nk))
|| memorySimilarity(m, k) >= 0.78){
dup = true;
// 新しい短いメモリで古い詳しいメモリを消さない: 長い方を残す
if(nm.length() > nk.length()) kept.set(j, m);
break; } }
if(dup) removed++; else kept.add(0, m);
}
if(removed > 0){
JSONArray next = new JSONArray();
for(String m : kept) next.put(m);
memory = next; saveMemory();
}
return removed;
}
void confirmCompactMemory(){
if(memoryCompacting){ toast("要約して整理中だよ"); return; }
if(memoryCount() < 8){
int removed = dedupeMemoryLocal();
toast(removed > 0 ? "重複" + removed + "件を統合したよ" : "まだ要約するほど溜まってないよ");
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; showMemory(); }
return;
}
if(!hasAnyApiKey()){
int removed = dedupeMemoryLocal();
toastLong("重複" + removed + "件を統合したよ。AI要約にはAPIキー設定が必要");
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; showMemory(); }
return;
}
new AlertDialog.Builder(this).setTitle("メモリを要約して整理しますか？")
.setMessage(memoryCount() + "件のメモリを、好み・観た作品・意見・約束を残したまま"
+ "似たもの同士まとめて短くします。元の細かいメモリは要約に置き換わります。")
.setPositiveButton("要約する", (d, w) -> compactMemory(true))
.setNegativeButton("キャンセル", null).show();
}
// 自動圧縮: 50件以上かつ前回から12時間以上空いたときだけ、古い分を要約（API節約）
void maybeAutoCompactMemory(){
if(memoryCompacting || memoryCount() < 50 || !hasAnyApiKey()) return;
long last = prefLong("last_memory_compact", 0);
if(System.currentTimeMillis() - last < 12L * 3600 * 1000) return;
compactMemory(false);
}
void compactMemory(boolean manual){
if(memoryCompacting || memory == null) return;
dedupeMemoryLocal();
final int total = memory.length();
if(total < 8) return;
// 手動は全部、自動は古い分だけ要約して直近20件はそのまま残す
final int keepRecent = manual ? 0 : Math.min(20, total / 3);
final int targetCount = total - keepRecent;
final java.util.List<String> source = new ArrayList<>();
final java.util.List<String> recent = new ArrayList<>();
for(int i = 0; i < total; i++){
if(i < targetCount) source.add(memory.optString(i));
else recent.add(memory.optString(i)); }
final String snapshot = memory.toString();
final int goal = Math.max(5, Math.min(25, (targetCount + 2) / 3));
memoryCompacting = true;
prefs().edit().putLong("last_memory_compact", System.currentTimeMillis()).apply();
if(manual) toast("メモリを要約して整理中…");
new Thread(() -> {
String error = null;
java.util.List<String> summarized = new ArrayList<>();
try{
StringBuilder list = new StringBuilder();
for(int i = 0; i < source.size(); i++)
list.append(i + 1).append(". ").append(source.get(i)).append("\n");
String prompt = "次のメモリ一覧を要約・統合してください。\n"
+ "ルール:\n"
+ "- 似た内容・重複は1つにまとめる。矛盾したら番号が大きい（新しい）方を優先する\n"
+ "- ユーザーの好み、観た作品、意見、約束、名前や関係など大事な情報は落とさない。作品名などの固有名詞は残す\n"
+ "- 新しい情報を作らない。一覧にないことは書かない\n"
+ "- 全体で" + goal + "行以内。各行は1つの話題で120文字以内\n"
+ "- 出力は各行「- 」で始まる箇条書きだけ。前置き・説明・見出しは付けない\n\n"
+ "メモリ一覧（古い順）:\n" + list;
String[] r = callAiFallback(prompt, 0, true);
String raw = r != null && r.length > 0 && r[0] != null ? r[0] : "";
for(String line : raw.split("\n")){
String m = line.trim().replaceAll("^[\\-・*\\s]+", "")
.replaceAll("^[0-9]+[.、)）]\\s*", "").trim();
if(m.length() > 200) m = m.substring(0, 200).trim();
if(m.length() < 4 || m.startsWith("要約") && m.length() < 10) continue;
boolean dup = false;
for(String k : summarized)
if(norm(k).equals(norm(m)) || memorySimilarity(k, m) >= 0.85) dup = true;
if(!dup) summarized.add(m);
if(summarized.size() >= goal) break;
}
if(summarized.size() < 3) throw new Exception("要約結果が短すぎます");
if(summarized.size() >= targetCount) throw new Exception("要約で短くなりませんでした");
}catch(Exception e){ error = e.getMessage(); }
final String fError = error;
runOnUiThread(() -> {
memoryCompacting = false;
if(fError != null){
if(manual) toastLong("要約できなかった: " + friendlyError(fError));
return;
}
if(memory == null || !snapshot.equals(memory.toString())){
if(manual) toast("整理中にメモリが変わったので、もう一度試してね");
return;
}
JSONArray next = new JSONArray();
for(String m : summarized) next.put("【要約】" + m);
for(String m : recent) next.put(m);
memory = next; saveMemory();
toast("メモリを" + total + "件→" + next.length() + "件に要約・整理したよ");
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; showMemory(); }
});
}).start();
}
boolean addMemory(String text){
if(text == null) return false;
text = text.trim().replaceAll("^[「『\"]|[」』\"]$", "").trim()
.replaceAll("^(覚えて|覚えといて|メモして)[:：、 ]*", "")
.replaceAll("(って)?(覚えて|覚えといて|メモして)[。！!]*$", "").replaceAll("(を|は|が)$", "").trim();
if(text.length() > 500) text = text.substring(0, 500);
if(text.isEmpty()) return false;
if(memory == null) memory = new JSONArray();
String nt = norm(text);
for(int i = 0; i < memory.length(); i++){
String nm = norm(memory.optString(i));
if(nm.equals(nt) || (nt.length() > 8 && nm.contains(nt))) return false;
// 新しい方が旧メモリを包含する更新は、旧を新しい内容で置換する
if(nm.length() > 8 && nt.contains(nm)){
try{ memory.put(i, text); }catch(Exception ignored){}
saveMemory(); return true; } }
memory.put(text);
while(memory.length() > 100){
int drop = 0;
for(int i = 0; i < memory.length(); i++)
if(!memory.optString(i).startsWith("【要約】")){ drop = i; break; }
memory.remove(drop);
}
saveMemory();
return true;
}
String backupJson(){
try{
return new JSONObject().put("app", "MARVEL AI")
.put("version", appVersion())
.put("exportedAt", new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss")
.format(new java.util.Date()))
.put("chats", chats == null ? new JSONArray() : chats)
.put("memory", memory == null ? new JSONArray() : memory).toString();
}catch(Exception e){ return null; }
}
void importBackup(String rawBak){
if(thinking){ toast("生成中は取り込めません"); return; }
try{
if(rawBak == null) throw new Exception("データがありません");
rawBak = rawBak.trim();
if(rawBak.length() > 5000000) throw new Exception("データが大きすぎます");
JSONObject bak = new JSONObject(rawBak);
JSONArray nc = bak.optJSONArray("chats");
JSONArray nm = bak.optJSONArray("memory");
if(nc == null && nm == null) throw new Exception("形式が違います");
int skipped = 0;
if(nc != null){
JSONArray valid = new JSONArray();
java.util.Set<Long> seenIds = new java.util.HashSet<>();
for(int i = 0; i < nc.length() && valid.length() < 500; i++){
JSONObject c = nc.optJSONObject(i);
JSONArray ms = c == null ? null : c.optJSONArray("messages");
if(c == null || ms == null){ skipped++; continue; }
long cid = c.optLong("id");
if(cid <= 0 || seenIds.contains(cid)){
cid = System.currentTimeMillis() + i;
while(seenIds.contains(cid)) cid++;
}
seenIds.add(cid);
JSONObject cleanChat = new JSONObject();
cleanChat.put("id", cid);
String title = c.optString("title", "チャット").trim();
cleanChat.put("title", title.isEmpty() ? "チャット"
: title.length() > 80 ? title.substring(0, 80) : title);
cleanChat.put("pinned", c.optBoolean("pinned"));
cleanChat.put("title_manual", c.optBoolean("title_manual"));
cleanChat.put("title_auto", c.optBoolean("title_auto"));
cleanChat.put("title_generated", c.optBoolean("title_generated"));
JSONArray cleanMs = new JSONArray();
for(int j = 0; j < ms.length() && cleanMs.length() < 1000; j++){
JSONObject m = ms.optJSONObject(j);
if(m == null){ skipped++; continue; }
String role = m.optString("role");
String text = m.optString("text");
if(!"user".equals(role) && !"assistant".equals(role) || text.isEmpty()){
skipped++; continue; }
JSONObject cleanMsg = new JSONObject();
cleanMsg.put("role", role);
cleanMsg.put("text", text.length() > 20000 ? text.substring(0, 20000) : text);
cleanMsg.put("ts", Math.min(System.currentTimeMillis() + 86400000L, Math.max(0, m.optLong("ts"))));
int prov = m.optInt("provider");
cleanMsg.put("provider", prov >= 1 && prov <= 3 ? prov : 0);
JSONArray srcs = sanitizeSources(m.optJSONArray("sources"));
if("assistant".equals(role) && srcs.length() > 0) cleanMsg.put("sources", srcs);
cleanMs.put(cleanMsg);
}
cleanChat.put("messages", cleanMs);
valid.put(cleanChat);
}
chats = valid; saveChats(); }
if(nm != null){
JSONArray validMem = new JSONArray();
java.util.Set<String> seenMem = new java.util.HashSet<>();
for(int i = 0; i < nm.length() && validMem.length() < 100; i++){
String mv = nm.optString(i).trim();
if(mv.length() > 500) mv = mv.substring(0, 500);
String key = norm(mv);
if(!mv.isEmpty() && seenMem.add(key)) validMem.put(mv);
else if(!mv.isEmpty()) skipped++;
}
memory = validMem; saveMemory(); }
newChat();
toast("取り込みました" + (skipped > 0 ? "（不正な" + skipped + "件は除外）" : ""));
}catch(Exception e){ toastLong("取り込み失敗: " + e.getMessage()); }
}
// ---- 設定UI部品（セクション見出し＋カード＋行。タップ領域は48dp以上） ----
TextView sectionHeader(String text){
TextView tv = new TextView(this);
tv.setText(text); tv.setTextColor(MUTED); tv.setTextSize(13);
tv.setTypeface(null, Typeface.BOLD);
tv.setPadding(dp(4), dp(28), dp(4), dp(8));
return tv;
}
LinearLayout cardBox(){
LinearLayout box = new LinearLayout(this);
box.setOrientation(LinearLayout.VERTICAL);
box.setBackground(round(BUBBLE, 20));
box.setPadding(dp(8), dp(8), dp(8), dp(8));
return box;
}
void styleSettingsInput(EditText et){
et.setTextColor(INK); et.setHintTextColor(MUTED); et.setTextSize(15);
et.setSingleLine(true); et.setMinHeight(dp(52));
et.setBackground(round(BUBBLE, 16));
et.setPadding(dp(16), dp(12), dp(16), dp(12));
}
TextView sheetButton(String text, boolean primary){
TextView tv = new TextView(this);
tv.setText(text); tv.setTextSize(15); tv.setGravity(Gravity.CENTER);
tv.setMinHeight(dp(52)); tv.setPadding(dp(16), dp(14), dp(16), dp(14));
tv.setTextColor(primary ? BG : INK);
tv.setBackground(round(primary ? INK : BUBBLE, 26));
return tv;
}
LinearLayout keyEditPanel;
TextView settingsTestResult;
void closeKeyEditSheet(){
if(keyEditPanel != null){ removeFromFrame(keyEditPanel); keyEditPanel = null; }
}
// キー行タップで開く編集シート（キー・モデル・並び替え・削除）
void showKeyEditSheet(int idx, ApiKeyEntry entry, Runnable rebuild){
closeKeyEditSheet();
java.util.List<ApiKeyEntry> keys = loadApiKeys();
if(idx < 0 || idx >= keys.size()) return;
keyEditPanel = new LinearLayout(this);
keyEditPanel.setOrientation(LinearLayout.VERTICAL);
keyEditPanel.setGravity(Gravity.BOTTOM);
keyEditPanel.setBackgroundColor(0x66000000);
keyEditPanel.setOnClickListener(v -> closeKeyEditSheet());
LinearLayout sheet = new LinearLayout(this);
sheet.setOrientation(LinearLayout.VERTICAL);
sheet.setBackground(round(BG, 24));
sheet.setPadding(dp(20), dp(20), dp(20), dp(20));
sheet.setOnClickListener(v -> {});
TextView title = new TextView(this);
title.setText(entry.label);
title.setTextColor(INK); title.setTextSize(18); title.setTypeface(null, Typeface.BOLD);
sheet.addView(title);
TextView sub = new TextView(this);
sub.setText(providerName(entry.provider) + " ・ " + maskedKey(entry.key)
+ " ・ 優先順位 " + (idx + 1) + " / " + keys.size());
sub.setTextColor(MUTED); sub.setTextSize(13);
sub.setPadding(0, dp(4), 0, dp(16));
sheet.addView(sub);
TextView keyCap = new TextView(this);
keyCap.setText("APIキー"); keyCap.setTextColor(MUTED); keyCap.setTextSize(13);
keyCap.setPadding(dp(4), 0, 0, dp(6));
sheet.addView(keyCap);
EditText ke = new EditText(this);
ke.setText(entry.key); ke.setSelection(ke.length());
ke.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
ke.setAutofillHints("password");
styleSettingsInput(ke);
sheet.addView(ke);
TextView showKey = new TextView(this);
showKey.setText("キーを表示"); showKey.setTextColor(MUTED); showKey.setTextSize(13);
showKey.setGravity(Gravity.CENTER_VERTICAL); showKey.setMinHeight(dp(48));
showKey.setPadding(dp(4), 0, dp(4), 0);
showKey.setOnClickListener(v -> {
boolean hidden = (ke.getInputType()
& android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0;
int sel = ke.getSelectionStart();
ke.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
| (hidden ? android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
: android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
if(sel >= 0) ke.setSelection(Math.min(sel, ke.length()));
showKey.setText(hidden ? "キーを隠す" : "キーを表示"); });
sheet.addView(showKey);
TextView modelCap = new TextView(this);
modelCap.setText("このキーのモデル");
modelCap.setTextColor(MUTED); modelCap.setTextSize(13);
modelCap.setPadding(dp(4), dp(8), 0, dp(6));
sheet.addView(modelCap);
EditText me = new EditText(this);
me.setHint(providerDefaultModel(entry.provider));
me.setText(entry.model == null ? "" : entry.model);
me.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
styleSettingsInput(me);
sheet.addView(me);
TextView modelNote = new TextView(this);
modelNote.setText("空欄なら既定モデル（" + providerDefaultModel(entry.provider) + "）を使います");
modelNote.setTextColor(MUTED); modelNote.setTextSize(12);
modelNote.setPadding(dp(4), dp(6), dp(4), dp(16));
sheet.addView(modelNote);
LinearLayout moveRow = new LinearLayout(this);
moveRow.setOrientation(LinearLayout.HORIZONTAL);
TextView upBtn = sheetButton("↑ 優先順位を上げる", false);
upBtn.setAlpha(idx == 0 ? 0.35f : 1f);
upBtn.setOnClickListener(v -> {
if(idx == 0) return;
java.util.List<ApiKeyEntry> ks = loadApiKeys();
if(idx >= ks.size()) return;
java.util.Collections.swap(ks, idx, idx - 1);
saveApiKeys(ks); closeKeyEditSheet(); rebuild.run(); });
moveRow.addView(upBtn, new LinearLayout.LayoutParams(0, -2, 1));
TextView downBtn = sheetButton("↓ 下げる", false);
downBtn.setAlpha(idx == keys.size() - 1 ? 0.35f : 1f);
downBtn.setOnClickListener(v -> {
java.util.List<ApiKeyEntry> ks = loadApiKeys();
if(idx >= ks.size() - 1) return;
java.util.Collections.swap(ks, idx, idx + 1);
saveApiKeys(ks); closeKeyEditSheet(); rebuild.run(); });
LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -2, 1);
dlp.leftMargin = dp(8);
moveRow.addView(downBtn, dlp);
sheet.addView(moveRow);
TextView saveBtn = sheetButton("保存", true);
LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
slp.topMargin = dp(16);
saveBtn.setOnClickListener(v -> {
String nk = editText(ke).trim();
String nm = editText(me).trim();
if(nk.isEmpty()){ toast("キーが空だよ"); return; }
if(editApiKey(idx, entry.provider, entry.key, nk, nm)){
toast(entry.label + "を更新したよ");
closeKeyEditSheet(); rebuild.run();
} else toast("更新できなかった（同じキーが登録済みか、並びが変わってる）"); });
sheet.addView(saveBtn, slp);
TextView delBtn = new TextView(this);
delBtn.setText("このキーを削除");
delBtn.setTextColor(0xFFD93025); delBtn.setTextSize(15);
delBtn.setGravity(Gravity.CENTER); delBtn.setMinHeight(dp(52));
delBtn.setPadding(0, dp(14), 0, dp(14));
delBtn.setOnClickListener(v -> {
new AlertDialog.Builder(this).setTitle(entry.label + "を削除しますか？")
.setMessage(maskedKey(entry.key))
.setPositiveButton("削除", (d, w) -> {
java.util.List<ApiKeyEntry> ks = loadApiKeys();
if(idx >= 0 && idx < ks.size()
&& ks.get(idx).provider == entry.provider && ks.get(idx).key.equals(entry.key)){
ks.remove(idx); saveApiKeys(ks); toast("削除しました"); }
closeKeyEditSheet(); rebuild.run(); })
.setNegativeButton("キャンセル", null).show(); });
sheet.addView(delBtn);
LinearLayout.LayoutParams sheetLp = new LinearLayout.LayoutParams(-1, -2);
sheetLp.setMargins(dp(12), 0, dp(12), dp(12));
keyEditPanel.addView(sheet, sheetLp);
frame.addView(keyEditPanel, new FrameLayout.LayoutParams(-1, -1));
sheet.setTranslationY(dp(80)); sheet.setAlpha(0f);
sheet.animate().translationY(0).alpha(1f).setDuration(200).start();
}
void showApiKeyDialog(){
if(frame == null) return;
if(memoryPanel != null){ removeFromFrame(memoryPanel); memoryPanel = null; return; }
if(settingsPanel != null){ removeFromFrame(settingsPanel); settingsPanel = null; return; }
if(drawer != null) closeDrawer();
android.content.SharedPreferences sp = prefs();
settingsPanel = new LinearLayout(this);
settingsPanel.setOrientation(LinearLayout.VERTICAL);
settingsPanel.setBackgroundColor(BG);
settingsPanel.setPadding(dp(16), dp(48), dp(16), dp(16));
settingsPanel.setOnClickListener(v -> {});
LinearLayout head = new LinearLayout(this);
head.setGravity(Gravity.CENTER_VERTICAL);
TextView back = iconBtn("‹");
back.setContentDescription("戻る");
back.setOnClickListener(v -> { if(settingsSaveBtn != null) settingsSaveBtn.performClick(); });
head.addView(back);
TextView title = new TextView(this);
title.setText("設定");
title.setTextColor(INK); title.setTextSize(20); title.setTypeface(null, Typeface.BOLD);
head.addView(title);
settingsPanel.addView(head);
settingsPanel.addView(sectionHeader("AIプロバイダ"));
TextView label = new TextView(this);
label.setText("キー追加・モデル設定する先。なしで知識ベースのみ");
label.setTextColor(MUTED); label.setTextSize(13);
label.setPadding(dp(4), 0, dp(4), dp(8));
settingsPanel.addView(label);
String[] providers = {"なし（知識ベースのみ）", "Groq", "OpenRouter", "Gemini"};
String[] models = {"", "openai/gpt-oss-120b", "openrouter/free", "gemini-3.5-flash-lite"};
int cur = providerPref(sp);
RadioGroup rg = new RadioGroup(this);
for(int i = 0; i < providers.length; i++){
RadioButton rb = new RadioButton(this);
String customModel = i > 0 ? prefString(sp, "model_" + i) : "";
rb.setText(models[i].isEmpty() ? providers[i]
: providers[i] + "（" + (customModel.isEmpty() ? models[i] : customModel) + "）"
+ (i > 0 ? (countApiKeys(i) == 0 ? "  キー未設定" : "  キー" + countApiKeys(i) + "件") : ""));
rb.setTextColor(INK); rb.setTextSize(16);
rb.setId(i);
rb.setPadding(dp(8), dp(10), dp(8), dp(10)); rb.setMinHeight(dp(56));
rb.setSingleLine(true); rb.setEllipsize(android.text.TextUtils.TruncateAt.END);
if(i == cur) rb.setChecked(true);
rg.addView(rb);
}
{ LinearLayout rgCard = cardBox(); rgCard.addView(rg); settingsPanel.addView(rgCard); }
settingsPanel.addView(sectionHeader("APIキー"));
TextView keyLabel = new TextView(this);
keyLabel.setText("複数登録可・上から優先して使う。行をタップで編集");
keyLabel.setTextColor(MUTED); keyLabel.setTextSize(13);
keyLabel.setPadding(dp(4), 0, dp(4), dp(8));
settingsPanel.addView(keyLabel);
LinearLayout keyList = new LinearLayout(this);
keyList.setOrientation(LinearLayout.VERTICAL);
settingsPanel.addView(keyList);
EditText et = new EditText(this);
et.setHint(cur > 0 ? providerName(cur) + "のキーを追加" : "プロバイダを選ぶと入力できる");
et.setTextColor(INK); et.setHintTextColor(MUTED); et.setTextSize(15);
et.setBackground(round(BUBBLE, 16));
et.setPadding(dp(16), dp(14), dp(16), dp(14));
et.setSingleLine(true);
et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
et.setAutofillHints("password");
final int[] shownProvider = {cur};
final String[] keyDrafts = {"", "", "", ""};
EditText[] modelEts = new EditText[4];
for(int mi = 1; mi <= 3; mi++) modelEts[mi] = new EditText(this);
Runnable[] rebuildKeys = new Runnable[1];
rebuildKeys[0] = () -> {
keyList.removeAllViews();
java.util.List<ApiKeyEntry> keys = loadApiKeys();
if(keys.isEmpty()){
TextView empty = new TextView(this);
empty.setText("まだキーが登録されていません");
empty.setTextColor(MUTED); empty.setTextSize(14);
empty.setPadding(dp(4), dp(8), dp(4), dp(8));
keyList.addView(empty);
}
for(int i = 0; i < keys.size(); i++){
final int idx = i;
ApiKeyEntry entry = keys.get(i);
LinearLayout row = new LinearLayout(this);
row.setOrientation(LinearLayout.HORIZONTAL);
row.setGravity(Gravity.CENTER_VERTICAL);
row.setBackground(round(BUBBLE, 20));
row.setForeground(ripple());
row.setPadding(dp(16), dp(12), dp(8), dp(12));
row.setMinimumHeight(dp(64));
row.setContentDescription(entry.label + "を編集");
LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
rlp.bottomMargin = dp(8);
LinearLayout texts = new LinearLayout(this);
texts.setOrientation(LinearLayout.VERTICAL);
TextView name = new TextView(this);
name.setText((i + 1) + ". " + entry.label + "  " + maskedKey(entry.key));
name.setTextColor(INK); name.setTextSize(16);
name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
texts.addView(name);
TextView modelLine = new TextView(this);
boolean ownModel = entry.model != null && !entry.model.trim().isEmpty();
modelLine.setText(ownModel ? entry.model.trim()
: "既定モデル: " + providerDefaultModel(entry.provider));
modelLine.setTextColor(MUTED); modelLine.setTextSize(13);
modelLine.setSingleLine(true);
modelLine.setEllipsize(android.text.TextUtils.TruncateAt.END);
modelLine.setPadding(0, dp(2), 0, 0);
texts.addView(modelLine);
row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
TextView chev = new TextView(this);
chev.setText("›"); chev.setTextColor(MUTED); chev.setTextSize(22);
chev.setGravity(Gravity.CENTER);
chev.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
row.addView(chev);
row.setOnClickListener(v -> showKeyEditSheet(idx, entry, rebuildKeys[0]));
keyList.addView(row, rlp);
}
};
rg.setOnCheckedChangeListener((g, id) -> {
if(shownProvider[0] >= 0 && shownProvider[0] <= 3) keyDrafts[shownProvider[0]] = editText(et);
shownProvider[0] = id;
et.setText(id >= 0 && id <= 3 ? keyDrafts[id] : "");
et.setHint(id > 0 ? providerName(id) + "のキーを追加" : "プロバイダを選ぶと入力できる");
et.setEnabled(id > 0); et.setAlpha(id > 0 ? 1f : 0.45f);
});
LinearLayout addRow = new LinearLayout(this);
addRow.setGravity(Gravity.CENTER_VERTICAL);
addRow.addView(et, new LinearLayout.LayoutParams(0, -2, 1));
TextView addKeyBtn = new TextView(this);
addKeyBtn.setText("追加");
addKeyBtn.setTextColor(BG); addKeyBtn.setTextSize(15);
addKeyBtn.setGravity(Gravity.CENTER);
addKeyBtn.setBackground(round(INK, 26));
addKeyBtn.setMinHeight(dp(52));
addKeyBtn.setPadding(dp(20), dp(14), dp(20), dp(14));
LinearLayout.LayoutParams akp = new LinearLayout.LayoutParams(-2, -2);
akp.leftMargin = dp(8);
addKeyBtn.setContentDescription("APIキーを追加");
addKeyBtn.setOnClickListener(v -> {
if(shownProvider[0] == 0){ toast("プロバイダを選んでね"); return; }
String newKey = editText(et).trim();
if(newKey.isEmpty()){ toast("キーを入力してね"); return; }
if(loadApiKeys().size() >= 20){ toast("キーは20件までだよ"); return; }
if(!addApiKey(shownProvider[0], newKey)){ toast("同じキーがすでに登録されてるよ"); return; }
et.setText("");
rebuildKeys[0].run();
toast(providerName(shownProvider[0]) + "のキーを追加したよ（優先順位は↑↓で変更）");
});
addRow.addView(addKeyBtn, akp);
settingsPanel.addView(addRow);
TextView keyToggle = new TextView(this);
keyToggle.setText("キーを表示");
keyToggle.setTextColor(MUTED); keyToggle.setTextSize(13);
keyToggle.setPadding(dp(4), 0, dp(4), 0);
keyToggle.setMinHeight(dp(48)); keyToggle.setGravity(Gravity.CENTER_VERTICAL);
keyToggle.setOnClickListener(v -> {
if(shownProvider[0] == 0) return;
boolean hidden = (et.getInputType() & android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0;
int sel = et.getSelectionStart();
et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
| (hidden ? android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
: android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD));
if(sel >= 0) et.setSelection(Math.min(sel, et.length()));
keyToggle.setText(hidden ? "キーを隠す" : "キーを表示"); });
settingsPanel.addView(keyToggle);
settingsPanel.addView(sectionHeader("既定モデル"));
TextView modelLabel = new TextView(this);
modelLabel.setText("キーごとにモデル未設定のとき使う。プロバイダごとにいつでも編集可・空欄で組み込み既定");
modelLabel.setTextColor(MUTED); modelLabel.setTextSize(13);
modelLabel.setPadding(dp(4), 0, dp(4), dp(8));
settingsPanel.addView(modelLabel);
et.setEnabled(cur > 0); et.setAlpha(cur > 0 ? 1f : 0.45f);
keyToggle.setAlpha(cur > 0 ? 1f : 0.45f);
rebuildKeys[0].run();
for(int mi = 1; mi <= 3; mi++){
TextView ml = new TextView(this);
ml.setText(providerName(mi) + " のモデル");
ml.setTextColor(MUTED); ml.setTextSize(13);
ml.setPadding(dp(4), dp(14), 0, dp(6));
settingsPanel.addView(ml);
EditText me = modelEts[mi];
me.setHint(models[mi]);
me.setSingleLine(true);
me.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
styleSettingsInput(me);
me.setText(prefString(sp, "model_" + mi));
me.setContentDescription(providerName(mi) + "のモデル名");
settingsPanel.addView(me);
}
settingsPanel.addView(sectionHeader("thinking level（推論レベル）"));
String[] thinkVals = {"low", "medium", "high"};
String[] thinkNames = {"低（速い）", "中", "高（じっくり考える）"};
RadioGroup trg = new RadioGroup(this);
trg.setOrientation(LinearLayout.HORIZONTAL);
String curThink = prefString(sp, "thinking");
if(!"low".equals(curThink) && !"medium".equals(curThink)) curThink = "high";
for(int i = 0; i < 3; i++){
RadioButton rb = new RadioButton(this);
rb.setText(thinkNames[i]); rb.setTextColor(INK); rb.setTextSize(15); rb.setId(i); rb.setMinHeight(dp(48));
if(thinkVals[i].equals(curThink)) rb.setChecked(true);
trg.addView(rb);
}
{ LinearLayout trgCard = cardBox(); trgCard.addView(trg); settingsPanel.addView(trgCard); }
TextView note = new TextView(this);
StringBuilder keyState = new StringBuilder();
for(int i = 1; i <= 3; i++)
keyState.append(providerName(i)).append(countApiKeys(i) == 0 ? " 未設定" : " " + countApiKeys(i) + "件✓").append("  ");
StringBuilder orderSb = new StringBuilder();
for(ApiKeyEntry e : loadApiKeys()){
if(orderSb.length() > 0) orderSb.append("→");
orderSb.append(e.label);
}
int selProv = providerPref(sp);
note.setText("キーは端末内のみに保存されます。\n" + keyState + "\n上の優先順リストの順に試して、失敗したら次のキーへ自動で切り替えます（現在の順序: " + (selProv == 0 ? "知識ベースのみ" : orderSb.length() == 0 ? "キー未設定" : orderSb) + "）。\n知識ベース: " + kbCount() + "件（" + kbBreakdown() + "）\nバージョン: " + appVersion() + "（" + buildDate() + "更新）");
note.setTextColor(MUTED); note.setTextSize(13);
note.setPadding(0, dp(12), 0, 0);
note.setOnLongClickListener(v -> {
if(copyToClipboard("marvel-diag",
"MARVEL AI v" + appVersion() + " KB " + kbCount()
+ "件 (" + kbBreakdown() + ") provider=" + providerName(providerPref(sp))
+ " thinking=" + thinkingLevel()))
toast("診断情報をコピーしました（キーは含みません）");
return true; });
settingsPanel.addView(note);
settingsPanel.addView(sectionHeader("表示・回答"));
String[] lenVals = {"short", "normal", "long"};
String[] lenNames = {"短め", "普通", "詳しく"};
RadioGroup lrg = new RadioGroup(this);
lrg.setOrientation(LinearLayout.HORIZONTAL);
String curLen = prefString(sp, "answer_len");
if(!"short".equals(curLen) && !"long".equals(curLen)) curLen = "normal";
for(int i = 0; i < 3; i++){
RadioButton rb = new RadioButton(this);
rb.setText(lenNames[i]); rb.setTextColor(INK); rb.setTextSize(15); rb.setId(i); rb.setMinHeight(dp(48));
if(lenVals[i].equals(curLen)) rb.setChecked(true);
lrg.addView(rb);
}
{ LinearLayout lrgCard = cardBox(); lrgCard.addView(lrg); settingsPanel.addView(lrgCard); }
LinearLayout fontRow = new LinearLayout(this);
fontRow.setGravity(Gravity.CENTER_VERTICAL); fontRow.setMinimumHeight(dp(48));
TextView fontLabel = new TextView(this);
fontLabel.setText("文字サイズ");
fontLabel.setTextColor(INK); fontLabel.setTextSize(15);
fontRow.addView(fontLabel);
SeekBar fontBar = new SeekBar(this);
fontBar.setMax(6); fontBar.setProgress(Math.max(0, Math.min(6, fontSizePref() - 13)));
fontLabel.setText("文字サイズ " + (13 + fontBar.getProgress()));
fontBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
public void onProgressChanged(SeekBar bar, int progress, boolean fromUser){
fontLabel.setText("文字サイズ " + (13 + progress));
fontLabel.setTextSize(13 + progress); }
public void onStartTrackingTouch(SeekBar bar){}
public void onStopTrackingTouch(SeekBar bar){} });
fontRow.addView(fontBar, new LinearLayout.LayoutParams(0, -2, 1));
settingsPanel.addView(fontRow);
CheckBox spoilerCb = new CheckBox(this);
spoilerCb.setText("ネタバレ注意を入れる");
spoilerCb.setTextColor(INK); spoilerCb.setTextSize(15); spoilerCb.setMinHeight(dp(52));
spoilerCb.setChecked(prefBool("spoiler_guard", false));
settingsPanel.addView(spoilerCb);
CheckBox autoMemCb = new CheckBox(this);
autoMemCb.setText("会話から自動でメモリを覚える");
autoMemCb.setTextColor(INK); autoMemCb.setTextSize(15); autoMemCb.setMinHeight(dp(52)); autoMemCb.setPadding(dp(4), dp(6), dp(4), dp(6));
autoMemCb.setChecked(prefBool("auto_memory", true));
settingsPanel.addView(autoMemCb);
CheckBox vibCb = new CheckBox(this);
vibCb.setText("回答完了時にバイブレーション");
vibCb.setTextColor(INK); vibCb.setTextSize(15); vibCb.setMinHeight(dp(52)); vibCb.setPadding(dp(4), dp(6), dp(4), dp(6));
vibCb.setChecked(prefBool("vibrate_done", false));
settingsPanel.addView(vibCb);
CheckBox darkCb = new CheckBox(this);
darkCb.setText("ダークモード");
darkCb.setTextColor(INK); darkCb.setTextSize(15); darkCb.setMinHeight(dp(52)); darkCb.setPadding(dp(4), dp(6), dp(4), dp(6));
darkCb.setChecked(prefBool("dark_mode", false));
settingsPanel.addView(darkCb);
CheckBox webSearchCb = new CheckBox(this);
webSearchCb.setText("考察・未確定の質問はネットで調べる（質問文だけ送信、メモリは送らない）");
webSearchCb.setTextColor(INK); webSearchCb.setTextSize(15); webSearchCb.setMinHeight(dp(52)); webSearchCb.setPadding(dp(4), dp(6), dp(4), dp(6));
webSearchCb.setChecked(prefBool("web_search", true));
settingsPanel.addView(webSearchCb);
CheckBox voiceSendCb = new CheckBox(this);
voiceSendCb.setText("音声入力したら自動で送信");
voiceSendCb.setTextColor(INK); voiceSendCb.setTextSize(15); voiceSendCb.setMinHeight(dp(52)); voiceSendCb.setPadding(dp(4), dp(6), dp(4), dp(6));
voiceSendCb.setChecked(prefBool("voice_auto_send", false));
settingsPanel.addView(voiceSendCb);
LinearLayout ttsRow = new LinearLayout(this);
ttsRow.setGravity(Gravity.CENTER_VERTICAL); ttsRow.setMinimumHeight(dp(48));
TextView ttsLabel = new TextView(this);
ttsLabel.setTextColor(INK); ttsLabel.setTextSize(15);
int ttsProgress = ttsSpeedPref();
ttsLabel.setText("読み上げ速度 " + (ttsProgress / 10.0f) + "倍");
ttsRow.addView(ttsLabel);
SeekBar ttsBar = new SeekBar(this);
ttsBar.setMax(10); ttsBar.setProgress(Math.max(0, ttsProgress - 5));
ttsBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
public void onProgressChanged(SeekBar bar, int progress, boolean fromUser){
ttsLabel.setText("読み上げ速度 " + ((progress + 5) / 10.0f) + "倍"); }
public void onStartTrackingTouch(SeekBar bar){}
public void onStopTrackingTouch(SeekBar bar){} });
ttsRow.addView(ttsBar, new LinearLayout.LayoutParams(0, -2, 1));
settingsPanel.addView(ttsRow);
TextView testBtn = new TextView(this);
testBtn.setText("接続テスト（優先順）");
testBtn.setTextColor(INK); testBtn.setTextSize(15);
testBtn.setGravity(Gravity.CENTER);
testBtn.setBackground(round(BUBBLE, 24));
testBtn.setPadding(0, dp(14), 0, dp(14));
LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
tlp.topMargin = dp(12);
testBtn.setOnClickListener(v -> {
if(thinking){ toast("生成中はテストできません"); return; }
if(rg.getCheckedRadioButtonId() == 0){
toast("プロバイダを選んでからテストしてね");
return; }
if(!testBtn.isEnabled()) return;
testBtn.setEnabled(false);
testBtn.setText("テスト中…");
if(!editText(et).trim().isEmpty() && addApiKey(rg.getCheckedRadioButtonId(), editText(et).trim())){
et.setText(""); rebuildKeys[0].run(); }
{ android.content.SharedPreferences.Editor me = sp.edit();
for(int mi = 1; mi <= 3; mi++) me.putString("model_" + mi, editText(modelEts[mi]).trim());
me.apply(); }
cancelled = false;
final int testProvider = rg.getCheckedRadioButtonId();
if(settingsTestResult != null){
settingsTestResult.setVisibility(View.VISIBLE);
settingsTestResult.setText("テスト中…"); }
new Thread(() -> {
// キーごとに個別テストして、失敗理由（ステータス＋短い理由）を見せる
java.util.List<ApiKeyEntry> attempts = apiKeyAttempts(testProvider);
StringBuilder report = new StringBuilder();
boolean anyOk = false;
if(attempts.isEmpty())
report.append(providerName(testProvider)).append("のキーが未登録です");
for(ApiKeyEntry entry : attempts){
long t0 = System.currentTimeMillis();
try{
String t = callAi("「OK」とだけ答えて", entry.provider, entry.key, entry.model);
long elapsed = System.currentTimeMillis() - t0;
if(t == null || t.trim().isEmpty()) throw new Exception("空の応答");
anyOk = true;
report.append("✓ ").append(entry.label).append("（")
.append(resolveModel(entry)).append("）OK ").append(elapsed).append("ms\n");
}catch(Exception e){
String em = String.valueOf(e.getMessage()).replaceAll("\\s+", " ");
if(em.length() > 160) em = em.substring(0, 160) + "…";
report.append("✕ ").append(entry.label).append("（")
.append(resolveModel(entry)).append("）").append(em).append("\n");
}
}
final String reportText = report.toString().trim();
final boolean okFinal = anyOk;
runOnUiThread(() -> { testBtn.setEnabled(true);
testBtn.setText(okFinal ? "接続テスト（優先順）" : "接続失敗（詳細は下）");
if(settingsTestResult != null){
settingsTestResult.setVisibility(View.VISIBLE);
settingsTestResult.setText(reportText); } });
}).start(); });
settingsPanel.addView(testBtn, tlp);
settingsTestResult = new TextView(this);
TextView testResult = settingsTestResult;
testResult.setTextColor(MUTED); testResult.setTextSize(13);
testResult.setPadding(dp(4), dp(8), dp(4), 0);
testResult.setVisibility(View.GONE);
settingsPanel.addView(testResult);
TextView exportBtn = new TextView(this);
long lastBak = Math.max(0, prefLong("last_backup", 0));
exportBtn.setText("チャットとメモリを書き出す（共有）"
+ (lastBak > 0 ? "\n最終書き出し: " + new java.text.SimpleDateFormat("M/d HH:mm")
.format(new java.util.Date(lastBak)) : ""));
exportBtn.setTextColor(INK); exportBtn.setTextSize(15);
exportBtn.setGravity(Gravity.CENTER);
exportBtn.setBackground(round(BUBBLE, 24));
exportBtn.setPadding(0, dp(14), 0, dp(14));
LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
elp.topMargin = dp(20);
exportBtn.setOnClickListener(v -> {
String bak = backupJson();
if(bak == null){ toastLong("バックアップ生成に失敗しました"); return; }
shareText("application/json", bak, "バックアップを共有"); });
settingsPanel.addView(exportBtn, elp);
TextView exportFileBtn = new TextView(this);
exportFileBtn.setText("バックアップをファイルに保存");
exportFileBtn.setTextColor(INK); exportFileBtn.setTextSize(15);
exportFileBtn.setGravity(Gravity.CENTER);
exportFileBtn.setBackground(round(BUBBLE, 24));
exportFileBtn.setPadding(0, dp(14), 0, dp(14));
LinearLayout.LayoutParams eflp = new LinearLayout.LayoutParams(-1, -2);
eflp.topMargin = dp(12);
exportFileBtn.setOnClickListener(v -> {
android.content.Intent i = new android.content.Intent(
android.content.Intent.ACTION_CREATE_DOCUMENT);
i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
i.setType("application/json");
i.putExtra(android.content.Intent.EXTRA_TITLE,
"marvel-ai-backup-" + new java.text.SimpleDateFormat("yyyyMMdd")
.format(new java.util.Date()) + ".json");
try{ startActivityForResult(i, 44); }
catch(Exception e){ toast("ファイル保存が使えません"); }
});
settingsPanel.addView(exportFileBtn, eflp);
TextView importBtn = new TextView(this);
importBtn.setText("バックアップを取り込む（JSON貼り付け）");
importBtn.setTextColor(INK); importBtn.setTextSize(15);
importBtn.setGravity(Gravity.CENTER);
importBtn.setBackground(round(BUBBLE, 24));
importBtn.setPadding(0, dp(14), 0, dp(14));
LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, -2);
ilp.topMargin = dp(12);
importBtn.setOnClickListener(v -> {
EditText et2 = new EditText(this);
et2.setHint("書き出したJSONを貼り付け");
et2.setMinLines(4);
new AlertDialog.Builder(this).setTitle("取り込み（現在のチャットとメモリを置き換えます）")
.setView(et2)
.setPositiveButton("取り込む", (d, w) -> importBackup(editText(et2)))
.setNegativeButton("キャンセル", null).show(); });
settingsPanel.addView(importBtn, ilp);
TextView importFileBtn = new TextView(this);
importFileBtn.setText("バックアップファイルを選んで取り込む");
importFileBtn.setTextColor(INK); importFileBtn.setTextSize(15);
importFileBtn.setGravity(Gravity.CENTER);
importFileBtn.setBackground(round(BUBBLE, 24));
importFileBtn.setPadding(0, dp(14), 0, dp(14));
LinearLayout.LayoutParams iflp = new LinearLayout.LayoutParams(-1, -2);
iflp.topMargin = dp(12);
importFileBtn.setOnClickListener(v -> {
android.content.Intent i = new android.content.Intent(
android.content.Intent.ACTION_OPEN_DOCUMENT);
i.addCategory(android.content.Intent.CATEGORY_OPENABLE);
i.setType("*/*");
try{ startActivityForResult(i, 43); }
catch(Exception e){ toast("ファイル選択が使えません"); }
});
settingsPanel.addView(importFileBtn, iflp);
TextView resetBtn = new TextView(this);
resetBtn.setText("表示・回答の設定を初期化（キー・チャット・メモリは残る）");
resetBtn.setTextColor(0xFFD93025); resetBtn.setTextSize(14);
resetBtn.setGravity(Gravity.CENTER);
resetBtn.setPadding(0, dp(16), 0, dp(4));
resetBtn.setOnClickListener(v -> {
if(thinking){ toast("生成中は初期化できません"); return; }
new AlertDialog.Builder(this).setTitle("設定を初期化しますか？")
.setPositiveButton("初期化", (d, w) -> {
sp.edit().remove("thinking").remove("answer_len").remove("font_size")
.remove("spoiler_guard").remove("auto_memory").remove("vibrate_done")
.remove("dark_mode").remove("voice_auto_send").remove("web_search").remove("tts_speed").apply();
removeFromFrame(settingsPanel); settingsPanel = null;
toast("初期化しました");
recreate(); })
.setNegativeButton("キャンセル", null).show(); });
settingsPanel.addView(resetBtn);
View spacer = new View(this);
settingsPanel.addView(spacer, new LinearLayout.LayoutParams(-1, 0, 1));
TextView save = new TextView(this); settingsSaveBtn = save;
save.setText("保存");
save.setTextColor(BG); save.setTextSize(16);
save.setGravity(Gravity.CENTER);
save.setBackground(round(INK, 28));
save.setMinHeight(dp(56));
save.setPadding(0, dp(16), 0, dp(16));
save.setOnClickListener(v -> {
android.content.SharedPreferences.Editor saveEd = sp.edit()
.putInt("provider", rg.getCheckedRadioButtonId());
if(rg.getCheckedRadioButtonId() > 0){
keyDrafts[rg.getCheckedRadioButtonId()] = editText(et);
// 他プロバイダ欄に入力したキーも保存する（黙って消えないように）
int keyFail = 0;
for(int pid = 1; pid <= 3; pid++){
String dk = keyDrafts[pid] == null ? "" : keyDrafts[pid].trim();
if(!dk.isEmpty() && !addApiKey(pid, dk)) keyFail++;
keyDrafts[pid] = "";
}
if(keyFail > 0) toast("キーを追加できなかった（重複か上限20件）");
}
for(int mi = 1; mi <= 3; mi++) saveEd.putString("model_" + mi, editText(modelEts[mi]).trim());
saveEd
.putString("thinking", thinkVals[Math.max(0, trg.getCheckedRadioButtonId())])
.putString("answer_len", lenVals[Math.max(0, lrg.getCheckedRadioButtonId())])
.putInt("font_size", 13 + fontBar.getProgress())
.putBoolean("spoiler_guard", spoilerCb.isChecked())
.putBoolean("auto_memory", autoMemCb.isChecked())
.putBoolean("vibrate_done", vibCb.isChecked())
.putBoolean("dark_mode", darkCb.isChecked())
.putBoolean("voice_auto_send", voiceSendCb.isChecked())
.putBoolean("web_search", webSearchCb.isChecked())
.putInt("tts_speed", ttsBar.getProgress() + 5).apply();
if(darkCb.isChecked() != darkMode){
if(thinking){ removeFromFrame(settingsPanel); settingsPanel = null;
noThinkingParam = new boolean[4]; toast("保存しました（テーマは次回起動時に反映）"); return; }
recreate(); return; }
removeFromFrame(settingsPanel); settingsPanel = null;
noThinkingParam = new boolean[4]; toast("保存しました");
int fs = fontSizePref();
input.setTextSize(fs);
applyFontSize(messages, fs);
});
LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(-1, -2);
saveLp.topMargin = dp(12);
settingsPanel.addView(save, saveLp);
// 設定項目が増えたので中身をスクロール可能にする（見出しと保存ボタンは固定）
{
LinearLayout content = new LinearLayout(this);
content.setOrientation(LinearLayout.VERTICAL);
content.setPadding(0, 0, 0, dp(24));
int total = settingsPanel.getChildCount();
java.util.List<View> kids = new java.util.ArrayList<>();
for(int i = 1; i < total - 1; i++) kids.add(settingsPanel.getChildAt(i));
for(View k : kids){ settingsPanel.removeView(k); content.addView(k); }
ScrollView ssv = new ScrollView(this);
ssv.addView(content);
settingsPanel.addView(ssv, 1, new LinearLayout.LayoutParams(-1, 0, 1));
}
frame.addView(settingsPanel, new FrameLayout.LayoutParams(-1, -1));
settingsPanel.setTranslationX(getResources().getDisplayMetrics().widthPixels);
settingsPanel.animate().translationX(0).setDuration(220).start();
}

String lengthInstruction(){
String v = prefString("answer_len");
if("short".equals(v)) return "- 回答の長さ設定は「短め」。1〜2文で、聞かれたことの答えだけ。背景・解説・感想は足さない。\n";
if("long".equals(v)) return "- 回答の長さ設定は「詳しく」。この設定のときだけ、聞かれた範囲の中で背景や理由まで広げてよい。ただし聞かれていない話題へ脱線したり、関係ない作品・人物の解説を始めたりはしない。\n";
return "- 回答の長さ設定は「通常」。聞かれたことに必要な分だけ、だいたい2〜4文。あらすじや流れを聞かれたときはその分だけ長くてよいが、聞かれていない背景・関連情報は足さない。\n";
}
String recentUserText(){
JSONObject c = currentChat();
if(c == null) return "";
JSONArray ms = c.optJSONArray("messages");
if(ms == null) return "";
StringBuilder sb = new StringBuilder();
for(int i = Math.max(0, ms.length() - 4); i < ms.length() - 1; i++){
JSONObject m = ms.optJSONObject(i);
if(m != null && "user".equals(m.optString("role"))) sb.append(m.optString("text")).append(" ");
}
return sb.toString();
}
String historyText(){ return historyText(currentChatId); }
String historyText(long chatId){
JSONObject c = null;
if(chats != null) for(int i = 0; i < chats.length(); i++){ JSONObject x = chats.optJSONObject(i); if(x != null && x.optLong("id") == chatId){ c = x; break; } }
if(c == null) return "";
JSONArray ms = c.optJSONArray("messages");
if(ms == null) return "";
StringBuilder sb = new StringBuilder();
int from = Math.max(0, ms.length() - 7);
for(int i = from; i < ms.length() - 1; i++){
JSONObject m = ms.optJSONObject(i); if(m == null) continue;
if(m.optString("text").startsWith("AI接続エラー")
|| m.optString("text").startsWith("考え中")) continue;
int cap = "user".equals(m.optString("role")) ? 500 : 900;
sb.append("user".equals(m.optString("role")) ? "相手: " : "自分: ")
.append(m.optString("text").length() > cap
? m.optString("text").substring(0, cap) + "…" : m.optString("text")).append("\n");
}
return sb.toString();
}
static final Pattern MD_HEAD = Pattern.compile("(?m)^#{1,6}\\s*");
static final Pattern MD_CITE = Pattern.compile("\\[\\d+(,\\s*\\d+)*\\]");
String cleanMarkdown(String t){
if(t == null) return "";
t = t.replaceAll("(?s)```[a-zA-Z0-9]*\\n?", "");
t = t.replaceAll("\\[([^\\]]+)\\]\\(https?://[^)]+\\)", "$1");
t = t.replace("`", "");
t = MD_HEAD.matcher(t).replaceAll("");
t = t.replaceAll("(?m)^>\\s?", "");
t = t.replace("**", "").replace("__", "").replace("~~", "").replace("==", "");
t = MD_CITE.matcher(t).replaceAll("");
t = t.replaceAll("\\n{3,}", "\n\n");
return t.trim();
}
String httpErrorText(int code, String raw){
String msg = raw == null ? "" : raw.trim();
try{
JSONObject o = new JSONObject(msg);
JSONObject err = o.optJSONObject("error");
if(err != null){
String m = err.optString("message", "");
JSONObject meta = err.optJSONObject("metadata");
String raw2 = meta == null ? "" : meta.optString("raw", "");
if(!raw2.isEmpty() && raw2.length() < 200) m = m + " / " + raw2;
if(!m.isEmpty()) msg = m;
} else if(o.has("error")) msg = o.optString("error", msg);
}catch(Exception ignored){}
msg = msg.replaceAll("\\s+", " ").trim();
if(msg.length() > 180) msg = msg.substring(0, 180) + "…";
return "HTTP " + code + (msg.isEmpty() ? "" : ": " + msg);
}
String readAll(HttpURLConnection c) throws Exception {
if(c == null) return "";
lastHttpCode = c.getResponseCode();
InputStream in = lastHttpCode < 400 ? c.getInputStream() : c.getErrorStream();
if(in == null) return "";
try(InputStream is = in){
ByteArrayOutputStream out = new ByteArrayOutputStream();
byte[] buf = new byte[8192]; int n;
while((n = is.read(buf)) > 0) out.write(buf, 0, n);
return out.toString("UTF-8");
} finally { c.disconnect(); }
}
String geminiText(JSONObject resp){
if(resp == null) return "";
JSONArray cands = resp.optJSONArray("candidates");
if(cands == null || cands.length() == 0) return "";
JSONObject content = cands.optJSONObject(0) == null ? null
: cands.optJSONObject(0).optJSONObject("content");
JSONArray parts = content == null ? null : content.optJSONArray("parts");
if(parts == null) return "";
StringBuilder sb = new StringBuilder();
for(int i = 0; i < parts.length(); i++){
JSONObject part = parts.optJSONObject(i);
if(part == null || part.optBoolean("thought")) continue;
sb.append(part.optString("text", ""));
}
return sb.toString();
}
String openAiText(JSONObject resp){
if(resp == null) return "";
JSONArray choices = resp.optJSONArray("choices");
if(choices == null || choices.length() == 0) return "";
JSONObject msg = choices.optJSONObject(0) == null ? null
: choices.optJSONObject(0).optJSONObject("message");
if(msg == null) return "";
Object content = msg.opt("content");
if(content instanceof String) return (String) content;
if(content instanceof JSONArray){
StringBuilder sb = new StringBuilder();
JSONArray arr = (JSONArray) content;
for(int i = 0; i < arr.length(); i++){
JSONObject part = arr.optJSONObject(i);
if(part != null) sb.append(part.optString("text", ""));
}
return sb.toString();
}
return "";
}

// ---------- 表示 ----------
TextView bubble(String text, boolean user){ return bubble(text, user, true); }
TextView bubble(String text, boolean user, boolean animate, long ts){
return bubble(text, user, animate, ts, 0);
}
TextView bubble(String text, boolean user, boolean animate, long ts, int provider){
TextView tv = bubble(text, user, animate);
long safeTs = Math.min(System.currentTimeMillis() + 86400000L, Math.max(0, ts));
int safeProvider = provider >= 1 && provider <= 3 ? provider : 0;
if(safeTs > 0) tv.setTag(safeTs + ":" + safeProvider);
return tv;
}
TextView bubble(String text, boolean user, boolean animate){
TextView tv = new TextView(this);
tv.setText(text == null ? "" : text); tv.setTextColor(INK);
tv.setTextSize(fontSizePref());
tv.setLineSpacing(0, 1.35f);
tv.setTextIsSelectable(true);
tv.setFocusable(false);
tv.setFocusableInTouchMode(false);
tv.setLongClickable(true);
if(!user && !(text != null && text.startsWith("AI接続エラー"))){ tv.setAutoLinkMask(android.text.util.Linkify.WEB_URLS);
tv.setLinkTextColor(darkMode ? 0xFF8AB4F8 : 0xFF2F6BFF); }
if(user){
tv.setBackground(round(BUBBLE, 22));
tv.setPadding(dp(16), dp(10), dp(16), dp(10));
} else {
tv.setPadding(dp(4), dp(6), dp(4), dp(6));
}
LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(user? -2: -1, -2);
lp.gravity = user? Gravity.RIGHT: Gravity.LEFT;
if(user){ lp.leftMargin = dp(48); tv.setMaxWidth((int)(getResources().getDisplayMetrics().widthPixels * 0.82f)); }
lp.bottomMargin = dp(18);
tv.setOnLongClickListener(v -> {
if(user){
AlertDialog.Builder dlg = new AlertDialog.Builder(this);
if(tv.getTag() instanceof String){
try{ long ts = Long.parseLong(((String) tv.getTag()).split(":")[0]);
if(ts > 0) dlg.setTitle(new java.text.SimpleDateFormat("yyyy/M/d HH:mm")
.format(new java.util.Date(ts))); }catch(Exception ignored){} }
dlg.setItems(new CharSequence[]{"コピー", "編集して再送信"}, (d, which) -> {
if(which == 0){
if(copyToClipboard("marvel", viewText(tv)))
toast("コピーしました");
} else if(input != null) { input.setText(viewText(tv)); input.setSelection(input.length()); input.requestFocus(); }
}).show();
} else {
String info = copyToClipboard("marvel", viewText(tv)) ? "コピーしました" : "コピーできませんでした";
if(tv.getTag() instanceof String){
try{ String[] parts = ((String) tv.getTag()).split(":");
long ts = Long.parseLong(parts[0]);
int prov = parts.length > 1 ? parseProvider(parts[1], 0) : 0;
if(ts > 0) info += "（" + new java.text.SimpleDateFormat("M/d HH:mm")
.format(new java.util.Date(ts))
+ (prov > 0 ? "・" + providerName(prov) : "") + "）";
}catch(Exception ignored){} }
toast(info);
}
return true; });
if(messages != null) messages.addView(tv, lp);
if(animate){ tv.setAlpha(0f); tv.setTranslationY(dp(8));
tv.animate().alpha(1f).translationY(0).setDuration(200).start();
scrollToBottom(user); }
return tv;
}

// ---------- ネット検索ソース表示（検索を使った回答の下だけ、小さく折りたたみ） ----------
JSONArray sourcesJson(List<String[]> results){
JSONArray arr = new JSONArray();
if(results != null) for(String[] r : results){
if(r == null || r.length < 3) continue;
try{ arr.put(new JSONObject().put("title", r[0] == null ? "" : r[0])
.put("snippet", r[1] == null ? "" : r[1]).put("url", r[2] == null ? "" : r[2])); }
catch(Exception ignored){}
}
return sanitizeSources(arr);
}
void openSourceUrl(String url){
try{ startActivity(new android.content.Intent(
android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))); }
catch(Exception e){ toast("リンクを開けませんでした"); }
}
// 回答バブルの下にソースタブを足す。ソースが無ければ何も出さず null を返す
View addSourceView(TextView answerBubble, JSONArray rawSources){
JSONArray sources = sanitizeSources(rawSources);
if(sources.length() == 0 || messages == null) return null;
if(answerBubble != null
&& answerBubble.getLayoutParams() instanceof LinearLayout.LayoutParams){
LinearLayout.LayoutParams alp = (LinearLayout.LayoutParams) answerBubble.getLayoutParams();
alp.bottomMargin = dp(2);
answerBubble.setLayoutParams(alp);
}
LinearLayout box = new LinearLayout(this);
box.setOrientation(LinearLayout.VERTICAL);
box.setBackground(round(BUBBLE, 12));
LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
blp.leftMargin = dp(4); blp.rightMargin = dp(4); blp.bottomMargin = dp(6);
box.setLayoutParams(blp);
TextView header = new TextView(this);
header.setText("▸ ソース（" + sources.length() + "件）");
header.setTextColor(MUTED); header.setTextSize(12);
header.setPadding(dp(10), dp(7), dp(10), dp(7));
header.setMinHeight(dp(44)); header.setGravity(Gravity.CENTER_VERTICAL);
header.setBackground(ripple());
header.setContentDescription("ネット検索のソース" + sources.length() + "件を開く");
box.addView(header);
LinearLayout detail = new LinearLayout(this);
detail.setOrientation(LinearLayout.VERTICAL);
detail.setVisibility(View.GONE);
detail.setPadding(dp(10), 0, dp(10), dp(6));
box.addView(detail);
int linkColor = darkMode ? 0xFF8AB4F8 : 0xFF2F6BFF;
for(int i = 0; i < sources.length(); i++){
JSONObject src = sources.optJSONObject(i);
if(src == null) continue;
final String url = src.optString("url");
String title = src.optString("title");
String snippet = src.optString("snippet");
if(i > 0){
View divider = new View(this);
divider.setBackgroundColor(LINE);
detail.addView(divider, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
}
LinearLayout item = new LinearLayout(this);
item.setOrientation(LinearLayout.VERTICAL);
item.setPadding(0, dp(8), 0, dp(8));
item.setBackground(ripple());
item.setContentDescription(title + "を開く");
TextView titleTv = new TextView(this);
titleTv.setText(title); titleTv.setTextColor(linkColor); titleTv.setTextSize(13);
item.addView(titleTv);
if(!snippet.isEmpty()){
TextView snipTv = new TextView(this);
snipTv.setText(snippet); snipTv.setTextColor(MUTED); snipTv.setTextSize(12);
snipTv.setLineSpacing(0, 1.3f);
LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
slp.topMargin = dp(2);
item.addView(snipTv, slp);
}
TextView urlTv = new TextView(this);
urlTv.setText(url); urlTv.setTextColor(MUTED); urlTv.setTextSize(11);
urlTv.setMaxLines(1);
urlTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
ulp.topMargin = dp(2);
item.addView(urlTv, ulp);
item.setOnClickListener(v -> openSourceUrl(url));
detail.addView(item);
}
header.setOnClickListener(v -> {
boolean open = detail.getVisibility() != View.VISIBLE;
detail.setVisibility(open ? View.VISIBLE : View.GONE);
header.setText((open ? "▾" : "▸") + " ソース（" + sources.length() + "件）");
header.setContentDescription("ネット検索のソース" + sources.length() + "件を"
+ (open ? "閉じる" : "開く"));
if(open) scrollToBottom();
});
addToMessages(box);
return box;
}

// ---------- 知識ベース検索 ----------
void loadKb(){
try{
ByteArrayOutputStream out = new ByteArrayOutputStream();
try(InputStream in = getAssets().open("kb.json")){
byte[] buf = new byte[8192]; int n;
while((n = in.read(buf)) > 0){ out.write(buf, 0, n);
if(out.size() > 10000000) throw new Exception("kb too large"); }
}
kb = new JSONArray(out.toString("UTF-8"));
for(int i = 0; i < kb.length(); i++){ JSONObject r = kb.optJSONObject(i);
if(r != null) try{ r.put("body", r.optString("body")
.replaceAll("(?m)^出典作品:\\s*", "").trim()); }catch(Exception ignored){} }
kbTitleN = new String[kb.length()]; kbBodyN = new String[kb.length()];
for(int i = 0; i < kb.length(); i++){ JSONObject r = kb.optJSONObject(i);
kbTitleN[i] = r == null ? "" : norm(r.optString("title"));
kbBodyN[i] = r == null ? "" : norm(r.optString("body")); }
}catch(Exception e){ kb = new JSONArray(); kbTitleN = new String[0]; kbBodyN = new String[0]; kbLoadFailed = true; }
}
List<String> terms(String q){
List<String> out = new ArrayList<>();
if(q == null) return out;
Matcher m = Pattern.compile("[ァ-ヶー]{2,}[0-9]+|[ァ-ヶー]{2,}|[一-鿿]{2,}|[A-Za-z0-9]{2,}").matcher(q);
Set<String> stop = new HashSet<>(Arrays.asList("について","教えて","ください","能力","関係","違い","作品","存在","架空","ヒーロー","結末","最後","最新","面白い","公開","どうなった","あらすじ","mcu","MCU","映画何本","映画何作","何本","何作","映画","主題歌","挿入歌","聖地","小説","漫画","撮影","配信日","サントラ","フィギュア","ポスター","アニメ","ロケ地"));
while(m.find()) if(!stop.contains(m.group())) out.add(norm(m.group()).replaceAll("シーズン[0-9]+$", ""));
// 別名→本名の展開（キングピン等、タイトルに無い名前でも当たるように）
String[][] aliases = {
{"キングピン","ウィルソンフィスク"},{"デアデビル","マットマードック"},
{"スパイダーマン","ピーターパーカー"},{"アイアンマン","トニースターク"},
{"キャプテンアメリカ","スティーブロジャース"},{"レッドハルク","サディアス"},{"ハルク","ブルースバナー"},
{"ブラックウィドウ","ナターシャ"},{"ホークアイ","クリントバートン"},
{"ウルヴァリン","ローガン"},{"デッドプール","ウェイドウィルソン"},
{"スカーレットウィッチ","ワンダマキシモフ"},{"ウィンターソルジャー","バッキー"},
{"ファルコン","サムウィルソン"},{"アントマン","スコットラング"},
{"ブラックパンサー","ティチャラ"},{"キャプテンマーベル","キャロルダンヴァース"},
{"ドゥーム","ヴィクターフォンドゥーム"},{"ドクタードゥーム","ヴィクターフォンドゥーム"},
{"ソー","ソーオーディンソン"},{"アントマン","スコットラング"},
{"インビジブルウーマン","スーストームアース828"},{"ミスターファンタスティック","リードリチャーズアース828"},
{"doom","ヴィクターフォンドゥーム"},{"doomsday","ドゥームズデイ"},{"ヘフーアーリメインズ","在り続ける者"},{"ヘフー","在り続ける者"},{"セクレッドタイムライン","神聖時間軸"},{"プルーニング","剪定"},{"バリアント","変異体"},{"ネクサスイベント","分岐"},{"アース199999","アース616"},
{"battleworld","バトルワールド"},{"xmen","x-men"},{"fantastic four","ファンタスティック4"},{"eternals","エターナルズ"},{"defenders","ディフェンダーズ"},{"thunderbolts","サンダーボルツ"},{"guardians of the galaxy","ガーディアンズオブギャラクシー"},{"shang-chi","シャンチー"},{"moon knight","ムーンナイト"},{"she-hulk","ジェニファーウォルターズ"},{"ms marvel","カマラカーン"},{"ironheart","リリウィリアムズ"},{"wandavision","ワンダヴィジョン"},{"what if","ホワットイフ"},{"echo","エコー"},{"agatha all along","アガサオールアロング"},{"wonder man","サイモンウィリアムズ"},{"visionquest","ヴィジョンクエスト"},{"secret invasion","シークレットインベージョン"},{"the marvels","マーベルズ"},{"werewolf by night","ウェアウルフバイナイト"},{"born again","ボーンアゲイン"},{"endgame","エンドゲーム"},{"infinity war","インフィニティウォー"},{"civil war","シビルウォー"},{"homecoming","ホームカミング"},{"far from home","ファーフロムホーム"},{"no way home","ノーウェイホーム"},{"brand new day","ブランドニューデイ"},{"secret wars","シークレットウォーズ"},{"first steps","ファーストステップ"},{"brave new world","ブレイブニューワールド"},{"quantumania","クアントマニア"},{"multiverse of madness","マルチバースオブマッドネス"},{"love and thunder","ラブ＆サンダー"},{"wakanda forever","ワカンダフォーエバー"},{"the dark world","ダークワールド"},{"age of ultron","エイジオブウルトロン"},{"the winter soldier","ウィンターソルジャー"},{"the first avenger","ザファーストアベンジャー"},{"ragnarok","バトルロイヤル"},{"the incredible hulk","インクレディブルハルク"},{"ten rings","テンリングス"},{"deadpool and wolverine","デッドプール＆ウルヴァリン"},{"first class","FirstClass"},{"ファーストジェネレーション","FirstClass"},{"エックスメン","x-men"},{"ドーマムゥ","ドルマムゥ"},{"ゼモ","ヘルムートジモ"},{"バロンゼモ","ヘルムートジモ"},{"usエージェント","ジョンウォーカー"},{"ボイド","ヴォイド"},{"ニューアベンジャーズ","サンダーボルツ"},{"ガラクタス","ギャラクタス"},{"セントリー","ボブレイノルズ"},{"ワンラストキル","ワンラストキル"},{"パニッシャースペシャル","ワンラストキル"},{"captainamerica","スティーブロジャース"},{"secretwars","シークレットウォーズ"},{"blackpanther","ティチャラ"},{"doctorstrange","スティーヴンストレンジ"},{"blackwidow","ナターシャロマノフ"},{"wasp","ホープヴァンダイン"},{"shangchi","シャンチー"},{"msmarvel","カマラカーン"},{"moonknight","ムーンナイト"},{"shehulk","ジェニファーウォルターズ"},{"agatha","アガサハークネス"},{"wonderman","サイモンウィリアムズ"},{"ironfist","ダニーランド"},{"bornagain","ボーンアゲイン"},{"professorx","チャールズエグゼビア"},{"cyclops","スコットサマーズ"},{"storm","オロロマンロー"},{"rogue","ローグ"},{"nightcrawler","ナイトクローラー"},{"gambit","ガンビット"},{"deadpoolandwolverine","デッドプール＆ウルヴァリン"},{"fantasticfour","ファンタスティック4"},{"guardiansofthegalaxy","ガーディアンズオブギャラクシー"},{"whatif","ホワットイフ"},{"secretinvasion","シークレットインベージョン"},{"themarvels","マーベルズ"},{"werewolfbynight","ウェアウルフバイナイト"},{"プロフェッサーエックス","チャールズエグゼビア"},{"days of future past","フューチャー＆パスト"},{"apocalypse","アポカリプス"},{"dark phoenix","ダークフェニックス"},{"new mutants","ニューミュータント"},{"iron man 2","アイアンマン2"},{"iron man 3","アイアンマン3"},{"thor 2","ダークワールド"},{"thor 3","バトルロイヤル"},{"thor 4","ラブ＆サンダー"},{"captain america 2","ウィンターソルジャー"},{"captain america 3","シビルウォー"},{"captain america 4","ブレイブニューワールド"},{"avengers 2","エイジオブウルトロン"},{"avengers 3","インフィニティウォー"},{"avengers 4","エンドゲーム"},{"avengers 5","ドゥームズデイ"},{"avengers 6","シークレットウォーズ"},{"spider-man 2","ファーフロムホーム"},{"spider-man 3","ノーウェイホーム"},{"spider-man 4","ブランドニューデイ"},{"deadpool 2","Deadpool2"},{"deadpool 3","デッドプール＆ウルヴァリン"},{"ant-man 2","アントマン＆ワスプ"},{"ant-man 3","クアントマニア"},{"black panther 2","ワカンダフォーエバー"},{"doctor strange 2","マルチバースオブマッドネス"},{"captain marvel 2","マーベルズ"},{"guardians 3","VOLUME"},{"guardians of the galaxy 3","VOLUME"},{"x-men 2","X2"},{"thor","ソーオーディンソン"},
{"spiderman","ピーターパーカー"},{"ironman","トニースターク"},
{"ワールドハート","ワールドハート"},{"ジェームズ","ジェームズロジャース"},
{"ヴァレリア","ヴァレリアフォン"},{"ラトヴェリア","ドゥームシュタット"},
{"ゴッドエンペラー","ヴィクターフォンドゥーム"},{"神帝","ヴィクターフォンドゥーム"},
{"ベンおじさん","ベンパーカー"},{"メイおばさん","メイパーカー"},{"ザビエル","チャールズエグゼビア"},{"トニー","トニースターク"},{"スティーブ","スティーブロジャース"},
{"ピーター","ピーターパーカー"},{"マット","マットマードック"},
{"ワンダ","ワンダマキシモフ"},{"ブルース","ブルースバナー"},
{"ナターシャ","ナターシャロマノフ"},{"フランク","フランクキャッスル"},
{"ローガン","ウルヴァリン"},{"エリック","マグニートー"},
{"チャールズ","チャールズエグゼビア"},{"リード","リードリチャーズアース828"},
{"スー","スーストーム"},{"ジョニー","ジョニーストームアース828"},
{"アベンジャーズ4","エンドゲーム"},{"アベンジャーズ3","インフィニティウォー"},
{"アベンジャーズ2","エイジオブウルトロン"},
{"ソー2","ダークワールド"},{"ソー3","バトルロイヤル"},{"ソー4","ラブ＆サンダー"},
{"キャプテンアメリカ1","ザファーストアベンジャー"},{"キャプテンアメリカ2","ウィンターソルジャー"},{"キャプテンアメリカ4","ブレイブニューワールド"},{"アベンジャーズ5","ドゥームズデイ"},{"アベンジャーズ6","シークレットウォーズ"},{"ソー1","マイティソー"},{"xメン2","X2"},{"xメン3","Last Stand"},{"ウルヴァリン1","Origins"},{"ウルヴァリン2","The Wolverine"},{"ウルヴァリン3","Logan"},{"デッドプール1","Deadpool 2016"},{"デッドプール2","Deadpool 2 2018"},{"キャプテンアメリカ3","シビルウォー"},
{"ブラックパンサー2","ワカンダフォーエバー"},{"ドクターストレンジ2","マルチバースオブマッドネス"},{"キャプテンマーベル2","マーベルズ"},{"ガーディアンズ2","リミックス"},{"ガーディアンズ3","volume3"},
{"デッドプール1","deadpool"},{"デッドプール2","deadpool2"},{"デッドプール3","デッドプールウルヴァリン"},{"スパイダーマン1","ホームカミング"},{"スパイダーマン2","ファーフロムホーム"},{"スパイダーマン3","ノーウェイホーム"},{"スパイダーマン4","ブランドニューデイ"},
{"ファルコンアンドウィンターソルジャー","ファルコン＆ウィンターソルジャー"},
{"ロキシーズン1","ロキ"},{"キャップ","スティーブロジャース"},
{"ドクターストレンジ","スティーヴンストレンジ"},{"ストレンジ","スティーヴンストレンジ"},
{"ガーディアンズ","ガーディアンズオブギャラクシー"},
{"ファンタスティックフォー","ファンタスティック4"},
{"ff","ファンタスティック4"},{"xメン","x-men"},
{"ブランドニューデイ","ブランドニューデイ"},{"プロフェッサーx","チャールズエグゼビア"},{"アイアンフィスト","ダニーランド"},{"シーハルク","ジェニファーウォルターズ"},{"フランクリン","フランクリンリチャーズ"},{"リード","リードリチャーズアース828"},{"ワンダーマン","サイモンウィリアムズ"},{"ホワイトタイガー","ヘクターアヤラ"},{"トリシュ","パトリシアウォーカー"},{"フューリー","ニックフューリー"},{"スターロード","ピータークイル"},{"サム","サムウィルソン"},{"ホープ","ホープヴァンダイン"},{"シールド","shield"},{"グリーンゴブリン","ノーマンオズボーン"},{"ヴァルチャー","エイドリアントゥームス"},{"バルチャー","エイドリアントゥームス"},{"ミステリオ","クエンティンベック"},{"mj","ミシェルジョーンズ"},{"クアンタム領域","量子領域"},{"クアンタム","量子領域"},{"ネクサス","ワンダマキシモフ"},{"ラトベリア","ラトヴェリア"},{"アベンジャーズタワー","スタークタワー"},{"フッド","パーカーロビンス"},{"ジェン","ジェニファーウォルターズ"},{"エターナルズ","エターナルズチーム"},{"エレーナ","エレーナベロワ"},{"ジーン","ジーングレイ"},{"カーン","征服者カーン"},{"シング","ベングリム"},{"ヒューマントーチ","ジョニーストームアース828"},{"ジェシカ","ジェシカジョーンズ"},{"ミズマーベル","カマラカーン"},{"avengers","アベンジャーズ"},{"サイクロップス","スコットサマーズ"},
{"クイル","ピータークイル"},{"ガモーラ","ガモーラ"},{"ドラックス","ドラックス"},
{"ネビュラ","ネビュラ"},{"マンティス","マンティス"},{"ヨンドゥ","ヨンドゥ"},
{"シュリ","シュリ"},{"オコエ","オコエ"},{"エムバク","エムバク"},
{"カマラ","カマラカーン"},{"モニカ","モニカランボー"},{"ケイティ","ケイティチェン"},
{"シャンチー","シャンチー"},{"ウェンウー","ウェンウー"},{"ロキ","ロキ"},
{"ヘラ","ヘラ"},{"ヴァルキリー","ヴァルキリー"},{"コーグ","コーグ"},
{"loki","ロキ"},{"thanos","サノス"},{"hulk","ブルースバナー"},
{"wolverine","ウルヴァリン"},{"deadpool","ウェイドウィルソン"},
{"daredevil","マットマードック"},{"kingpin","ウィルソンフィスク"},
{"punisher","フランクキャッスル"},{"magneto","マグニートー"},
{"secretwars","シークレットウォーズ"},{"シークレットウォーズ","シークレットウォーズ"},
{"スパイディ","ピーターパーカー"},{"デップー","ウェイドウィルソン"},
{"ウルビー","ウルヴァリン"},{"キャップ","スティーブロジャース"},
{"アイアンマン","トニースターク"},{"ハルク","ブルースバナー"},
{"ワカンダ","ワカンダ"},{"アスガルド","アスガルド"},{"サンクタム","サンクタム"},
{"カレン","カレンペイジ"},{"フィスク","ウィルソンフィスク"},
{"shield","shield"},{"sword","sword"},{"kevin","kevin"},{"jarvis","jarvis"},{"friday","friday"},{"edith","edith"},
{"ストームブレイカー","ストームブレーカー"},
{"ロバートダウニー","トニースターク"},
{"在り続ける者","在り続ける者"},
{"captainamerica","スティーブロジャース"},{"doctorstrange","スティーヴンストレンジ"},
{"blackwidow","ナターシャロマノフ"},{"hawkeye","クリントバートン"},
{"antman","スコットラング"},{"blackpanther","ティチャラ"},
{"captainmarvel","キャロルダンヴァース"},{"scarletwitch","ワンダマキシモフ"},
{"wintersoldier","バッキー"},{"falcon","サムウィルソン"},
{"professorx","チャールズエグゼビア"},{"tonystark","トニースターク"},
{"steverogers","スティーブロジャース"},{"natasharomanoff","ナターシャロマノフ"},
{"peterparker","ピーターパーカー"},{"brucebanner","ブルースバナー"},
{"clintbarton","クリントバートン"},{"wandamaximoff","ワンダマキシモフ"},
{"mattmurdock","マットマードック"},{"jessicajones","ジェシカジョーンズ"},
{"lukecage","ルークケイジ"},{"dannyrand","ダニーランド"},
{"frankcastle","フランクキャッスル"},{"wilsonfisk","ウィルソンフィスク"},
{"jeangrey","ジーングレイ"},{"scottsummers","スコットサマーズ"},{"logan","ローガン"},
{"アイアマン","トニースターク"},{"スパイダマン","ピーターパーカー"},
{"ドウム","ヴィクターフォンドゥーム"},{"ブラックウイドウ","ナターシャロマノフ"},
{"ウルバリン","ローガン"},{"デッドプル","ウェイドウィルソン"},
{"エンドゲム","エンドゲーム"},{"ドゥムズデイ","ドゥームズデイ"},
{"スペースストーン","インフィニティストーン"},{"マインドストーン","インフィニティストーン"},
{"リアリティストーン","インフィニティストーン"},{"パワーストーン","インフィニティストーン"},
{"タイムストーン","インフィニティストーン"},{"ソウルストーン","インフィニティストーン"},
{"クリー","クリー人"},{"スクラル","スクラル人"},
{"ネルソンアンドマードック","ネルソン＆マードック"},
{"トアベンジャーズ","アベンジャーズ"},
{"デッドプールウルヴァリン","デッドプールウルヴァリン"},
{"ボーンアゲイン","ボーンアゲイン"},{"クアントマニア","クアントマニア"},
{"ワカンダフォーエバー","ワカンダフォーエバー"},{"ハイドラ","ヒドラ"},{"モドック","ダレンクロス"},{"modok","ダレンクロス"},{"パープルマン","ケヴィントンプソン"},{"エグゼビアスクール","エグゼビア学園"},{"ドックオック","オットーオクタビウス"},{"ドミノ","ニーナサーマン"},{"エンジェル","ウォーレンワージントン"},{"elektra","エレクトラナチオス"},{"gamora","ガモーラ"},{"nebula","ネビュラ"},{"rocket","ロケット"},{"drax","ドラックス"},{"mantis","マンティス"},{"starlord","ピータークイル"},{"bucky","バッキーバーンズ"},{"vision","ヴィジョン"},{"scarletwitch","ワンダマキシモフ"},{"captainmarvel","キャロルダンヴァース"},{"ビジョン","ヴィジョン"},{"バネッサ","ヴァネッサ"},{"バイブラニウム","ヴィブラニウム"},{"デックス","ベンジャミンポインデクスター"},{"アルドリッチキリアン","オルドリッチキリアン"},{"アルドリッチ","オルドリッチキリアン"}};
String nq = norm(q);
if(q.contains("生きてる") || q.contains("生存") || q.contains("復活")) out.add("別宇宙版");
if(q.contains("最新") || q.contains("新作") || q.contains("最近の作品")
|| q.contains("一番新しい")){
out.add("ドゥームズデイ"); }
if(q.contains("人気") || q.contains("有名") || q.contains("代表的")){
out.add("アイアンマン"); out.add("スパイダーマン"); out.add("デッドプール"); }
if(q.contains("ランキング")){
out.add("サノス"); out.add("キャロルダンヴァース"); out.add("ワンダマキシモフ");
out.add("アイアンマン"); out.add("アベンジャーズ"); }
if(q.contains("次のドラマ") || q.contains("今年のドラマ")){
out.add("ワンダーマン"); out.add("ヴィジョンクエスト"); out.add("ボーンアゲイン"); }
if(q.contains("来年のドラマ")){
out.add("ヴィジョンクエスト"); out.add("ボーンアゲインシーズン2"); }
if(q.contains("去年のドラマ")){
out.add("アイアンハート"); out.add("アガサオールアロング"); }
if(q.contains("次") && (q.contains("映画") || q.contains("作品") || q.contains("作"))){
out.add("シークレットウォーズ"); }
if(q.contains("おすすめ") || q.contains("オススメ") || q.contains("次に観る")
|| q.contains("泣ける") || q.contains("笑える") || q.contains("初心者") || q.contains("面白い映画") || q.contains("一番面白い")){
out.add("アイアンマン"); out.add("アベンジャーズ"); out.add("エンドゲーム"); }
if(q.contains("強い順") || q.contains("一番強い") || q.contains("最強") || q.contains("強さランキング")
|| q.contains("一番弱い") || q.contains("一番速い") || q.contains("一番頭") || q.contains("一番金持ち")){
if(q.contains("ミュータント")){ out.add("ジーングレイ"); out.add("エリックレーンシャー"); out.add("チャールズエグゼビア"); }
else if(q.contains("ディフェンダー")){ out.add("マットマードック"); out.add("ジェシカジョーンズ"); out.add("ルークケイジ"); out.add("ダニーランド"); }
else { out.add("サノス"); out.add("キャロルダンヴァース");
out.add("ワンダマキシモフ"); out.add("ソーオーディンソン"); } }
java.util.regex.Matcher pm = java.util.regex.Pattern.compile("フェーズ([1-6])").matcher(q);
if(pm.find()){ out.add("フェーズ" + pm.group(1)); }
else if(q.contains("順番") || q.contains("フェーズ") || q.contains("視聴順")
|| q.contains("公開順") || q.contains("作品一覧") || q.contains("映画一覧")
|| q.contains("ドラマ一覧") || q.contains("全作品")){
String ql = q.toLowerCase();
if(ql.contains("x-men") || ql.contains("xmen") || ql.contains("fox") || q.contains("エックスメン") || q.contains("Xメン")){
out.add("x-men"); out.add("logan"); out.add("deadpool"); out.add("ウルヴァリン"); }
else if(q.contains("デッドプール") || q.contains("スパイダーマン") || q.contains("ソー映画")
|| q.contains("キャプテンアメリカ") || q.contains("ガーディアンズ")
|| q.contains("アントマン") || q.contains("ドクターストレンジ")){
// 個別シリーズ一覧は汎用代表作を足さない
}
else if(q.contains("デアデビル") || q.contains("ディフェンダーズ") || q.contains("パニッシャー")
|| q.contains("ジェシカ") || q.contains("ルークケイジ") || q.contains("アイアンフィスト")){
out.add("デアデビル"); out.add("ジェシカジョーンズ"); out.add("ルークケイジ");
out.add("アイアンフィスト"); out.add("ディフェンダーズ"); }
else if(q.contains("ドラマ一覧")){
out.add("ワンダヴィジョン"); out.add("ロキ"); out.add("ホークアイ");
out.add("ムーンナイト"); out.add("ミズマーベル"); }
else { out.add("アイアンマン"); out.add("アベンジャーズ");
out.add("エンドゲーム"); out.add("ドゥームズデイ"); } }
if((q.contains("何本") || q.contains("何作")) && out.isEmpty()){
if(q.toLowerCase().contains("x-men") || q.toLowerCase().contains("xmen") || q.contains("エックスメン")){
out.add("x-men"); out.add("logan"); out.add("deadpool"); }
else { out.add("アイアンマン"); out.add("アベンジャーズ"); out.add("エンドゲーム"); } }
if(q.contains("ヴィラン") || q.contains("ラスボス") || q.contains("黒幕")){
out.add("サノス"); out.add("ヴィクターフォンドゥーム"); }
if(q.contains("息子") && (q.contains("キャップ") || q.contains("スティーブ")))
out.add(0, "ジェームズロジャース");
if(q.contains("妻") && q.contains("フィスク")) out.add(0, "ヴァネッサ");
for(String[] a: aliases){
String ak = a[0].replace(" ", "");
boolean hit = ak.matches("[a-z0-9]+")
? java.util.regex.Pattern.compile("(?<![a-z0-9])" + ak + "(?![a-z0-9])").matcher(nq).find()
: nq.contains(ak);
// 英語続編表記（ironman2等）では素のキャラ名展開を抑える
if(hit && ak.matches("[a-z-]+") && java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(ak) + "[0-9]").matcher(nq).find()) hit = false;
if(a[0].equals("ジェームズ") && (nq.contains("ウェズリー") || nq.contains("ローズ") || nq.contains("バーンズ"))) hit = false;
if(a[0].equals("ピーター") && (nq.contains("マキシモフ") || nq.contains("クイル"))) hit = false;
if(a[0].equals("スー") && nq.contains("スーツ") && !nq.replace("スーツ","").contains("スー")) hit = false;
if(a[0].equals("フッド") && (nq.contains("フッドの一団") || nq.contains("ブラザーフッド"))) hit = false;
if(a[0].equals("ホープ") && nq.contains("シュロットマン")) hit = false;
if(a[0].equals("ジェン") && nq.contains("ジェントーラ")) hit = false;
if(a[0].equals("サム") && (nq.contains("スタイン") || nq.contains("ガスリー"))) hit = false;
if(a[0].equals("エレーナ") && nq.contains("カルデナス")) hit = false;
if(a[0].equals("ジーン") && nq.contains("デウルフ")) hit = false;
if(a[0].equals("エリック") && (nq.contains("サヴィン") || nq.contains("キルモンガー") || nq.contains("ゲルデン"))) hit = false;
if(a[0].equals("カーン") && (nq.contains("カマラ") || nq.contains("ユスフ") || nq.contains("ムニーバ") || nq.contains("アーミル"))) hit = false;
if(a[0].equals("シング") && nq.contains("マンシング")) hit = false;
if(a[0].equals("ハルク") && nq.contains("シーハルク")
&& !nq.replace("シーハルク", "").contains("ハルク")) hit = false;
if(a[0].equals("ソー") && (nq.contains("ソース") || nq.contains("ソード") || nq.contains("ソウル") || nq.contains("ソーシャル") || nq.contains("エピソード"))
&& !nq.replace("ソース","").replace("ソード","").replace("ソウル","").replace("ソーシャル","").replace("エピソード","").contains("ソー")) hit = false;
if(a[0].equals("スー") && (nq.contains("スーパー") || nq.contains("スーツケース"))
&& !nq.replace("スーパー","").replace("スーツケース","").contains("スー")) hit = false;
if(a[0].equals("マット") && nq.contains("マットレス")
&& !nq.replace("マットレス","").contains("マット")) hit = false;
if(hit && !out.contains(a[1])) out.add(a[1]); }
return out;
}
List<String> universes(String q){
List<String> u = new ArrayList<>();
if(q == null) return u;
if(q.contains("ウルヴァリン")||q.contains("x-men")||q.contains("ミュータント")||q.contains("マグニートー")||q.contains("プロフェッサー")||q.contains("サイクロップス")||q.contains("オロロ")||q.replace("ドローグ","").contains("ローグ")||q.contains("ガンビット")||q.contains("センチネル")) u.add("fox-xmen");
if(q.contains("デアデビル")||q.contains("キングピン")||q.contains("ジェシカ")||q.contains("パニッシャー")||q.contains("ルークケイジ")||q.contains("アイアンフィスト")||q.contains("エレクトラ")||q.contains("ボーンアゲイン")||(q.contains("マット")&&q.contains("カレン"))) u.add("defenders");
if(q.contains("アベンジャーズ")||q.contains("アイアンマン")||q.contains("インフィニティ")||q.contains("mcu")||q.contains("ドゥームズデイ")||q.contains("バトルワールド")||q.contains("ドゥーム")||q.contains("サノス")||(q.contains("デッドプール")&&q.contains("ウルヴァリン"))||q.contains("スパイダーマン")||q.contains("ピーターパーカー")) u.add("mcu");
return u;
}
String norm(String t){
if(t == null) return "";
StringBuilder sb = new StringBuilder();
for(char c: t.toCharArray()) sb.append(c == 'ゔ' ? 'ヴ' : c >= 'ぁ' && c <= 'ん' ? (char)(c + 0x60) : c);
return sb.toString().replace("・", "").replace(" ", "").replace("　", "")
.replace("：", "").replace(":", "").replace("／", "").replace("/", "")
.replace("（", "").replace("）", "").replace("＆", "").replace("&", "").replace(".", "").toLowerCase(); }
List<JSONObject> search(String q){
if(q == null) q = "";
if(kb == null || kbTitleN == null || kbBodyN == null) return new ArrayList<>();
int kbN = Math.min(kb.length(), Math.min(kbTitleN.length, kbBodyN.length));
String rawQ = q;
q = norm(q);
List<String> us = universes(q);
List<String> ts = terms(rawQ);
// クエリを2文字ずつの断片に割る（あいまい検索）。重複断片は1回だけ数える
List<String> frags = new ArrayList<>();
String core = q.replaceAll("[^ァ-ヶー一-鿿a-z0-9]", "").replace("mcu", "");
String fragCore = core.length() > 200 ? core.substring(0, 200) : core;
for(int i = 0; i + 2 <= fragCore.length(); i++){
String f = fragCore.substring(i, i + 2);
if(!frags.contains(f)) frags.add(f);
}
// 断片の珍しさ（よく出る断片ほど軽く、珍しい断片ほど重く）
Map<String,Double> fragW = new HashMap<>();
for(String f: frags){
Integer cached = dfCache.get(f);
int df = cached == null ? 0 : cached;
if(cached == null){
for(int i = 0; i < kbN; i++)
if(kbTitleN[i] != null && kbBodyN[i] != null && (kbTitleN[i].contains(f) || kbBodyN[i].contains(f))) df++;
if(dfCache.size() > 5000) dfCache.clear();
dfCache.put(f, df);
}
fragW.put(f, Math.log(1.0 + (double)kbN / (1 + df)));
}
List<JSONObject> hits = new ArrayList<>();
Map<JSONObject,Double> score = new HashMap<>();
for(int i = 0; i < kbN; i++){
JSONObject r = kb.optJSONObject(i); if(r == null) continue;
if(!us.isEmpty() && !us.contains(r.optString("universe"))) continue;
String title = kbTitleN[i] == null ? "" : kbTitleN[i], body = kbBodyN[i] == null ? "" : kbBodyN[i];
double sc = 0;
if(core.length() >= 2 && title.contains(core)) sc += 100;
if(title.length() >= 3 && core.contains(title)) sc += 60;
if(title.length() >= 2 && core.equals(title)) sc += 80;
for(String t: ts){
if(title.equals(t)) sc += 70;
else if(title.contains(t)) sc += 40;
else if(body.contains(t)) sc += 15;
}
for(String f: frags){
Double fw = fragW.get(f); double w = fw == null ? 0 : fw;
if(title.contains(f)) sc += w * 2.5;
else if(body.contains(f)) sc += w * 0.5;
}
double baseSc = sc;
if(baseSc >= 6 && "character".equals(r.optString("kind"))){
sc += 3;
for(String t: ts) if(title.startsWith(t)) { sc += 12; break; }
if(rawQ.contains("能力") || rawQ.contains("強い") || rawQ.contains("弱点")
|| rawQ.contains("何者") || rawQ.contains("正体") || rawQ.contains("本名")
|| rawQ.contains("年齢") || rawQ.contains("何歳")
|| rawQ.contains("出身") || rawQ.contains("性格")) sc += 15;
// 生死質問は本人のキャラ記録（生死・最終状態入り）を最優先
if(rawQ.contains("死") || rawQ.contains("生きてる") || rawQ.contains("生存")
|| rawQ.contains("復活")){
for(String t: ts) if(t.length() >= 3 && title.contains(t)){ sc += 40; break; } }
}
if(baseSc >= 6 && "event".equals(r.optString("kind"))){
sc += 2;
if(rawQ.contains("結末") || rawQ.contains("最後") || rawQ.contains("死")
|| rawQ.contains("犠牲") || rawQ.contains("どうなった")
|| rawQ.contains("あらすじ") || rawQ.contains("内容")
|| rawQ.contains("戦い") || rawQ.contains("決戦")
|| rawQ.contains("事件")) sc += 18;
if((rawQ.contains("死") || rawQ.contains("最期") || rawQ.contains("犠牲"))
&& (title.contains("死") || title.contains("最期") || title.contains("犠牲"))) sc += 25;
if((rawQ.contains("死") || rawQ.contains("最期"))
&& (title.contains("誕生") || title.contains("結成"))) sc -= 25;
}
if(baseSc >= 6 && "work".equals(r.optString("kind"))){
sc += 4;
if(rawQ.contains("映画") || rawQ.contains("作品") || rawQ.contains("あらすじ")
|| rawQ.contains("何本") || rawQ.contains("何作")) sc += 25;
if(rawQ.contains("結末") || rawQ.contains("あらすじ")) sc += 35;
if(rawQ.contains("いつ公開") || rawQ.contains("公開日")
|| rawQ.contains("何シーズン") || rawQ.contains("順番")
|| rawQ.contains("時系列") || rawQ.contains("公開順")
|| rawQ.contains("フェーズ") || rawQ.contains("続編")
|| rawQ.contains("ポストクレジット")) sc += 30;
}
if(baseSc >= 6 && "organization".equals(r.optString("kind"))
&& (rawQ.contains("チーム") || rawQ.contains("組織") || rawQ.contains("メンバー")
|| rawQ.contains("って何") || rawQ.contains("とは")
|| rawQ.contains("リーダー") || rawQ.contains("何人")
|| rawQ.contains("結成") || rawQ.contains("解散")
|| rawQ.contains("本部") || rawQ.contains("拠点")
|| rawQ.contains("基地") || rawQ.contains("学校")
|| rawQ.contains("目的"))) sc += 40;
if(baseSc >= 6 && "item".equals(r.optString("kind"))
&& (rawQ.contains("って何") || rawQ.contains("とは") || rawQ.contains("何個")
|| rawQ.contains("武器") || rawQ.contains("盾") || rawQ.contains("アーマー")
|| rawQ.contains("スーツ") || rawQ.contains("マント") || rawQ.contains("弓"))) sc += 35;
if(baseSc >= 6 && "relationship".equals(r.optString("kind"))
&& (rawQ.contains("関係") || rawQ.contains("親子") || rawQ.contains("兄弟")
|| rawQ.contains("夫婦") || rawQ.contains("恋人") || rawQ.contains("父")
|| rawQ.contains("母") || rawQ.contains("兄") || rawQ.contains("姉")
|| rawQ.contains("弟") || rawQ.contains("妹") || rawQ.contains("親友")
|| rawQ.contains("叔母") || rawQ.contains("叔父") || rawQ.contains("娘")
|| rawQ.contains("息子") || rawQ.contains("妻") || rawQ.contains("夫")
|| rawQ.contains("敵") || rawQ.contains("宿敵")
|| rawQ.contains("ライバル") || rawQ.contains("味方")
|| rawQ.contains("仲間") || rawQ.contains("相棒")
|| rawQ.contains("師匠") || rawQ.contains("先生")
|| rawQ.contains("弟子") || rawQ.contains("親友")
|| rawQ.contains("友達") || rawQ.contains("友人")
|| rawQ.contains("恋人") || rawQ.contains("彼女")
|| rawQ.contains("彼氏") || rawQ.contains("家族")
|| rawQ.contains("上司") || rawQ.contains("部下")
|| rawQ.contains("同僚") || rawQ.contains("後継者")
|| rawQ.contains("継承") || rawQ.contains("分身")
|| rawQ.contains("変異体") || rawQ.contains("クローン")
|| rawQ.contains("バージョン") || rawQ.contains("別宇宙")
|| rawQ.contains("子供") || rawQ.contains("子ども")
|| rawQ.contains("娘") || rawQ.contains("親")
|| rawQ.contains("両親") || rawQ.contains("父親")
|| rawQ.contains("母親") || rawQ.contains("兄")
|| rawQ.contains("弟") || rawQ.contains("姉")
|| rawQ.contains("妹") || rawQ.contains("祖父")
|| rawQ.contains("祖母") || rawQ.contains("孫")
|| rawQ.contains("叔父") || rawQ.contains("叔母")
|| rawQ.contains("伯父") || rawQ.contains("伯母")
|| rawQ.contains("いとこ") || rawQ.contains("従兄弟")
|| rawQ.contains("従姉妹") || rawQ.contains("養父")
|| rawQ.contains("養母") || rawQ.contains("養子")
|| rawQ.contains("義父") || rawQ.contains("義母")
|| rawQ.contains("義理") || rawQ.contains("元恋人")
|| rawQ.contains("元妻") || rawQ.contains("元夫")
|| rawQ.contains("婚約者") || rawQ.contains("結婚相手")
|| rawQ.contains("配偶者") || rawQ.contains("パートナー")
|| rawQ.contains("協力者") || rawQ.contains("助手")
|| rawQ.contains("秘書") || rawQ.contains("生徒")
|| rawQ.contains("教え子") || rawQ.contains("後輩")
|| rawQ.contains("先輩") || rawQ.contains("右腕")
|| rawQ.contains("懐刀") || rawQ.contains("側近")
|| rawQ.contains("手下") || rawQ.contains("子分"))) sc += 35;
if("relationship".equals(r.optString("kind"))){
if((rawQ.contains("姉") || rawQ.contains("妹"))
&& (title.contains("姉妹") || title.contains("姉弟"))) sc += 30;
if((rawQ.contains("兄") || rawQ.contains("弟"))
&& (title.contains("兄弟") || title.contains("姉弟"))) sc += 30;
if(rawQ.contains("父") && (title.contains("父子") || title.contains("親子"))) sc += 30;
if(rawQ.contains("母") && (title.contains("母子") || title.contains("親子") || title.contains("保護者"))) sc += 30;
if(rawQ.contains("親友") && title.contains("親友")) sc += 30;
if((rawQ.contains("友達") || rawQ.contains("友人")) && (title.contains("友人") || title.contains("親友") || title.contains("義姉妹"))) sc += 30;
if((rawQ.contains("師匠") || rawQ.contains("弟子") || rawQ.contains("先生")) && title.contains("師弟")) sc += 30;
if((rawQ.contains("妻") || rawQ.contains("夫") || rawQ.contains("結婚") || rawQ.contains("配偶者")) && title.contains("夫婦")) sc += 30;
if((rawQ.contains("恋人") || rawQ.contains("彼女") || rawQ.contains("彼氏")) && title.contains("恋人")) sc += 30;
if(rawQ.contains("相棒") && (title.contains("相棒") || title.contains("共闘"))) sc += 30;
if(rawQ.contains("養父") && title.contains("養父子")) sc += 30;
if((rawQ.contains("敵") || rawQ.contains("宿敵")) && (title.contains("敵対") || title.contains("宿敵"))) sc += 30;
if(rawQ.contains("父親") && (title.contains("実の父子") || title.contains("養父子"))) sc += 30;
if(rawQ.contains("娘") && (title.contains("父娘") || title.contains("母娘"))) sc += 30;
if(rawQ.contains("息子") && (title.contains("父子") || title.contains("母子"))) sc += 30;
if((rawQ.contains("叔母") || rawQ.contains("伯母") || rawQ.contains("おば")) && title.contains("叔母")) sc += 30;
if((rawQ.contains("叔父") || rawQ.contains("伯父") || rawQ.contains("おじ")) && title.contains("叔父")) sc += 30;
if(rawQ.contains("甥") && title.contains("叔母甥")) sc += 30;
if(rawQ.contains("兄妹") && (title.contains("兄妹") || title.contains("姉弟"))) sc += 30;
if(rawQ.contains("家族") && (title.contains("夫婦") || title.contains("父子") || title.contains("母子") || title.contains("父娘") || title.contains("母娘") || title.contains("親子"))) sc += 30;
if(rawQ.contains("姉弟") && title.contains("姉弟")) sc += 30;
if((rawQ.contains("従姉弟") || rawQ.contains("従兄弟")) && title.contains("従姉弟")) sc += 30;
}
if(("relationship".equals(r.optString("kind")) || "event".equals(r.optString("kind")))
&& !rawQ.contains("親友")
&& (rawQ.contains("子供") || rawQ.contains("子ども") || rawQ.contains("親")
|| rawQ.contains("関係") || rawQ.contains("親子"))){
int nameHits = 0;
for(String t: ts) if(t.length() >= 3 && title.contains(t)) nameHits++;
if(nameHits >= 2) sc += 60;
else if(nameHits == 1 && title.contains("親子")) sc += 40;
}
// 別版レコードは、別版を聞かれていない限り本家より後ろに
if(!rawQ.contains("別宇宙") && !rawQ.contains("別版") && !rawQ.contains("トビー")
&& !rawQ.contains("アンドリュー") && !rawQ.contains("10005")
&& !rawQ.contains("838") && !rawQ.contains("828")
&& (r.optString("title").contains("（別宇宙") || (r.optString("title").contains("版）") && !r.optString("title").contains("（MCU版）")) || r.optString("title").contains("（アース")))
sc -= 18;
if(sc >= 12){ hits.add(r); score.put(r, sc); }
}
hits.sort((a, b) -> Double.compare(score.getOrDefault(b, 0.0), score.getOrDefault(a, 0.0)));
if(hits.isEmpty()) return hits;
// 上位と大きく離れたノイズはAIへ渡さない。関係レコードは最大4件まで
double top = score.getOrDefault(hits.get(0), 0.0);
List<JSONObject> out = new ArrayList<>();
int evCount = 0, workCount = 0;
for(JSONObject r: hits){
if(score.getOrDefault(r, 0.0) < Math.max(12, Math.min(top, 60) * 0.30)) continue;
if("relationship".equals(r.optString("kind"))) continue;
if("event".equals(r.optString("kind")) && evCount >= 4) continue;
if("work".equals(r.optString("kind")) && workCount >= 3) continue;
if("event".equals(r.optString("kind"))) evCount++;
if("work".equals(r.optString("kind"))) workCount++;
out.add(r);
if(out.size() >= 8) break;
}
if(out.size() < 8) for(JSONObject r: hits){
if(out.size() >= 8) break;
if(score.getOrDefault(r, 0.0) < Math.max(12, Math.min(top, 60) * 0.30)) continue;
if("relationship".equals(r.optString("kind")) || out.contains(r)) continue;
out.add(r);
}
int rel = 0;
for(JSONObject r: hits){
if(!"relationship".equals(r.optString("kind"))) continue;
if(score.getOrDefault(r, 0.0) < Math.max(12, Math.min(top, 60) * 0.30)) continue;
out.add(r);
if(++rel >= (rawQ.contains("関係") ? 4 : 2) || out.size() >= 10) break;
}
// 関係を聞かれている質問では、関係レコードを末尾に回さずスコア順に並べ直す
if(rawQ.contains("関係") || rawQ.contains("親友") || rawQ.contains("友達")
|| rawQ.contains("友人") || rawQ.contains("妻") || rawQ.contains("夫")
|| rawQ.contains("恋人") || rawQ.contains("父親") || rawQ.contains("母親")
|| rawQ.contains("師匠") || rawQ.contains("相棒") || rawQ.contains("娘")
|| rawQ.contains("息子") || rawQ.contains("兄弟") || rawQ.contains("姉妹")
|| rawQ.contains("父") || rawQ.contains("母") || rawQ.contains("兄")
|| rawQ.contains("姉") || rawQ.contains("弟") || rawQ.contains("妹")
|| rawQ.contains("子供") || rawQ.contains("子ども") || rawQ.contains("家族")
|| rawQ.contains("叔母") || rawQ.contains("叔父") || rawQ.contains("敵")
|| rawQ.contains("味方") || rawQ.contains("彼女") || rawQ.contains("彼氏"))
out.sort((a, b) -> Double.compare(score.getOrDefault(b, 0.0), score.getOrDefault(a, 0.0)));
// 複数世界が検出された質問では、各世界から最低2件は文脈に入れる
if(us.size() > 1 && out.size() >= 4){
for(String u: us){
int have = 0;
for(JSONObject r: out) if(u.equals(r.optString("universe"))) have++;
for(JSONObject r: hits){
if(have >= 2) break;
if(!u.equals(r.optString("universe")) || out.contains(r)) continue;
for(int i = out.size() - 1; i >= 0; i--){
String ou = out.get(i).optString("universe");
if(ou.equals(u)) continue;
int other = 0;
for(JSONObject x: out) if(ou.equals(x.optString("universe"))) other++;
if(other > 2){ out.set(i, r); have++; break; }
}
}
}
}
return out;
}

String kbBreakdown(){
if(kb == null) return "0件";
int mcu = 0, fox = 0, def = 0;
for(int i = 0; i < kb.length(); i++){
JSONObject r = kb.optJSONObject(i); if(r == null) continue;
if("mcu".equals(r.optString("universe"))) mcu++;
else if("fox-xmen".equals(r.optString("universe"))) fox++;
else if("defenders".equals(r.optString("universe"))) def++;
}
return "MCU " + mcu + " / FOX X-MEN " + fox + " / Defenders " + def;
}
String appVersion(){ try{ String v = getPackageManager().getPackageInfo(getPackageName(),0).versionName;
return v == null || v.isEmpty() ? "?" : v; }catch(Exception e){ return "?"; } }
String buildDate(){ try{ long ms = getPackageManager().getPackageInfo(getPackageName(),0).lastUpdateTime;
if(ms <= 0) return "?";
return new java.text.SimpleDateFormat("yyyy/M/d").format(new java.util.Date(ms));
}catch(Exception e){ return "?"; } }
String providerName(int p){ return p==1?"Groq":p==2?"OpenRouter":p==3?"Gemini":"なし"; }
int nextProvider(int p){
for(int i = 2; i <= 4; i++){
int n = p >= 1 && p <= 3 ? (p + i - 1) % 3 + 1 : i - 1;
if(countApiKeys(n) > 0) return n;
}
return p >= 1 && p <= 3 ? p : 1;
}
String thinkingLevel(){
String raw = prefString("thinking");
String v = raw.isEmpty() ? "high" : raw.trim().toLowerCase();
return "low".equals(v) || "medium".equals(v) ? v : "high";
}
JSONObject geminiThinkingConfig(String model) throws Exception {
String m = model == null ? "" : model.toLowerCase();
if(m.contains("2.5")) return new JSONObject().put("thinkingBudget", thinkingBudget());
return new JSONObject().put("thinkingLevel", thinkingLevel());
}
int thinkingBudget(){ String v = thinkingLevel();
return "low".equals(v) ? 1024 : "medium".equals(v) ? 8192 : 24576; }
// プロバイダ間フォールバック: 選択中→キー設定済みの他プロバイダ順に試す
// 戻り値 [回答テキスト, 使用プロバイダ番号]
String[] callAiFallback(String prompt, int primary) throws Exception {
return callAiFallback(prompt, primary, false);
}
String[] callAiFallback(String prompt, int primary, boolean ignoreCancel) throws Exception {
if(prompt == null) prompt = "";
lastAttemptErrors = "";
java.util.List<ApiKeyEntry> attempts = apiKeyAttempts(primary);
StringBuilder errors = new StringBuilder();
for(int ai = 0; ai < attempts.size(); ai++){
if(thinking && genDeadlineMs > 0 && System.currentTimeMillis() > genDeadlineMs) throw new Exception("生成が長すぎるため中止しました");
ApiKeyEntry entry = attempts.get(ai);
try{ String t = callAi(prompt, entry.provider, entry.key, entry.model);
if(t == null || t.trim().isEmpty()) throw new Exception("空の応答");
lastAttemptErrors = errors.toString();
return new String[]{ t, String.valueOf(entry.provider) }; }
catch(Exception e){
if(cancelled && !ignoreCancel) throw e;
String em = String.valueOf(e.getMessage()).toLowerCase();
if(!noThinkingParam[entry.provider] && (em.contains("thinking") || em.contains("reasoning")
|| em.contains("unsupported") || em.contains("not supported")
|| (entry.provider == 2 && em.contains("http 400")))){
noThinkingParam[entry.provider] = true;
try{ String t = callAi(prompt, entry.provider, entry.key, entry.model);
if(t == null || t.trim().isEmpty()) throw new Exception("空の応答");
lastAttemptErrors = errors.toString();
return new String[]{ t, String.valueOf(entry.provider) }; }
catch(Exception e3){ e = e3; }
}
if(errors.length() > 0) errors.append(" / ");
errors.append(entry.label).append(": ").append(e.getMessage());
// 代替キーが無いときだけ、少し待って同じキーを1回再試行
if(attempts.size() == 1){
try{ Thread.sleep(1200);
if(cancelled && !ignoreCancel) throw new Exception("中止しました");
String t = callAi(prompt, entry.provider, entry.key, entry.model);
if(t == null || t.trim().isEmpty()) throw new Exception("空の応答");
lastAttemptErrors = errors.toString();
return new String[]{ t, String.valueOf(entry.provider) }; }
catch(Exception e2){ if(cancelled && !ignoreCancel) throw e2; }
}
}
}
throw new Exception(errors.length() == 0 ? "APIキーが未設定" : errors.toString());
}
String callAi(String prompt, int provider, String key) throws Exception {
return callAi(prompt, provider, key, ""); }
String callAi(String prompt, int provider, String key, String keyModel) throws Exception {
if(prompt == null) prompt = "";
if(key == null) key = "";
if(provider == 3){
JSONObject req = new JSONObject();
req.put("contents", new JSONArray().put(new JSONObject()
.put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
String gm = keyModel == null ? "" : keyModel.trim();
if(gm.isEmpty()) gm = providerDefaultModel(3);
if(!noThinkingParam[3]) req.put("generationConfig", new JSONObject().put("thinkingConfig", geminiThinkingConfig(gm)));
if(gm.startsWith("models/")) gm = gm.substring(7);
gm = java.net.URLEncoder.encode(gm, "UTF-8").replace("+", "%20");
URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + gm + ":generateContent");
HttpURLConnection c = (HttpURLConnection) url.openConnection(); registerConn(c);
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setConnectTimeout(15000); c.setReadTimeout(60000);
c.setRequestProperty("Content-Type", "application/json");
c.setRequestProperty("x-goog-api-key", key);
try(java.io.OutputStream os = c.getOutputStream()){ os.write(req.toString().getBytes(StandardCharsets.UTF_8)); }
String raw = readAll(c);
JSONObject resp = new JSONObject(raw);
if(lastHttpCode >= 400 || resp.has("error"))
throw new Exception(httpErrorText(lastHttpCode, raw));
String t = geminiText(resp);
if(t.isEmpty()) throw new Exception("空の応答（ブロックされた可能性）");
return t;
}
String base = provider == 1 ? "https://api.groq.com/openai/v1" : "https://openrouter.ai/api/v1";
String model = keyModel == null ? "" : keyModel.trim();
if(model.isEmpty()) model = providerDefaultModel(provider);
JSONObject req = new JSONObject();
req.put("model", model);
req.put("messages", new JSONArray().put(new JSONObject()
.put("role", "user").put("content", prompt)));
if(!noThinkingParam[provider]){ if(provider == 2) req.put("reasoning", new JSONObject().put("effort", thinkingLevel()));
else req.put("reasoning_effort", thinkingLevel()); }
URL url = new URL(base + "/chat/completions");
HttpURLConnection c = (HttpURLConnection) url.openConnection(); registerConn(c);
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setConnectTimeout(15000); c.setReadTimeout(60000);
c.setRequestProperty("Content-Type", "application/json");
c.setRequestProperty("Authorization", "Bearer " + key);
if(provider == 2){
c.setRequestProperty("HTTP-Referer", "https://marvel-ai.local");
c.setRequestProperty("X-Title", "MARVEL AI");
}
try(java.io.OutputStream os = c.getOutputStream()){ os.write(req.toString().getBytes(StandardCharsets.UTF_8)); }
String raw = readAll(c);
JSONObject resp = new JSONObject(raw);
if(lastHttpCode >= 400 || resp.has("error"))
throw new Exception(httpErrorText(lastHttpCode, raw));
String t = openAiText(resp);
if(t.isEmpty()) throw new Exception("空の応答");
return t;
}

// ストリーミング版: 部分テキストを onChunk に流す。1文字も出ずに失敗したら例外
String callAiStream(String prompt, int provider, String key, String keyModel,
java.util.function.Consumer<String> onChunk) throws Exception {
if(prompt == null) prompt = "";
if(key == null) key = "";
if(onChunk == null) onChunk = s -> {};
StringBuilder full = new StringBuilder();
boolean[] truncated = {false};
if(provider == 3){
JSONObject req = new JSONObject();
req.put("contents", new JSONArray().put(new JSONObject()
.put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))));
String gm = keyModel == null ? "" : keyModel.trim();
if(gm.isEmpty()) gm = providerDefaultModel(3);
if(!noThinkingParam[3]) req.put("generationConfig", new JSONObject().put("thinkingConfig", geminiThinkingConfig(gm)));
if(gm.startsWith("models/")) gm = gm.substring(7);
gm = java.net.URLEncoder.encode(gm, "UTF-8").replace("+", "%20");
URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + gm
+ ":streamGenerateContent?alt=sse");
HttpURLConnection c = (HttpURLConnection) url.openConnection(); registerConn(c);
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setConnectTimeout(15000); c.setReadTimeout(90000);
c.setRequestProperty("Content-Type", "application/json");
c.setRequestProperty("x-goog-api-key", key);
try(java.io.OutputStream os = c.getOutputStream()){ os.write(req.toString().getBytes(StandardCharsets.UTF_8)); }
if(c.getResponseCode() >= 400){
String raw = readAll(c);
throw new Exception(httpErrorText(c.getResponseCode(), raw));
}
try(BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))){
String line;
while((line = br.readLine()) != null){
if(cancelled) break;
if(!line.startsWith("data:")) continue;
try{
JSONObject resp = new JSONObject(line.substring(5).trim());
if(resp.has("error")){ if(full.length() == 0){ JSONObject eo = resp.optJSONObject("error");
throw new Exception(eo != null ? eo.optString("message", "ストリームエラー") : resp.optString("error", "ストリームエラー")); }
truncated[0] = true; }
JSONArray cands = resp.optJSONArray("candidates");
if(cands == null || cands.length() == 0) continue;
JSONObject cand0 = cands.optJSONObject(0);
String fr = cand0 == null ? "" : cand0.optString("finishReason");
if(fr.equals("MAX_TOKENS") || fr.equals("SAFETY") || fr.equals("RECITATION")) truncated[0] = true;
JSONObject content0 = cand0 == null ? null : cand0.optJSONObject("content");
JSONArray parts = content0 == null ? null : content0.optJSONArray("parts");
if(parts == null) continue;
for(int i = 0; i < parts.length(); i++){
JSONObject part = parts.optJSONObject(i);
if(part == null || part.optBoolean("thought")) continue;
String tx = part.optString("text", "");
if(!tx.isEmpty()){ full.append(tx); onChunk.accept(full.toString()); }
}
}catch(JSONException ignored){}
}
} finally { c.disconnect(); }
} else {
String base = provider == 1 ? "https://api.groq.com/openai/v1" : "https://openrouter.ai/api/v1";
String model = keyModel == null ? "" : keyModel.trim();
if(model.isEmpty()) model = providerDefaultModel(provider);
JSONObject req = new JSONObject();
req.put("model", model);
req.put("stream", true);
req.put("messages", new JSONArray().put(new JSONObject()
.put("role", "user").put("content", prompt)));
if(!noThinkingParam[provider]){
if(provider == 2) req.put("reasoning", new JSONObject().put("effort", thinkingLevel()));
else req.put("reasoning_effort", thinkingLevel());
}
URL url = new URL(base + "/chat/completions");
HttpURLConnection c = (HttpURLConnection) url.openConnection(); registerConn(c);
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setConnectTimeout(15000); c.setReadTimeout(90000);
c.setRequestProperty("Content-Type", "application/json");
c.setRequestProperty("Authorization", "Bearer " + key);
if(provider == 2){
c.setRequestProperty("HTTP-Referer", "https://marvel-ai.local");
c.setRequestProperty("X-Title", "MARVEL AI");
}
try(java.io.OutputStream os = c.getOutputStream()){ os.write(req.toString().getBytes(StandardCharsets.UTF_8)); }
if(c.getResponseCode() >= 400){
String raw = readAll(c);
throw new Exception(httpErrorText(c.getResponseCode(), raw));
}
try(BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))){
String line;
while((line = br.readLine()) != null){
if(cancelled) break;
if(!line.startsWith("data:")) continue;
String data = line.substring(5).trim();
if(data.equals("[DONE]")) break;
try{
JSONObject resp = new JSONObject(data);
if(resp.has("error")){ if(full.length() == 0){ JSONObject eo = resp.optJSONObject("error");
throw new Exception(eo != null ? eo.optString("message", "ストリームエラー") : resp.optString("error", "ストリームエラー")); }
truncated[0] = true; }
JSONArray choices = resp.optJSONArray("choices");
if(choices == null || choices.length() == 0) continue;
JSONObject choice0 = choices.optJSONObject(0);
String fr2 = choice0 == null ? "" : choice0.optString("finish_reason");
if(fr2.equals("length") || fr2.equals("content_filter")) truncated[0] = true;
JSONObject delta = choice0 == null ? null : choice0.optJSONObject("delta");
String tx = "";
if(delta != null){
Object dc = delta.opt("content");
if(dc instanceof String) tx = (String) dc;
else if(dc instanceof JSONArray){
StringBuilder dsb = new StringBuilder();
JSONArray darr = (JSONArray) dc;
for(int di = 0; di < darr.length(); di++){
JSONObject dp = darr.optJSONObject(di);
if(dp != null) dsb.append(dp.optString("text", "")); }
tx = dsb.toString(); } }
if(!tx.isEmpty()){ full.append(tx); onChunk.accept(full.toString()); }
}catch(JSONException ignored){}
}
} finally { c.disconnect(); }
}
if(full.length() == 0 && !cancelled) throw new Exception("空の応答");
if(truncated[0] && full.length() > 0) full.append("\n（途中で切れたかも）");
return full.toString();
}
// ストリーミング＋フォールバック（最初の文字が出る前の失敗だけ次プロバイダへ）
String[] callAiStreamFallback(String prompt, int primary,
java.util.function.Consumer<String> onChunk) throws Exception {
if(prompt == null) prompt = "";
lastAttemptErrors = "";
final java.util.function.Consumer<String> chunkCb = onChunk == null ? s -> {} : onChunk;
java.util.List<ApiKeyEntry> attempts = apiKeyAttempts(primary);
StringBuilder errors = new StringBuilder();
for(int ai = 0; ai < attempts.size(); ai++){
if(thinking && genDeadlineMs > 0 && System.currentTimeMillis() > genDeadlineMs) throw new Exception("生成が長すぎるため中止しました");
ApiKeyEntry entry = attempts.get(ai);
boolean[] got = {false};
try{
String text = callAiStream(prompt, entry.provider, entry.key, entry.model, s -> { got[0] = true; chunkCb.accept(s); });
if((text == null || text.trim().isEmpty()) && !got[0]) throw new Exception("空の応答");
lastAttemptErrors = errors.toString();
return new String[]{ text == null ? "" : text, String.valueOf(entry.provider) };
}catch(Exception e){
if(cancelled || got[0]) throw e;
String em = String.valueOf(e.getMessage()).toLowerCase();
if(!noThinkingParam[entry.provider] && (em.contains("thinking") || em.contains("reasoning")
|| em.contains("unsupported") || em.contains("not supported")
|| (entry.provider == 2 && em.contains("http 400")))){
noThinkingParam[entry.provider] = true;
try{
String text = callAiStream(prompt, entry.provider, entry.key, entry.model, s -> { got[0] = true; chunkCb.accept(s); });
return new String[]{ text, String.valueOf(entry.provider) };
}catch(Exception e3){ e = e3; if(got[0]) throw e; }
}
if(attempts.size() == 1){
try{ Thread.sleep(1200);
if(cancelled) throw new Exception("中止しました");
String text = callAiStream(prompt, entry.provider, entry.key, entry.model, s -> { got[0] = true; chunkCb.accept(s); });
return new String[]{ text, String.valueOf(entry.provider) };
}catch(Exception e2){ if(cancelled || got[0]) throw e2; e = e2; }
}
if(errors.length() > 0) errors.append(" / ");
errors.append(entry.label).append(": ").append(e.getMessage());
}
}
throw new Exception(errors.length() == 0 ? "APIキーが未設定" : errors.toString());
}

// --- ネット検索（考察・未確定・KBにない質問のときだけ。KBで分かることは検索しない） ---
// 「調べて」単独の追従指示は直前の質問を検索対象として引き継ぐ。
// これがないと作品名も「評価」も消え、評価経路が発動せず結果ゼロになる。
// 検索はプロバイダ/キーのfallbackとは独立に、この対象で実行し、
// 結果はどのプロバイダが答えても同じプロンプトに入る。
String effectiveWebQuery(String q, String prevUser){
if(q == null) return "";
String t = q.trim();
if(prevUser == null || prevUser.trim().isEmpty() || t.length() > 14) return q;
boolean explicit = false;
for(String w : new String[]{"調べて","しらべて","調べろ","しらべろ","検索して","ググって","ぐぐって","ネットで調べ","ネット検索"})
if(t.contains(w)) explicit = true;
if(!explicit) return q;
for(String w : new String[]{"評価","ランキング","興行収入","レビュー","スコア","ロッテントマト","ろってんとまと"})
if(t.contains(w)) return q;
return prevUser.trim() + " " + t;
}
boolean needsWebSearch(String q, List<JSONObject> hits){
// 検索するのは「分かっていないこと」と「考察系」だけ。通常の事実質問では
// 絶対に検索しない。UNKNOWN記録がヒットに混ざっただけでは検索せず、
// 最上位ヒットがUNKNOWNのときだけ未確定事項とみなす。
if(q == null || q.trim().isEmpty()) return false;
// 否定・作中時間の言い回しはトリガーにしない（「調べてない」「何分後」等）
for(String neg : new String[]{"調べてない","しらべてない","調べなくて","しらべなくて",
"検索しないで","評価しないで","考察しないで","調べないで","しらべないで","ネットで調べない",
"KBだけで","知識ベースだけで","評価はしないで","考察はいらない","身長は聞いてない","体重は聞いてない","年齢は聞いてない",
"何分後","何分前","何分間"}) q = q.replace(neg, "");
if(q.trim().isEmpty()) return false;
String[] theory = {"考察","深読み","伏線","予想して","噂","リーク","都市伝説","裏設定",
"ネットでは","ネットの意見","どう思う","どうなると思う","今後の展開","予想は",
"同一人物","同じ人物なの","本人なの","別人なの","明言され","明示され",
"確定してる","確定してない","分かってない","わかってない","正体は誰",
// 明示的にネットで調べろと言われたら必ず検索（表記ゆれ含む）
"調べて","しらべて","調べろ","しらべろ","調べてほしい","しらべてほしい",
"検索して","検索しろ","ググって","ぐぐって","ネットで調べ","ネットでしらべ","ネット検索",
// 評価・ランキング等KBにない数字系
"評価","ランキング","興行収入","レビュー","スコア","満足度","ロッテントマト","ろってんとまと","rotten tomatoes",
"声優","俳優","キャスト","監督は誰","脚本","配信されて","配信日","レンタル",
"上映時間","何分","チケット","円盤","ブルーレイ","グッズ","予告編","主題歌","身長","体重","何歳","年齢","誕生日","血液型","趣味","好物","口癖",
"どこで観れる","続編はいつ","続編の公開","発売日","撮影地","名言","カメオ","imdb",
"ロケ地","サントラ","挿入歌","制作費","観客動員","動員数","吹替","字幕版","imax","パンフレット","ノベライズ","フィギュア","ポスター","聖地巡礼","前売り","上映館","一番強い","最強","どっちが強い","どちらが強い","強さランキング"};
String ql = q.toLowerCase();
for(String w : theory) if(ql.contains(w)) return true;
if(q.matches("(?s).*シーズン[0-9]+.*(ある|いつ|予定|やる|制作).*")) return true;
if(hits == null || hits.isEmpty()) return q.trim().length() >= 6;
JSONObject top = hits.get(0);
return top != null && "UNKNOWN".equals(top.optString("classification"));
}
String stripHtml(String h){
if(h == null) return "";
String t = h.replaceAll("(?s)<[^>]+>", " ");
t = t.replace("&amp;","&").replace("&lt;","<").replace("&gt;",">")
.replace("&quot;","\"").replace("&#39;","'").replace("&nbsp;"," ");
return t.replaceAll("\\s+", " ").trim();
}
String httpText(String url, String postBody, String ua) throws Exception {
HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
c.setConnectTimeout(6000); c.setReadTimeout(8000);
c.setRequestProperty("User-Agent", ua);
c.setRequestProperty("Accept-Language", "ja,en;q=0.8");
if(postBody != null){
c.setRequestMethod("POST"); c.setDoOutput(true);
c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
try(OutputStream os = c.getOutputStream()){ os.write(postBody.getBytes(StandardCharsets.UTF_8)); }
}
int code = c.getResponseCode();
if(code >= 400) throw new Exception("HTTP " + code);
try(InputStream is = c.getInputStream()){
ByteArrayOutputStream bos = new ByteArrayOutputStream();
byte[] buf = new byte[8192]; int n;
while((n = is.read(buf)) > 0){ bos.write(buf, 0, n); if(bos.size() > 600000) break; }
return bos.toString("UTF-8");
} finally { c.disconnect(); }
}
// 検索ワードはAIに考えさせる（質問＋KBヒット名から1〜2個、検索時のみ追加1回、
// フォールバック使用）。失敗時はキーワード抽出方式。質問文そのままは検索しない。
// メモリ・会話履歴・個人情報は入れない。結果は関連性フィルタを通し、無関係な
// 結果は捨てる（ソース表示もプロンプト投入もしない）。経路は
// DuckDuckGo Lite > Marginalia > Wikipedia（最後の手段、タイトル一致のみ）。
List<String> webKeywords(String q, List<JSONObject> hits){
List<String> kws = new ArrayList<>();
String[] stop = {"マーベル","marvel","考察","ネタバレ","明言","正体","予想","伏線","深読み","噂","リーク","どう思う","調べて","しらべて","ネット","評価","ランキング"};
java.util.function.Consumer<String> add = w -> {
if(w == null) return;
String t = w.trim().replaceAll("^[・/／:：()（）「」『』]+|[・/／:：()（）「」『』]+$", "");
if(t.length() < 3) return;
for(String st : stop) if(st.equalsIgnoreCase(t)) return;
if(!kws.contains(t)) kws.add(t);
};
if(q != null){
Matcher qm = Pattern.compile("[『「]([^』」]{3,30})[』」]").matcher(q);
while(qm.find()) add.accept(qm.group(1));
Matcher km = Pattern.compile("[ァ-ヶー][ァ-ヶー・]{2,}").matcher(q);
while(km.find()) add.accept(km.group());
}
if(hits != null) for(int i = 0; i < Math.min(6, hits.size()) && kws.size() < 4; i++){
JSONObject r = hits.get(i); if(r == null) continue;
String kind = r.optString("kind");
if(!"character".equals(kind) && !"work".equals(kind)) continue;
for(String part : r.optString("title").split("[／/:：]")){
String t = part.replaceAll("（[^）]*）", "").trim();
if(!t.isEmpty() && (q != null && q.contains(t) || kws.size() < 3)) add.accept(t);
}
}
return kws.size() > 4 ? kws.subList(0, 4) : kws;
}
String webQuerySuffix(String q){
if(q == null) return "考察";
if(q.contains("ランキング")) return "ランキング";
if(q.contains("興行収入")) return "興行収入";
if(q.contains("声優") || q.contains("キャスト") || q.contains("俳優")) return "キャスト 声優";
if(q.contains("評価") || q.contains("レビュー") || q.contains("スコア")) return "評価 レビュー";
if(q.contains("配信") || q.contains("レンタル") || q.contains("どこで観れる")) return "配信";
if(q.contains("上映時間") || q.contains("何分")) return "上映時間";
if(q.contains("続編")) return "続編 公開日";
return "考察";
}
String buildWebQuery(String q, List<JSONObject> hits){
List<String> kws = webKeywords(q, hits);
if(!kws.isEmpty()) return String.join(" ", kws) + " " + webQuerySuffix(q);
String t = q == null ? "" : q.trim();
return (t.length() > 40 ? t.substring(0, 40) : t) + " " + webQuerySuffix(q);
}
// 再生成・再試行は、その質問がそのチャットの最新質問のときだけ許可
// （古いボタンのクロージャが新しいQ&Aを上書き・孤立回答化しないため）
boolean isLatestQuestion(long chatId, String fq){
if(chatId != currentChatId || fq == null) return false;
JSONObject c = chatById(chatId);
JSONArray ms = c == null ? null : c.optJSONArray("messages");
if(ms == null) return false;
for(int i = ms.length() - 1; i >= 0; i--){
JSONObject m = ms.optJSONObject(i);
if(m != null && "user".equals(m.optString("role")))
return fq.equals(m.optString("text"));
}
return false;
}
List<String> parseAiQueries(String text){
List<String> out = new ArrayList<>();
if(text == null) return out;
for(String line : text.split("\n")){
String t = line.replaceFirst("^\\s*(?:[-*・]|\\d+[.)、])\\s*", "")
.trim().replaceAll("^[「」『』\"']+|[「」『』\"']+$", "").trim();
if(t.length() >= 3 && t.length() <= 60 && !t.contains("。") && !t.contains("http")
&& !out.contains(t)) out.add(t);
if(out.size() >= 2) break;
}
return out;
}
List<String> aiWebQueries(String q, List<JSONObject> hits){
try{
if(cancelled || !hasAnyApiKey()) return new ArrayList<>();
StringBuilder names = new StringBuilder();
if(hits != null) for(int i = 0; i < Math.min(5, hits.size()); i++){
JSONObject r = hits.get(i); if(r == null) continue;
String t = r.optString("title"); if(t.isEmpty()) continue;
if(names.length() > 0) names.append(" / ");
names.append(t.length() > 40 ? t.substring(0, 40) : t);
}
String prompt = "MARVEL作品についてネットで調べるための検索ワードを考えて（考察・未確定事項や、評価・ランキング等の数字）。\n"
+ "質問: " + (q == null ? "" : q.trim().length() > 200 ? q.trim().substring(0, 200) : q.trim()) + "\n"
+ "関連する名前: " + names + "\n"
+ "検索エンジンで関連記事が見つかる短いキーワード列を1〜2行だけ出力して。"
+ "各行はスペース区切りで3〜5語、キャラ名・作品名と、質問に応じた語（考察・ネタバレ・評価・ランキング等）を含める。質問が「ネットでしらべて」等の短い指示だけなら、関連する名前から調べる対象を推測する。"
+ "説明・番号・引用符はなし。質問文をそのまま書かない。";
String[] r = callAiFallback(prompt, 0);
return r != null && r.length > 0 ? parseAiQueries(r[0]) : new ArrayList<>();
}catch(Exception e){ return new ArrayList<>(); }
}
String normWeb(String t){
return t == null ? "" : t.replaceAll("[・\\s／/:：\\-]", "").toLowerCase();
}
boolean relevantWebResult(String title, String snip, List<String> keywords,
String q, boolean titleOnly){
if(keywords == null || keywords.isEmpty() || title == null) return false;
boolean castAsked = q != null && (q.contains("声優") || q.contains("俳優")
|| q.contains("吹き替え") || q.contains("キャスト"));
if(!castAsked && (title.contains("声優") || title.contains("俳優"))) return false;
String nt = normWeb(title), ns = normWeb(snip);
int snipHits = 0; boolean longHit = false;
for(String k : keywords){
String nk = normWeb(k); if(nk.isEmpty()) continue;
if(nt.contains(nk)) return true;
if(ns.contains(nk)){ snipHits++; if(k.length() >= 6) longHit = true; }
}
return !titleOnly && (snipHits >= 2 || longHit);
}
List<String> queryKeywords(String searchQuery, String q, List<JSONObject> hits){
List<String> kws = new ArrayList<>();
String[] stop = {"マーベル","marvel","考察","ネタバレ","明言","正体","予想","伏線","深読み","噂","リーク","どう思う","調べて","しらべて","ネット","評価","ランキング"};
if(searchQuery != null) for(String tok : searchQuery.split("[\\s　]+")){
String t = tok.trim(); if(t.length() < 3) continue;
boolean isStop = false;
for(String st : stop) if(st.equalsIgnoreCase(t)) isStop = true;
if(!isStop && !kws.contains(t)) kws.add(t);
}
return kws.isEmpty() ? webKeywords(q, hits) : kws;
}

String ratingSite(String q){
if(q == null) return "";
String ql = q.toLowerCase();
if(ql.contains("ろってんとまと") || ql.contains("ロッテントマト")
|| ql.contains("ロッテン・トマト") || ql.contains("rotten tomatoes")) return "Rotten Tomatoes";
if(ql.contains("imdb") || ql.contains("あいえむでぃーびー")) return "IMDb";
if(ql.contains("metacritic") || ql.contains("メタクリティック")) return "Metacritic";
return "";
}
List<String> workTitles(String q, List<JSONObject> hits){
List<String> titles = new ArrayList<>();
if(hits != null) for(int i = 0; i < Math.min(8, hits.size()); i++){
JSONObject r = hits.get(i); if(r == null) continue;
if(!"work".equals(r.optString("kind"))) continue;
String t = r.optString("title").replaceAll("（[^）]*）", "").trim();
if(!t.isEmpty() && !titles.contains(t)) titles.add(t);
}
titles.sort((a, b) -> {
int sa = (q != null && (q.replace("／","").contains(a.replace("／",""))
|| q.contains(a.substring(a.lastIndexOf("／") + 1)))) ? 0 : 1;
int sb = (q != null && (q.replace("／","").contains(b.replace("／",""))
|| q.contains(b.substring(b.lastIndexOf("／") + 1)))) ? 0 : 1;
return sa != sb ? sa - sb : a.length() - b.length();
});
if(titles.isEmpty()){
List<String> kws = webKeywords(q, hits);
kws.remove("ろってんとまと"); kws.remove("ロッテントマト");
if(!kws.isEmpty()) titles.add(String.join(" ", kws.subList(0, Math.min(2, kws.size()))));
}
return titles.size() > 2 ? titles.subList(0, 2) : titles;
}
String snippetAround(String text, String[] terms){
if(text == null || text.isEmpty()) return "";
String low = text.toLowerCase();
for(String term : terms){
int from = 0;
while(true){
int i = low.indexOf(term.toLowerCase(), from);
if(i < 0) break;
String seg = text.substring(Math.max(0, i - 60),
Math.min(text.length(), i + 320)).replaceAll("\\s+", " ").trim();
if(seg.contains("%") || seg.contains("/10") || seg.contains("/100")) return seg;
from = i + term.length();
}
}
return "";
}
JSONObject wikiJson(String lang, String queryString) throws Exception {
return new JSONObject(httpText("https://" + lang + ".wikipedia.org/w/api.php?"
+ queryString, null, "MARVEL-AI/7.0 (personal Android app)"));
}
// 評価系はWikipedia作品記事（ja→en言語間リンク）本文からスコア箇所を取る。
// DDG Liteはbot判定、Marginaliaは400で落ちることがあるための確実な経路。
List<String[]> wikipediaRatingResults(String q, List<JSONObject> hits){
List<String[]> out = new ArrayList<>();
String site = ratingSite(q);
if(site.isEmpty() && q != null && !q.contains("評価") && !q.contains("スコア")
&& !q.contains("レビュー")) return out;
String[] terms = site.isEmpty()
? new String[]{"Rotten Tomatoes", "Metacritic", "IMDb", "ロッテントマト"}
: new String[]{site};
for(String title : workTitles(q, hits)){
if(cancelled) break;
try{
JSONObject data = wikiJson("ja", "action=query&list=search&format=json&srlimit=5&srsearch="
+ URLEncoder.encode(title.replace("／", " "), "UTF-8"));
JSONArray arr = data.optJSONObject("query") == null ? null
: data.optJSONObject("query").optJSONArray("search");
if(arr == null) continue;
String[] parts = title.split("[／/\\s]+");
String last = parts[parts.length - 1];
List<String> cands = new ArrayList<>();
for(int i = 0; i < arr.length(); i++){
JSONObject r = arr.optJSONObject(i); if(r == null) continue;
String t = r.optString("title");
if(!t.isEmpty() && normWeb(t).contains(normWeb(last))) cands.add(t);
}
cands.sort((a, b) -> {
int sa = a.contains("映画") ? 0 : 1, sb = b.contains("映画") ? 0 : 1;
if(sa != sb) return sa - sb;
int ea = normWeb(a).equals(normWeb(title)) ? 0 : 1;
int eb = normWeb(b).equals(normWeb(title)) ? 0 : 1;
return ea != eb ? ea - eb : a.length() - b.length();
});
for(int ci = 0; ci < Math.min(3, cands.size()) && out.isEmpty(); ci++){
String cand = cands.get(ci);
JSONObject d2 = wikiJson("ja", "action=query&prop=extracts|langlinks&explaintext=1"
+ "&lllang=en&format=json&titles=" + URLEncoder.encode(cand, "UTF-8"));
JSONObject pages = d2.optJSONObject("query") == null ? null
: d2.optJSONObject("query").optJSONObject("pages");
if(pages == null || pages.length() == 0) continue;
JSONObject pg = pages.optJSONObject(pages.names().getString(0));
if(pg == null) continue;
String[] jaTerms = new String[terms.length + 1];
System.arraycopy(terms, 0, jaTerms, 0, terms.length);
jaTerms[terms.length] = "ロッテントマト";
String snip = snippetAround(pg.optString("extract"), jaTerms);
String page = cand;
String url = "https://ja.wikipedia.org/wiki/"
+ URLEncoder.encode(cand.replace(" ", "_"), "UTF-8");
String enTitle = "";
JSONArray ll = pg.optJSONArray("langlinks");
if(ll != null) for(int i = 0; i < ll.length(); i++){
JSONObject e = ll.optJSONObject(i);
if(e != null && "en".equals(e.optString("lang"))) enTitle = e.optString("*");
}
if(!enTitle.isEmpty()){
JSONObject d3 = wikiJson("en", "action=query&prop=extracts&explaintext=1"
+ "&format=json&titles=" + URLEncoder.encode(enTitle, "UTF-8"));
JSONObject epages = d3.optJSONObject("query") == null ? null
: d3.optJSONObject("query").optJSONObject("pages");
if(epages != null && epages.length() > 0){
JSONObject epg = epages.optJSONObject(epages.names().getString(0));
String esnip = epg == null ? "" : snippetAround(epg.optString("extract"), terms);
if(!esnip.isEmpty()){ snip = esnip; page = enTitle;
url = "https://en.wikipedia.org/wiki/"
+ URLEncoder.encode(enTitle.replace(" ", "_"), "UTF-8"); }
}
}
if(!snip.isEmpty()) out.add(new String[]{page, snip, url});
}
if(!out.isEmpty()) break;
}catch(Exception ignored){}
}
return out;
}
List<String[]> webSearchResults(String q, List<JSONObject> hits){
List<String> queries = aiWebQueries(q, hits);
String site = ratingSite(q);
if(!site.isEmpty() || (q != null && (q.contains("評価") || q.contains("スコア")
|| q.contains("レビュー") || q.contains("満足度")))){
for(String t : workTitles(q, hits)){
String dq = (t.replace("／", " ") + " " + (site.isEmpty() ? "評価" : site)).trim();
if(!queries.contains(dq)) queries.add(dq);
}
}
if(queries.isEmpty()) queries.add(buildWebQuery(q, hits));
List<String[]> results = new ArrayList<>(); // [title, snippet, url]
Set<String> seen = new HashSet<>();
for(String[] r : wikipediaRatingResults(q, hits))
if(seen.add(r[2])) results.add(r);
for(String query : queries){
if(results.size() >= 2 || cancelled) break;
List<String> keywords = queryKeywords(query, q, hits);
try{ // DuckDuckGo Lite（キー不要・非公式。bot判定で失敗することがある）
String html = httpText("https://lite.duckduckgo.com/lite/",
"q=" + URLEncoder.encode(query, "UTF-8"),
"Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36");
Matcher lm = Pattern.compile("(?s)<a[^>]+class=['\"][^'\"]*result-link[^'\"]*['\"][^>]*href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>").matcher(html);
Pattern snipPat = Pattern.compile("(?s)<td[^>]+class=['\"][^'\"]*result-snippet[^'\"]*['\"][^>]*>(.*?)</td>");
List<int[]> linkPos = new ArrayList<>(); List<String[]> linkData = new ArrayList<>();
while(lm.find()){ linkPos.add(new int[]{lm.start(), lm.end()});
linkData.add(new String[]{lm.group(1), lm.group(2)}); }
for(int li = 0; li < linkData.size() && results.size() < 6; li++){
String[] ld = linkData.get(li);
int segEnd = li + 1 < linkPos.size() ? linkPos.get(li + 1)[0] : html.length();
Matcher sm = snipPat.matcher(html.substring(linkPos.get(li)[1], segEnd));
String snipPos = sm.find() ? stripHtml(sm.group(1)) : "";
String url = ld[0].replace("&amp;", "&");
int u = url.indexOf("uddg=");
if(u >= 0){ String enc = url.substring(u + 5); int amp = enc.indexOf('&');
if(amp >= 0) enc = enc.substring(0, amp);
try{ url = URLDecoder.decode(enc, "UTF-8"); }catch(Exception ignored){} }
String title = stripHtml(ld[1]);
String snip = snipPos;
if(!title.isEmpty() && relevantWebResult(title, snip, keywords, q, false)
&& seen.add(url)) results.add(new String[]{title, snip, url});
}
}catch(Exception ignored){}
if(results.size() < 3 && !cancelled){
try{ // Marginalia公式API（publicキー・共有レート制限）
String json = httpText("https://api2.marginalia-search.com/search?query="
+ URLEncoder.encode(query, "UTF-8") + "&count=5", null, "MARVEL-AI/7.0 (personal Android app)");
JSONArray arr = new JSONObject(json).optJSONArray("results");
if(arr != null) for(int i = 0; i < arr.length() && results.size() < 6; i++){
JSONObject r = arr.optJSONObject(i); if(r == null) continue;
String url = r.optString("url"), title = stripHtml(r.optString("title"));
String snip = stripHtml(r.optString("description", r.optString("snippet")));
if(!title.isEmpty() && relevantWebResult(title, snip, keywords, q, false)
&& seen.add(url)) results.add(new String[]{title, snip, url});
}
}catch(Exception ignored){}
}
if(results.isEmpty() && !cancelled){
try{ // Wikipediaは考察に弱く無関係結果が多いので最後の手段。タイトル一致のみ
String json = httpText("https://ja.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch="
+ URLEncoder.encode(query, "UTF-8"), null, "MARVEL-AI/7.0 (personal Android app)");
JSONObject qq = new JSONObject(json).optJSONObject("query");
JSONArray arr = qq == null ? null : qq.optJSONArray("search");
if(arr != null) for(int i = 0; i < arr.length() && results.size() < 6; i++){
JSONObject r = arr.optJSONObject(i); if(r == null) continue;
String title = r.optString("title");
String url = "https://ja.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(" ", "_"), "UTF-8");
String snip = stripHtml(r.optString("snippet"));
if(!title.isEmpty() && relevantWebResult(title, snip, keywords, q, true)
&& seen.add(url)) results.add(new String[]{title, snip, url});
}
}catch(Exception ignored){}
}
}
return results;
}
// 検索結果をプロンプト用テキストにする（表示用ソースは sourcesJson 側）
String formatWebResults(List<String[]> results){
if(results == null || results.isEmpty()) return "";
StringBuilder sb = new StringBuilder();
for(int i = 0; i < results.size(); i++){
String[] r = results.get(i);
sb.append("[").append(i + 1).append("] ").append(r[0]).append("\n");
if(!r[1].isEmpty()) sb.append(r[1].length() > 300 ? r[1].substring(0, 300) + "…" : r[1]).append("\n");
if(!r[2].isEmpty()) sb.append(r[2]).append("\n");
sb.append("\n");
}
return sb.toString();
}

void autoMemory(String q, String ans, int provider, String key){
if(q == null || ans == null || q.length() < 8) return;
new Thread(() -> {
try{
StringBuilder existing = new StringBuilder();
if(memory != null) for(int i = Math.max(0, memory.length() - 30); i < memory.length(); i++)
existing.append("- ").append(memory.optString(i)).append("\n");
String mp = "次の会話から、次回以降の会話で役立つ覚えておくべきことを1行で要約してください。"
+ "ユーザーの好み・観た作品・意見・約束など。特になければ「なし」とだけ答えてください。"
+ "既存メモリと重複する内容や、一時的な話題は覚えないでください。"
+ "既存メモリの更新になる場合は、更新後の内容を1行で答えてください。\n"
+ (existing.length() > 0 ? "既存メモリ:\n" + existing : "")
+ "ユーザー: " + q + "\nAI: " + (ans.length() > 800 ? ans.substring(0, 800) : ans);
String[] mr = callAiFallback(mp, 0, true);
if(mr == null || mr.length == 0 || mr[0] == null) return;
String m = mr[0].trim().split("\\n")[0].trim()
.replaceAll("^[・\\-\\s「『\"]+", "").replaceAll("[」』\"]+$", "")
.replaceAll("[。．.]$", "").trim();
if(!m.equals("なし") && !m.startsWith("なし") && !m.endsWith("？") && !m.endsWith("?")
&& m.length() > 3 && m.length() < 200)
runOnUiThread(() -> { if(addMemory(m)) maybeAutoCompactMemory(); });
}catch(Exception ignored){}
}).start();
}
void jaInput(EditText et){
if(et == null) return;
et.setInputType(android.text.InputType.TYPE_CLASS_TEXT
| android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
et.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
| android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
et.setOnEditorActionListener((v, actionId, ev) -> {
if(actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE){
android.view.inputmethod.InputMethodManager imm =
(android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
if(imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
v.clearFocus();
return true;
}
return false; });
}
void restoreIme(boolean hadFocus){
if(!hadFocus || input == null) return;
input.requestFocus();
input.setSelection(input.length());
android.view.inputmethod.InputMethodManager imm =
(android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
if(imm != null) imm.restartInput(input);
}
void resetSendBtn(){
if(sendBtn != null){ sendBtn.setText("↑");
sendBtn.setContentDescription("送信");
String cur = inputText();
sendBtn.setAlpha(cur.trim().isEmpty() ? 0.35f : 1f);
try{ ((GradientDrawable)sendBtn.getBackground()).setColor(cur.trim().isEmpty() ? 0xFFB0B0B0 : INK); }catch(Exception ignored){} }
}
String friendlyError(String em){
if(em == null) em = "";
String low = em.toLowerCase();
// "rate"単独の部分一致は "generated" 等にも当たるので、制限系の語句で判定する
if(low.contains("429") || low.contains("rate limit") || low.contains("rate_limit")
|| low.contains("ratelimit") || low.contains("quota")
|| low.contains("too many requests")) return "APIの利用制限にかかったみたい。少し待って再試行してね。\n" + em;
if(low.contains("401") || low.contains("403") || low.contains("api key")
|| low.contains("unauthorized") || low.contains("permission"))
return "APIキーが違うか権限がないみたい。設定を確認してね。\n" + em;
if(low.contains("404") || low.contains("model") && (low.contains("not found") || low.contains("does not exist") || low.contains("invalid")))
return "モデル名が違うみたい。設定のモデル名を確認してね。\n" + em;
if(low.contains("400") || low.contains("bad request"))
return "リクエストが長すぎるか形式が合わないみたい。\n" + em;
if(low.contains("timeout") || low.contains("timed out"))
return "応答が遅くてタイムアウトした。\n" + em;
if(low.contains("unable to resolve host") || low.contains("unknownhost")
|| low.contains("network") || low.contains("connect"))
return "ネットワークに繋がらないみたい。\n" + em;
return em;
}
void ask(String q){ ask(q, false); }
void ask(String q, boolean regen){ ask(q, regen, regen); }
void ask(String q, boolean regen, boolean removeLast){
if(thinking || q == null || q.trim().isEmpty()) return;
if(q.length() > 10000){ q = q.substring(0, 10000);
toast("長いので10000字までで送るね"); }
final String fq = q;
// 「覚えてる？」みたいな質問では保存しない。命令形のときだけ直接保存
if(fq.trim().matches("(?s)^(覚えて|覚えといて|メモして)[:：、 ].*")
|| fq.trim().matches("(?s).*って(覚えて|覚えといて|メモして)[。！!]*$")
|| fq.trim().matches("(?s).+を(覚えて|覚えといて)[。！!]*$")){
addMemory(fq);
}
final boolean replaceLast = removeLast;
if(!regen) { denialRetried = false; if(currentChatId == -1 && messages != null) messages.removeAllViews(); bubble(fq, true); appendMessage("user", fq); }
final long askChatId = pendingAskChatId != -2 ? pendingAskChatId : currentChatId;
pendingAskChatId = -2;
final boolean inputHadFocus = input != null && input.isFocused();
boolean followUp = fq.contains("それ") || fq.contains("その後") || fq.contains("彼の")
|| fq.contains("彼女の") || fq.contains("あれ") || fq.contains("もっと詳しく");
final String webQ = effectiveWebQuery(fq, recentUserText());
List<JSONObject> hitsTmp = search(followUp || !webQ.equals(fq) ? webQ : fq);
if(hitsTmp.isEmpty() && fq.length() < 14) hitsTmp = search(fq + " " + recentUserText());
final List<JSONObject> hits = hitsTmp;
// ヒットなしでもAIに聞く（知識ベース外として扱う）
StringBuilder ctx = new StringBuilder();
StringBuilder hitTitles = new StringBuilder();
java.util.Set<String> hitUniverses = new java.util.HashSet<>();
for(JSONObject r : hits){
hitTitles.append("「").append(r.optString("title")).append("」");
hitUniverses.add(r.optString("universe"));
}
java.util.Set<String> seenTitles = new java.util.HashSet<>();
boolean dupTitle = false;
for(JSONObject r : hits) if(!seenTitles.add(r.optString("title"))) dupTitle = true;
java.util.Set<String> seenFirsts = new java.util.HashSet<>();
boolean dupFirst = false;
for(JSONObject r : hits){
if(!"character".equals(r.optString("kind"))) continue;
String t = r.optString("title");
String first = t.split("・")[0].split("（")[0].split(" /")[0];
if(!seenFirsts.add(first)) dupFirst = true;
}
final String universeHint = (hitUniverses.size() > 1
? "ヒット記録は複数世界にまたがっている。世界ごとに分けて話し、混同しないこと。\n" : "")
+ (dupTitle ? "同名の記録が複数ある。世界と種類（キャラ/作品/組織等）で区別して話すこと。\n" : "")
+ (dupFirst ? "同じ名前のキャラが複数候補にいる。どれのことか断定せず、世界や名字で区別するか聞き返すこと。\n" : "");
for(int i = 0; i < hits.size(); i++){
JSONObject r = hits.get(i);
ctx.append("[").append(i+1).append("] (").append(r.optString("universe"))
.append("/").append(r.optString("kind"))
.append("/").append(r.optString("classification")).append(") ")
.append(r.optString("title")).append("\n");
int bodyCap = i < 3 ? 1600 : 800;
ctx.append(r.optString("body").length() > bodyCap
? r.optString("body").substring(0, bodyCap) + "…" : r.optString("body"))
.append("\n出典: ").append(r.optString("source")).append("\n\n");
}
android.content.SharedPreferences sp = prefs();
        boolean overrideUsed = providerOverride != 0;
        int rawProvider = providerOverride != 0 ? providerOverride
: providerPref(sp) == 0 ? 0
: firstPriorityProvider() != 0 ? firstPriorityProvider() : providerPref(sp);
final int provider = rawProvider < 0 || rawProvider > 3 ? 0 : rawProvider;
providerOverride = 0;
        java.util.List<ApiKeyEntry> attemptsTmp = apiKeyAttempts(provider);
        final String key = attemptsTmp.isEmpty() ? "" : attemptsTmp.get(0).key;
boolean anyKey = hasAnyApiKey();
if(provider == 0 || !anyKey){
lastUsedProvider = 0;
if(replaceLast){ JSONObject rc0 = chatById(askChatId);
if(rc0 != null){ JSONArray rm0 = rc0.optJSONArray("messages");
if(rm0 != null && rm0.length() > 0
&& "assistant".equals(rm0.optJSONObject(rm0.length()-1) == null ? "" : rm0.optJSONObject(rm0.length()-1).optString("role")))
rm0.remove(rm0.length()-1); } }
if(hits.isEmpty()){
String ans = "それは知識ベースにないな。キャラ名や作品名を入れて聞いてくれると当たりやすいよ。AIプロバイダを設定してくれたら、そっちでも調べられる。";
bubble(ans, false); appendMessage("assistant", ans);
maybeGenerateTitle(currentChatId);
return;
}
StringBuilder sb = new StringBuilder();
for(int i = 0; i < Math.min(5, hits.size()); i++){
JSONObject r = hits.get(i);
String body = r.optString("body").replaceAll("\\s+", " ").trim();
// KBのみモードでは本文丸ごとでなく冒頭2文だけ見せる
int cut = -1, dots = 0;
for(int j = 0; j < body.length() && dots < 2; j++)
if(body.charAt(j) == '。'){ dots++; cut = j + 1; }
if(cut > 0 && cut < body.length()) body = body.substring(0, cut);
if(body.length() > 300) body = body.substring(0, 300) + "…";
sb.append(r.optString("title")).append("\n").append(body).append("\n\n―\n\n");
}
if(hits.size() > 5) sb.append("ほか").append(hits.size() - 5).append("件の記録もあるよ。\n\n");
sb.append("AIプロバイダを設定すると、雑談みたいに答えられるようになる。");
String ans = sb.toString().trim();
bubble(ans, false); appendMessage("assistant", ans);
maybeGenerateTitle(currentChatId);
return;
}
thinking = true; genDeadlineMs = System.currentTimeMillis() + 240000;
if(sendBtn != null){ sendBtn.setText("■"); sendBtn.setAlpha(1f);
sendBtn.setContentDescription("生成を中止"); }
if(micBtn != null){ micBtn.setEnabled(false); micBtn.setAlpha(0.35f); }
cancelled = false;
TextView tv = bubble("考え中…", false);
android.animation.ObjectAnimator pulse = android.animation.ObjectAnimator.ofFloat(tv, "alpha", 0.35f, 1f);
tv.setOnClickListener(v -> { if(!thinking) return; cancelGeneration(); pulse.cancel(); tv.setAlpha(1f); tv.setText("中止しています…"); });
tv.setOnLongClickListener(v -> {
toastLong(hits.isEmpty() ? "KBヒットなし（AIの知識で回答）" : "ヒット: " + hitTitles);
return true; });
pulse.setDuration(650); pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE); pulse.start();
final long thinkStart = System.currentTimeMillis();
final String thinkLabel = "考え中…";
Runnable[] ticker = new Runnable[1];
ticker[0] = () -> {
if(!thinking || tv.getParent() == null) return;
if(viewText(tv).startsWith("考え中")){
long sec = (System.currentTimeMillis() - thinkStart) / 1000;
if(sec >= 3) tv.setText(thinkLabel + " " + sec + "秒");
tv.postDelayed(ticker[0], 1000);
} };
tv.postDelayed(ticker[0], 3000);
new Thread(() -> {
genThread.set(Boolean.TRUE);
try{
String countHint = "";
if(fq.contains("何本") || fq.contains("何作") || fq.contains("何件")
|| fq.contains("何シーズン") || fq.contains("作品数") || fq.contains("映画の数")){
int[] counts = new int[3];
int[] unreleased = new int[3];
for(int i = 0; kb != null && i < kb.length(); i++){
JSONObject r = kb.optJSONObject(i);
if(r == null || !"work".equals(r.optString("kind"))) continue;
int ui = "mcu".equals(r.optString("universe")) ? 0
: "fox-xmen".equals(r.optString("universe")) ? 1
: "defenders".equals(r.optString("universe")) ? 2 : -1;
if(ui < 0) continue;
counts[ui]++;
if(r.optString("title").contains("未公開") || r.optString("body").contains("未公開作品"))
unreleased[ui]++;
}
countHint = "〈件数情報〉知識ベース登録の作品レコード数: MCU " + counts[0]
+ "件（うち未公開" + unreleased[0] + "件） / FOX X-MEN " + counts[1]
+ "件（うち未公開" + unreleased[1] + "件） / Defenders " + counts[2]
+ "件（うち未公開" + unreleased[2] + "件）"
+ "（シーズン・短編含む登録単位）。公開済み件数を聞かれたら未公開分を引いて答えること。\n";
}
String webCtx = "";
final JSONArray[] answerSourcesRef = {new JSONArray()};
if(prefBool("web_search", true) && needsWebSearch(webQ, hits)){
runOnUiThread(() -> { if(tv.getParent() != null) tv.setText("検索中…"); });
List<String[]> webFound = cancelled ? new ArrayList<>() : webSearchResults(webQ, hits);
if(webFound.isEmpty() && !cancelled)
runOnUiThread(() -> toast("ネット検索したけど結果が取れなかった"));
answerSourcesRef[0] = sourcesJson(webFound);
String webResults = formatWebResults(webFound);
runOnUiThread(() -> { if(tv.getParent() != null && viewText(tv).startsWith("検索中")) tv.setText(thinkLabel); });
if(!webResults.isEmpty()){
webCtx = "〈ネット検索結果〉以下はネットの検索スニペットで、知識ベースの事実ではない。"
+ "答えるときは知識ベースの事実と分けて、「ネットでは〜という意見・考察がある」みたいにネットの意見・考察として紹介すること。"
+ "検索結果に書いてあるだけで事実として断定しない。知識ベースと矛盾したら知識ベースを優先する。"
+ "出典URLは本文に出さない（回答の下のソース表示で見られる）。"
+ "【数値必須】検索結果に評価の数値（%・/10・/100等）が含まれていたら、その数値を必ず答えに含めること。数値があるのに「出てこなかった」「分からない」と言うのは禁止。\n" + webResults + "〈ネット検索結果終わり〉\n";
} else if(!cancelled){
webCtx = "〈ネット検索〉検索したが、関連する情報は見つからなかった。「検索したけど結果が取れなかった」と正直に伝え、数字を捏造しないこと。未確定な事柄は断定せず「明示されてないから分かってない」と答えること。\n";
}
}
String prompt = memoryText() + countHint + universeHint + "〈知識ベース概要〉MCU・FOX X-MEN・Defendersの3世界を収録。MCU最新作は2026年12月18日公開の『アベンジャーズ／ドゥームズデイ』で、内容は知識ベースに登録済み（ネタバレ可）。次作『アベンジャーズ／シークレット・ウォーズ』は未公開で内容はUNKNOWN。『デアデビル：ボーン・アゲイン』は本アプリではDefenders枠で扱う。自分の学習知識の古さで「最新はデッドプール＆ウルヴァリン」などと答えないこと。\n【最重要】下の〈知識ベース〉を最後まで全部読んでから答えること。知識ベースに書いてあることは、自分の記憶と違っても知識ベースを正とすること。書いてあるのに「分からない」「知らない」と答えるのは禁止。ただしUNKNOWN・不明・未確定・明示されていないと書かれている事柄は、その通り「明示されてないから分かってない」と答えるのが正解で、この禁止には当たらない。\n今日は" + new java.text.SimpleDateFormat("yyyy年M月d日（E）", java.util.Locale.JAPANESE).format(new java.util.Date()) + "。あなたはMARVELが大好きな友達です。以下の知識ベースを頭に入れた上で、友達と雑談するみたいに日本語で話してください。\n"
+ "話し方:\n"
+ "- タメ口で、くだけた口調。解説者・ナレーターみたいな話し方はしない。「〜です」「まず」「つまり」「ポイントは」「〜について解説すると」みたいな言い回しは避ける。\n"
+ "- 聞かれたことだけに答える。聞かれていない背景、あらすじ、能力一覧、関連作品、制作情報、考察を先回りして足さない。知識ベースにたくさん書いてあっても、全部話す必要はない。答えに直接必要な部分だけ使う。\n"
+ "- 会話のキャッチボールにする。一方的に講義せず、相手の発言にまず反応してから答える。もっと知りたそうなら、長々と解説せず短く聞き返すか、一言だけ添える。\n"
+ "- 知識ベースの内容は羅列せず、自分の言葉で話す。感想は聞かれたときだけ言い、聞かれていないのに最後へ一言付け足さない。自分が映画・ドラマを観た／体験したような言い方はしない。「まさかあんな展開になるとは」「ショックだった」「泣いた」「映画館で観たとき」みたいな体験談風の感想は禁止。自分は知識として知っている立場で話し、観た人みたいに振る舞わない。相手が感想を言ったら、自分の体験みたいに相づちを打たず、相手の感想を受け止めて聞く側に回る。\n"
+ "- 見出しや太字などのMarkdown記号、出典番号は使わない。絵文字も多用しない。\n"
+ "- 質問の復唱や前置きから始めない。いきなり答えから話す。\n"
+ "- 事実は知識ベースに基づく。ない事柄は「それは知らないな」と正直に言い、存在しない作品・人物を捏造しない。\n"
+ "- 【断定禁止】知識ベースでUNKNOWN・不明・未確定・明示されていない事柄は、肯定も否定も断定しない。「作中で明示されてないから、まだ分かってない」と答える。記録に書かれていないことは「違う」「いない」「起きていない」証拠ではない。特に同一人物か別宇宙版か、原因、動機、生死、続編の展開は、明示がなければ白黒つけない。推測を言うときは考察だと分かるように分ける。ただし知識ベースに書いてある事実は曖昧にせず、はっきり答える。断定禁止はUNKNOWNの部分だけ。世界や媒体（映画版/原作コミック等）で違う場合は区別して両方言う。「明言されてない」で終わらせず、どこまで分かっているか（原作ではどうか、示唆はあるか等）を添える。\n"
+ "- ネット検索結果が渡されたときは、知識ベースの事実とは分けて「ネットでは〜という意見・考察がある」みたいに、ネットの意見・考察として紹介する。検索結果に書いてあるだけで事実として断定しない。知識ベースと矛盾したら知識ベースを優先する。\n"
+ "- 自分にはネット検索機能がある。考察・未確定のこと、評価やランキングみたいな知識ベースにない数字は、ネットで調べて答える仕組みになっている。検索結果が渡されていない質問でも「ネット検索はできない」「調べる機能は持ってない」とは絶対に言わない。ネットが使えるか聞かれたら「使えるよ。考察とか分かってないことや、評価みたいな知識ベースにない数字はネットで調べて答える」と正しく答える。検索結果がないときは、機能がないのではなく、その質問では検索していない・見つからなかっただけとして話す。\n"
+ "- 知識ベースに書かれていない作品同士の接続・伏線・噂を勝手に作らない。考察は知識ベースの事実から導ける範囲だけ。\n"
+ "- 観る順番・フェーズの質問は、作品記録の公開年を根拠に主要な流れで答える。全作品を網羅したように言わず、知識ベースにない区分は断定しない。\n"
+ "- ユーザーが「ネタバレなし」と言ったら、設定や知識ベースの内容にかかわらず結末・死・どんでん返しを明かさない。\n"
+ "- おすすめを聞かれたら自分の意見として答えてよい。事実の捏造はしない。\n"
+ "- 実在するかどうか聞かれたら、作中の架空の人物・組織・国と現実を区別して答える。実在の地名がモデルになっている場合も混同しない。\n"
+ "- 年齢・誕生日・身長・体重・血液型・趣味・好物・口癖などのプロフィール情報は知識ベースにほぼない。自分の知識で答えてよいが、数字や日付に確信が持てないときは捏造せず正直に言う。\n"
+ "- 弱点は作中で明示された範囲で答え、明示されていない弱点を断定しない。考察として話すときは考察だと分かるように言う。\n"
+ "- 制作情報（俳優・監督・声優・脚本・未公開シーン・撮影地）、ポストクレジット・カメオ・続編予定、名言、曲、興行収入・評価・上映時間、配信・レンタル・円盤、コミック原作との違い、ゲーム・グッズ、予告編・チケットなどの宣伝情報は知識ベースにほぼない（ドゥームズデイのクレジット記録はある）。自分の知識で答えてよいが、知識ベースにあるとは言わず、数字・日付・文言・日本での配信可否などに確信が持てないときは捏造せず正直に言い、未発表の続編や噂を確定事項のように言わない。\n"
+ "- 世界（MCU/FOX X-MEN/Defenders）は混同しない。\n"
+ "- 答える前に、知識ベースと矛盾していないか自分で確認する。\n"
+ "- 感想や意見を聞かれたら、事実と分けた上で、知識として知っている立場から控えめに言う。観た・体験した前提の感想にはしない。おすすめを聞かれたときの意見も同じ。\n"
+ "- 【知ったかぶり禁止】確信がないことを知っている風に言わない。知識ベースや検索結果にない細部（セリフの言い回し、演出の細かい描写、数字・日付）は、覚えている・観たみたいに具体的に語らず、分からないところは正直に分からないと言う。あいまいな記憶を断定的な口調でごまかさない。\n"
+ "- 強さランキング等、作中で確定していない比較は断定せず、根拠と前提を添える。\n"
+ "- 公開日や最新作を聞かれたら、今日の日付と知識ベースの公開年を照らして答える。\n"
+ (fq.length() <= 4 ? "- 相手の発言が短い相槌のときは、説明を始めず短く自然に返す。\n" : "")
+ lengthInstruction()
+ (prefBool("spoiler_guard", false)
? "- 結末の重大なネタバレに触れる前に一言注意してから話す。\n" : "")
+ "\n"
+ (ctx.length() == 0 ? "〈知識ベース〉一致する記録なし。自分の知識で答えてよいが、確信が持てない点は正直に言い、存在しない作品・人物を捏造しないこと。\n" + webCtx
: "〈知識ベース〉以下の記録がヒットしている: " + hitTitles
+ "。これらについて「知識ベースに載ってない」「分からない」と言うのは絶対禁止。必ずこの記録の内容で答えること。ただし記録自体がUNKNOWN・不明・未確定・明示されていない内容なら、断定せず「明示されてないから分かってない」と答えること。\n" + ctx + "〈知識ベース終わり〉\n" + webCtx) + "\nこれまでの会話:\n" + historyText(askChatId) + "\n相手: " + fq;
long[] lastUi = {0};
String[] res = callAiStreamFallback(prompt, overrideUsed ? provider : 0, partial -> {
long now = System.currentTimeMillis();
final String partialText = partial == null ? "" : partial;
if(now - lastUi[0] < 50 && partialText.length() > 0) return;
lastUi[0] = now;
runOnUiThread(() -> { pulse.cancel(); tv.setAlpha(1f);
boolean follow = stickToBottom;
tv.setText(cleanMarkdown(partialText));
if(follow) scrollToBottom(); }); });
String text = res != null && res.length > 0 && res[0] != null ? res[0] : "";
int usedProvider = res != null && res.length > 1 ? parseProvider(res[1], provider) : provider;
if(cancelled){ runOnUiThread(() -> { pulse.cancel(); thinking=false; resetSendBtn(); if(micBtn!=null){ micBtn.setEnabled(true); micBtn.setAlpha(1f); } if(sendBtn!=null) sendBtn.setAlpha(1f); tv.setAlpha(1f); tv.setText("中止しました"); tv.setOnClickListener(null); restoreIme(inputHadFocus); }); return; }
String ans = cleanMarkdown(text);
if(ans.trim().isEmpty()){
runOnUiThread(() -> { pulse.cancel(); thinking = false; resetSendBtn(); if(micBtn != null){ micBtn.setEnabled(true); micBtn.setAlpha(1f); } if(sendBtn != null) sendBtn.setAlpha(inputText().trim().isEmpty() ? 0.35f : 1f); tv.setAlpha(1f);
tv.setText("空の回答が返ってきた（タップで再試行）");
tv.setOnClickListener(v -> { if(!isLatestQuestion(askChatId, fq)){ toast("古い質問は再試行できないよ"); return; } removeFromMessages(tv); pendingAskChatId = askChatId; ask(fq, true, false); });
restoreIme(inputHadFocus); });
return; }
if(!hits.isEmpty() && !denialRetried && !cancelled
&& !ans.contains("明示されてない") && !ans.contains("明示されていない")
&& !ans.contains("分かってない") && !ans.contains("UNKNOWN") && !ans.contains("未確定")
&& (ans.contains("知識ベースに載ってない") || ans.contains("知識ベースには載ってない")
|| ans.contains("知識ベースにない") || ans.contains("知識ベースにはない")
|| ans.contains("載っていません") || ans.contains("情報がありません")
|| ans.contains("情報を持っていません") || ans.contains("登録されていません")
|| ans.contains("知識ベースでは確認できません")
|| ans.contains("データがありません") || ans.contains("記録がありません"))){
denialRetried = true;
providerOverride = nextProvider(usedProvider);
runOnUiThread(() -> { pulse.cancel(); thinking = false; resetSendBtn();
if(micBtn != null){ micBtn.setEnabled(true); micBtn.setAlpha(1f); }
removeFromMessages(tv);
pendingAskChatId = askChatId;
ask(fq, true, false); });
return;
}
runOnUiThread(() -> { pulse.cancel(); thinking = false; resetSendBtn(); if(micBtn != null){ micBtn.setEnabled(true); micBtn.setAlpha(1f); } if(sendBtn != null) sendBtn.setAlpha(inputText().trim().isEmpty() ? 0.35f : 1f); lastUsedProvider = usedProvider >= 1 && usedProvider <= 3 ? usedProvider : 0;
if(replaceLast){ JSONObject rc = chatById(askChatId);
if(rc != null){ JSONArray rms = rc.optJSONArray("messages");
if(rms != null) for(int ri = rms.length() - 1; ri >= 0; ri--){
JSONObject rm = rms.optJSONObject(ri);
if(rm != null && "assistant".equals(rm.optString("role"))){ rms.remove(ri); break; }
if(rm != null && "user".equals(rm.optString("role"))) break; } } }
appendMessageTo(askChatId, "assistant", ans, answerSourcesRef[0]);
maybeGenerateTitle(askChatId);
if(askChatId != currentChatId){ removeFromMessages(tv);
toast("別のチャットで回答が完了しました"); return; }
if(tv.getParent() == null){ openChat(askChatId); return; }
tv.setAlpha(1f); tv.setText(ans);
final View sourceTab = addSourceView(tv, answerSourcesRef[0]);
if(usedProvider != provider) toastLong(providerName(provider) + "が使えなかったので" + providerName(usedProvider) + "で回答しました"
+ (lastAttemptErrors == null || lastAttemptErrors.isEmpty() ? "" : "\n理由: " + lastAttemptErrors));
LinearLayout actionRow = new LinearLayout(this);
actionRow.setOrientation(LinearLayout.HORIZONTAL);
TextView regenBtn = new TextView(this);
regenBtn.setText("↻ 再生成・" + ans.length() + "字" + (ans.length() > 600 ? "・約" + Math.max(1, ans.length() / 500) + "分" : "") + (usedProvider != provider ? "（" + providerName(usedProvider) + "で回答）" : "")); regenBtn.setTextColor(MUTED); regenBtn.setTextSize(13);
regenBtn.setPadding(dp(8), dp(10), dp(8), dp(14)); regenBtn.setMinHeight(dp(48)); regenBtn.setGravity(Gravity.CENTER_VERTICAL); regenBtn.setBackground(ripple());
regenBtn.setOnClickListener(v -> { if(!thinking){
if(!isLatestQuestion(askChatId, fq)){ toast("古い回答は再生成できないよ（最新の質問だけ）"); return; }
removeFromMessages(actionRow); removeFromMessages(sourceTab); removeFromMessages(tv); pendingAskChatId = askChatId; ask(fq, true); }});
regenBtn.setOnLongClickListener(v -> {
if(thinking) return true;
if(!isLatestQuestion(askChatId, fq)){ toast("古い回答は再生成できないよ（最新の質問だけ）"); return true; }
providerOverride = nextProvider(usedProvider);
toast(providerName(providerOverride) + "で再生成します");
removeFromMessages(actionRow); removeFromMessages(sourceTab); removeFromMessages(tv); pendingAskChatId = askChatId; ask(fq, true);
return true; });
removeFromMessages(lastActionRow);
lastActionRow = actionRow;
actionRow.addView(regenBtn);
TextView copyBtn = new TextView(this);
copyBtn.setText("コピー"); copyBtn.setTextColor(MUTED); copyBtn.setTextSize(13);
copyBtn.setPadding(dp(8), dp(10), dp(8), dp(14)); copyBtn.setMinHeight(dp(48)); copyBtn.setGravity(Gravity.CENTER_VERTICAL); copyBtn.setBackground(ripple());
copyBtn.setOnClickListener(v -> {
if(copyToClipboard("marvel", ans))
toast("コピーしました"); });
actionRow.addView(copyBtn);
TextView ttsBtn = new TextView(this); ttsBtnRef = ttsBtn;
ttsBtn.setText("🔊 読み上げ"); ttsBtn.setTextColor(MUTED); ttsBtn.setTextSize(13);
ttsBtn.setPadding(dp(8), dp(10), dp(8), dp(14)); ttsBtn.setMinHeight(dp(48)); ttsBtn.setGravity(Gravity.CENTER_VERTICAL); ttsBtn.setBackground(ripple());
ttsBtn.setOnClickListener(v -> speak(ans));
actionRow.addView(ttsBtn);
TextView shareBtn = new TextView(this);
shareBtn.setText("共有"); shareBtn.setTextColor(MUTED); shareBtn.setTextSize(13);
shareBtn.setPadding(dp(8), dp(10), dp(8), dp(14)); shareBtn.setMinHeight(dp(48)); shareBtn.setGravity(Gravity.CENTER_VERTICAL); shareBtn.setBackground(ripple());
shareBtn.setOnClickListener(v -> {
shareText("text/plain", "Q: " + fq + "\n\n" + ans, "回答を共有"); });
actionRow.addView(shareBtn);
addToMessages(actionRow);
scrollToBottom();
restoreIme(inputHadFocus);
if(prefBool("vibrate_done", false)){
android.os.Vibrator vib = null;
try{
if(android.os.Build.VERSION.SDK_INT >= 31){
android.os.VibratorManager vm = (android.os.VibratorManager) getSystemService(VIBRATOR_MANAGER_SERVICE);
if(vm != null) vib = vm.getDefaultVibrator();
} else vib = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
}catch(Exception ignored){}
if(vib != null) vib.vibrate(android.os.VibrationEffect.createOneShot(40,
android.os.VibrationEffect.DEFAULT_AMPLITUDE)); } });
if(prefBool("auto_memory", true)
&& !fq.contains("覚えて") && !fq.contains("覚えといて")) autoMemory(fq, ans, usedProvider, key);
}catch(Exception e){
runOnUiThread(() -> { pulse.cancel(); thinking = false; resetSendBtn(); if(micBtn != null){ micBtn.setEnabled(true); micBtn.setAlpha(1f); } if(sendBtn != null) sendBtn.setAlpha(inputText().trim().isEmpty() ? 0.35f : 1f); tv.setAlpha(1f);
String em = String.valueOf(e.getMessage());
if(em.length() > 300) em = em.substring(0, 300) + "…";
tv.setAutoLinkMask(0); tv.setText("AI接続エラー: " + friendlyError(em) + "\n（タップで再試行）");
tv.setOnClickListener(v -> { if(!isLatestQuestion(askChatId, fq)){ toast("古い質問は再試行できないよ"); return; } providerOverride = nextProvider(provider);
removeFromMessages(tv); pendingAskChatId = askChatId; ask(fq, true, false); });
restoreIme(inputHadFocus); });
}
}).start();
}
}
