package cn.playhub.launcher;

import com.frostwire.jlibtorrent.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

public final class TorrentWorker {
    private TorrentWorker(){}
    public static void download(PlayHubApp app,JSONObject job,BooleanSupplier cancelled)throws Exception{
        SessionManager session=null;
        try{
            checkActive(cancelled);session=new SessionManager();session.start();
            File root=new File(app.getFilesDir(),"torrents/"+job.getString("id"));
            if(!root.isDirectory()&&!root.mkdirs())throw new IOException("无法创建 BT 私有目录");
            File metadata=new File(root,"metadata.torrent"),data=new File(root,"data");
            if(!data.isDirectory()&&!data.mkdir())throw new IOException("无法创建 BT 数据目录");
            checkActive(cancelled);
            if(!metadata.isFile()){
                byte[] bytes;
                if("magnet".equals(job.optString("kind"))){bytes=session.fetchMagnet(job.getString("url"),30,root);if(bytes==null)throw new IOException("磁力元数据暂不可用，请重试或选择其他来源");}
                else {java.net.HttpURLConnection connection=Net.open(job.getString("url"),java.util.Collections.emptyMap());try{if(connection.getResponseCode()!=200)throw new Net.HttpError(connection.getResponseCode());try(InputStream in=connection.getInputStream();ByteArrayOutputStream output=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){checkActive(cancelled);if(output.size()+n>8*1024*1024)throw new IOException("种子元数据过大");output.write(b,0,n);}bytes=output.toByteArray();}}finally{connection.disconnect();}}
                checkActive(cancelled);
                try(FileOutputStream out=new FileOutputStream(metadata)){out.write(bytes);out.getFD().sync();}
            }
            TorrentInfo info=new TorrentInfo(metadata);FileStorage storage=info.files();
            if(!info.isValid()||storage.numFiles()==0||storage.numFiles()>Policies.MAX_ENTRIES||info.totalSize()>Policies.MAX_FILE)throw new IOException("种子文件数或容量超限");
            Set<String> seen=new HashSet<>();JSONArray files=new JSONArray();
            for(int i=0;i<storage.numFiles();i++){
                String path=storage.filePath(i);Policies.archivePath(data,path,seen);
                if(storage.fileAbsolutePath(i)||storage.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).nonZero())throw new IOException("种子包含绝对路径或符号链接");
                JSONObject item=new JSONObject();item.put("index",i);item.put("path",path);item.put("size",storage.fileSize(i));item.put("pad",storage.padFileAt(i));files.put(item);
            }
            int selected=job.optInt("selected_file",-1);
            if(selected<0){synchronized(app){checkActive(cancelled);job.put("torrent_files",files);job.put("status","选择文件");app.updateJob(job);}return;}
            if(selected>=storage.numFiles()||storage.padFileAt(selected))throw new IOException("BT 文件选择无效");
            Priority[] priorities=Priority.array(Priority.IGNORE,storage.numFiles());priorities[selected]=Priority.NORMAL;
            session.download(info,data,null,priorities,null,null);
            TorrentHandle handle=null;long deadline=System.currentTimeMillis()+30000;
            while(handle==null){checkActive(cancelled);handle=session.find(info);if(handle!=null&&!handle.isValid())handle=null;if(System.currentTimeMillis()>deadline)throw new IOException("BT 任务启动超时");if(handle==null)Thread.sleep(250);}
            long lastProgress=System.currentTimeMillis(),previous=-1;
            while(true){
                checkActive(cancelled);
                handle.setDownloadLimit((int)(app.limitMiB()*1024*1024));
                TorrentStatus status=handle.status();if(status.errorCode().isError())throw new IOException(status.errorCode().message());
                long done=handle.fileProgress()[selected];if(done!=previous){previous=done;lastProgress=System.currentTimeMillis();}
                synchronized(app){job.put("bytes",done);job.put("total",storage.fileSize(selected));job.put("peers",status.numPeers());job.put("speed",status.downloadRate());job.put("upload_speed",status.uploadRate());app.updateJob(job);}
                if(status.isFinished()&&done==storage.fileSize(selected))break;
                if(System.currentTimeMillis()-lastProgress>180000)throw new IOException("BT 三分钟无进度，可稍后续传或改用其他来源");Thread.sleep(1000);
            }
            handle.pause();session.stop();session=null;
            File source=new File(data,storage.filePath(selected)).getCanonicalFile();
            if(!source.getPath().startsWith(data.getCanonicalPath()+File.separator)||Files.isSymbolicLink(source.toPath())||source.length()!=storage.fileSize(selected))throw new IOException("BT 完成文件路径或长度不符");
            String sha=job.optString("sha256");if(!sha.trim().isEmpty()&&!sha.equalsIgnoreCase(DownloadService.sha256(source)))throw new IOException("BT 文件 SHA-256 不符");
            File target=new File(app.downloads,job.getString("id")+"-"+Policies.fileName(storage.fileName(selected))),part=new File(app.downloads,target.getName()+".part");
            try{Installer.copy(new FileInputStream(source),part,Policies.MAX_FILE);synchronized(app){checkActive(cancelled);if(!part.renameTo(target))throw new IOException("无法提交 BT 下载文件");job.put("name",storage.fileName(selected));job.put("file",target.getPath());job.put("status","完成");app.updateJob(job);}}finally{if(part.exists())part.delete();}
        }catch(LinkageError e){throw new IOException("BT 原生库不支持当前设备架构或依赖不完整",e);}
        finally{if(session!=null)session.stop();}
    }
    private static void checkActive(BooleanSupplier cancelled)throws InterruptedIOException{if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())throw new InterruptedIOException("任务已暂停或取消");}
}
