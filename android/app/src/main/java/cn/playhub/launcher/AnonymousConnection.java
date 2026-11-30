package cn.playhub.launcher;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;

/** 公开附件专用：不使用系统 Cookie、认证或代理，DNS 核验结果直接供真实连接使用。 */
final class AnonymousConnection extends HttpURLConnection {
    private static final ThreadPoolExecutor DNS = new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,
        new SynchronousQueue<Runnable>(),r->{Thread t=new Thread(r,"github-dns");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    private static final ScheduledThreadPoolExecutor TIMER = timer();
    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor timer=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"github-deadline");t.setDaemon(true);return t;});
        timer.setRemoveOnCancelPolicy(true);return timer;
    }
    private final Net.Scope scope;
    private final long headerDeadline,bodyDeadline;
    private final GithubMirrors.AddressResolver resolver;
    private final Map<String,String> headers=new LinkedHashMap<>();
    private volatile boolean cancelled;
    private volatile Call call;
    private volatile Future<?> dns;
    private volatile Response response;
    private ScheduledFuture<?> expiry;

    AnonymousConnection(URL url,long headerDeadline,long bodyDeadline,Net.Scope scope) {
        this(url,headerDeadline,bodyDeadline,scope,InetAddress::getAllByName);
    }
    AnonymousConnection(URL url,long headerDeadline,long bodyDeadline,Net.Scope scope,GithubMirrors.AddressResolver resolver) {
        super(url);this.headerDeadline=headerDeadline;this.bodyDeadline=bodyDeadline;this.scope=scope;this.resolver=resolver;
    }
    private void active(long deadline)throws IOException {
        if(cancelled||Thread.currentThread().isInterrupted()||scope.cancelled())throw new InterruptedIOException("任务已暂停或取消");
        if(System.nanoTime()>=deadline)throw new SocketTimeoutException("公开附件连接预算已耗尽");
    }
    List<InetAddress> lookup(String host)throws UnknownHostException {
        Future<InetAddress[]> pending=null;
        try {
            active(headerDeadline);
            try {pending=DNS.submit(()->resolver.resolve(host));}
            catch(RejectedExecutionException e){throw new IOException("DNS 解析资源已占满，请稍后重试",e);}
            dns=pending;InetAddress[] addresses;
            while(true) {
                active(headerDeadline);
                try {addresses=pending.get(Math.min(TimeUnit.MILLISECONDS.toNanos(50),Math.max(1,headerDeadline-System.nanoTime())),TimeUnit.NANOSECONDS);break;}
                catch(TimeoutException ignored) {}
            }
            active(headerDeadline);
            if(addresses==null||addresses.length==0)throw new IOException("下载地址没有公开网络地址");
            for(InetAddress address:addresses)if(!GithubMirrors.publicAddress(address))throw new IOException("拒绝本机、内网或保留网络下载地址");
            return Collections.unmodifiableList(new ArrayList<>(Arrays.asList(addresses)));
        }catch(IOException|ExecutionException|CancellationException e) {
            UnknownHostException failure=new UnknownHostException("公开下载 DNS 解析被拒绝或超时");failure.initCause(e);throw failure;
        }catch(InterruptedException e) {
            Thread.currentThread().interrupt();UnknownHostException failure=new UnknownHostException("DNS 解析已取消");failure.initCause(e);throw failure;
        }finally {if(pending!=null)pending.cancel(true);dns=null;}
    }
    static OkHttpClient.Builder anonymousClient() {
        return new OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).authenticator(okhttp3.Authenticator.NONE)
            .proxyAuthenticator(okhttp3.Authenticator.NONE).proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false);
    }
    @Override public void connect()throws IOException {
        if(response!=null){active(bodyDeadline);return;}
        active(headerDeadline);
        long remaining=Math.max(1,TimeUnit.NANOSECONDS.toMillis(headerDeadline-System.nanoTime()));
        OkHttpClient client=anonymousClient().dns(this::lookup)
            .connectTimeout(Math.min(getConnectTimeout(),remaining),TimeUnit.MILLISECONDS)
            .readTimeout(getReadTimeout(),TimeUnit.MILLISECONDS)
            .callTimeout(bodyDeadline==Long.MAX_VALUE?0:Math.max(1,TimeUnit.NANOSECONDS.toMillis(bodyDeadline-System.nanoTime())),TimeUnit.MILLISECONDS)
            .connectionPool(new ConnectionPool(0,1,TimeUnit.NANOSECONDS)).build();
        Request.Builder request=new Request.Builder().url(url).get();
        for(Map.Entry<String,String> header:headers.entrySet())request.header(header.getKey(),header.getValue());
        Call created=client.newCall(request.build());call=created;
        active(headerDeadline);
        expiry=TIMER.schedule(this::disconnect,Math.max(0,headerDeadline-System.nanoTime()),TimeUnit.NANOSECONDS);
        try {
            active(headerDeadline);Response received=created.execute();
            try {active(headerDeadline);response=received;connected=true;responseCode=received.code();responseMessage=received.message();}
            catch(IOException e){received.close();throw e;}
        }catch(IOException e){disconnect();throw e;}
        finally {ScheduledFuture<?> timer=expiry;if(timer!=null)timer.cancel(false);}
    }
    @Override public void disconnect() {
        cancelled=true;Future<?> pending=dns;if(pending!=null)pending.cancel(true);
        Call current=call;if(current!=null)current.cancel();
        Response received=response;if(received!=null)received.close();
        ScheduledFuture<?> timer=expiry;if(timer!=null)timer.cancel(false);
    }
    @Override public boolean usingProxy(){return false;}
    @Override public int getResponseCode()throws IOException {connect();return responseCode;}
    @Override public InputStream getInputStream()throws IOException {connect();if(responseCode>=400)throw new FileNotFoundException("HTTP "+responseCode);return response.body().byteStream();}
    @Override public String getHeaderField(String name) {try {connect();return name==null?"HTTP/1.1 "+responseCode+" "+responseMessage:response.header(name);}catch(IOException e){return null;}}
    @Override public long getContentLengthLong(){try {connect();return response.body()==null?-1:response.body().contentLength();}catch(IOException e){return -1;}}
    @Override public String getContentType(){return getHeaderField("Content-Type");}
    @Override public void setRequestProperty(String name,String value) {
        if(connected)throw new IllegalStateException("连接已建立");
        if(!Arrays.asList("user-agent","accept-encoding","range","if-range").contains(name.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException("公开附件拒绝会话或非必要请求头");
        headers.put(name,value);
    }
}
