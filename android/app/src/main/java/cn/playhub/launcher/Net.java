package cn.playhub.launcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

public final class Net {
    private Net() {}
    public static HttpURLConnection open(String url, Map<String,String> headers) throws IOException {
        return open(url,headers,20000,30000,null);
    }
    public static URI checkedUrl(String url,Set<String> allowedHosts)throws IOException {
        URI uri=Policies.https(url);
        if(allowedHosts!=null && ((uri.getPort()!=-1 && uri.getPort()!=443)
                || !allowedHosts.contains(uri.getHost().toLowerCase(java.util.Locale.ROOT))))
            throw new IOException("来源地址不在官方 HTTPS 白名单内");
        return uri;
    }
    public static HttpURLConnection open(String url,Map<String,String> headers,int connectTimeout,int readTimeout,Set<String> allowedHosts)throws IOException {
        return open(url,headers,connectTimeout,readTimeout,allowedHosts,false);
    }
    public static final class Scope {
        private final java.util.Set<HttpURLConnection> connections=java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final java.util.function.BooleanSupplier signal;
        final long deadline;
        private volatile boolean stopped;
        public Scope(long deadline,java.util.function.BooleanSupplier signal){this.deadline=deadline;this.signal=signal;}
        boolean cancelled(){return stopped||signal.getAsBoolean();}
        void check()throws IOException {
            if(cancelled()||Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("任务已暂停或取消");
            if(System.nanoTime()>=deadline)throw new java.net.SocketTimeoutException("连接总预算已耗尽");
        }
        void register(HttpURLConnection connection)throws IOException {connections.add(connection);try {check();}catch(IOException e){release(connection);throw e;}}
        public void release(HttpURLConnection connection){connections.remove(connection);connection.disconnect();}
        public void cancel(){stopped=true;for(HttpURLConnection connection:connections)connection.disconnect();}
    }
    public static HttpURLConnection open(String url,Map<String,String> headers,int connectTimeout,int readTimeout,Set<String> allowedHosts,boolean publicEndpoint)throws IOException {
        return open(url,headers,connectTimeout,readTimeout,allowedHosts,publicEndpoint,new Scope(Long.MAX_VALUE,()->false));
    }
    public static HttpURLConnection open(String url,Map<String,String> headers,int connectTimeout,int readTimeout,Set<String> allowedHosts,boolean publicEndpoint,Scope scope)throws IOException {
        URI uri=checkedUrl(url,allowedHosts);
        long headerDeadline=publicEndpoint?Math.min(scope.deadline,System.nanoTime()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(connectTimeout)):scope.deadline;
        for(int n=0;n<8;n++) {
            scope.check();
            if(publicEndpoint&&(uri.getPort()!=-1&&uri.getPort()!=443||uri.getHost().indexOf(':')>=0||!uri.getHost().matches("[A-Za-z0-9.-]+")||uri.getHost().matches("[0-9.]+")))
                throw new IOException("公开附件仅允许 HTTPS 默认端口域名");
            if(System.nanoTime()>=headerDeadline)throw new java.net.SocketTimeoutException("重定向连接总预算已耗尽");
            HttpURLConnection c=publicEndpoint?new AnonymousConnection(uri.toURL(),headerDeadline,scope.deadline,scope):(HttpURLConnection)uri.toURL().openConnection();
            boolean handedOff=false;
            scope.register(c);
            try {
                c.setInstanceFollowRedirects(false);c.setConnectTimeout(connectTimeout);c.setReadTimeout(readTimeout);
                c.setRequestProperty("User-Agent","PlayHub-Android");
                c.setRequestProperty("Accept-Encoding","identity");
                for(Map.Entry<String,String> h:headers.entrySet())c.setRequestProperty(h.getKey(),h.getValue());
                int status=c.getResponseCode();scope.check();
                if(status==301 || status==302 || status==303 || status==307 || status==308) {
                    String location=c.getHeaderField("Location");
                    if(location==null)throw new IOException("重定向缺少地址");
                    try {uri=checkedUrl(uri.resolve(location).toString(),allowedHosts);}
                    catch(IllegalArgumentException e){throw new IOException("重定向地址无效",e);}
                } else {handedOff=true;return c;}
            } finally {if(!handedOff)scope.release(c);}
        }
        throw new IOException("来源重定向过多");
    }
    public static String text(String url,int maxBytes)throws IOException {
        return text(url,maxBytes,java.util.Collections.emptyMap(),20000,30000,null);
    }
    public static String text(String url,int maxBytes,Map<String,String> headers,int connectTimeout,int readTimeout,Set<String> allowedHosts)throws IOException {
        HttpURLConnection c=open(url,headers,connectTimeout,readTimeout,allowedHosts);
        try {
            int status=c.getResponseCode();
            if(status!=200)throw new HttpError(status);
            if(c.getContentLengthLong()>maxBytes)throw new ResponseLimitError();
            return readText(c.getInputStream(),maxBytes);
        } finally {c.disconnect();}
    }
    public static String readText(InputStream in,int limit)throws IOException {
        try(InputStream input=in;ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[8192];int n;
            while((n=input.read(b))!=-1){if(n>limit-out.size())throw new ResponseLimitError();out.write(b,0,n);}
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }
    public static final class ResponseLimitError extends IOException {
        public ResponseLimitError(){super("响应内容超过安全上限");}
    }
    public static final class HttpError extends IOException {
        public final int code;
        public HttpError(int code){super("HTTP "+code+(code==429?"（API 请求限流）":code==403?"（访问受限或 API 限流）":""));this.code=code;}
    }
}
