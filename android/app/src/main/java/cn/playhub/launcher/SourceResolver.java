package cn.playhub.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public final class SourceResolver {
    public record Choice(String name,String url,long size,String sha256,String kind){}
    private SourceResolver(){}
    public static String kind(JSONObject source){return source.optString("type",source.optString("kind","direct")).toLowerCase(java.util.Locale.ROOT);}
    public static String label(JSONObject source,String fallback){String label=source.optString("label").trim();if(label.isEmpty())label=source.optString("name").trim();return label.isEmpty()?fallback:label;}
    public static boolean cloud(String kind){return java.util.Arrays.asList("cloud","browser","baidu","lanzou","quark","aliyun","123pan","nutstore","onedrive","google_drive").contains(kind);}
    public static String assetSha(JSONObject asset,JSONObject source)throws IOException {
        String configured=hashField(source,"sha256"),digest=hashField(asset,"digest"),official="";
        if(!configured.isEmpty())configured=validSha(configured);
        if(!digest.isEmpty()){
            if(!digest.regionMatches(true,0,"sha256:",0,7))throw new IOException("GitHub 资源 digest 不是有效 SHA-256");
            official=validSha(digest.substring(7));
        }
        if(!official.isEmpty()&&!configured.isEmpty()&&!official.equals(configured))throw new IOException("配置 SHA-256 与 GitHub 官方资源 digest 冲突，已拒绝下载");
        return official.isEmpty()?configured:official;
    }
    private static String hashField(JSONObject object,String key)throws IOException {
        if(object==null||object.isNull(key))return "";
        Object value=object.opt(key);if(!(value instanceof String))throw new IOException(key+" 必须是 SHA-256 字符串");
        return ((String)value).trim();
    }
    private static String validSha(String value)throws IOException {
        if(!value.matches("[0-9a-fA-F]{64}"))throw new IOException("SHA-256 必须是 64 位十六进制字符串");
        return value.toLowerCase(java.util.Locale.ROOT);
    }
    public interface TextTransport {String get(String url,int maxBytes)throws IOException;}
    public static List<Choice> resolve(JSONObject source)throws Exception{return resolve(source,Net::text);}
    public static List<Choice> resolve(JSONObject source,TextTransport transport)throws Exception{
        String url=source.optString("url"),kind=kind(source),sha=assetSha(null,source);
        if(url.startsWith("magnet:"))return java.util.Arrays.asList(new Choice("BT 磁力任务",url,-1,sha,"magnet"));
        URI uri=Policies.https(url);
        String host=uri.getHost().toLowerCase(java.util.Locale.ROOT);
        if(cloud(kind)||kind.equals("auto")&&Policies.officialCloudUrl(url)){
            if(!Policies.officialCloudUrl(url))throw new IOException("仅支持已识别的云服务官方 HTTPS 网页；不提供第三方镜像");
            return java.util.Arrays.asList(new Choice(label(source,"官方网页"),url,source.optLong("size",-1),sha,"cloud"));
        }
        if(java.util.Arrays.asList("gh-proxy.com","ghproxy.net","ghfast.top","bgithub.xyz","github.ur1.fun").contains(host)){
            url=GithubMirrors.normalizeOrigin(url);uri=Policies.https(url);host="github.com";
        }
        if(kind.equals("github")||kind.equals("github_release")||host.equals("github.com")&&uri.getPath().contains("/releases"))return github(source,uri,transport);
        if(kind.equals("mediafire")||host.equals("www.mediafire.com")||host.equals("mediafire.com")){
            if(!(host.equals("mediafire.com")||host.endsWith(".mediafire.com"))||!Policies.officialCloudUrl(url))throw new IOException("MediaFire 来源必须使用官方 HTTPS 域名，不提供第三方镜像");
            String html=transport.get(url,3*1024*1024);
            Element link=Jsoup.parse(html,url).selectFirst("a#downloadButton[href]");
            if(link==null)throw new IOException("MediaFire 未提供公开单文件下载；可能需要验证，请在官方网页处理");
            String direct=link.absUrl("href");Policies.https(direct);
            if(!URI.create(direct).getHost().toLowerCase(java.util.Locale.ROOT).endsWith(".mediafire.com"))throw new IOException("MediaFire 下载链接主机不符");
            return java.util.Arrays.asList(new Choice(name(source,direct),direct,source.optLong("size",-1),sha,"direct"));
        }
        if(kind.equals("torrent")||uri.getPath().endsWith(".torrent"))return java.util.Arrays.asList(new Choice(name(source,url),url,-1,sha,"torrent"));
        if(!java.util.Arrays.asList("auto","direct","http","https","url","apk","").contains(kind))throw new IOException("此来源类型尚未实现："+kind);
        return java.util.Arrays.asList(new Choice(name(source,url),url,source.optLong("size",-1),sha,"direct"));
    }
    static String name(JSONObject source,String url){
        String configured=source.optString("filename",source.optString("file_name"));if(!configured.trim().isEmpty())return Policies.fileName(configured);
        String path=URI.create(url).getPath();String end=path.substring(path.lastIndexOf('/')+1);try{end=URLDecoder.decode(end,StandardCharsets.UTF_8.name());}catch(Exception ignored){}
        return Policies.fileName(end);
    }
    private static List<Choice> github(JSONObject source,URI uri,TextTransport transport)throws Exception{
        String[] p=uri.getPath().split("/");if(!uri.getHost().equalsIgnoreCase("github.com")||p.length<3||!p[1].matches("[A-Za-z0-9_.-]+")||!p[2].matches("[A-Za-z0-9_.-]+"))throw new IOException("请提供公开 GitHub 仓库 Releases 地址");
        String[] raw=uri.getRawPath().split("/");boolean direct=raw.length>6&&raw[3].equals("releases")&&raw[4].equals("download");
        String endpoint="https://api.github.com/repos/"+p[1]+"/"+p[2]+"/releases/";
        if(raw.length>5&&raw[3].equals("releases")&&(raw[4].equals("tag")||direct))endpoint+="tags/"+raw[5];else endpoint+="latest";
        JSONObject release;
        try{release=new JSONObject(transport.get(endpoint,4*1024*1024));}
        catch(IOException e){
            String configured=assetSha(null,source),exact=uri.toString();
            if(direct&&GithubMirrors.publicRelease(exact)&&GithubMirrors.hasHash(configured))return java.util.Arrays.asList(new Choice(name(source,exact),exact,source.optLong("size",-1),configured,"direct"));
            throw new IOException("GitHub 附件信息未能读取；请重试。若管理员已提供完整官方附件地址与可信 SHA-256，可在直链配置后使用镜像。",e);
        }
        JSONArray assets=release.optJSONArray("assets");List<Choice> result=new ArrayList<>();
        String match=direct?URLDecoder.decode(raw[raw.length-1].replace("+","%2B"),StandardCharsets.UTF_8.name()):source.optString("asset",source.optString("filename"));
        if(assets!=null)for(int i=0;i<assets.length();i++){JSONObject a=assets.getJSONObject(i);String n=a.optString("name");if(!match.trim().isEmpty()&&!match.equals(n))continue;
            String download=a.optString("browser_download_url");
            if(!GithubMirrors.publicRelease(download)||!URI.create(download).getRawPath().startsWith("/"+p[1]+"/"+p[2]+"/releases/download/"))continue;
            if(direct&&!GithubMirrors.normalizeOrigin(uri.toString()).equals(GithubMirrors.normalizeOrigin(download)))continue;
            if(n.toLowerCase(java.util.Locale.ROOT).matches(".*\\.(apk|zip|7z|tar|gz|bz2|xz|torrent)$"))result.add(new Choice(Policies.fileName(n),download,a.optLong("size",-1),assetSha(a,source),n.endsWith(".torrent")?"torrent":"direct"));}
        if(result.isEmpty())throw new IOException("公开 Release 没有匹配的 Android 安装包或压缩包；不会选择 PC 资源");return result;
    }
}
