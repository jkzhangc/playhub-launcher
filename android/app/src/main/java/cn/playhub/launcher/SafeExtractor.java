package cn.playhub.launcher;

import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class SafeExtractor {
    private final File root;
    private final Set<String> seen=new HashSet<>();
    private int entries;
    private long bytes;
    private SafeExtractor(File root){this.root=root;}
    public static File extract(File archive,File parent)throws Exception{
        String name=archive.getName().toLowerCase(Locale.ROOT);
        if(name.endsWith(".apk"))throw new IOException("APK 必须交给系统安装，不能作为游戏压缩包解压");
        File temp=new File(parent,"extract-"+java.util.UUID.randomUUID());
        if(!temp.mkdir())throw new IOException("无法创建独立解压目录");
        SafeExtractor extractor=new SafeExtractor(temp);
        try{
            if(name.endsWith(".zip"))extractor.zip(archive);
            else if(name.endsWith(".7z"))extractor.seven(archive);
            else try(InputStream file=new BufferedInputStream(new FileInputStream(archive))){
                InputStream stream=file;
                boolean compressed=name.endsWith(".gz")||name.endsWith(".bz2")||name.endsWith(".xz")||name.endsWith(".tgz")||name.endsWith(".tbz2")||name.endsWith(".txz");
                if(compressed)stream=new BufferedInputStream(new CompressorStreamFactory().createCompressorInputStream(file));
                if(name.endsWith(".tar")||name.matches(".*\\.(tar\\.(gz|bz2|xz)|tgz|tbz2|txz)$")){
                    try(ArchiveInputStream<?> in=new ArchiveStreamFactory().createArchiveInputStream("tar",stream)){
                        ArchiveEntry entry;
                        while((entry=in.getNextEntry())!=null){TarArchiveEntry t=(TarArchiveEntry)entry;
                            if(!in.canReadEntryData(entry)||t.isSymbolicLink()||t.isLink()||(!t.isFile()&&!t.isDirectory()))throw new IOException("TAR 包含链接或特殊文件");
                            extractor.entry(t.getName(),t.isDirectory(),t.getSize(),in);
                        }
                    }
                }else if(compressed){try(InputStream in=stream){String n=archive.getName().replaceFirst("(?i)\\.(gz|bz2|xz)$","");extractor.entry(n,false,-1,in);}}
                else throw new IOException("支持 ZIP / 7z / TAR / GZ / BZ2 / XZ");
            }
            return temp;
        }catch(Exception e){deleteOwnTree(temp,parent);throw e;}
    }
    private void zip(File file)throws Exception{
        try(ZipFile zip=ZipFile.builder().setFile(file).get()){
            Enumeration<ZipArchiveEntry> e=zip.getEntries();while(e.hasMoreElements()){ZipArchiveEntry z=e.nextElement();int mode=z.getUnixMode()&0170000;
                if(z.isUnixSymlink() || (mode!=0&&mode!=0100000&&mode!=0040000) || !zip.canReadEntryData(z))throw new IOException("ZIP 包含链接、特殊文件或不支持的加密");
                try(InputStream in=zip.getInputStream(z)){entry(z.getName(),z.isDirectory(),z.getSize(),in);}
            }
        }
    }
    private void seven(File file)throws Exception{
        try(SevenZFile z=SevenZFile.builder().setFile(file).get()){
            SevenZArchiveEntry e;while((e=z.getNextEntry())!=null){
                if(e.isAntiItem()||e.getHasWindowsAttributes()&&(e.getWindowsAttributes()&0x400)!=0)throw new IOException("7z 包含链接或反向条目");
                // 7z 的 Unix 类型位位于 WindowsAttributes 高 16 位。
                int mode=e.getHasWindowsAttributes()?(e.getWindowsAttributes()>>>16)&0170000:0;
                if(mode!=0&&mode!=0100000&&mode!=0040000)throw new IOException("7z 包含链接或特殊文件");
                final SevenZFile source=z;
                InputStream in=new InputStream(){public int read()throws IOException{byte[] b=new byte[1];return read(b)==-1?-1:b[0]&255;}public int read(byte[] b,int o,int l)throws IOException{return source.read(b,o,l);}};
                entry(e.getName(),e.isDirectory(),e.getSize(),in);
            }
        }
    }
    private void entry(String name,boolean dir,long size,InputStream in)throws Exception{
        if(++entries>Policies.MAX_ENTRIES || size>Policies.MAX_EXTRACTED || bytes+Math.max(0,size)>Policies.MAX_EXTRACTED)throw new IOException("解压超过文件数或容量上限");
        File target=Policies.archivePath(root,name,seen);
        if(dir){if(!target.isDirectory()&&!target.mkdirs())throw new IOException("无法创建解压目录");return;}
        if(!target.getParentFile().isDirectory()&&!target.getParentFile().mkdirs())throw new IOException("无法创建解压目录");
        if(Files.exists(target.toPath()))throw new IOException("压缩包包含重复文件或目录冲突");
        long current=0;byte[] buffer=new byte[65536];
        try(FileOutputStream out=new FileOutputStream(target)){int n;while((n=in.read(buffer))!=-1){bytes+=n;current+=n;if(bytes>Policies.MAX_EXTRACTED)throw new IOException("解压容量超过 8 GiB 上限");out.write(buffer,0,n);}}
        if(size>=0&&current!=size)throw new IOException("压缩包条目长度不匹配");
    }
    private static void deleteOwnTree(File file,File parent)throws IOException{
        if(!file.getCanonicalPath().startsWith(parent.getCanonicalPath()+File.separator))return;
        if(Files.isSymbolicLink(file.toPath())){Files.deleteIfExists(file.toPath());return;}
        File[] children=file.listFiles();if(children!=null)for(File child:children)deleteOwnTree(child,parent);Files.deleteIfExists(file.toPath());
    }
}
