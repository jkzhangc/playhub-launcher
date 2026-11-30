package cn.playhub.launcher;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DownloadService extends Service {
    public static final String CHANNEL="playhub-downloads";
    private PlayHubApp app;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Set<String> running=ConcurrentHashMap.newKeySet();
    public static boolean isRunning(String id){return running.contains(id);}
    private volatile Net.Scope downloadScope;
    private final Set<Net.Scope> probeScopes=ConcurrentHashMap.newKeySet();
    private volatile String active="";
    private volatile boolean stopping;
    private int latestStartId;
    @Override public void onCreate(){super.onCreate();app=(PlayHubApp)getApplication();getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"游戏下载",NotificationManager.IMPORTANCE_LOW));}
    public static void command(android.content.Context c,String id,String action){Intent i=new Intent(c,DownloadService.class).putExtra("id",id).putExtra("command",action);c.startForegroundService(i);}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        latestStartId=startId;
        if(intent==null){finishIfIdle();return START_NOT_STICKY;}
        try {Notification n=notification("正在准备下载");if(Build.VERSION.SDK_INT>=29)startForeground(41,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);else startForeground(41,n);}catch(Exception e){app.report(e);stopSelf();return START_NOT_STICKY;}
        String id=intent.getStringExtra("id"),action=intent.getStringExtra("command");JSONObject job=app.job(id);
        if(job==null||stopping){finishIfIdle();return START_NOT_STICKY;}
        synchronized(app){try{
            if("pause".equals(action)||"cancel".equals(action)){
                if("完成".equals(job.optString("status"))){finishIfIdle();return START_NOT_STICKY;}
                job.put("status","cancel".equals(action)?"已取消":"已暂停");app.save();
                if(id.equals(active)){Net.Scope scope=downloadScope;if(scope!=null)scope.cancel();disconnectProbes();}
                // 取消仅改变任务状态，保留自有分片与文件；删除必须有独立确认。
            }else if("start".equals(action)&&!running.contains(id)&&!"完成".equals(job.optString("status"))){
                job.put("status","等待中");job.put("error","");app.save();running.add(id);worker.execute(()->runJob(id));
            }
        }catch(Exception e){app.report(e);}}
        app.changed();finishIfIdle();return START_NOT_STICKY;
    }
    private void finishIfIdle(){if(running.isEmpty()){stopForeground(STOP_FOREGROUND_REMOVE);stopSelfResult(latestStartId);}}
    private void checkActive(JSONObject job)throws InterruptedIOException{synchronized(app){if(stopping||Thread.currentThread().isInterrupted()||!"下载中".equals(job.optString("status")))throw new InterruptedIOException("任务已暂停或取消");}}
    private Notification notification(String text){Intent i=new Intent(this,MainActivity.class);PendingIntent p=PendingIntent.getActivity(this,0,i,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);return new Notification.Builder(this,CHANNEL).setSmallIcon(cn.playhub.launcher.R.drawable.ic_playhub).setContentTitle("PlayHub 下载队列").setContentText(text).setContentIntent(p).setOnlyAlertOnce(true).setOngoing(true).build();}
    private void publish(JSONObject j)throws IOException{app.updateJob(j);getSystemService(NotificationManager.class).notify(41,notification(j.optString("name")+" · "+j.optString("status")));}
    private void runJob(String id){JSONObject job=app.job(id);active=id;
        try{
            synchronized(app){if(job==null||!"等待中".equals(job.optString("status")))return;if(stopping)throw new InterruptedIOException("下载服务已停止");job.put("status","下载中");publish(job);}
            if(Arrays.asList("magnet","torrent").contains(job.optString("kind")))TorrentWorker.download(app,job,()->{synchronized(app){return stopping||Thread.currentThread().isInterrupted()||!"下载中".equals(job.optString("status"));}});
            else http(job);
        }catch(Exception e){synchronized(app){try{if(!Arrays.asList("已暂停","已取消").contains(job.optString("status"))){job.put("status","失败");job.put("error",safeFailure(e));}app.save();}catch(Exception x){app.report(x);}}}
        finally{disconnectProbes();Net.Scope scope=downloadScope;if(scope!=null)scope.cancel();downloadScope=null;active="";running.remove(id);app.changed();app.main.post(this::finishIfIdle);}
    }

    private void http(JSONObject job)throws Exception {
        String origin=job.getString("url"),hash=job.optString("sha256");
        if(!hash.isEmpty()&&!GithubMirrors.hasHash(hash))throw new IOException("SHA-256 必须为 64 位十六进制");
        boolean publicRelease="direct".equals(job.optString("kind"))&&GithubMirrors.publicRelease(origin);
        boolean mirrors=publicRelease&&GithubMirrors.hasHash(hash);
        String mode;JSONArray selected,approvedNodes;
        synchronized(app){JSONObject settings=app.settings();mode=settings.optString("github_mode","origin");JSONArray ids=settings.optJSONArray("github_mirrors"),nodes=settings.optJSONArray("github_akams_nodes");selected=ids==null?new JSONArray():new JSONArray(ids.toString());approvedNodes=nodes==null?new JSONArray():new JSONArray(nodes.toString());job.put("probes",new JSONArray());job.put("errors",new JSONArray());publish(job);}
        List<GithubMirrors.Route> routes=mirrors?GithubMirrors.candidates(origin,hash,mode,selected,approvedNodes):Collections.singletonList(new GithubMirrors.Route("origin",publicRelease?"GitHub 源站":"原始来源",origin));
        AtomicBoolean probeStopped=new AtomicBoolean();
        GithubMirrors.Transport transport=new GithubMirrors.Transport(){
            public boolean cancelled(){synchronized(app){return stopping||!"下载中".equals(job.optString("status"));}}
            public GithubMirrors.Probe probe(GithubMirrors.Route route,long deadline)throws Exception {
                long start=System.nanoTime();
                try {
                    GithubMirrors.Probe result=probeRoute(job,route,deadline,probeStopped);
                    synchronized(app){if(!probeStopped.get()&&!cancelled()){job.getJSONArray("probes").put(new JSONObject().put("id",route.id()).put("name",route.name()).put("url",route.url()).put("bytes",result.bytes()).put("elapsed_ms",result.elapsedMillis()).put("speed",(long)result.speed()));publish(job);}}
                    return result;
                }catch(IOException e){
                    synchronized(app){if(!probeStopped.get()&&!cancelled()){job.getJSONArray("probes").put(new JSONObject().put("id",route.id()).put("name",route.name()).put("url",route.url()).put("elapsed_ms",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)).put("error",safeFailure(e)));publish(job);}}
                    throw e;
                }
            }
            public void stopProbes(){probeStopped.set(true);disconnectProbes();}
            public void download(GithubMirrors.Route route)throws Exception {
                synchronized(app){checkActive(job);GithubMirrors.resumeState(job,route);job.put("route_name",route.name());job.put("current_url",route.url());job.put("source_id",GithubMirrors.sourceId(route));job.put("speed",0);publish(job);}
                httpRoute(job,route,publicRelease);
            }
            public void failed(GithubMirrors.Route route,IOException error)throws Exception {
                synchronized(app){checkActive(job);job.getJSONArray("errors").put(new JSONObject().put("id",route.id()).put("name",route.name()).put("url",route.url()).put("error",safeFailure(error)));job.put("speed",0);publish(job);}
            }
        };
        if(mirrors&&"auto".equals(mode))routes=GithubMirrors.ranked(routes,transport);
        GithubMirrors.download(routes,transport);
    }

    private HttpURLConnection openRoute(GithubMirrors.Route route,Map<String,String> headers,boolean publicRelease,Net.Scope scope)throws IOException {
        return Net.open(route.url(),headers,publicRelease?6000:20000,publicRelease?6000:30000,
            publicRelease?GithubMirrors.redirectHosts(route):null,publicRelease,scope);
    }
    private boolean cancelled(JSONObject job){synchronized(app){return stopping||!"下载中".equals(job.optString("status"));}}
    private void checkProbe(JSONObject job,long deadline,AtomicBoolean stopped)throws IOException {
        checkActive(job);if(stopped.get()||System.nanoTime()>=deadline)throw new InterruptedIOException("测速预算已耗尽");
    }
    private GithubMirrors.Probe probeRoute(JSONObject job,GithubMirrors.Route route,long deadline,AtomicBoolean stopped)throws Exception {
        checkProbe(job,deadline,stopped);long stamp=System.nanoTime();
        Map<String,String> headers=new HashMap<>();headers.put("Range","bytes=0-"+(GithubMirrors.MAX_PROBE-1));
        Net.Scope scope=new Net.Scope(deadline,()->stopped.get()||cancelled(job));probeScopes.add(scope);
        try {
            HttpURLConnection c=openRoute(route,headers,true,scope);
            checkProbe(job,deadline,stopped);int status=c.getResponseCode();long length=c.getContentLengthLong(),total;
            if(status==206)total=Policies.rangeTotal(c.getHeaderField("Content-Range"),0,length);
            else if(status==200)total=length;
            else throw new Net.HttpError(status);
            rejectHtml(c);long expected=job.optLong("expected_size",-1);
            if(total>Policies.MAX_FILE||expected>=0&&total>=0&&total!=expected)throw new IOException("测速响应长度与附件不符");
            long bytes=0,limit=Math.min(GithubMirrors.MAX_PROBE,length>=0?length:GithubMirrors.MAX_PROBE);
            byte[] buffer=new byte[16384];
            try(InputStream in=c.getInputStream()) {
                while(bytes<limit) {
                    checkProbe(job,deadline,stopped);int n=in.read(buffer,0,(int)Math.min(buffer.length,limit-bytes));
                    if(n==-1){if(length>=0&&bytes<limit)throw new EOFException("测速响应提前结束");break;}
                    bytes+=n;
                }
            }
            checkProbe(job,deadline,stopped);
            if(bytes==0)throw new IOException("测速未返回附件数据");
            return new GithubMirrors.Probe(bytes,Math.max(1,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-stamp)));
        }finally {scope.cancel();probeScopes.remove(scope);}
    }

    private void httpRoute(JSONObject job,GithubMirrors.Route route,boolean publicRelease)throws Exception {
        String id=job.getString("id");JSONObject resume;
        synchronized(app){resume=GithubMirrors.resumeState(job,route);publish(job);}
        File part=new File(app.downloads,GithubMirrors.partName(id,route)),target=new File(app.downloads,id+"-"+Policies.fileName(job.getString("name")));
        if(resume.optBoolean("quarantined")) {
            if(part.exists()&&!part.renameTo(new File(app.downloads,part.getName()+".bad-sha-"+UUID.randomUUID())))throw new IOException("无法隔离校验失败的分片");
            synchronized(app){resume.remove("quarantined");resume.remove("validator");resume.remove("total");publish(job);}
        }
        long offset=part.isFile()?part.length():0;String validator=resume.optString("validator");
        if(offset>0&&validator.isEmpty()){try(RandomAccessFile reset=new RandomAccessFile(part,"rw")){reset.setLength(0);}offset=0;}
        Map<String,String> headers=GithubMirrors.rangeHeaders(offset,validator);
        checkActive(job);Net.Scope scope=new Net.Scope(Long.MAX_VALUE,()->cancelled(job));downloadScope=scope;
        try {
            HttpURLConnection c=openRoute(route,headers,publicRelease,scope);
            checkActive(job);int status=c.getResponseCode();long content=c.getContentLengthLong(),total;
            if(status==206) {
                total=Policies.rangeTotal(c.getHeaderField("Content-Range"),offset,content);
                if(offset>0&&(!validator.equals(chooseValidator(c))||resume.has("total")&&resume.optLong("total",-1)>=0&&resume.optLong("total")!=total)) {
                    synchronized(app){resume.remove("validator");resume.remove("total");publish(job);}
                    throw new IOException("续传实体已变更，分片未合并；重试将从该线路重新下载");
                }
            }else if(status==200){offset=0;total=content;}
            else if(status==416) {
                synchronized(app){resume.remove("validator");resume.remove("total");publish(job);}
                throw new IOException("服务器拒绝续传区间，重试将从该线路重新下载");
            }else throw new Net.HttpError(status);
            rejectHtml(c);
            if(total>Policies.MAX_FILE)throw new IOException("文件超过 20 GiB 上限");
            long expected=job.optLong("expected_size",-1);if(expected>=0&&total>=0&&expected!=total)throw new IOException("下载长度与来源元数据不一致");
            synchronized(app){checkActive(job);String receivedValidator=chooseValidator(c);resume.put("validator",receivedValidator).put("total",total);job.put("validator",receivedValidator);job.put("total",total);job.put("bytes",offset);publish(job);}
            long received=offset,stamp=android.os.SystemClock.elapsedRealtime(),sampleBytes=offset;byte[] buffer=new byte[65536];
            long budgetStamp=stamp,budgetBytes=0;double previousLimit=app.limitMiB();
            try(InputStream in=c.getInputStream();RandomAccessFile out=new RandomAccessFile(part,"rw")) {
                if(offset==0)out.setLength(0);out.seek(offset);int n;
                while((n=in.read(buffer))!=-1) {
                    checkActive(job);received+=n;
                    if(received>Policies.MAX_FILE||total>=0&&received>total||expected>=0&&received>expected)throw new IOException("服务器文件长度越界");
                    out.write(buffer,0,n);
                    double limit=app.limitMiB();long now=android.os.SystemClock.elapsedRealtime();
                    if(limit!=previousLimit){previousLimit=limit;budgetStamp=now;budgetBytes=0;}budgetBytes+=n;
                    while(limit>0) {
                        checkActive(job);long wait=(long)(budgetBytes*1000.0/(limit*1024*1024))-(android.os.SystemClock.elapsedRealtime()-budgetStamp);
                        if(wait<=0)break;Thread.sleep(Math.min(wait,100));
                        double updated=app.limitMiB();if(updated!=limit){limit=updated;previousLimit=updated;budgetStamp=android.os.SystemClock.elapsedRealtime();budgetBytes=0;}
                    }
                    now=android.os.SystemClock.elapsedRealtime();if(now-budgetStamp>1000){budgetStamp=now;budgetBytes=0;}
                    if(now-stamp>700){long speed=(received-sampleBytes)*1000/Math.max(1,now-stamp);stamp=now;sampleBytes=received;synchronized(app){resume.put("bytes",received);job.put("bytes",received);job.put("speed",speed);publish(job);}}
                }
                out.getFD().sync();
            }
            if(total>=0&&received!=total||expected>=0&&received!=expected)throw new EOFException("连接提前结束，可重试续传");
            checkActive(job);
            String sha=job.optString("sha256");
            if(!sha.isEmpty()&&!sha.equalsIgnoreCase(hashActive(part,job))) {
                synchronized(app){resume.put("quarantined",true);resume.remove("validator");resume.remove("total");publish(job);}
                if(part.renameTo(new File(app.downloads,part.getName()+".bad-sha-"+UUID.randomUUID())))synchronized(app){resume.remove("quarantined");publish(job);}
                throw new IOException("SHA-256 校验不符，已隔离该线路分片，禁止安装");
            }
            synchronized(app){checkActive(job);GithubMirrors.commitPart(part,target);job.put("bytes",received);job.put("total",received);job.put("speed",0);job.put("file",target.getPath());job.put("status","完成");publish(job);}
        }finally {scope.cancel();if(downloadScope==scope)downloadScope=null;}
    }
    private static void rejectHtml(HttpURLConnection c)throws IOException {
        String type=c.getContentType();if(type!=null){type=type.toLowerCase(Locale.ROOT);if(type.contains("text/html")||type.contains("application/xhtml"))throw new IOException("来源返回网页而非文件，请改用官方网页下载");}
    }
    private String hashActive(File file,JSONObject job)throws Exception {
        MessageDigest m=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){checkActive(job);m.update(b,0,n);}}
        return hex(m.digest());
    }
    private static String safeFailure(Exception e) {
        String message=e.getMessage();if(message==null||message.isEmpty())return e.getClass().getSimpleName();
        if(message.contains("://")||message.toLowerCase(Locale.ROOT).matches(".*(token|authorization|cookie|password|credential|signature)[=: ].*"))return e.getClass().getSimpleName()+"（连接失败）";
        return message.length()>240?message.substring(0,240):message;
    }
    private void disconnectProbes(){for(Net.Scope scope:probeScopes)scope.cancel();}
    private static String chooseValidator(HttpURLConnection c){String e=c.getHeaderField("ETag");if(e!=null&&!e.startsWith("W/"))return e;String d=c.getHeaderField("Last-Modified");return d==null?"":d;}
    private static String hex(byte[] digest){StringBuilder s=new StringBuilder();for(byte x:digest)s.append(String.format(Locale.ROOT,"%02x",x&255));return s.toString();}
    public static String sha256(File file)throws Exception{MessageDigest m=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)m.update(b,0,n);}return hex(m.digest());}
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onTimeout(int startId,int fgsType){stopping=true;pauseAll();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    private void pauseAll(){synchronized(app){try{JSONArray a=app.jobs();for(int i=0;i<a.length();i++){JSONObject j=a.getJSONObject(i);if(Arrays.asList("下载中","等待中").contains(j.optString("status")))j.put("status","已暂停");}app.save();}catch(Exception e){app.report(e);}}Net.Scope scope=downloadScope;if(scope!=null)scope.cancel();disconnectProbes();}
    @Override public void onDestroy(){stopping=true;pauseAll();worker.shutdownNow();running.removeIf(id->!id.equals(active));super.onDestroy();}
}
