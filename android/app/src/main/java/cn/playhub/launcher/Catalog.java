package cn.playhub.launcher;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Catalog {
    public static final String URL = "https://raw.githubusercontent.com/jkzhangc/playhub-launcher/main/catalog/android.json";
    public static final String API_URL = "https://api.github.com/repos/jkzhangc/playhub-launcher/contents/catalog/android.json?ref=main";
    public static final int MAX_BYTES=8*1024*1024, CONNECT_TIMEOUT=6000, READ_TIMEOUT=10000;
    public static final Set<String> HOSTS=java.util.Collections.unmodifiableSet(new HashSet<>(java.util.Arrays.asList("raw.githubusercontent.com","api.github.com")));
    public interface Transport {
        String fetch(String url,java.util.Map<String,String> headers,int maxBytes,int connectTimeout,int readTimeout,Set<String> allowedHosts)throws IOException;
    }
    public static final class RouteFailure extends IOException {
        public final String route,kind;
        public final int httpCode;
        private RouteFailure(String route,String kind,IOException cause) {
            super(route+"："+failureDetail(kind,cause),cause);
            this.route=route;this.kind=kind;httpCode=cause instanceof Net.HttpError?((Net.HttpError)cause).code:0;
        }
    }
    public static final class LoadFailure extends IOException {
        public final List<RouteFailure> failures;
        private LoadFailure(List<RouteFailure> failures) {
            super(failures.get(0).getMessage()+"；"+failures.get(1).getMessage(),failures.get(0));
            this.failures=java.util.Collections.unmodifiableList(new ArrayList<>(failures));
            addSuppressed(failures.get(1));
        }
        public boolean allMissing(){return failures.size()==2 && failures.get(0).httpCode==404 && failures.get(1).httpCode==404;}
        public String state(boolean hasCache){return !hasCache && allMissing()?"missing":"offline";}
    }
    private static String failureDetail(String kind,IOException error) {
        if(error instanceof Net.HttpError)return error.getMessage();
        if("invalid".equals(kind))return "清单格式无效";
        if("limit".equals(kind))return "清单超过 8 MiB 安全上限";
        if(error instanceof java.net.SocketTimeoutException)return "网络连接或读取超时";
        if(error instanceof javax.net.ssl.SSLException)return "TLS 安全连接失败";
        if(error instanceof java.net.UnknownHostException)return "域名解析失败";
        String message=error.getMessage();
        if(message!=null && message.toLowerCase(java.util.Locale.ROOT).contains("reset"))return "网络连接被重置（Connection reset）";
        return "网络请求失败（"+error.getClass().getSimpleName()+"）";
    }
    public static Catalog load(String preference)throws IOException {return load(preference,(url,headers,maxBytes,connectTimeout,readTimeout,hosts)->Net.text(url,maxBytes,headers,connectTimeout,readTimeout,hosts));}
    public static Catalog load(String preference,Transport transport)throws IOException {
        List<RouteFailure> failures=new ArrayList<>();
        String[] routes="api".equals(preference)?new String[]{"api","raw"}:new String[]{"raw","api"};
        for(String route:routes) {
            String json;
            try {
                java.util.Map<String,String> headers=java.util.Collections.singletonMap("Accept","api".equals(route)?"application/vnd.github.raw+json":"application/json");
                json=transport.fetch("api".equals(route)?API_URL:URL,headers,MAX_BYTES,CONNECT_TIMEOUT,READ_TIMEOUT,HOSTS);
                if(json!=null && json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>MAX_BYTES)throw new Net.ResponseLimitError();
            } catch(IOException e){failures.add(new RouteFailure(route,e instanceof Net.ResponseLimitError?"limit":e instanceof Net.HttpError?"http":"network",e));continue;}
            try {
                Catalog loaded=parse(json);loaded.route=route;
                loaded.detail=failures.isEmpty()?"已通过 "+route+" 路线完成检查":failures.get(0).getMessage()+"；已自动切换 "+route+" 路线";
                return loaded;
            } catch(IOException e){failures.add(new RouteFailure(route,"invalid",e));}
        }
        throw new LoadFailure(failures);
    }
    public String route="",detail="";
    public JSONObject snapshot()throws IOException {
        try {
            JSONArray items=new JSONArray(),ids=new JSONArray();
            for(Game game:games)items.put(game.raw);
            for(String id:weekly)ids.put(id);
            return new JSONObject().put("format","playhub-catalog-v1").put("games",items)
                    .put("merchandising",new JSONObject().put("hero",hero).put("weekly_ids",ids));
        } catch(org.json.JSONException e){throw new IOException("无法保存已校验的安卓清单",e);}
    }
    public final List<Game> games = new ArrayList<>();
    public final List<String> weekly = new ArrayList<>();
    public JSONObject hero = new JSONObject();
    public String status = "尚未刷新安卓商店";
    public static Catalog parse(String json) throws IOException {
        if(json==null || json.trim().isEmpty())throw new IOException("安卓清单内容为空");
        try {
            JSONObject root = new JSONObject(json);
            if (!"playhub-catalog-v1".equals(root.optString("format")) || root.optJSONArray("games") == null)
                throw new IOException("安卓清单格式不受支持");
            Catalog result = new Catalog();
            Set<String> ids = new HashSet<>();
            JSONArray games = root.getJSONArray("games");
            for (int i=0; i<games.length(); i++) {
                JSONObject item = games.optJSONObject(i);
                if(item==null)throw new IOException("安卓清单游戏条目格式无效");
                if(!"android".equals(item.optString("platform")))continue;
                Game g = new Game(item);
                if (!g.id.matches("[A-Za-z0-9._-]{1,100}") || !ids.add(g.id)) throw new IOException("安卓游戏标识缺失或重复");
                result.games.add(g);
            }
            JSONObject merch = root.optJSONObject("merchandising");
            if (merch != null) {
                JSONObject h = merch.optJSONObject("hero");
                if (h != null && ids.contains(h.optString("game_id"))) result.hero = h;
                JSONArray w = merch.optJSONArray("weekly_ids");
                if (w!=null) for(int i=0;i<w.length();i++) if(ids.contains(w.optString(i)) && !result.weekly.contains(w.optString(i))) result.weekly.add(w.optString(i));
            }
            result.status = result.games.isEmpty() ? "安卓商店暂未上架游戏" : "安卓专属商店 · " + result.games.size() + " 款游戏";
            return result;
        } catch (org.json.JSONException e) { throw new IOException("安卓清单不是有效 JSON", e); }
    }
    public Game find(String id) { for(Game g:games) if(g.id.equals(id)) return g; return null; }
}
