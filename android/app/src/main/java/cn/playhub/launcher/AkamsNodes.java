package cn.playhub.launcher;

import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.regex.*;

/** Read-only discovery. A discovered node is never automatically approved. */
public final class AkamsNodes {
    public static final String SITE="https://github.akams.cn/";
    private static final Set<String> HOSTS=Collections.singleton("github.akams.cn");
    private static final Pattern SCRIPT=Pattern.compile("<script[^>]*\\bsrc\\s*=\\s*[\"']([^\"']+)[\"']",Pattern.CASE_INSENSITIVE);
    private static final Pattern NODE=Pattern.compile("(?:[\"']?label[\"']?)\\s*:\\s*[\"'][^\"'\\r\\n]{1,100}[\"']\\s*,\\s*(?:[\"']?value[\"']?)\\s*:\\s*[\"']([a-zA-Z0-9.-]{1,253})[\"']");
    public interface Transport {String get(String url,int maxBytes,int timeoutMillis)throws IOException;}
    private AkamsNodes(){}
    public static boolean validHost(String host){
        if(host==null||host.length()>253||!host.equals(host.toLowerCase(Locale.ROOT))||!host.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?"))return false;
        String[] labels=host.split("\\.",-1);
        if(labels.length<2||!labels[labels.length-1].matches("[a-z]{2,63}"))return false;
        for(String label:labels)if(label.length()>63||!label.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))return false;
        return !host.equals("github.com")&&!host.equals("api.github.com")&&!host.equals("raw.githubusercontent.com")&&!host.equals("github.akams.cn")
            &&!host.endsWith(".localhost")&&!host.endsWith(".local")&&!host.endsWith(".localdomain")&&!host.endsWith(".internal")&&!host.endsWith(".lan")&&!host.endsWith(".home")&&!host.endsWith(".onion")&&!host.endsWith(".test")&&!host.endsWith(".invalid")&&!host.endsWith(".example");
    }
    public static List<String> parse(String script){
        LinkedHashSet<String> nodes=new LinkedHashSet<>();Matcher matcher=NODE.matcher(script==null?"":script);
        while(matcher.find()&&nodes.size()<80){String host=matcher.group(1).toLowerCase(Locale.ROOT);if(validHost(host))nodes.add(host);}
        return new ArrayList<>(nodes);
    }
    public static List<String> scripts(String html){
        LinkedHashSet<String> urls=new LinkedHashSet<>();Matcher matcher=SCRIPT.matcher(html==null?"":html);
        while(matcher.find()&&urls.size()<12){try{URI u=URI.create(SITE).resolve(matcher.group(1));String p=u.getPath();
            if("https".equals(u.getScheme())&&"github.akams.cn".equals(u.getHost())&&u.getRawUserInfo()==null&&(u.getPort()==-1||u.getPort()==443)&&u.getRawQuery()==null&&u.getRawFragment()==null&&p!=null&&p.matches("/_next/static/chunks/[A-Za-z0-9_-]+[.]js"))urls.add(u.toString());
        }catch(IllegalArgumentException ignored){}}
        return new ArrayList<>(urls);
    }
    private static String bounded(String text,int limit)throws IOException {
        if(text==null||text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>limit)throw new IOException("Akams 响应超过安全上限或为空");
        return text;
    }
    public static List<String> fetch()throws IOException {
        Net.Scope scope=new Net.Scope(System.nanoTime()+30_000_000_000L,()->false);
        try{return fetch((url,limit,timeout)->{
            java.net.HttpURLConnection c=Net.open(url,Collections.emptyMap(),Math.min(4000,timeout),Math.min(6000,timeout),HOSTS,true,scope);
            try{if(c.getResponseCode()!=200)throw new Net.HttpError(c.getResponseCode());if(c.getContentLengthLong()>limit)throw new Net.ResponseLimitError();return Net.readText(c.getInputStream(),limit);}finally{scope.release(c);}
        });}finally{scope.cancel();}
    }
    public static List<String> fetch(Transport transport)throws IOException {
        long deadline=System.nanoTime()+30_000_000_000L;int remainingBytes=8*1024*1024;
        String html=bounded(transport.get(SITE,1024*1024,6000),1024*1024);remainingBytes-=html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        List<String> direct=parse(html);if(!direct.isEmpty())return direct;
        for(String url:scripts(html)){
            int remaining=(int)((deadline-System.nanoTime())/1_000_000L);if(remaining<=0||remainingBytes<=0)break;
            try{int limit=Math.min(3*1024*1024,remainingBytes);String js=bounded(transport.get(url,limit,Math.min(6000,remaining)),limit);
                int length=js.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;remainingBytes-=length;
                if(length>3*1024*1024||remainingBytes<0)throw new IOException("节点脚本超过安全上限");
                List<String> nodes=parse(js);if(!nodes.isEmpty())return nodes;
            }catch(IOException ignored){}
        }
        throw new IOException("未能从 Akams 页面读取节点；站点结构可能变化。保留原已确认节点，可用浏览器查看。");
    }
}
