package cn.playhub.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.function.Consumer;

public final class Installer {
    private Installer(){}
    public static void downloadConsent(Activity activity,PlayHubApp app,Game game,Consumer<Boolean> done){
        PackageInfo current=PackageChecks.installed(app,game.packageName);
        if(current==null){new AlertDialog.Builder(activity).setTitle("下载与安装提示").setMessage("未检测到可见的旧安装（包可见性受限时状态未知）。\nAndroid 同包通常不能并装两个版本。系统可能覆盖安装；不会卸载游戏，也不保证存档备份。\n如果你需要保留旧安装包，请先确认旧游戏可见或手动备份。")
                .setPositiveButton("继续下载",(d,w)->done.accept(false)).setNegativeButton("取消",null).show();return;}
        new AlertDialog.Builder(activity).setTitle("更新前保留旧安装包？").setMessage("当前："+current.versionName+"（"+PackageChecks.code(current)+"）\n是：先备份可读取的完整旧 APK，再下载。\n否：新包安装成功且真实版本、签名核实后，仅清理 PlayHub 自有旧 APK。\n保留 APK 不等于同时安装两个版本，也不代表备份存档；不会先卸载或删除游戏私有数据。")
                .setPositiveButton("是，先保留旧 APK",(d,w)->app.io.execute(()->{
                    try{backup(app,current);app.main.post(()->{notice(activity,"旧 APK 已保存至 PlayHub 私有备份目录；不含存档。");done.accept(true);});}
                    catch(Exception e){app.main.post(()->notice(activity,"无法承诺完整备份，已停止此选项："+e.getMessage()+"。可取消，或重新选择“否”。"));}
                })).setNeutralButton("否",(d,w)->done.accept(false)).setNegativeButton("取消",null).show();
    }
    static synchronized void backup(PlayHubApp app,PackageInfo installed)throws Exception{
        if(installed.applicationInfo==null||installed.applicationInfo.splitSourceDirs!=null&&installed.applicationInfo.splitSourceDirs.length>0)throw new IOException("这是 split 安装，单个 APK 无法完整备份");
        File source=new File(installed.applicationInfo.sourceDir);if(!source.isFile()||!source.canRead())throw new IOException("系统不允许读取旧 APK");
        File target=new File(app.backups,installed.packageName+"-"+PackageChecks.code(installed)+".apk"),part=new File(app.backups,target.getName()+".part");
        copy(new FileInputStream(source),part,Policies.MAX_FILE);
        PackageInfo checked=PackageChecks.archive(app,part);
        if(!checked.packageName.equals(installed.packageName)||PackageChecks.code(checked)!=PackageChecks.code(installed)||!PackageChecks.signers(checked,false).equals(PackageChecks.signers(installed,false)))throw new IOException("备份 APK 校验不通过");
        if(target.exists()){if(!DownloadService.sha256(target).equals(DownloadService.sha256(part)))throw new IOException("已有同版本备份内容不一致");part.delete();}
        else if(!part.renameTo(target))throw new IOException("无法保存旧 APK 备份");
    }
    public static void install(Activity activity,PlayHubApp app,File apk,Game game,boolean keep){
        app.io.execute(()->{try{
            PackageChecks.validate(app,apk,game);
            PackageInfo candidate=PackageChecks.archive(app,apk);
            if(!apk.getCanonicalFile().getParentFile().equals(app.downloads.getCanonicalFile()))throw new IOException("仅允许安装 PlayHub 自有下载目录中的 APK");
            app.main.post(()->{
                if(Build.VERSION.SDK_INT>=26&&!activity.getPackageManager().canRequestPackageInstalls()){
                    new AlertDialog.Builder(activity).setTitle("需要系统安装授权").setMessage("请允许 PlayHub 请求安装未知来源应用。授权后返回并再次点击安装；不会后台静默安装。")
                            .setPositiveButton("打开系统设置",(d,w)->activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+app.getPackageName())))).setNegativeButton("取消",null).show();return;
                }
                new AlertDialog.Builder(activity).setTitle("交给系统确认安装").setMessage(game.title+"\n"+candidate.versionName+"（"+PackageChecks.code(candidate)+"）\n包名："+candidate.packageName+"\n已检查包名、版本和可见旧安装的签名连续性。系统仍将执行最终签名与安装验证。")
                        .setPositiveButton("请求系统安装",(d,w)->{
                            app.io.execute(()->{try{
                                PackageChecks.validate(app,apk,game);
                                PackageInfo requested=PackageChecks.archive(app,apk),before=PackageChecks.installed(app,game.packageName);
                                if(keep&&before!=null)backup(app,before);
                                JSONObject p=new JSONObject();p.put("package",requested.packageName);p.put("code",PackageChecks.code(requested));p.put("beforeVersionCode",before==null?-1:PackageChecks.code(before));
                                p.put("signers",new JSONArray(PackageChecks.signers(requested,false)));p.put("game_id",game.id);p.put("apk",apk.getCanonicalPath());p.put("apk_size",apk.length());p.put("apk_sha256",DownloadService.sha256(apk));p.put("keep",keep);
                                synchronized(app){
                                    if(app.local(game)==null)app.remember(game,false);JSONObject local=app.local(game);
                                    p.put("previous_apk",local.optString("last_apk"));p.put("previous_size",local.optLong("last_apk_size",-1));p.put("previous_sha256",local.optString("last_apk_sha256"));p.put("previous_code",local.optLong("last_apk_code",-1));
                                }
                                app.main.post(()->{if(activity.isFinishing()||activity.isDestroyed())return;try{
                                    synchronized(app){PackageInfo latest=PackageChecks.installed(app,requested.packageName);p.put("beforeVersionCode",latest==null?-1:PackageChecks.code(latest));JSONArray pending=app.state.getJSONArray("pending");for(int index=pending.length()-1;index>=0;index--)if(pending.getJSONObject(index).optString("package").equals(requested.packageName))pending.remove(index);pending.put(p);app.save();}
                                    Uri uri=new Uri.Builder().scheme("content").authority(app.getPackageName()+".apk").appendPath(apk.getName()).build();
                                    Intent intent=new Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);activity.startActivity(intent);
                                }catch(Exception e){synchronized(app){try{JSONArray pending=app.state.getJSONArray("pending");for(int index=pending.length()-1;index>=0;index--)if(pending.optJSONObject(index)==p)pending.remove(index);app.save();}catch(Exception failure){app.report(failure);}}notice(activity,e.getMessage());}});
                            }catch(Exception e){app.main.post(()->notice(activity,e.getMessage()));}});
                        }).setNegativeButton("取消",null).show();
            });
        }catch(Exception e){app.main.post(()->notice(activity,e.getMessage()));}});
    }
    static void copy(InputStream input,File target,long max)throws IOException{
        try(InputStream in=input;FileOutputStream out=new FileOutputStream(target)){byte[] b=new byte[65536];long size=0;int n;while((n=in.read(b))!=-1){size+=n;if(size>max)throw new IOException("文件超过允许上限");out.write(b,0,n);}out.getFD().sync();}
    }
    public static void notice(Activity a,String message){if(!a.isFinishing())new AlertDialog.Builder(a).setTitle("PlayHub").setMessage(message).setPositiveButton("知道了",null).show();}
}
