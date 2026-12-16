// SPDX-License-Identifier: GPL-3.0-only
// Copyright © 2026 Little Goosey
package xyz.goosegba.arc;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.util.AtomicFile;
import android.util.Patterns;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

/** Website builds only. No incoming intent, checkout redirect or browser cookie grants access. */
public final class ActivationActivity extends Activity {
    private static final String ORIGIN = "https://gooseyarc.com";
    private static final int BG = 0xff10151c, ACCENT = 0xffff993d, TEXT = 0xfff5f6f8, SUB = 0xffbec7d3;
    private String device;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private EditText email, pin;
    private Button send, activate, paste;
    private TextView status;
    private boolean zh, busy, leaving;
    private long nextSend;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        zh = getResources().getConfiguration().getLocales().get(0).getLanguage().equals("zh");
        // Private per-install state, never in game exports, backups or shared storage.
        // This is NOT a licence for the code or a restriction on source builds.
        device=deviceDigest();
        if(device==null){
            TextView message=new TextView(this);
            message.setGravity(Gravity.CENTER); message.setTextColor(TEXT); message.setBackgroundColor(BG);
            message.setText(t("无法读取此 Android 用户的设备标识，请联系支持。","Device identity unavailable. Please contact support.")+"\ng07849090920@gmail.com");
            setContentView(message);
            return;
        }
        try {
            if (BrowserReceipt.acceptedOffline(device,receipt().readFully(),upgradedInstall())) { enter(); return; }
        } catch (java.io.IOException absent) { /* fresh install */ }
        showForm();
        acceptReturn(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (status != null && !leaving) acceptReturn(intent);
    }

    private File pending() {
        return new File(getNoBackupFilesDir(), "activation-challenge-v1");
    }

    private void startBrowser() {
        if (busy) return;
        String nonce = BrowserReceipt.challenge();
        try (FileOutputStream out = new FileOutputStream(pending())) {
            out.write(nonce.getBytes(StandardCharsets.US_ASCII));
        } catch (java.io.IOException e) {
            status.setText(t("无法创建验证请求，请检查可用空间。","Cannot save request. Check free space."));
            return;
        }
        status.setText(t("在浏览器中核对本机编号，完成验证后返回。未自动返回时可复制回执，再点下方粘贴。",
            "Check the device reference in your browser. If you cannot return automatically, copy the receipt and paste it below."));
        paste.setVisibility(View.VISIBLE);
        // Fragment stays out of server access logs. No email or PIN in this link.
        open("activate/#" + device + "." + nonce);
    }

    private void acceptReturn(Intent intent) {
        if (!Intent.ACTION_VIEW.equals(intent.getAction())) return;
        String data = intent.getDataString();
        if (data == null || !data.matches("gooseyarc://activate/[A-Za-z0-9_-]{88,96}")) return;
        applyReceipt(data.substring("gooseyarc://activate/".length()));
    }

    private void applyReceipt(String token) {
        if (busy || leaving) return;
        try {
            File file = pending();
            String challenge = file.length() == 32
                ? new String(java.nio.file.Files.readAllBytes(file.toPath()),StandardCharsets.US_ASCII) : "";
            if (BrowserReceipt.valid(device,challenge,System.currentTimeMillis()-file.lastModified(),token)) {
                save(challenge, token);
                enter();
                return;
            }
        } catch (java.io.IOException e) {
            status.setText(t("无法保存验证信息，请检查可用空间。","Cannot save verification. Check free space."));
            return;
        }
        status.setText(t("回执无效或已过期。请从本机重新发起浏览器验证。",
            "Invalid or expired receipt. Start browser verification again on this device."));
    }

    private void pasteReceipt() {
        android.content.ClipboardManager cb = getSystemService(android.content.ClipboardManager.class);
        android.content.ClipData clip = cb == null ? null : cb.getPrimaryClip();
        CharSequence text = clip != null && clip.getItemCount()==1 ? clip.getItemAt(0).getText() : null;
        applyReceipt(text != null && text.length()<=100 ? text.toString().trim() : "");
    }

