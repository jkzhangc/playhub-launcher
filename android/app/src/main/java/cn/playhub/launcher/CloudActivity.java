package cn.playhub.launcher;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;
import android.widget.*;
import org.json.JSONObject;
import java.util.*;

public final class CloudActivity extends Activity {
    private WebView web;
    private PlayHubApp app;
    private TextView note;
    private AlertDialog externalPrompt;
    public static boolean official(String url){return Policies.officialCloudUrl(url);}
    private boolean navigate(String url){
        if(Policies.officialCloudPage(url))return false;
        try{Policies.https(url);}catch(Exception e){Installer.notice(this,"已阻止非 HTTPS 页面或外部应用跳转");return true;}
        if(isFinishing()||isDestroyed()||externalPrompt!=null&&externalPrompt.isShowing())return true;
        externalPrompt=new AlertDialog.Builder(this).setTitle("是否使用系统浏览器打开？")
                .setMessage("该地址不在已核验的云服务或必要登录域名名单中，已阻止在应用内打开；不将其视为官方网站。\n"+url+"\n系统浏览器使用自己的登录状态。")
                .setPositiveButton("系统浏览器",(d,w)->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}catch(ActivityNotFoundException e){Installer.notice(this,"未找到可打开此链接的浏览器");}})
                .setNegativeButton("留在当前网页",null).show();
        return true;
    }
    private void confirmClose(){
        new AlertDialog.Builder(this).setTitle("关闭云网页？")
                .setMessage("关闭网页不会撤销已交给系统下载管理器的在途任务。请在 PlayHub 下载页面或系统下载队列中单独取消。")
                .setPositiveButton("关闭网页",(d,w)->finish()).setNegativeButton("继续浏览",null).show();
    }
    @Override public void onCreate(Bundle bundle){super.onCreate(bundle);app=(PlayHubApp)getApplication();String url=getIntent().getStringExtra("url");
        if(!official(url)){Installer.notice(this,"仅允许已识别的云服务官方 HTTPS 网页；不会在任意页面收集登录信息。");finish();return;}
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(16,16,16,8);root.setBackgroundColor(0xfff4f8fc);
        note=new TextView(this);note.setText("已核验云服务域名 · Cookie 仅在本应用独立 WebView 中保存\n登录、验证码与文件选择由服务商网页处理；PlayHub 不读取账号密码、不绕过验证码。关闭网页或退出登录不会撤销系统在途下载。");root.addView(note);
        LinearLayout controls=new LinearLayout(this);root.addView(controls);
        Button back=new Button(this);back.setText("关闭网页");controls.addView(back);back.setOnClickListener(v->confirmClose());
        Button clear=new Button(this);clear.setText("退出云登录");controls.addView(clear);clear.setOnClickListener(v->new AlertDialog.Builder(this).setMessage("清除此应用云网页的全部 Cookie 和网页存储？不会影响浏览器或 PC 登录，也不会撤销已交给系统下载管理器的在途任务；如需取消，请单独操作下载队列。")
                .setPositiveButton("清除",(d,w)->{CookieManager.getInstance().removeAllCookies(ok->{CookieManager.getInstance().flush();WebStorage.getInstance().deleteAllData();if(web!=null&&!isFinishing()&&!isDestroyed()){web.clearCache(true);web.loadUrl(url);}});}).setNegativeButton("取消",null).show());
        Button monitor=new Button(this);monitor.setText("查看系统下载");controls.addView(monitor);monitor.setOnClickListener(v->startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)));
        web=new WebView(this);root.addView(web,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);settings.setSafeBrowsingEnabled(true);settings.setJavaScriptCanOpenWindowsAutomatically(false);settings.setSupportMultipleWindows(false);
        CookieManager.getInstance().setAcceptCookie(true);CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest r){return r.isForMainFrame()&&navigate(r.getUrl().toString());}
            @Override public boolean shouldOverrideUrlLoading(WebView view,String u){return navigate(u);}
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest r){
                if(r.isForMainFrame()&&!Policies.officialCloudPage(r.getUrl().toString())){
                    runOnUiThread(()->navigate(r.getUrl().toString()));
                    return new WebResourceResponse("text/plain","UTF-8",new java.io.ByteArrayInputStream(new byte[0]));
                }
                return null;
            }
            @Override public void onPageStarted(WebView view,String u,android.graphics.Bitmap icon){if(!Policies.officialCloudPage(u)){view.stopLoading();navigate(u);}}
            @Override public void onPageFinished(WebView v,String u){
                if(!Policies.officialCloudPage(u)){v.stopLoading();note.setText("已阻止未核验的页面；仅允许名单内的云服务及必要登录域名。");return;}
                note.setText("已核验云服务／登录域名："+Uri.parse(u).getHost()+"\n登录、验证码与文件选择由服务商网页处理；PlayHub 不读取账号密码、不绕过验证码。关闭或退出不会撤销系统在途下载。");
            }
        });
        web.setDownloadListener((download,userAgent,disposition,mime,size)->{
            try{Policies.https(download);String name=Policies.fileName(URLUtil.guessFileName(download,disposition,mime));
                new AlertDialog.Builder(this).setTitle("交给系统下载管理器？").setMessage(name+"\n下载会携带当前云网页对应的 Cookie，仅用于本次请求。关闭网页或退出云登录不会撤销系统在途任务；请在 PlayHub 下载页面或系统下载队列中单独取消。APK 安装仍须确认。")
                        .setPositiveButton("下载",(d,w)->{try{
                            String id=UUID.randomUUID().toString();DownloadManager.Request request=new DownloadManager.Request(Uri.parse(download));request.setTitle(name);request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);request.setDestinationInExternalFilesDir(this,"cloud",id+"-"+name);
                            String cookie=CookieManager.getInstance().getCookie(download);if(cookie!=null)request.addRequestHeader("Cookie",cookie);request.addRequestHeader("User-Agent",userAgent);
                            long systemId=getSystemService(DownloadManager.class).enqueue(request);
                            JSONObject job=new JSONObject();job.put("id",id);job.put("system_id",systemId);job.put("name",name);job.put("status","系统下载中");job.put("kind","cloud");job.put("game_id",getIntent().getStringExtra("game_id"));job.put("keep",getIntent().getBooleanExtra("keep",true));job.put("sha256",getIntent().getStringExtra("sha256"));job.put("expected_size",getIntent().getLongExtra("expected_size",-1));
                            synchronized(app){app.jobs().put(job);app.save();}app.changed();Installer.notice(this,"已加入系统下载。返回 PlayHub 的下载页面可检查实际完成状态。");
                        }catch(Exception e){Installer.notice(this,e.getMessage());}}).setNegativeButton("取消",null).show();
            }catch(Exception e){Installer.notice(this,e.getMessage());}
        });web.loadUrl(url);
        if(android.os.Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets a=insets.getInsets(android.view.WindowInsets.Type.systemBars());root.setPadding(16+a.left,16+a.top,16+a.right,8+a.bottom);return insets;});
    }
    @Override public void onBackPressed(){confirmClose();}
    @Override protected void onDestroy(){if(externalPrompt!=null)externalPrompt.dismiss();if(web!=null){web.stopLoading();web.destroy();web=null;}super.onDestroy();}
}
