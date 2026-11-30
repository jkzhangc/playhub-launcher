package cn.playhub.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

public final class GithubMirrors {
    public static final String[] IDS={"ghproxy","ghproxy_net","ghfast","bgithub","ur1","tuna","akams"};
    public static final String[] LABELS={"GH-Proxy","GHProxy.net","GHFast","bgithub（实验，连通性未确认）","ur1（实验，当前不可用）","TUNA（仅已收录项目；未收录请手动访问）","Akams"};
    public static final int MAX_PROBE=256*1024;
    public static final long PROBE_BUDGET_MS=9000;
    private static volatile Set<String> tunaProjects=Collections.emptySet();
    private GithubMirrors() {}

    public record Route(String id,String name,String url) {}
    public record Probe(long bytes,long elapsedMillis) {
        public double speed(){return bytes*1000.0/Math.max(1,elapsedMillis);}
    }
    public interface Transport {
        Probe probe(Route route,long deadlineNanos)throws Exception;
        void download(Route route)throws Exception;
        boolean cancelled();
        default void failed(Route route,IOException error)throws Exception {}
        default void stopProbes() {}
    }
    interface AddressResolver { InetAddress[] resolve(String host)throws IOException; }

    // 只接受调用方已核验的项目清单；空清单不会把 TUNA 误当成通用代理。
    public static void setTunaProjects(Collection<String> projects) {
        Set<String> checked=new HashSet<>();
        if(projects!=null)for(String project:projects)
            if(project!=null&&project.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")&&!project.contains(".."))checked.add(project);
        tunaProjects=Collections.unmodifiableSet(checked);
    }

    public static boolean publicRelease(String url) {
        try {releaseParts(url);return true;}catch(IOException e){return false;}
    }
    public static boolean hasHash(String hash){return hash!=null&&hash.matches("[0-9a-fA-F]{64}");}

    public static List<Route> candidates(String origin,String hash,String mode,JSONArray ids) {
        return candidates(origin,hash,mode,ids,null);
    }
    public static List<Route> candidates(String origin,String hash,String mode,JSONArray ids,JSONArray approvedNodes) {
        List<Route> routes=new ArrayList<>();
        if(!publicRelease(origin))return routes;
        String canonical;
        try {canonical=canonical(releaseParts(origin));}catch(IOException e){return routes;}
        Route official=new Route("origin","GitHub 源站",canonical);
        if(!hasHash(hash)||!Arrays.asList("smart","auto","mirror").contains(mode)) {
            routes.add(official);return routes;
        }
        Set<String> selected=new LinkedHashSet<>();
        if(ids!=null)for(int i=0;i<ids.length();i++) {
            Object value=ids.opt(i);if(value instanceof String&&Arrays.asList(IDS).contains(value))selected.add((String)value);
        }
        if(!"mirror".equals(mode))routes.add(official);
        Set<String> urls=new HashSet<>();urls.add(canonical);
        for(String id:selected) {
            String label=LABELS[Arrays.asList(IDS).indexOf(id)];
            if("akams".equals(id)) {
                if(approvedNodes!=null)for(int i=0;i<Math.min(5,approvedNodes.length());i++) {
                    String host=approvedHost(approvedNodes.opt(i));
                    if(host!=null)add(routes,urls,new Route("akams:"+host,"Akams · "+host,"https://"+host+"/"+canonical));
                }
                continue;
            }
            if("tuna".equals(id)) {
                try {
                    String[] p=releaseParts(canonical);
                    if(tunaProjects.contains(p[0]+"/"+p[1])) {
                        String base="https://mirrors.tuna.tsinghua.edu.cn/github-release/"+encode(p[0])+"/"+encode(p[1])+"/";
                        add(routes,urls,new Route(id,label,base+encode(p[2])+"/"+encode(p[3])));
                        add(routes,urls,new Route(id,label+" · 备用目录",base+encode(p[3])));
                    }
                }catch(IOException ignored) {}
                continue;
            }
            String url;
            switch(id) {
                case "ghproxy":url="https://gh-proxy.com/"+canonical;break;
                case "ghproxy_net":url="https://ghproxy.net/"+canonical;break;
                case "ghfast":url="https://ghfast.top/"+canonical;break;
                case "bgithub":url="https://bgithub.xyz"+URI.create(canonical).getRawPath();break;
                case "ur1":url="https://github.ur1.fun/"+canonical;break;
                default:continue;
            }
            add(routes,urls,new Route(id,label,url));
        }
        if("mirror".equals(mode))routes.add(official);
        return routes;
    }
    private static void add(List<Route> routes,Set<String> urls,Route route){if(urls.add(route.url()))routes.add(route);}
    private static String approvedHost(Object value) {
        if(!(value instanceof String))return null;
        String raw=(String)value;
        for(int i=0;i<raw.length();i++)if(raw.charAt(i)>127)return null;
        String host=raw.toLowerCase(Locale.ROOT);
        if(host.length()>253||!host.matches("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?[.])+(?:[a-z]{2,63}|xn--[a-z0-9-]{1,59})"))return null;
        for(String suffix:Arrays.asList("localhost","local","localdomain","internal","lan","home","test","invalid","example","onion"))
            if(host.equals(suffix)||host.endsWith("."+suffix))return null;
        return host;
    }

    public static String normalizeOrigin(String input)throws IOException {
        URI uri=secureUri(input);
        if(uri.getRawQuery()!=null||uri.getRawFragment()!=null)throw new IOException("附件地址不能包含查询参数或片段");
        if("github.com".equalsIgnoreCase(uri.getHost()))return canonical(releaseParts(input));
        String host=uri.getHost().toLowerCase(Locale.ROOT),path=uri.getRawPath(),origin;
        if(Arrays.asList("gh-proxy.com","ghproxy.net","ghfast.top","github.ur1.fun").contains(host)) {
            if(path==null||!path.startsWith("/https://github.com/"))throw new IOException("镜像不是公开 GitHub Release 附件");
            origin=path.substring(1);
        }else if("bgithub.xyz".equals(host))origin="https://github.com"+path;
        else if("mirrors.tuna.tsinghua.edu.cn".equals(host)&&path!=null&&path.startsWith("/github-release/")) {
            String[] p=path.substring("/github-release/".length()).split("/",-1);
            if(p.length!=4)throw new IOException("TUNA 备用目录缺少标签，无法还原源站地址");
            origin="https://github.com/"+p[0]+"/"+p[1]+"/releases/download/"+p[2]+"/"+p[3];
        }else throw new IOException("无法识别此 GitHub 附件镜像");
        return canonical(releaseParts(origin));
    }

    private static URI secureUri(String text)throws IOException {
        URI uri=Policies.https(text);
        if(uri.getPort()!=-1&&uri.getPort()!=443)throw new IOException("仅允许 HTTPS 默认端口");
        for(int i=0;i<text.length();i++)if(Character.isWhitespace(text.charAt(i))||Character.isISOControl(text.charAt(i)))
            throw new IOException("地址含空白或控制字符");
        return uri;
    }
    private static String[] releaseParts(String url)throws IOException {
        URI uri=secureUri(url);
        if(!"github.com".equalsIgnoreCase(uri.getHost())||uri.getRawQuery()!=null||uri.getRawFragment()!=null)
            throw new IOException("仅允许公开 GitHub Release 附件");
        String[] raw=uri.getRawPath().split("/",-1);
        if(raw.length!=7||!"releases".equals(raw[3])||!"download".equals(raw[4]))throw new IOException("不是 Release 附件路径");
        String[] p={decode(raw[1]),decode(raw[2]),decode(raw[5]),decode(raw[6])};
        if(!p[0].matches("[A-Za-z0-9_.-]+")||!p[1].matches("[A-Za-z0-9_.-]+"))throw new IOException("仓库名称无效");
        return p;
    }
    private static String decode(String segment)throws IOException {
        if(segment.isEmpty())throw new IOException("附件路径段为空");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        for(int i=0;i<segment.length();) {
            char ch=segment.charAt(i);
            if(ch=='%') {
                if(i+2>=segment.length())throw new IOException("路径百分号编码无效");
                int hi=Character.digit(segment.charAt(i+1),16),lo=Character.digit(segment.charAt(i+2),16);
                if(hi<0||lo<0)throw new IOException("路径百分号编码无效");
                bytes.write(hi*16+lo);i+=3;
            }else {
                int cp=segment.codePointAt(i);byte[] b=new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
                bytes.write(b,0,b.length);i+=Character.charCount(cp);
            }
        }
        String result;
        try {result=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();}
        catch(CharacterCodingException e){throw new IOException("路径不是有效 UTF-8",e);}
        if(result.equals(".")||result.equals(".."))throw new IOException("附件路径含目录穿越");
        for(int i=0;i<result.length();i++)if("/\\%?#".indexOf(result.charAt(i))>=0||Character.isISOControl(result.charAt(i)))
            throw new IOException("附件路径含不安全字符");
        return result;
    }
    private static String encode(String segment) {
        StringBuilder out=new StringBuilder();
        for(byte b:segment.getBytes(StandardCharsets.UTF_8)) {
            int c=b&255;
            if(c>='a'&&c<='z'||c>='A'&&c<='Z'||c>='0'&&c<='9'||"-._~".indexOf(c)>=0)out.append((char)c);
            else out.append('%').append("0123456789ABCDEF".charAt(c>>>4)).append("0123456789ABCDEF".charAt(c&15));
        }
        return out.toString();
    }
    private static String canonical(String[] p){return "https://github.com/"+encode(p[0])+"/"+encode(p[1])+"/releases/download/"+encode(p[2])+"/"+encode(p[3]);}

    public static String sourceId(Route route) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest((route.id()+"\n"+route.url()).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder();for(byte b:digest)hex.append(String.format(Locale.ROOT,"%02x",b&255));return hex.toString();
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static String partName(String jobId,Route route){return jobId+("origin".equals(route.id())?"":"-"+sourceId(route))+".part";}
    public static JSONObject resumeState(JSONObject job,Route route)throws JSONException {
        JSONObject states=job.optJSONObject("route_resume");
        if(states==null){states=new JSONObject();job.put("route_resume",states);}
        String key=sourceId(route);JSONObject state=states.optJSONObject(key);
        if(state==null) {
            state=new JSONObject().put("source_id",key).put("sha256",job.optString("sha256"));
            if("origin".equals(route.id())&&states.length()==0&&job.optString("source_id").isEmpty())
                state.put("validator",job.optString("validator"));
            states.put(key,state);
        }
        if(!key.equals(state.optString("source_id"))||!job.optString("sha256").equalsIgnoreCase(state.optString("sha256"))) {
            state.remove("validator");state.remove("total");state.put("source_id",key).put("sha256",job.optString("sha256"));
        }
        return state;
    }
    public static Set<String> redirectHosts(Route route) {
        Set<String> hosts=new HashSet<>(Arrays.asList("github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com"));
        try {
            String host=secureUri(route.url()).getHost().toLowerCase(Locale.ROOT);
            if(Arrays.asList("gh-proxy.com","ghproxy.net","ghfast.top","bgithub.xyz","github.ur1.fun","mirrors.tuna.tsinghua.edu.cn").contains(host)
                ||host.equals(approvedHost(host))&&("akams:"+host).equals(route.id()))hosts.add(host);
        }catch(IOException ignored) {}
        return hosts;
    }
    public static Map<String,String> rangeHeaders(long offset,String validator) {
        Map<String,String> headers=new HashMap<>();
        if(offset>0&&validator!=null&&!validator.isEmpty()){headers.put("Range","bytes="+offset+"-");headers.put("If-Range",validator);}
        return headers;
    }
    public static void commitPart(java.io.File part,java.io.File target)throws IOException {
        // 不传 REPLACE_EXISTING；目标在检查后被创建也必须失败，保留原目标和分片。
        java.nio.file.Files.move(part.toPath(),target.toPath());
    }
    public static void validatePublicEndpoint(String url)throws IOException {validatePublicEndpoint(url,InetAddress::getAllByName);}
    static void validatePublicEndpoint(String url,AddressResolver resolver)throws IOException {
        URI uri=secureUri(url);InetAddress[] addresses=resolver.resolve(uri.getHost());
        if(addresses==null||addresses.length==0)throw new IOException("下载地址没有公开网络地址");
        for(InetAddress address:addresses)if(!publicAddress(address))throw new IOException("拒绝本机、内网或保留网络下载地址");
    }
    static boolean publicAddress(InetAddress address) {
        if(address==null||address.isAnyLocalAddress()||address.isLoopbackAddress()||address.isLinkLocalAddress()||address.isSiteLocalAddress()||address.isMulticastAddress())return false;
        byte[] b=address.getAddress();int first=b[0]&255,second=b[1]&255;
        if(b.length==4)return first!=0&&first!=10&&first!=127&&first<224
            &&!(first==100&&second>=64&&second<=127)&&!(first==169&&second==254)
            &&!(first==172&&second>=16&&second<=31)&&!(first==192&&(second==168||second==0))
            &&!(first==198&&(second==18||second==19||second==51&&(b[2]&255)==100))
            &&!(first==203&&second==0&&(b[2]&255)==113);
        return b.length==16&&(first&224)==32
            &&!(first==32&&second==1&&((b[2]&255)==13&&(b[3]&255)==184||(b[2]&255)==0&&(b[3]&255)==0))
            &&!(first==32&&second==2);
    }

    private static void active(Transport transport)throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted()||transport.cancelled())throw new InterruptedIOException("任务已暂停或取消");
    }
    public static List<Route> ranked(List<Route> routes,Transport transport)throws Exception {
        active(transport);if(routes.size()<2)return new ArrayList<>(routes);
        ExecutorService pool=Executors.newFixedThreadPool(Math.min(3,routes.size()),r->{Thread t=new Thread(r,"github-probe");t.setDaemon(true);return t;});
        CompletionService<Map.Entry<Route,Probe>> completed=new ExecutorCompletionService<>(pool);
        List<Future<Map.Entry<Route,Probe>>> futures=new ArrayList<>();Map<Route,Double> speeds=new HashMap<>();
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(PROBE_BUDGET_MS);
        try {
            for(Route route:routes)futures.add(completed.submit(()->{
                active(transport);if(System.nanoTime()>=deadline)throw new IOException("测速总预算已耗尽");
                return new AbstractMap.SimpleImmutableEntry<>(route,transport.probe(route,deadline));
            }));
            int pending=routes.size();
            while(pending>0) {
                active(transport);long remaining=deadline-System.nanoTime();if(remaining<=0)break;
                Future<Map.Entry<Route,Probe>> f=completed.poll(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(100)),TimeUnit.NANOSECONDS);
                if(f==null)continue;pending--;
                try {Map.Entry<Route,Probe> e=f.get();if(e.getValue().bytes()>0)speeds.put(e.getKey(),e.getValue().speed());}
                catch(ExecutionException ignored) {}
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("任务已暂停或取消");}
        finally {for(Future<?> f:futures)f.cancel(true);transport.stopProbes();pool.shutdownNow();}
        active(transport);
        List<Route> ordered=new ArrayList<>();for(Route route:routes)if(speeds.containsKey(route))ordered.add(route);
        ordered.sort((a,b)->Double.compare(speeds.get(b),speeds.get(a)));
        for(Route route:routes)if("origin".equals(route.id())&&!ordered.contains(route))ordered.add(route);
        if(ordered.isEmpty()&&!routes.isEmpty())ordered.add(routes.get(0));
        return ordered;
    }
    public static Route download(List<Route> routes,Transport transport)throws Exception {
        IOException last=null;
        for(Route route:routes) {
            active(transport);
            try {transport.download(route);return route;}
            catch(IOException e){active(transport);last=e;transport.failed(route,e);}
        }
        throw last==null?new IOException("没有可用的公开附件下载线路"):last;
    }
}
