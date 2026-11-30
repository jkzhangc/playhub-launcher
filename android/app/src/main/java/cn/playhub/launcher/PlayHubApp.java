package cn.playhub.launcher;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PlayHubApp extends Application {
    public final ExecutorService io=Executors.newFixedThreadPool(3);
    public final Handler main=new Handler(Looper.getMainLooper());
    public final List<Runnable> listeners=new CopyOnWriteArrayList<>();
    private final AtomicBoolean refreshing=new AtomicBoolean();
    private JsonStore store;
    public JSONObject state=new JSONObject();
    public volatile Catalog catalog=new Catalog();
    public volatile String error="";
    public volatile String catalogState="idle",catalogDetail="",catalogRoute="";
    private volatile boolean hasCatalogCache;
    public boolean storeHealthy=true;
    public File downloads, backups, extraction;
    private final Runnable periodic=new Runnable(){public void run(){if(foreground){refresh(); main.postDelayed(this,15*60*1000L);}}};
    private boolean foreground;
    @Override public void onCreate(){
        super.onCreate();
        downloads=new File(getFilesDir(),"downloads"); backups=new File(getFilesDir(),"backups"); extraction=new File(getFilesDir(),"extracted");
        downloads.mkdirs(); backups.mkdirs(); extraction.mkdirs();
        store=new JsonStore(new File(getFilesDir(),"android-state.json"));
        try {state=store.read(); ensure("library",new JSONObject()); ensure("downloads",new JSONArray()); ensure("settings",new JSONObject()); ensure("pending",new JSONArray());
            JSONArray jobs=state.getJSONArray("downloads"); for(int i=0;i<jobs.length();i++){JSONObject j=jobs.getJSONObject(i); if(java.util.Arrays.asList("下载中","等待中","解析中").contains(j.optString("status")))j.put("status","已暂停");}
            save();
        } catch(Exception e){storeHealthy=false;error=e.getMessage();}
        BroadcastReceiver packages=new BroadcastReceiver(){public void onReceive(Context c,Intent i){io.execute(()->{PackageChecks.reconcile(PlayHubApp.this);changed();});}};
        IntentFilter f=new IntentFilter();f.addAction(Intent.ACTION_PACKAGE_ADDED);f.addAction(Intent.ACTION_PACKAGE_REPLACED);f.addAction(Intent.ACTION_PACKAGE_CHANGED);f.addDataScheme("package");
        if(android.os.Build.VERSION.SDK_INT>=33)registerReceiver(packages,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(packages,f);
        try{JSONObject cached=state.optJSONObject("catalog_cache");if(cached!=null){catalog=Catalog.parse(cached.toString());hasCatalogCache=true;catalogState="offline";catalogRoute=state.optString("catalog_last_route","");catalogDetail="显示已校验的安卓缓存，尚未完成本次网络检查";catalog.status="离线缓存 · "+catalog.games.size()+" 款安卓游戏，尚未完成本次检查";}}
        catch(Exception e){catalogState="offline";catalogDetail="安卓商店缓存无效，等待重新检查";}
        refresh();
    }
    private void ensure(String key,Object value)throws Exception{if(!state.has(key))state.put(key,value);}
    public synchronized void save() throws IOException {if(!storeHealthy)throw new IOException("持久化只读："+error);store.write(state);}
    public synchronized JSONObject settings(){return state.optJSONObject("settings")==null?new JSONObject():state.optJSONObject("settings");}
    public synchronized void setting(String key,Object value)throws Exception{
        JSONObject settings=state.optJSONObject("settings");if(settings==null){settings=new JSONObject();state.put("settings",settings);}
        Object previous=settings.opt(key);settings.put(key,value);
        try{save();}catch(Exception e){if(previous==null)settings.remove(key);else settings.put(key,previous);throw e;}changed();
    }
    public synchronized double limitMiB(){double value=settings().optDouble("limit_mib",0);return Double.isFinite(value)&&value>0?Math.min(value,1024):0;}
    public synchronized JSONObject library(){return state.optJSONObject("library")==null?new JSONObject():state.optJSONObject("library");}
    public synchronized JSONArray jobs(){return state.optJSONArray("downloads")==null?new JSONArray():state.optJSONArray("downloads");}
    public synchronized JSONObject job(String id){JSONArray a=jobs();for(int i=0;i<a.length();i++){JSONObject j=a.optJSONObject(i);if(j!=null&&id.equals(j.optString("id")))return j;}return null;}
    public synchronized JSONObject local(Game g){return library().optJSONObject(g.id);}
    public synchronized void remember(Game g,boolean favorite)throws Exception{
        JSONObject local=local(g);if(local==null)local=new JSONObject();
        local.put("game",g.raw);local.put("favorite",favorite);library().put(g.id,local);save();changed();
    }
    public synchronized void updateJob(JSONObject job)throws IOException {save();changed();}
    public void report(Exception e){error=e.getMessage()==null?e.toString():e.getMessage();changed();}
    public void changed(){main.post(()->{for(Runnable r:listeners)r.run();});}
    public void visible(boolean active){foreground=active;main.removeCallbacks(periodic);if(active){main.postDelayed(periodic,15*60*1000L);io.execute(()->{PackageChecks.reconcile(this);changed();});}}
    public boolean isRefreshing(){return refreshing.get();}
    public void refresh(){
        if(!refreshing.compareAndSet(false,true))return;
        catalogState="loading";catalogDetail="正在检查安卓商店；网络失败时自动尝试另一官方路线";changed();
        final String preference;
        synchronized(this){preference=settings().optString("catalog_route","auto");}
        io.execute(()->{
            try {
                Catalog loaded=Catalog.load(preference);
                JSONObject cache=loaded.snapshot();
                catalog=loaded;hasCatalogCache=true;catalogRoute=loaded.route;catalogDetail=loaded.detail;catalogState="online";
                synchronized(this){
                    state.put("catalog_cache",cache);state.put("catalog_checked_at",System.currentTimeMillis());state.put("catalog_last_route",loaded.route);
                    try{save();}catch(IOException e){catalogDetail+="；本次缓存未能写入磁盘，已保留磁盘上的旧缓存";}
                }
            } catch(Catalog.LoadFailure e){
                catalogState=e.state(hasCatalogCache);
                boolean missing="missing".equals(catalogState);
                catalogDetail=e.getMessage()+(hasCatalogCache?"；保留上次安卓缓存与更新提示，本次未完成在线检查":missing?"；两条官方路线均返回 404，安卓清单尚未发布或不可访问":"；本次未能取得有效清单，请检查网络后重试");
                catalog.status=hasCatalogCache?"离线缓存 · "+catalog.games.size()+" 款安卓游戏（不是最新检查结果）":missing?"安卓商店清单尚未发布或不可访问":"安卓商店暂时离线，尚未取得有效清单";
            } catch(Exception e){
                catalogState="offline";catalogDetail="安卓商店检查未能完成"+(hasCatalogCache?"；保留上次安卓缓存与更新提示":"；请稍后重试");
                catalog.status=hasCatalogCache?"离线缓存 · "+catalog.games.size()+" 款安卓游戏（不是最新检查结果）":"安卓商店暂时离线，尚未取得有效清单";
            } finally {
                refreshing.set(false);
                try{PackageChecks.reconcile(this);}finally{changed();}
            }
        });
    }
}