    private String deviceDigest() {
        try {
            String id=Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
            if(id==null || !id.matches("[0-9a-fA-F]{1,16}"))return null;
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(
                ("com.gooseyarc.emulator/web-device/v1/"+id.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder(64);
            for(byte b:digest)result.append(Integer.toHexString(256+(b&255)).substring(1));
            return result.toString();
        }catch(java.security.NoSuchAlgorithmException | SecurityException unavailable){return null;}
    }

    private boolean upgradedInstall() {
        try {
            android.content.pm.PackageInfo self = getPackageManager().getPackageInfo(getPackageName(),0);
            return self.lastUpdateTime > self.firstInstallTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) { return false; }
    }

    private AtomicFile receipt() {
        return new AtomicFile(new File(getNoBackupFilesDir(), "website-purchase-v1"));
    }

    private void save(String challenge, String token) throws java.io.IOException {
        byte[] record = BrowserReceipt.offlineRecord(device,challenge,token);
        AtomicFile file = receipt();
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(record);
            file.finishWrite(stream);
        } catch (java.io.IOException e) {
            file.failWrite(stream);
            throw e;
        }
        if (!Arrays.equals(file.readFully(), record)) throw new java.io.IOException();
        pending().delete();
    }

    private void enter() {
        if (leaving || isFinishing() || isDestroyed()) return;
        leaving = true;
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        finish();
    }

    private String t(String cn, String en) { return zh ? cn : en; }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private GradientDrawable shape(int fill) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(fill);
        return g;
    }
    private <T extends View> T add(LinearLayout host, T v, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(gap);
        host.addView(v, lp);
        return v;
    }
    private TextView text(LinearLayout host, String s, int size, int color, int gap) {
        TextView v = add(host, new TextView(this), gap);
        v.setText(s); v.setTextColor(color); v.setTextSize(size); v.setLineSpacing(dp(2), 1);
        return v;
    }
    private EditText input(String hint, int type, int max) {
        EditText v = new EditText(this);
        v.setSingleLine(); v.setInputType(type); v.setHint(hint); v.setHintTextColor(0xffaab4c0);
        v.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        v.setTextColor(TEXT); v.setTextSize(16); v.setMinHeight(dp(50));
        v.setSaveEnabled(false); v.setPadding(dp(14), dp(8), dp(10), dp(8));
        GradientDrawable g = shape(0xff1c2530); g.setStroke(dp(1), 0xff44505e); v.setBackground(g);
        return v;
    }
    private Button button(String label, boolean primary, View.OnClickListener action) {
        Button b = new Button(this);
        b.setAllCaps(false); b.setText(label); b.setTextColor(primary ? BG : ACCENT);
        b.setBackground(shape(primary ? ACCENT : 0xff272e37));
        b.setMinHeight(dp(50)); b.setTextSize(15); b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setOnClickListener(action);
        return b;
    }

