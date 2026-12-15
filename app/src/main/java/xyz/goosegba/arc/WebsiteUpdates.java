// SPDX-License-Identifier: GPL-3.0-only
// Copyright © 2026 Little Goosey
package xyz.goosegba.arc;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

/** Explicit website-only update check. No background polling, installer permission or user data. */
public final class WebsiteUpdates {
    private static final String SITE="https://gooseyarc.com";

    public static void show(Context context) {
        if (!"web".equals(BuildConfig.FLAVOR) || !"production".equals(BuildConfig.BUILD_TYPE)) return;
        boolean zh="zh".equals(context.getResources().getConfiguration().getLocales().get(0).getLanguage());
        String current=(zh?"当前版本  ":"Installed  ")+BuildConfig.VERSION_NAME+"\n";
        AlertDialog dialog=new AlertDialog.Builder(context,android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(zh?"检查更新":"Check for updates")
            .setMessage(current+(zh?"正在查询官网…":"Checking the website…"))
            .setNegativeButton(zh?"关闭":"Close",null)
            .setPositiveButton(zh?"订单与下载":"Orders & downloads",(d,i)->{
                try {
                    context.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(SITE+(zh?"/zh/orders/":"/en/orders/"))));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(context,SITE,Toast.LENGTH_LONG).show();
                }
            }).show();
        Thread worker=new Thread(()->{
            String result;
            try {
                JSONObject info=fetch();
                String latest=info.getString("versionName");
                int code=info.getInt("versionCode");
                if(!latest.matches("[0-9]{1,5}([.][0-9]{1,5}){2}") || code<1 ||
                        !"com.gooseyarc.emulator".equals(info.getString("product")) ||
                        !"web".equals(info.getString("channel")))throw new IllegalArgumentException();
                result=(zh?"官网版本  ":"Website  ")+latest+"\n\n";
                if(code>BuildConfig.VERSION_CODE)
                    result+=zh?"有新版本。请从原订单免费下载，直接覆盖安装，不要卸载。":
                        "Update available. Download free from your order and install over this version. Do not uninstall.";
                else if(code==BuildConfig.VERSION_CODE && latest.equals(BuildConfig.VERSION_NAME))
                    result+=zh?"已是最新版本。":"You’re up to date.";
                else result+=zh?"官网暂无更高版本，请勿降级。":"No newer release available. Do not downgrade.";
            } catch(Exception e) {
                result=zh?"无法查询版本。可用浏览器打开「订单与下载」查看。":
                    "Could not check for updates. Open Orders & downloads in your browser.";
            }
            String message=current+result;
            new Handler(Looper.getMainLooper()).post(()->{
                if(dialog.isShowing())dialog.setMessage(message);
            });
        },"GooseyArc-version");
        dialog.setOnDismissListener(d->worker.interrupt());
        worker.start();
    }

    private static JSONObject fetch() throws Exception {
        HttpsURLConnection c=(HttpsURLConnection)new URL(SITE+"/api/store/version").openConnection();
        try {
            c.setConnectTimeout(6000); c.setReadTimeout(7000);
            c.setInstanceFollowRedirects(false); c.setUseCaches(false);
            if(c.getResponseCode()!=200)throw new java.io.IOException();
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                byte[] part=new byte[512]; int n;
                while((n=in.read(part))!=-1){
                    if(bytes.size()+n>2048)throw new java.io.IOException();
                    bytes.write(part,0,n);
                }
                return new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
            }
        } finally { c.disconnect(); }
    }
}
