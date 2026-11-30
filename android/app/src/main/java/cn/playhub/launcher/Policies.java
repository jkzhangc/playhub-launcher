package cn.playhub.launcher;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Policies {
    private Policies() {}
    public static final long MAX_FILE = 20L * 1024 * 1024 * 1024;
    public static final long MAX_EXTRACTED = 8L * 1024 * 1024 * 1024;
    public static final int MAX_ENTRIES = 20000;
    private static final Set<String> CLOUD_HOSTS=set("pan.baidu.com","pan.quark.cn","aliyundrive.com","alipan.com","123pan.com","123pan.cn","123865.com","lanzou.com","lanzoui.com","lanzoux.com","lanzouw.com","lanzouj.com","lanzouo.com","jianguoyun.com","onedrive.live.com","1drv.ms","drive.google.com","mediafire.com");
    private static final Set<String> CLOUD_LOGIN_HOSTS=set("passport.baidu.com","wappass.baidu.com","login.live.com","login.microsoftonline.com","accounts.google.com","passport.quark.cn","uac.quark.cn");
    public static boolean officialCloudUrl(String url) {
        try {
            URI uri=https(url);if(uri.getPort()!=-1&&uri.getPort()!=443)return false;
            String host=uri.getHost().toLowerCase(Locale.ROOT);
            for(String base:CLOUD_HOSTS)if(host.equals(base)||host.endsWith("."+base))return true;
        } catch(IOException ignored) {}
        return false;
    }
    public static boolean officialCloudPage(String url) {
        if(officialCloudUrl(url))return true;
        try {URI uri=https(url);return (uri.getPort()==-1||uri.getPort()==443)&&CLOUD_LOGIN_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));}
        catch(IOException ignored){return false;}
    }
    public static boolean activeDownload(String status) {
        return "下载中".equals(status)||"等待中".equals(status)||"解析中".equals(status)||"系统下载中".equals(status)
                ||"运行中".equals(status)||"排队中".equals(status);
    }
    public static boolean libraryFilter(String filter,boolean update,boolean installed,boolean downloading,boolean favorite) {
        if(filter==null)return false;
        switch(filter){
            case "全部":return true;
            case "有更新":return update;
            case "已安装":return installed;
            case "下载中":return downloading;
            case "已收藏":return favorite;
            default:return false;
        }
    }
    public static boolean reconciledUpdate(boolean previous,String installedPackage,long installedCode,String catalogPackage,long catalogCode) {
        if(installedCode<0||catalogCode<0||!packageName(installedPackage)||!installedPackage.equals(catalogPackage))return previous;
        return newer(installedCode,catalogCode);
    }
    public static boolean packageName(String name) {
        return name != null && name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }
    public static URI https(String text) throws IOException {
        if(text==null)throw new IOException("来源地址缺失");
        try {
            URI uri = URI.create(text);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null)
                throw new IOException("仅支持无账号信息的 HTTPS 地址");
            return uri;
        } catch (IllegalArgumentException e) { throw new IOException("来源地址无效", e); }
    }
    public static String fileName(String name) {
        String result = name == null ? "download.bin" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        result = result.replaceAll("^\\.+", "_");
        return result.trim().isEmpty() ? "download.bin" : result.substring(0, Math.min(150, result.length()));
    }
    public static File archivePath(File root, String name, Set<String> seen) throws IOException {
        if (name == null || name.isEmpty() || name.indexOf('\0') >= 0 || name.contains("\\") || name.startsWith("/") || name.matches("^[A-Za-z]:.*"))
            throw new IOException("压缩包路径不安全");
        String[] segments = name.split("/", -1);
        for (String s : segments) if (s.equals("..") || s.equals(".") || s.contains(":")) throw new IOException("压缩包包含路径穿越");
        File file = new File(root, name).getCanonicalFile();
        String base = root.getCanonicalPath() + File.separator;
        if (!file.getPath().startsWith(base)) throw new IOException("压缩包路径越界");
        String key = file.getPath().toLowerCase(Locale.ROOT);
        if (!seen.add(key)) throw new IOException("压缩包包含重复路径");
        return file;
    }
    public static File backupApk(File directory,File requested)throws IOException {
        File root=directory.getCanonicalFile(),file=requested.getCanonicalFile();
        if(java.nio.file.Files.isSymbolicLink(requested.toPath())||!root.equals(file.getParentFile())
                ||!file.getName().toLowerCase(Locale.ROOT).endsWith(".apk")
                ||!file.isFile()||!file.canRead()||file.length()<=0||file.length()>MAX_FILE)
            throw new IOException("备份不存在、不是完整 APK 文件或不在 PlayHub 备份目录");
        return file;
    }
    public static boolean newer(long installed, long remote) { return installed >= 0 && remote > installed; }
    public static boolean confirmedUpgrade(long beforeCode, String expectedPackage, long expectedCode, Set<String> expectedSigners,
                                           String actualPackage, long actualCode, Set<String> actualSigners) {
        return beforeCode >= 0 && expectedCode > beforeCode && expectedPackage.equals(actualPackage) && expectedCode == actualCode &&
                !expectedSigners.isEmpty() && expectedSigners.equals(actualSigners);
    }
    public static boolean observedInstallation(String expectedPackage,long expectedCode,Set<String> expectedSigners,
                                               String actualPackage,long actualCode,Set<String> actualSigners) {
        return expectedCode>=0 && expectedPackage.equals(actualPackage) && expectedCode==actualCode
                && !expectedSigners.isEmpty() && expectedSigners.equals(actualSigners);
    }
    public static boolean catalogUpdate(String installedPackage,long installedCode,String catalogPackage,long catalogCode) {
        return installedPackage.equals(catalogPackage) && newer(installedCode,catalogCode);
    }
    public static boolean mayCleanOldApk(boolean keep, long beforeCode, String expectedPackage, long expectedCode, Set<String> expectedSigners,
                                         String actualPackage, long actualCode, Set<String> actualSigners) {
        return !keep && confirmedUpgrade(beforeCode, expectedPackage, expectedCode, expectedSigners, actualPackage, actualCode, actualSigners);
    }
    public static boolean matchesOwnedApk(long recordedSize, String recordedHash, long actualSize, String actualHash) {
        return recordedSize > 0 && recordedSize == actualSize && recordedHash.matches("[0-9a-fA-F]{64}") && recordedHash.equalsIgnoreCase(actualHash);
    }
    public static boolean continuousSigners(Set<String> installedCurrent, Set<String> candidateHistory) {
        return !installedCurrent.isEmpty() && candidateHistory.containsAll(installedCurrent);
    }
    public static long rangeTotal(String value, long offset, long contentLength) throws IOException {
        Matcher m = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(value == null ? "" : value);
        if (!m.matches()) throw new IOException("服务器续传响应缺少有效 Content-Range");
        try {
            long start = Long.parseLong(m.group(1)), end = Long.parseLong(m.group(2)), total = Long.parseLong(m.group(3));
            if (start != offset || end < start || total <= end || total > MAX_FILE || (contentLength >= 0 && end - start + 1 != contentLength))
                throw new IOException("服务器续传区间不匹配");
            return total;
        } catch (NumberFormatException e) { throw new IOException("续传长度超限", e); }
    }
    public static Set<String> set(String... values) { return new HashSet<>(java.util.Arrays.asList(values)); }
}