    private void showForm() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG); scroll.setFillViewport(true);
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                         insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL); panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(24),dp(20),dp(24),dp(20));
        FrameLayout center = new FrameLayout(this) {
            @Override protected void onMeasure(int w, int h) {
                panel.getLayoutParams().width = Math.min(dp(516), MeasureSpec.getSize(w));
                super.onMeasure(w,h);
            }
        };
        center.addView(panel,new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER));
        scroll.addView(center,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout brand = add(panel,new LinearLayout(this),0);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageDrawable(getApplicationInfo().loadIcon(getPackageManager()));
        brand.addView(logo,dp(38),dp(38));
        text(brand,"   GooseyArc   /   "+t("官网版","Website edition"),16,ACCENT,0).setTypeface(Typeface.DEFAULT_BOLD);
        text(panel,t("验证购买邮箱","Verify your purchase"),26,TEXT,15).setTypeface(Typeface.DEFAULT_BOLD);
        text(panel,t("每个购买邮箱可绑定 2 台设备。首次验证需联网并发送设备标识摘要，成功后可永久离线。重装需重新验证。",
            "Up to two devices per purchase email. Verification sends a device ID hash once per install. You can then play offline indefinitely."),15,SUB,6);
        text(panel,t("本机编号 · ","This device · ")+device.substring(56).toUpperCase(Locale.ROOT),14,ACCENT,5);
        email = add(panel,input(t("购买邮箱","Purchase email"),InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,254),18);
        email.setAutofillHints(View.AUTOFILL_HINT_EMAIL_ADDRESS);
        LinearLayout row = add(panel,new LinearLayout(this),10);
        pin = input(t("6 位验证码","6-digit code"),InputType.TYPE_CLASS_NUMBER,6);
        pin.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout.LayoutParams left=new LinearLayout.LayoutParams(0,-2,1);
        left.rightMargin=dp(10);
        row.addView(pin,left);
        send=button("",false,v->submit(false)); row.addView(send,-2,-2);
        status=text(panel,t("请使用激活邮件中的验证码，查单验证码不可用于激活。",
            "Use the code in your activation email. Order lookup codes are separate."),14,SUB,10);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        activate=add(panel,button(t("验证并进入","Verify and continue"),true,v->submit(true)),14);
        add(panel,button(t("用浏览器验证","Verify in browser"),false,v->startBrowser()),10);
        paste=add(panel,button(t("粘贴浏览器回执","Paste browser receipt"),false,v->pasteReceipt()),8);
        paste.setVisibility(pending().isFile()?View.VISIBLE:View.GONE);
        pin.setOnEditorActionListener((v,a,e)->{ if(!busy)submit(true);return true; });
        LinearLayout links=add(panel,new LinearLayout(this),10);
        add(panel,button(t("我的订单 · 解绑旧设备","My orders · Unlink a device"),false,v->open("orders")),10);
        add(panel,button(t("检查更新","Check for updates"),false,v->WebsiteUpdates.show(this)),8);
        for(String[] pair : new String[][]{{"app-privacy",t("隐私","Privacy")},{"support",t("帮助","Help")},{"source",t("源码","Source")}}) {
            Button b=button(pair[1],false,v->open(pair[0]));
            b.setBackgroundColor(Color.TRANSPARENT);
            links.addView(b,new LinearLayout.LayoutParams(0,-2,1));
        }
        setContentView(scroll);
        update();
    }
    private void open(String page) {
        try { startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(ORIGIN+(zh?"/zh/":"/en/")+page+(page.contains("#")?"":"/")))); }
        catch (android.content.ActivityNotFoundException e) { status.setText("g07849090920@gmail.com"); }
    }
    private final Runnable countdown=this::update;
    private void update() {
        send.removeCallbacks(countdown);
        int seconds=(int)Math.ceil((nextSend-SystemClock.elapsedRealtime())/1000.0);
        send.setText(seconds>0 ? t("重发 ","Retry ")+seconds+"s" : t("发送验证码","Send code"));
        if(seconds>0)send.postDelayed(countdown,1000);
        send.setEnabled(!busy&&seconds<=0);
        activate.setEnabled(!busy); email.setEnabled(!busy); pin.setEnabled(!busy);
        send.setAlpha(send.isEnabled()?1f:.6f); activate.setAlpha(busy?.6f:1f);
    }
    @Override protected void onDestroy() {
        if(send!=null)send.removeCallbacks(countdown);
        worker.shutdownNow();
        super.onDestroy();
    }

    private void submit(boolean verify) {
        if(busy||(!verify&&nextSend>SystemClock.elapsedRealtime()))return;
        final String address=email.getText().toString().trim();
        final String code=pin.getText().toString().trim();
        if(!Patterns.EMAIL_ADDRESS.matcher(address).matches()){
            email.setError(t("请输入购买邮箱","Enter your purchase email"));email.requestFocus();return;
        }
        if(verify&&!code.matches("[0-9]{6}")){
            pin.setError(t("请输入 6 位验证码","Enter a six-digit code"));pin.requestFocus();return;
        }
        busy=true;
        update();
        status.setText(t("正在连接官网…","Contacting GooseyArc…"));
        worker.execute(()->{
            int result;
            String challenge = verify ? BrowserReceipt.challenge() : null;
            String[] signed = new String[1];
            long start = SystemClock.elapsedRealtime();
            try { result=request(address,verify?code:null,challenge,signed);
                if (verify && result==200 && !BrowserReceipt.valid(device,challenge,
                        SystemClock.elapsedRealtime()-start, signed[0])) result=0;
            }
            catch(java.net.UnknownHostException dns) { result=-1; }
            catch(javax.net.ssl.SSLException tls) { result=-2; }
            catch(java.net.SocketTimeoutException timeout) { result=-3; }
            catch(SecurityException denied) { result=-4; }
            catch(Exception unavailable) { result=0; }
            final int response=result;
            runOnUiThread(()->{
                if(isFinishing()||isDestroyed())return;
                busy=false;
                if(response==200&&verify){
                    try { save(challenge, signed[0]); enter(); return; }
                    catch(java.io.IOException e){status.setText(t("无法保存验证结果，请检查可用空间。","Could not save verification. Check available storage."));}
                }else if(response==200){
                    nextSend=SystemClock.elapsedRealtime()+60000;
                    pin.setText("");
                    status.setText(t("已发出，10 分钟内有效。请检查垃圾箱，或搜索 orders@mail.gooseyarc.com。",
                        "Code sent. It expires in 10 minutes. Check spam or search for orders@mail.gooseyarc.com."));
                }else if(response==401){
                    status.setText(t("验证码错误或已过期。请使用最新的激活邮件。","Invalid or expired code. Use the latest activation email."));
                }else if(response==403&&verify){
                    status.setText(t("该邮箱暂无有效官网订单。请核对购买邮箱，或联系支持。","No eligible website order found. Check your purchase email or contact support."));
                }else if(response==409){
                    status.setText(t("已绑定 2 台设备。请在“我的订单”验证邮箱、解绑旧设备后，获取新激活码。",
                        "Two devices are linked. Verify your email in My orders, unlink an old device and request a new code."));
                }else if(response==400){
                    status.setText(t("请核对邮箱和验证码。","Check your email address and code."));
                }else if(response==429){
                    status.setText(t("请求次数过多，请稍后重试。","Request limit reached. Please retry later."));
                }else{
                    String reason=response==-1?"DNS":response==-2?"TLS":response==-3?"TIMEOUT":response==-4?"ACCESS":response==0?"NETWORK":"HTTP "+response;
                    status.setText(t("应用未能完成验证，请点「用浏览器验证」。","Could not verify. Tap Verify in browser.")+" ("+reason+")");
                }
                update();
                if(!verify&&response==200)pin.requestFocus();
            });
        });
    }

    private int request(String email,String code,String challenge,String[] signed) throws Exception {
        String endpoint=ORIGIN+"/api/store/activation/"+(code==null?"code":"verify");
        HttpsURLConnection c=(HttpsURLConnection)new URL(endpoint).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type","application/json");
            c.setRequestProperty("Origin",ORIGIN);
            c.setRequestProperty("Accept","application/json");
            c.setRequestProperty("User-Agent","GooseyArc-Website/"+BuildConfig.VERSION_NAME);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(10000);c.setReadTimeout(15000);
            c.setDoOutput(true);
            JSONObject payload=new JSONObject().put("email",email);
            if(code!=null)payload.put("pin",code).put("device",device).put("challenge",challenge);
            byte[] body=payload.toString().getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(body.length);
            try(OutputStream output=c.getOutputStream()){output.write(body);}
            int http=c.getResponseCode();
            if(http!=200)return http;
            if(c.getContentType()==null||!c.getContentType().startsWith("application/json"))return 0;
            try(InputStream input=c.getInputStream()){
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                byte[] part=new byte[512];
                int n;
                while((n=input.read(part))!=-1){
                    if(bytes.size()+n>2048)return 0;
                    bytes.write(part,0,n);
                }
                JSONObject result=new JSONObject(bytes.toString("UTF-8"));
                if(code==null)return Boolean.TRUE.equals(result.opt("sent"))?200:0;
                signed[0] = result.optString("receipt","");
                return Boolean.TRUE.equals(result.opt("activated"))
                    &&"com.gooseyarc.emulator".equals(result.opt("product"))
                    &&device.substring(56).equals(result.opt("deviceRef"))
                    &&"web".equals(result.opt("channel"))?200:0;
            }
        }finally{c.disconnect();}
    }
}
