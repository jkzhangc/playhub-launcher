package cn.playhub.launcher;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

public final class PackageChecks {
    private PackageChecks(){}
    public static int flags(){return Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;}
    public static long code(PackageInfo p){return Build.VERSION.SDK_INT>=28?p.getLongVersionCode():p.versionCode;}
    public static PackageInfo installed(PlayHubApp app,String name){try{return app.getPackageManager().getPackageInfo(name,flags());}catch(Exception e){return null;}}
    public static PackageInfo archive(PlayHubApp app,File file)throws Exception{
        PackageInfo p=app.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(),flags());
        if(p==null || p.applicationInfo==null || !Policies.packageName(p.packageName) || signers(p,false).isEmpty())throw new Exception("不是可验证签名的完整 APK；不支持拆分安装包");
        if(p.splitNames!=null&&p.splitNames.length>0)throw new Exception("不支持 split APK，请导入官方完整 APK");
        return p;
    }
    public static Set<String> signers(PackageInfo p,boolean history)throws Exception{
        Signature[] s;
        if(Build.VERSION.SDK_INT>=28&&p.signingInfo!=null){s=history&&!p.signingInfo.hasMultipleSigners()?p.signingInfo.getSigningCertificateHistory():p.signingInfo.getApkContentsSigners();}
        else s=p.signatures;
        Set<String> result=new HashSet<>();if(s!=null)for(Signature sig:s){byte[] digest=MessageDigest.getInstance("SHA-256").digest(sig.toByteArray());StringBuilder b=new StringBuilder();for(byte v:digest)b.append(String.format("%02x",v&255));result.add(b.toString());}return result;
    }
    static Set<String> strings(JSONArray a){Set<String>s=new HashSet<>();if(a!=null)for(int i=0;i<a.length();i++)s.add(a.optString(i));return s;}
    public static void validate(PlayHubApp app,File apk,Game game)throws Exception{
        PackageInfo candidate=archive(app,apk);
        if(!game.packageName.equals(candidate.packageName))throw new Exception("APK 包名与安卓商店清单不符，已阻止安装");
        if(game.versionCode>=0 && code(candidate)!=game.versionCode)throw new Exception("APK versionCode 与清单不一致，已阻止安装");
        PackageInfo old=installed(app,game.packageName);
        if(old!=null){
            if(code(candidate)<code(old))throw new Exception("不允许降级，也不会先卸载旧游戏");
            if(!Policies.continuousSigners(signers(old,false),signers(candidate,true)))throw new Exception("APK 签名与现有安装不连续，已阻止安装");
        }
    }
    public static void reconcile(PlayHubApp app){synchronized(app){try{
        Iterator<String> keys=app.library().keys();
        while(keys.hasNext()){
            JSONObject local=app.library().getJSONObject(keys.next());JSONObject raw=local.optJSONObject("game");if(raw==null)continue;
            Game remembered=new Game(raw);Game current=app.catalog.find(remembered.id);
            Game target=current!=null?current:remembered;PackageInfo installed=installed(app,target.packageName);
            if(installed!=null){local.put("installed_code",code(installed));local.put("installed_version",installed.versionName);local.put("visibility","已安装");
                local.put("update",Policies.reconciledUpdate(local.optBoolean("update"),installed.packageName,code(installed),current==null?null:current.packageName,current==null?-1:current.versionCode));}
            else {local.put("visibility","未知／未安装或因系统限制不可见；保留已有更新提示，待实际版本核对");}
        }
        JSONArray pending=app.state.optJSONArray("pending");
        if(pending!=null)for(int i=pending.length()-1;i>=0;i--){JSONObject p=pending.getJSONObject(i);PackageInfo actual=installed(app,p.optString("package"));
            if(actual==null)continue;
            long beforeCode=p.optLong("beforeVersionCode",-1);
            boolean upgraded=Policies.confirmedUpgrade(beforeCode,p.optString("package"),p.optLong("code",-2),strings(p.optJSONArray("signers")),actual.packageName,code(actual),signers(actual,false));
            boolean observed=Policies.observedInstallation(p.optString("package"),p.optLong("code",-2),strings(p.optJSONArray("signers")),actual.packageName,code(actual),signers(actual,false));
            if(!observed)continue;
            File candidate=new File(p.optString("apk")).getCanonicalFile();File dir=app.downloads.getCanonicalFile();
            boolean candidateOwned=dir.equals(candidate.getParentFile())&&candidate.isFile()&&Policies.matchesOwnedApk(p.optLong("apk_size",-1),p.optString("apk_sha256"),candidate.length(),DownloadService.sha256(candidate));
            String previous=p.optString("previous_apk");
            if(upgraded&&candidateOwned&&!p.optBoolean("keep",true)&&!previous.trim().isEmpty()&&p.optLong("previous_code",-2)==beforeCode){
                File old=new File(previous).getCanonicalFile();
                if(dir.equals(old.getParentFile())&&!old.equals(candidate)&&old.isFile()&&old.getName().endsWith(".apk")&&Policies.matchesOwnedApk(p.optLong("previous_size",-1),p.optString("previous_sha256"),old.length(),DownloadService.sha256(old))){
                    PackageInfo oldInfo=archive(app,old);
                    if(oldInfo.packageName.equals(actual.packageName)&&code(oldInfo)==beforeCode&&Policies.continuousSigners(signers(oldInfo,false),signers(actual,true))&&!old.delete())app.error="安装已核实，但旧 APK 清理失败，已保留文件";
                }
            }
            JSONObject local=app.library().optJSONObject(p.optString("game_id"));if(local!=null){
                if(candidateOwned){local.put("last_apk",candidate.getPath());local.put("last_apk_size",p.getLong("apk_size"));local.put("last_apk_sha256",p.getString("apk_sha256"));local.put("last_apk_code",code(actual));}
                local.put("install_result",(upgraded?"已核实版本升级：":"已核实当前安装匹配（不推断本次安装成功，不清理旧包）：")+actual.versionName+"（"+code(actual)+"）");
                Game latest=app.catalog.find(p.optString("game_id"));
                PackageInfo latestInstalled=latest==null?null:installed(app,latest.packageName);
                local.put("update",Policies.reconciledUpdate(local.optBoolean("update"),latestInstalled==null?null:latestInstalled.packageName,latestInstalled==null?-1:code(latestInstalled),latest==null?null:latest.packageName,latest==null?-1:latest.versionCode));
                if(latest!=null&&latestInstalled==null)local.put("visibility","未知／未安装或因系统限制不可见；保留已有更新提示，待实际版本核对");
            }
            pending.remove(i);
        }
        if(app.storeHealthy)app.save();
    }catch(Exception e){app.report(e);}}}
}
