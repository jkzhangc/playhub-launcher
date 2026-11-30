package cn.playhub.launcher;

import org.junit.Test;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class MirrorTest {
    private static final String URL="https://github.com/example/game/releases/download/v1.0/game.apk";
    private static final String SHA="a".repeat(64);
    private interface Checked {void run()throws Exception;}
    private static void rejected(Checked action)throws Exception {
        try {action.run();fail("必须拒绝不安全输入");}catch(IOException expected){assertNotNull(expected.getMessage());}
    }
    private static JSONArray selected(String... ids){return new JSONArray(Arrays.asList(ids));}
    private static List<GithubMirrors.Route> routes(String mode){return GithubMirrors.candidates(URL,SHA,mode,selected("ghproxy","ghfast"));}

    @Test public void allowOnlyPublicReleasePath() {
        assertTrue(GithubMirrors.publicRelease(URL));assertTrue(GithubMirrors.publicRelease(URL.replace("github.com","GITHUB.COM:443")));
        for(String url:new String[]{null,"",URL+"?token=secret",URL+"?",URL+"#",URL+"#fragment",URL.replace("https:","http:"),URL.replace("github.com","user:pass@github.com"),URL.replace("github.com","github.com:444"),URL.replace("github.com","api.github.com"),URL.replace("github.com","github.com.attacker.test"),URL.replace("/releases/download/","/archive/"),URL+"/more",URL.replace("/game.apk","/"),URL.replace("/example/","/../")})assertFalse(String.valueOf(url),GithubMirrors.publicRelease(url));
    }
    @Test public void rejectTokensEncodingAndTraversal() {
        for(String segment:new String[]{"..",".","%2e%2e","%2Fetc","a%5Cb","a%00b","a%0Ab","a%7Fb","a%C2%85b","%252e%252e","file%3Ftoken%3Dsecret","a%23b","bad%XX","bad%","%C0%AF","%ED%A0%80"}) {
            String url=URL.substring(0,URL.lastIndexOf('/')+1)+segment;
            assertFalse(segment,GithubMirrors.publicRelease(url));assertTrue(GithubMirrors.candidates(url,SHA,"smart",selected("ghproxy")).isEmpty());
        }
    }
    @Test public void canonicalEncodingPreservesPlusAndUtf8()throws Exception {
        String input="https://github.com/example/game/releases/download/v1%20beta/%E6%B8%B8%E6%88%8F+demo.apk";
        assertTrue(GithubMirrors.publicRelease(input));String normalized=GithubMirrors.normalizeOrigin(input);
        assertEquals("https://github.com/example/game/releases/download/v1%20beta/%E6%B8%B8%E6%88%8F%2Bdemo.apk",normalized);
        assertEquals("https://ghfast.top/"+normalized,GithubMirrors.candidates(input,SHA,"smart",selected("ghfast")).get(1).url());
    }
    @Test public void hashRequiredBeforeAnyThirdPartyRoute() {
        for(String hash:new String[]{null,"",SHA.substring(1),SHA+"a","g".repeat(64),"sha256:"+SHA," "+SHA}) {
            List<GithubMirrors.Route> list=GithubMirrors.candidates(URL,hash,"mirror",selected(GithubMirrors.IDS));
            assertEquals(1,list.size());assertEquals("origin",list.get(0).id());
        }
        assertEquals(2,GithubMirrors.candidates(URL,SHA.toUpperCase(Locale.ROOT),"smart",selected("ghproxy")).size());
    }
    @Test public void modesDefaultOffAndRequireSelection() {
        assertEquals(GithubMirrors.IDS.length,GithubMirrors.LABELS.length);
        for(String mode:new String[]{null,"","origin","typo"})assertEquals(1,GithubMirrors.candidates(URL,SHA,mode,selected(GithubMirrors.IDS)).size());
        for(String mode:new String[]{"smart","auto","mirror"}) {
            assertEquals(1,GithubMirrors.candidates(URL,SHA,mode,null).size());
            assertEquals(1,GithubMirrors.candidates(URL,SHA,mode,new JSONArray()).size());
        }
        assertEquals("origin",routes("smart").get(0).id());assertEquals("origin",routes("auto").get(0).id());
        assertEquals("ghproxy",routes("mirror").get(0).id());assertEquals("origin",routes("mirror").get(2).id());
    }
    @Test public void selectedIdsAreDeduplicatedAndUnknownIgnored() {
        JSONArray ids=selected("ghfast","ghfast","unknown","ghproxy","ghfast");ids.put(42).put(JSONObject.NULL);
        List<GithubMirrors.Route> list=GithubMirrors.candidates(URL,SHA,"smart",ids);
        assertEquals(3,list.size());assertEquals("ghfast",list.get(1).id());assertEquals("ghproxy",list.get(2).id());
        assertEquals("https://gh-proxy.com/"+URL,list.get(2).url());
        assertEquals("https://ghproxy.net/"+URL,GithubMirrors.candidates(URL,SHA,"smart",selected("ghproxy_net")).get(1).url());
        assertEquals("https://bgithub.xyz/example/game/releases/download/v1.0/game.apk",GithubMirrors.candidates(URL,SHA,"smart",selected("bgithub")).get(1).url());
        assertEquals("https://github.ur1.fun/"+URL,GithubMirrors.candidates(URL,SHA,"smart",selected("ur1")).get(1).url());
    }
    @Test public void akamsRequiresExplicitApprovalSelectionAndHash() {
        JSONArray nodes=selected("cdn.example.com");
        assertEquals(1,GithubMirrors.candidates(URL,SHA,"smart",selected("akams")).size());
        assertEquals(1,GithubMirrors.candidates(URL,SHA,"smart",selected(),nodes).size());
        assertEquals(1,GithubMirrors.candidates(URL,"","smart",selected("akams"),nodes).size());
        assertEquals(1,GithubMirrors.candidates(URL,SHA,"origin",selected("akams"),nodes).size());
        List<GithubMirrors.Route> list=GithubMirrors.candidates(URL,SHA,"mirror",selected("akams"),selected("CDN.example.com","cdn.example.com"));
        assertEquals(2,list.size());assertEquals("akams:cdn.example.com",list.get(0).id());
        assertEquals("Akams · cdn.example.com",list.get(0).name());assertEquals("https://cdn.example.com/"+URL,list.get(0).url());
        assertEquals("origin",list.get(1).id());
    }
    @Test public void akamsRejectsNonDomainNodesAndCapsAtFive() {
        for(String host:new String[]{"localhost","a.localhost","127.0.0.1","[::1]","2130706433","0x7f000001","https://cdn.example.com","u:p@cdn.example.com","cdn.example.com/x","cdn.example.com:443","cdn.example.com?x","cdn.example.com#x","cdn.example.com."," a.example.com","a.local","a.internal","a.invalid","a.test","K.example.com","中.example.com","-a.example.com"})
            assertEquals(host,1,GithubMirrors.candidates(URL,SHA,"smart",selected("akams"),selected(host)).size());
        JSONArray nodes=new JSONArray().put(42).put(JSONObject.NULL).put(new JSONObject());
        assertEquals(1,GithubMirrors.candidates(URL,SHA,"smart",selected("akams"),nodes).size());
        assertEquals(6,GithubMirrors.candidates(URL,SHA,"smart",selected("akams"),selected("a.example.com","b.example.com","c.example.com","d.example.com","e.example.com","f.example.com")).size());
    }
    @Test public void akamsRedirectsRequireMatchingDomainAndPublicDns()throws Exception {
        GithubMirrors.Route route=GithubMirrors.candidates(URL,SHA,"smart",selected("akams"),selected("cdn.example.com")).get(1);
        assertTrue(GithubMirrors.redirectHosts(route).contains("cdn.example.com"));
        assertTrue(GithubMirrors.redirectHosts(route).contains("release-assets.githubusercontent.com"));
        assertFalse(GithubMirrors.redirectHosts(new GithubMirrors.Route("akams:localhost","Akams","https://localhost/"+URL)).contains("localhost"));
        assertFalse(GithubMirrors.redirectHosts(new GithubMirrors.Route("akams:127.0.0.1","Akams","https://127.0.0.1/"+URL)).contains("127.0.0.1"));
        assertFalse(GithubMirrors.redirectHosts(new GithubMirrors.Route("akams:other.example.com","Akams",route.url())).contains("cdn.example.com"));
        rejected(()->GithubMirrors.validatePublicEndpoint(route.url(),host->new InetAddress[]{InetAddress.getByAddress(new byte[]{127,0,0,1})}));
    }
    @Test public void tunaRequiresExplicitVerifiedProjectAndUsesTwoArchivePaths()throws Exception {
        GithubMirrors.setTunaProjects(Collections.emptySet());assertEquals(1,GithubMirrors.candidates(URL,SHA,"smart",selected("tuna")).size());
        try {
            GithubMirrors.setTunaProjects(Arrays.asList("example/game","../bad","example/game/extra"));
            List<GithubMirrors.Route> list=GithubMirrors.candidates(URL,SHA,"smart",selected("tuna","tuna"));
            assertEquals(3,list.size());
            assertEquals("https://mirrors.tuna.tsinghua.edu.cn/github-release/example/game/v1.0/game.apk",list.get(1).url());
            assertEquals("https://mirrors.tuna.tsinghua.edu.cn/github-release/example/game/game.apk",list.get(2).url());
            assertEquals(URL,GithubMirrors.normalizeOrigin(list.get(1).url()));rejected(()->GithubMirrors.normalizeOrigin(list.get(2).url()));
            assertEquals(1,GithubMirrors.candidates(URL.replace("/example/","/other/"),SHA,"smart",selected("tuna")).size());
        }finally {GithubMirrors.setTunaProjects(Collections.emptySet());}
    }
    @Test public void recognizedMirrorInputNormalizesOnlyToOfficial()throws Exception {
        for(String id:new String[]{"ghproxy","ghproxy_net","ghfast","bgithub","ur1"})assertEquals(URL,GithubMirrors.normalizeOrigin(GithubMirrors.candidates(URL,SHA,"smart",selected(id)).get(1).url()));
        for(String url:new String[]{"https://evil.test/"+URL,"https://ghfast.top/https://api.github.com/file", "https://ghfast.top/"+URL+"?token=secret","https://user:pass@ghfast.top/"+URL,"http://ghfast.top/"+URL,"https://ghfast.top:8443/"+URL})rejected(()->GithubMirrors.normalizeOrigin(url));
    }
    @Test public void resumeHeadersNeverIncludeAuthentication()throws Exception {
        assertTrue(GithubMirrors.rangeHeaders(0,"tag").isEmpty());assertTrue(GithubMirrors.rangeHeaders(20,"").isEmpty());
        Map<String,String> headers=GithubMirrors.rangeHeaders(20,"\"etag\"");
        assertEquals(Map.of("Range","bytes=20-","If-Range","\"etag\""),headers);
        for(String key:headers.keySet())assertFalse(Arrays.asList("cookie","cookie2","authorization","proxy-authorization").contains(key.toLowerCase(Locale.ROOT)));
        okhttp3.OkHttpClient client=AnonymousConnection.anonymousClient().build();
        assertSame(okhttp3.CookieJar.NO_COOKIES,client.cookieJar());
        assertSame(okhttp3.Authenticator.NONE,client.authenticator());
        assertSame(okhttp3.Authenticator.NONE,client.proxyAuthenticator());
        assertEquals(Proxy.NO_PROXY,client.proxy());
        assertFalse(client.followRedirects());assertFalse(client.followSslRedirects());assertFalse(client.retryOnConnectionFailure());
        AnonymousConnection c=new AnonymousConnection(new URL(URL),Long.MAX_VALUE,Long.MAX_VALUE,new Net.Scope(Long.MAX_VALUE,()->false));
        for(String name:new String[]{"Cookie","Cookie2","Authorization","Proxy-Authorization","Host","X-Api-Key"}) {
            try {c.setRequestProperty(name,"secret");fail(name);}catch(IllegalArgumentException expected) {}
        }
    }
    @Test public void routePartsAndValidatorsNeverMix()throws Exception {
        List<GithubMirrors.Route> routes=routes("smart");GithubMirrors.Route origin=routes.get(0),a=routes.get(1),b=routes.get(2);
        assertEquals("job.part",GithubMirrors.partName("job",origin));
        assertNotEquals(GithubMirrors.partName("job",a),GithubMirrors.partName("job",b));assertNotEquals(GithubMirrors.partName("job",origin),GithubMirrors.partName("job",a));
        JSONObject job=new JSONObject().put("sha256",SHA).put("validator","legacy-origin");
        JSONObject original=GithubMirrors.resumeState(job,origin);assertEquals("legacy-origin",original.getString("validator"));
        JSONObject mirror=GithubMirrors.resumeState(job,a);assertFalse(mirror.has("validator"));mirror.put("validator","mirror-a");job.put("validator","mirror-a");
        assertEquals("legacy-origin",GithubMirrors.resumeState(job,origin).getString("validator"));assertFalse(GithubMirrors.resumeState(job,b).has("validator"));
        job.put("sha256","b".repeat(64));assertFalse(GithubMirrors.resumeState(job,a).has("validator"));
        GithubMirrors.Route differentUrl=new GithubMirrors.Route(a.id(),a.name(),a.url().replace("v1.0","v2.0"));
        assertNotEquals(GithubMirrors.sourceId(a),GithubMirrors.sourceId(differentUrl));
        assertFalse(GithubMirrors.resumeState(job,differentUrl).has("validator"));
    }
    @Test public void mirrorFirstLegacyPartCannotAcquireMirrorValidator()throws Exception {
        JSONObject job=new JSONObject().put("sha256",SHA).put("validator","legacy-origin");
        GithubMirrors.Route mirror=routes("mirror").get(0),origin=routes("smart").get(0);
        GithubMirrors.resumeState(job,mirror).put("validator","mirror");job.put("validator","mirror");
        assertFalse(GithubMirrors.resumeState(job,origin).has("validator"));
    }
    @Test public void endpointValidationRejectsPrivateAndReservedAddressesWithoutDns()throws Exception {
        for(String ip:new String[]{"127.0.0.1","0.0.0.0","10.0.0.1","172.16.0.1","192.168.1.2","169.254.169.254","100.64.1.2","198.18.1.2","192.0.2.3","198.51.100.1","203.0.113.8","224.0.0.1","::1","fc00::1","fe80::1","2001:db8::1","2002:7f00:1::"}) {
            InetAddress address=InetAddress.getByName(ip);assertFalse(ip,GithubMirrors.publicAddress(address));
            rejected(()->GithubMirrors.validatePublicEndpoint(URL,host->new InetAddress[]{address}));
        }
        InetAddress publicIp=InetAddress.getByAddress(new byte[]{8,8,8,8});assertTrue(GithubMirrors.publicAddress(publicIp));
        GithubMirrors.validatePublicEndpoint(URL,host->new InetAddress[]{publicIp});
        rejected(()->GithubMirrors.validatePublicEndpoint(URL,host->new InetAddress[]{publicIp,InetAddress.getByAddress(new byte[]{127,0,0,1})}));
        rejected(()->GithubMirrors.validatePublicEndpoint("http://github.com/file",host->new InetAddress[]{publicIp}));
        rejected(()->GithubMirrors.validatePublicEndpoint("https://u:p@github.com/file",host->new InetAddress[]{publicIp}));
        assertTrue(GithubMirrors.redirectHosts(routes("smart").get(1)).contains("release-assets.githubusercontent.com"));
        assertFalse(GithubMirrors.redirectHosts(routes("smart").get(1)).contains("localhost"));
    }

    @Test public void committedPartNeverReplacesExistingTarget()throws Exception {
        java.nio.file.Path directory=java.nio.file.Files.createTempDirectory("mirror-commit-");
        File part=directory.resolve("job.part").toFile(),target=directory.resolve("job.apk").toFile();
        java.nio.file.Files.write(part.toPath(),new byte[]{1,2});java.nio.file.Files.write(target.toPath(),new byte[]{9});
        rejected(()->GithubMirrors.commitPart(part,target));
        assertArrayEquals(new byte[]{9},java.nio.file.Files.readAllBytes(target.toPath()));
        assertArrayEquals(new byte[]{1,2},java.nio.file.Files.readAllBytes(part.toPath()));
        File fresh=directory.resolve("fresh.apk").toFile();GithubMirrors.commitPart(part,fresh);
        assertFalse(part.exists());assertArrayEquals(new byte[]{1,2},java.nio.file.Files.readAllBytes(fresh.toPath()));
    }
    @Test public void scopeCancelsAlreadyRegisteredAndFutureConnections()throws Exception {
        Net.Scope scope=new Net.Scope(Long.MAX_VALUE,()->false);AtomicInteger disconnected=new AtomicInteger();
        HttpURLConnection c=new HttpURLConnection(new URL(URL)){public void connect(){}public boolean usingProxy(){return false;}public void disconnect(){disconnected.incrementAndGet();}};
        scope.register(c);scope.cancel();assertEquals(1,disconnected.get());
        rejected(()->scope.register(c));assertEquals(2,disconnected.get());
        Net.Scope expired=new Net.Scope(System.nanoTime()-1,()->false);rejected(()->expired.register(c));assertEquals(3,disconnected.get());
    }
    @Test public void anonymousDnsPassesOnlyTheValidatedSnapshot()throws Exception {
        InetAddress publicIp=InetAddress.getByAddress(new byte[]{8,8,8,8});
        InetAddress privateIp=InetAddress.getByAddress(new byte[]{127,0,0,1});
        AtomicInteger queries=new AtomicInteger();Net.Scope scope=new Net.Scope(Long.MAX_VALUE,()->false);
        AnonymousConnection c=new AnonymousConnection(new URL(URL),Long.MAX_VALUE,Long.MAX_VALUE,scope,host->new InetAddress[]{queries.incrementAndGet()==1?publicIp:privateIp});
        List<InetAddress> validated=c.lookup("github.com");assertEquals(List.of(publicIp),validated);assertEquals(1,queries.get());
        try {validated.add(privateIp);fail("已验证地址列表必须不可变");}catch(UnsupportedOperationException expected) {}
        rejected(()->c.lookup("github.com"));assertEquals(2,queries.get());
        AnonymousConnection mixed=new AnonymousConnection(new URL(URL),Long.MAX_VALUE,Long.MAX_VALUE,scope,host->new InetAddress[]{publicIp,privateIp});
        rejected(()->mixed.lookup("github.com"));
    }
    @Test public void dnsDeadlineAndCancelReturnWithoutWaitingForResolver()throws Exception {
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1),entered=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService caller=java.util.concurrent.Executors.newSingleThreadExecutor();
        Net.Scope scope=new Net.Scope(Long.MAX_VALUE,()->false);
        AnonymousConnection c=new AnonymousConnection(new URL(URL),Long.MAX_VALUE,Long.MAX_VALUE,scope,host->{
            entered.countDown();while(release.getCount()>0)try {release.await();}catch(InterruptedException ignored) {}
            return new InetAddress[]{InetAddress.getByAddress(new byte[]{8,8,8,8})};
        });
        try {
            scope.register(c);java.util.concurrent.Future<?> lookup=caller.submit(()->{try {c.lookup("github.com");throw new AssertionError("取消后不能返回地址");}catch(UnknownHostException expected) {}});
            assertTrue(entered.await(1,java.util.concurrent.TimeUnit.SECONDS));scope.cancel();lookup.get(1,java.util.concurrent.TimeUnit.SECONDS);
            AnonymousConnection expired=new AnonymousConnection(new URL(URL),System.nanoTime()-1,Long.MAX_VALUE,new Net.Scope(Long.MAX_VALUE,()->false),host->{throw new AssertionError("过期后禁止发起 DNS");});
            rejected(()->expired.lookup("github.com"));
        }finally {release.countDown();caller.shutdownNow();}
    }
    @Test public void publicConnectionsRejectLiteralAddressesBeforeAnyNetwork()throws Exception {
        for(String url:new String[]{"https://127.0.0.1/file","https://[::1]/file","https://8.8.8.8/file","https://github.com:8443/file"})
            rejected(()->Net.open(url,Collections.emptyMap(),6000,6000,null,true));
    }
    @Test public void cancelledScopePreventsOpeningAnyRedirectOrConnection()throws Exception {
        Net.Scope scope=new Net.Scope(Long.MAX_VALUE,()->false);scope.cancel();
        rejected(()->Net.open(URL,Collections.emptyMap(),6000,6000,GithubMirrors.redirectHosts(routes("smart").get(0)),true,scope));
        Net.Scope expired=new Net.Scope(System.nanoTime()-1,()->false);
        rejected(()->Net.open(URL,Collections.emptyMap(),6000,6000,null,true,expired));
    }
    @Test public void slowDnsIsBoundedByAbsoluteDeadline()throws Exception {
        java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        AnonymousConnection c=new AnonymousConnection(new URL(URL),System.nanoTime()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(150),Long.MAX_VALUE,new Net.Scope(Long.MAX_VALUE,()->false),host->{
            while(release.getCount()>0)try {release.await();}catch(InterruptedException ignored) {}
            return new InetAddress[]{InetAddress.getByAddress(new byte[]{8,8,8,8})};
        });
        long start=System.nanoTime();try {rejected(()->c.lookup("github.com"));assertTrue(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);}
        finally {release.countDown();}
    }

    private static class FakeTransport implements GithubMirrors.Transport {
        final List<String> downloads=new ArrayList<>(),failures=new ArrayList<>();
        volatile boolean cancelled,stopped;
        final AtomicInteger concurrent=new AtomicInteger(),maximum=new AtomicInteger();
        public boolean cancelled(){return cancelled;}
        public GithubMirrors.Probe probe(GithubMirrors.Route route,long deadline)throws Exception {
            int active=concurrent.incrementAndGet();maximum.accumulateAndGet(active,Math::max);
            try {assertTrue(deadline>System.nanoTime());return new GithubMirrors.Probe(1024,"ghfast".equals(route.id())?1:100);}
            finally {concurrent.decrementAndGet();}
        }
        public void stopProbes(){stopped=true;}
        public void download(GithubMirrors.Route route)throws Exception {downloads.add(route.id());if(!"ghfast".equals(route.id()))throw new IOException("离线模拟线路失败");}
        public void failed(GithubMirrors.Route route,IOException error){failures.add(route.id());}
    }
    @Test public void autoRanksRealSampleThroughputWithAtMostThreeWorkers()throws Exception {
        FakeTransport transport=new FakeTransport();List<GithubMirrors.Route> sorted=GithubMirrors.ranked(routes("auto"),transport);
        assertEquals("ghfast",sorted.get(0).id());assertTrue(transport.stopped);assertTrue(transport.maximum.get()<=3);assertTrue(transport.downloads.isEmpty());
        assertEquals("ghfast",GithubMirrors.download(sorted,transport).id());assertEquals(List.of("ghfast"),transport.downloads);
    }
    @Test public void failedProbesDoNotCreateMinutesOfUnprobedFallbacks()throws Exception {
        FakeTransport transport=new FakeTransport(){@Override public GithubMirrors.Probe probe(GithubMirrors.Route r,long deadline)throws Exception{throw new IOException("测速失败");}};
        List<GithubMirrors.Route> sorted=GithubMirrors.ranked(routes("auto"),transport);assertEquals(1,sorted.size());assertEquals("origin",sorted.get(0).id());
    }
    @Test public void smartFallsBackOnlyAfterFailure()throws Exception {
        FakeTransport transport=new FakeTransport();assertEquals("ghfast",GithubMirrors.download(routes("smart"),transport).id());
        assertEquals(List.of("origin","ghproxy","ghfast"),transport.downloads);assertEquals(List.of("origin","ghproxy"),transport.failures);
    }
    @Test public void pauseOrCancelNeverAdvancesToAnotherRoute()throws Exception {
        FakeTransport before=new FakeTransport();before.cancelled=true;rejected(()->GithubMirrors.download(routes("smart"),before));assertTrue(before.downloads.isEmpty());
        FakeTransport during=new FakeTransport(){@Override public void download(GithubMirrors.Route route)throws Exception {downloads.add(route.id());cancelled=true;throw new InterruptedIOException("已暂停");}};
        rejected(()->GithubMirrors.download(routes("smart"),during));assertEquals(List.of("origin"),during.downloads);assertTrue(during.failures.isEmpty());
        FakeTransport probing=new FakeTransport(){@Override public GithubMirrors.Probe probe(GithubMirrors.Route route,long deadline)throws Exception{cancelled=true;return new GithubMirrors.Probe(1,1);}};
        rejected(()->GithubMirrors.ranked(routes("auto"),probing));assertTrue(probing.stopped);assertTrue(probing.downloads.isEmpty());
    }
}
