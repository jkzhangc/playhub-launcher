package cn.playhub.launcher;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;

public class CoreTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private interface Checked {void run()throws Exception;}
    private void rejected(Checked action)throws Exception{try{action.run();fail("应拒绝不安全输入");}catch(IOException expected){assertNotNull(expected.getMessage());}}
    @Test public void validPackageNames(){assertTrue(Policies.packageName("com.example.game_2"));assertFalse(Policies.packageName("../game"));assertFalse(Policies.packageName("game"));assertFalse(Policies.packageName(null));}
    @Test public void onlyHttpsWithoutCredentials()throws Exception{assertEquals("downloads.example.com",Policies.https("https://downloads.example.com/game.apk").getHost());for(String url:new String[]{null,"http://example.com/a","file:///tmp/a","javascript:alert(1)","https://user:pass@example.com/a","not a URL"})rejected(()->Policies.https(url));}
    @Test public void safeFileNames(){assertFalse(Policies.fileName("../../game:bad?.apk").contains("/"));assertFalse(Policies.fileName("..\\game.apk").contains("\\"));assertEquals("download.bin",Policies.fileName(null));assertEquals("download.bin",Policies.fileName(" "));assertEquals(150,Policies.fileName("a".repeat(200)).length());}
    @Test public void traversalPathsRejected()throws Exception{File root=temporary.newFolder();for(String name:new String[]{"../escape","/escape","C:/escape","a/../escape","a/./b","a\\b","a:b",""})rejected(()->Policies.archivePath(root,name,new HashSet<>()));}
    @Test public void duplicatePathsRejected()throws Exception{File root=temporary.newFolder();Set<String> seen=new HashSet<>();Policies.archivePath(root,"folder/game.apk",seen);rejected(()->Policies.archivePath(root,"folder/game.apk",seen));rejected(()->Policies.archivePath(root,"FOLDER/GAME.APK",seen));}
    @Test public void validArchivePathsStayInsideRoot()throws Exception{File root=temporary.newFolder();assertTrue(Policies.archivePath(root,"游戏/安装.apk",new HashSet<>()).getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator));}
    @Test public void backupExportAcceptsOnlyDirectReadableApk()throws Exception{File root=temporary.newFolder(),apk=new File(root,"old-42.apk");Files.write(apk.toPath(),new byte[]{1,2,3});assertEquals(apk.getCanonicalFile(),Policies.backupApk(root,apk));}
    @Test public void backupExportRejectsOutsideAndNestedFiles()throws Exception{File root=temporary.newFolder(),outside=temporary.newFile("outside.apk");Files.write(outside.toPath(),new byte[]{1});rejected(()->Policies.backupApk(root,outside));File nested=new File(root,"nested");assertTrue(nested.mkdir());File apk=new File(nested,"old.apk");Files.write(apk.toPath(),new byte[]{1});rejected(()->Policies.backupApk(root,apk));rejected(()->Policies.backupApk(root,new File(root,"../outside.apk")));}
    @Test public void backupExportRejectsPartialEmptyMissingAndDirectory()throws Exception{File root=temporary.newFolder();File partial=new File(root,"old.apk.part");Files.write(partial.toPath(),new byte[]{1});rejected(()->Policies.backupApk(root,partial));File empty=new File(root,"empty.apk");assertTrue(empty.createNewFile());rejected(()->Policies.backupApk(root,empty));rejected(()->Policies.backupApk(root,new File(root,"missing.apk")));File dir=new File(root,"directory.apk");assertTrue(dir.mkdir());rejected(()->Policies.backupApk(root,dir));}
    @Test public void activeDownloadIncludesQueuedResolvingAndSystemJobs(){for(String status:new String[]{"下载中","等待中","解析中","系统下载中","运行中","排队中"})assertTrue(status,Policies.activeDownload(status));for(String status:new String[]{null,"","完成","失败","已暂停","已取消","选择文件"})assertFalse(status,Policies.activeDownload(status));}
    @Test public void libraryFiltersUseOnlyTheirCorrespondingFlags(){for(int flags=0;flags<16;flags++){boolean update=(flags&1)!=0,installed=(flags&2)!=0,downloading=(flags&4)!=0,favorite=(flags&8)!=0;assertTrue(Policies.libraryFilter("全部",update,installed,downloading,favorite));assertEquals(update,Policies.libraryFilter("有更新",update,installed,downloading,favorite));assertEquals(installed,Policies.libraryFilter("已安装",update,installed,downloading,favorite));assertEquals(downloading,Policies.libraryFilter("下载中",update,installed,downloading,favorite));assertEquals(favorite,Policies.libraryFilter("已收藏",update,installed,downloading,favorite));}assertFalse(Policies.libraryFilter(null,true,true,true,true));assertFalse(Policies.libraryFilter("未知",true,true,true,true));}
    @Test public void unknownOrIncomparableVersionsPreserveExistingUpdate(){assertTrue(Policies.reconciledUpdate(true,null,-1,"com.example.game",42));assertFalse(Policies.reconciledUpdate(false,null,-1,"com.example.game",42));assertTrue(Policies.reconciledUpdate(true,"com.example.game",42,null,-1));assertTrue(Policies.reconciledUpdate(true,"com.example.game",42,"com.example.game",-1));assertTrue(Policies.reconciledUpdate(true,"com.example.old",42,"com.example.new",1));assertFalse(Policies.reconciledUpdate(false,"com.example.old",42,"com.example.new",100));}
    @Test public void comparableVersionsMaySetAndClearUpdate(){assertTrue(Policies.reconciledUpdate(false,"com.example.game",1,"com.example.game",2));assertFalse(Policies.reconciledUpdate(true,"com.example.game",2,"com.example.game",2));assertFalse(Policies.reconciledUpdate(true,"com.example.game",3,"com.example.game",2));}
    @Test public void officialCloudAndLoginDomainsAreSeparate(){for(String url:new String[]{"https://pan.baidu.com/s/test","https://PAN.QUARK.CN/s/test","https://www.alipan.com/s/test","https://onedrive.live.com:443/test","https://drive.google.com/file/test"}){assertTrue(url,Policies.officialCloudUrl(url));assertTrue(url,Policies.officialCloudPage(url));}for(String host:new String[]{"passport.baidu.com","wappass.baidu.com","login.live.com","login.microsoftonline.com","accounts.google.com","passport.quark.cn","uac.quark.cn"}){assertTrue(host,Policies.officialCloudPage("https://"+host+"/login"));assertFalse(host,Policies.officialCloudUrl("https://"+host+"/login"));}}
    @Test public void unofficialCloudPagesAndLookalikeHostsAreRejected(){for(String url:new String[]{null,"https://example.com/a","https://pan.baidu.com.example.com/a","https://evilpan.baidu.com/a","https://accounts.google.com.example.com/a","https://evil.accounts.google.com/a","https://google.com/a","http://pan.baidu.com/a","https://user:pass@pan.baidu.com/a","https://pan.baidu.com:8443/a","https://accounts.google.com:8443/a","javascript:alert(1)"}){assertFalse(url,Policies.officialCloudUrl(url));assertFalse(url,Policies.officialCloudPage(url));}}
    @Test public void numericVersionComparison(){assertTrue(Policies.newer(9,10));assertFalse(Policies.newer(10,9));assertFalse(Policies.newer(-1,10));assertFalse(Policies.newer(10,10));}
    @Test public void signerContinuity(){assertTrue(Policies.continuousSigners(Set.of("old"),Set.of("old","new")));assertFalse(Policies.continuousSigners(Set.of("old"),Set.of("other")));assertFalse(Policies.continuousSigners(Set.of(),Set.of("new")));}
    @Test public void cleanupRequiresRealConfirmedInstall(){assertTrue(Policies.mayCleanOldApk(false,1,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));assertFalse(Policies.mayCleanOldApk(true,1,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));assertFalse(Policies.mayCleanOldApk(false,1,"a.b",2,Set.of("s"),"a.b",1,Set.of("s")));assertFalse(Policies.mayCleanOldApk(false,1,"a.b",2,Set.of(),"a.b",2,Set.of()));assertFalse(Policies.mayCleanOldApk(false,1,"a.b",2,Set.of("s"),"a.c",2,Set.of("s")));}
    @Test public void cancelledSameVersionReinstallNeverConfirms(){assertFalse(Policies.confirmedUpgrade(2,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));assertFalse(Policies.mayCleanOldApk(false,2,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));}
    @Test public void firstInstallObservationDoesNotAuthorizeCleanup(){assertTrue(Policies.observedInstallation("a.b",2,Set.of("s"),"a.b",2,Set.of("s")));assertFalse(Policies.observedInstallation("a.b",2,Set.of("s"),"a.b",2,Set.of("other")));assertFalse(Policies.mayCleanOldApk(false,-1,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));}
    @Test public void differentPackagesNeverCompareVersionCodes(){assertFalse(Policies.catalogUpdate("old.game",100,"new.game",2));assertTrue(Policies.catalogUpdate("new.game",1,"new.game",2));}
    @Test public void unknownBeforeVersionAndLegacyPendingNeverConfirm(){assertFalse(Policies.confirmedUpgrade(-1,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));assertFalse(Policies.confirmedUpgrade(3,"a.b",2,Set.of("s"),"a.b",2,Set.of("s")));}
    @Test public void oldApkOwnershipRequiresExactSizeAndHash(){String hash="a".repeat(64);assertTrue(Policies.matchesOwnedApk(123,hash,123,hash));assertFalse(Policies.matchesOwnedApk(122,hash,123,hash));assertFalse(Policies.matchesOwnedApk(123,hash,123,"b".repeat(64)));assertFalse(Policies.matchesOwnedApk(-1,"",123,hash));assertFalse(Policies.matchesOwnedApk(123,"unverified",123,"unverified"));}
    @Test public void exactContentRange()throws Exception{assertEquals(100,Policies.rangeTotal("bytes 50-99/100",50,50));assertEquals(100,Policies.rangeTotal("bytes 50-99/100",50,-1));}
    @Test public void invalidRangesRejected()throws Exception{for(String value:new String[]{null,"bytes 40-99/100","bytes 50-49/100","bytes 50-100/100","bytes 50-99/*","bytes 50-99/9999999999999999999999"})rejected(()->Policies.rangeTotal(value,50,50));rejected(()->Policies.rangeTotal("bytes 50-99/100",50,49));}
    @Test public void catalogRejectsInvalidFormat()throws Exception{rejected(()->Catalog.parse("{}"));rejected(()->Catalog.parse("not-json"));}
    @Test public void catalogOnlyUsesAndroidEntries()throws Exception{Catalog c=Catalog.parse("{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"pc\",\"platform\":\"windows\"},{\"id\":\"mobile\",\"title\":\"手机游戏\",\"platform\":\"android\"}]}");assertEquals(1,c.games.size());assertNull(c.find("pc"));assertEquals("手机游戏",c.find("mobile").title);}
    @Test public void catalogDuplicateIdsRejected()throws Exception{rejected(()->Catalog.parse("{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"a\",\"platform\":\"android\"},{\"id\":\"a\",\"platform\":\"android\"}]}"));}
    @Test public void catalogMerchandisingUsesOnlyExistingGames()throws Exception{Catalog c=Catalog.parse("{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"a\",\"platform\":\"android\"}],\"merchandising\":{\"hero\":{\"game_id\":\"pc\"},\"weekly_ids\":[\"a\",\"a\",\"pc\"]}}");assertEquals(0,c.hero.length());assertEquals(List.of("a"),c.weekly);}
    @Test public void gameSourcesAndFields()throws Exception{Game g=new Game(new JSONObject("{\"id\":\"a\",\"download_url\":\"https://example.com/game.apk\",\"controls\":[\"触屏\",\"手柄\"]}"));assertEquals(1,g.sources().size());assertEquals("direct",g.sources().get(0).getString("type"));assertTrue(g.field("controls","").contains("触屏"));assertEquals("缺省",g.field("missing","缺省"));}
    @Test public void gameAuthorFallsBackToDeveloper()throws Exception{assertEquals("Studio 开发者",new Game(new JSONObject().put("developer","Studio 开发者")).author);assertEquals("作者",new Game(new JSONObject().put("author","作者").put("developer","开发者")).author);assertEquals("开发者",new Game(new JSONObject().put("author"," ").put("developer","开发者")).author);assertEquals("未署名",new Game(new JSONObject()).author);}
    @Test public void gameStudioSourceFallbackPreservesType()throws Exception{Game game=new Game(new JSONObject().put("source","https://pan.baidu.com/s/example").put("source_type","baidu").put("version_code",42));assertEquals(42,game.versionCode);assertEquals(1,game.sources().size());assertEquals("https://pan.baidu.com/s/example",game.sources().get(0).getString("url"));assertEquals("baidu",game.sources().get(0).getString("type"));}
    @Test public void gameSourceFallbackPrecedence()throws Exception{JSONObject data=new JSONObject().put("source","https://example.com/studio.apk").put("source_type","cloud").put("download_url","https://example.com/legacy.apk");Game legacy=new Game(data);assertEquals("https://example.com/legacy.apk",legacy.sources().get(0).getString("url"));assertEquals("direct",legacy.sources().get(0).getString("type"));JSONObject configured=new JSONObject().put("url","https://example.com/configured.apk").put("type","direct");data.put("sources",new org.json.JSONArray().put(configured));assertSame(configured,new Game(data).sources().get(0));}
    @Test public void gameBlankLegacySourceFallsBackToStudio()throws Exception{Game game=new Game(new JSONObject().put("download_url"," ").put("source","https://example.com/game.apk").put("source_type"," ").put("author",JSONObject.NULL).put("developer","开发者"));assertEquals("开发者",game.author);assertEquals("direct",game.sources().get(0).getString("type"));assertTrue(new Game(new JSONObject()).sources().isEmpty());}
    @Test public void sourceLabelsPreferStudioLabel()throws Exception{JSONObject source=new JSONObject().put("label","官方网盘").put("name","旧标签").put("type","baidu").put("url","https://pan.baidu.com/s/example");assertEquals("官方网盘",SourceResolver.label(source,"缺省"));assertEquals("官方网盘",SourceResolver.resolve(source).get(0).name());source.put("label"," ");assertEquals("旧标签",SourceResolver.label(source,"缺省"));source.put("name"," ");assertEquals("缺省",SourceResolver.label(source,"缺省"));}
    @Test public void authorNotesRemainIndependentFromDescription()throws Exception{Game g=new Game(new JSONObject().put("id","notes").put("description","游戏介绍").put("author_notes","作者独立留言\n支持第二行"));assertEquals("游戏介绍",g.description);assertEquals("作者独立留言\n支持第二行",g.field("author_notes",""));}
    @Test public void catalogPreservesRealImagesAndVersionMetadata()throws Exception{JSONObject game=new JSONObject().put("id","media").put("platform","android").put("cover","https://example.com/cover.jpg").put("screenshots",new org.json.JSONArray().put("https://example.com/shot.jpg")).put("version_code",42).put("version","2.0");Game g=Catalog.parse(new JSONObject().put("format","playhub-catalog-v1").put("games",new org.json.JSONArray().put(game)).toString()).find("media");assertEquals("https://example.com/cover.jpg",g.cover);assertEquals("https://example.com/shot.jpg",g.raw.getJSONArray("screenshots").getString(0));assertEquals(42,g.versionCode);}
    @Test public void directSourceResolution()throws Exception{List<SourceResolver.Choice> choices=SourceResolver.resolve(new JSONObject("{\"url\":\"https://example.com/game.apk\",\"size\":123}"));assertEquals("game.apk",choices.get(0).name());assertEquals(123,choices.get(0).size());}
    @Test public void cloudSourceIsNotFakeFileListing()throws Exception{SourceResolver.Choice choice=SourceResolver.resolve(new JSONObject("{\"type\":\"baidu\",\"url\":\"https://pan.baidu.com/s/example\"}")).get(0);assertEquals("cloud",choice.kind());assertEquals(-1,choice.size());}
    @Test public void autoCloudHostsResolveWithoutFetchingOrFakeListing()throws Exception{for(String host:new String[]{"pan.baidu.com","pan.quark.cn","www.alipan.com","www.aliyundrive.com","www.123pan.com","123pan.cn","123865.com","share.lanzou.com","share.lanzoui.com","www.jianguoyun.com","onedrive.live.com","1drv.ms","drive.google.com","www.mediafire.com"}){String url="https://"+host+"/s/example";SourceResolver.Choice choice=SourceResolver.resolve(new JSONObject().put("type","auto").put("url",url)).get(0);assertEquals(host,"cloud",choice.kind());assertEquals(url,choice.url());assertEquals(-1,choice.size());assertEquals("",choice.sha256());}}
    @Test public void autoDoesNotTreatLookalikesOrLoginPagesAsCloudFiles()throws Exception{for(String host:new String[]{"pan.baidu.com.example.com","example.com","accounts.google.com"})assertEquals("direct",SourceResolver.resolve(new JSONObject().put("type","auto").put("url","https://"+host+"/game.apk")).get(0).kind());}
    @Test public void cloudSourcesRetainExpectedHashAndSize()throws Exception{String hash="a".repeat(64);SourceResolver.Choice choice=SourceResolver.resolve(new JSONObject().put("type","auto").put("url","https://pan.baidu.com/s/example").put("sha256",hash).put("size",123)).get(0);assertEquals("cloud",choice.kind());assertEquals(hash,choice.sha256());assertEquals(123,choice.size());}
    @Test public void explicitCloudSourcesRejectUnofficialDomains()throws Exception{for(String url:new String[]{"https://example.com/share","https://pan.baidu.com.example.com/share","https://accounts.google.com/share","https://pan.baidu.com:8443/share"})rejected(()->SourceResolver.resolve(new JSONObject().put("type","cloud").put("url",url)));}
    @Test public void githubDigestProvidesOfficialShaAndAcceptsMatchingConfiguration()throws Exception{String hash="0123456789abcdef".repeat(4);JSONObject asset=new JSONObject().put("digest","sha256:"+hash.toUpperCase(Locale.ROOT));assertEquals(hash,SourceResolver.assetSha(asset,new JSONObject()));assertEquals(hash,SourceResolver.assetSha(asset,new JSONObject().put("sha256",hash)));assertEquals(hash,SourceResolver.assetSha(new JSONObject().put("digest","SHA256:"+hash),new JSONObject().put("sha256",hash.toUpperCase(Locale.ROOT))));}
    @Test public void githubDigestConflictRejectsConfiguredOverride()throws Exception{JSONObject asset=new JSONObject().put("digest","sha256:"+"a".repeat(64));rejected(()->SourceResolver.assetSha(asset,new JSONObject().put("sha256","b".repeat(64))));}
    @Test public void absentGithubDigestUsesValidatedConfigurationOrEmpty()throws Exception{String hash="a".repeat(64);assertEquals("",SourceResolver.assetSha(null,null));assertEquals("",SourceResolver.assetSha(new JSONObject(),new JSONObject()));assertEquals("",SourceResolver.assetSha(new JSONObject().put("digest",JSONObject.NULL),new JSONObject().put("sha256",JSONObject.NULL)));assertEquals(hash,SourceResolver.assetSha(null,new JSONObject().put("sha256",hash.toUpperCase(Locale.ROOT))));assertEquals(hash,SourceResolver.assetSha(new JSONObject().put("digest",""),new JSONObject().put("sha256",hash)));}
    @Test public void invalidGithubDigestsAndConfiguredHashesAreRejected()throws Exception{for(String digest:new String[]{"sha256:","sha256:"+"a".repeat(63),"sha256:"+"g".repeat(64),"sha512:"+"a".repeat(64),"a".repeat(64)})rejected(()->SourceResolver.assetSha(new JSONObject().put("digest",digest),new JSONObject()));for(String hash:new String[]{"a".repeat(63),"a".repeat(65),"g".repeat(64),"sha256:"+"a".repeat(64)})rejected(()->SourceResolver.assetSha(null,new JSONObject().put("sha256",hash)));rejected(()->SourceResolver.assetSha(new JSONObject().put("digest",42),null));rejected(()->SourceResolver.assetSha(null,new JSONObject().put("sha256",42)));}
    @Test public void directSourceRejectsInvalidHashBeforeDownload()throws Exception{rejected(()->SourceResolver.resolve(new JSONObject().put("url","https://example.com/game.apk").put("sha256","invalid")));}
    @Test public void officialDigestDoesNotHideMalformedConfiguredHash()throws Exception{rejected(()->SourceResolver.assetSha(new JSONObject().put("digest","sha256:"+"a".repeat(64)),new JSONObject().put("sha256","invalid")));}
    @Test public void namedProvidersRejectMirrorDomainsWithoutFetching()throws Exception{for(String kind:new String[]{"github","github_release","mediafire"})rejected(()->SourceResolver.resolve(new JSONObject().put("type",kind).put("url","https://mirror.example.com/game.apk")));}
    @Test public void unsupportedSourcesFailExplicitly()throws Exception{rejected(()->SourceResolver.resolve(new JSONObject("{\"type\":\"unknown\",\"url\":\"https://example.com/a\"}")));rejected(()->SourceResolver.resolve(new JSONObject("{\"url\":\"http://example.com/a.apk\"}")));}
    @Test public void responseLimitsEnforced()throws Exception{assertEquals("你好",Net.readText(new ByteArrayInputStream("你好".getBytes(StandardCharsets.UTF_8)),10));rejected(()->Net.readText(new ByteArrayInputStream(new byte[11]),10));}
    private static final String VALID_CATALOG="{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"android-game\",\"platform\":\"android\"}]}";
    private static final class CatalogTransport implements Catalog.Transport {
        final List<String> urls=new ArrayList<>();
        final List<Map<String,String>> headers=new ArrayList<>();
        final Object[] replies;
        CatalogTransport(Object... replies){this.replies=replies;}
        public String fetch(String url,Map<String,String> headers,int maxBytes,int connectTimeout,int readTimeout,Set<String> hosts)throws IOException {
            assertEquals(8*1024*1024,maxBytes);assertEquals(6000,connectTimeout);assertEquals(10000,readTimeout);
            assertEquals(Set.of("raw.githubusercontent.com","api.github.com"),hosts);
            assertTrue(url.equals(Catalog.URL)||url.equals(Catalog.API_URL));
            this.urls.add(url);this.headers.add(headers);int index=urls.size()-1;
            if(index>=replies.length)throw new AssertionError("不应请求额外路线");
            Object reply=replies[index];if(reply instanceof IOException)throw (IOException)reply;return (String)reply;
        }
    }
    private Catalog.LoadFailure failedCatalog(String preference,CatalogTransport transport)throws Exception {
        try{Catalog.load(preference,transport);fail("两路线失败时必须抛出带分类的异常");return null;}catch(Catalog.LoadFailure e){assertEquals(2,transport.urls.size());return e;}
    }
    @Test public void catalogPrimarySuccessDoesNotRequestFallback()throws Exception {
        CatalogTransport transport=new CatalogTransport(VALID_CATALOG);Catalog catalog=Catalog.load("auto",transport);
        assertEquals(List.of(Catalog.URL),transport.urls);assertEquals("raw",catalog.route);assertEquals(1,catalog.games.size());assertEquals("application/json",transport.headers.get(0).get("Accept"));
    }
    @Test public void catalogConnectionResetFallsBackToOfficialApi()throws Exception {
        CatalogTransport transport=new CatalogTransport(new java.net.SocketException("Connection reset"),VALID_CATALOG);Catalog catalog=Catalog.load("auto",transport);
        assertEquals(List.of(Catalog.URL,Catalog.API_URL),transport.urls);assertEquals("api",catalog.route);assertTrue(catalog.detail.contains("Connection reset"));assertEquals("application/vnd.github.raw+json",transport.headers.get(1).get("Accept"));
    }
    @Test public void catalogInvalidPrimaryFallsBack()throws Exception {
        for(String invalid:new String[]{"not-json","{}","",null,"{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"same\",\"platform\":\"android\"},{\"id\":\"same\",\"platform\":\"android\"}]}"}){
            CatalogTransport transport=new CatalogTransport(invalid,VALID_CATALOG);Catalog catalog=Catalog.load("raw",transport);assertEquals("api",catalog.route);assertTrue(catalog.detail.contains("清单格式无效"));
        }
    }
    @Test public void catalogApiPreferenceOnlyChangesPriority()throws Exception {
        CatalogTransport success=new CatalogTransport(VALID_CATALOG);assertEquals("api",Catalog.load("api",success).route);assertEquals(List.of(Catalog.API_URL),success.urls);
        CatalogTransport fallback=new CatalogTransport(new java.net.SocketTimeoutException(),VALID_CATALOG);assertEquals("raw",Catalog.load("api",fallback).route);assertEquals(List.of(Catalog.API_URL,Catalog.URL),fallback.urls);
    }
    @Test public void catalogUnknownPreferenceDefaultsToRaw()throws Exception {
        for(String preference:new String[]{null,"unknown","auto","raw"}){CatalogTransport transport=new CatalogTransport(VALID_CATALOG);Catalog.load(preference,transport);assertEquals(List.of(Catalog.URL),transport.urls);}
    }
    @Test public void catalogOnlyTwo404ResponsesCountAsMissing()throws Exception {
        Catalog.LoadFailure failure=failedCatalog("auto",new CatalogTransport(new Net.HttpError(404),new Net.HttpError(404)));
        assertTrue(failure.allMissing());assertEquals(404,failure.failures.get(0).httpCode);assertEquals(404,failure.failures.get(1).httpCode);
    }
    @Test public void catalogFailuresPreserveCachedCatalogAndOnlyFirstAll404IsMissing()throws Exception {
        Catalog cached=Catalog.parse(VALID_CATALOG);JSONObject before=cached.snapshot();
        Catalog.LoadFailure missing=failedCatalog("auto",new CatalogTransport(new Net.HttpError(404),new Net.HttpError(404)));
        assertEquals("missing",missing.state(false));assertEquals("offline",missing.state(true));
        Catalog.LoadFailure mixed=failedCatalog("auto",new CatalogTransport(new Net.HttpError(404),new java.net.SocketException("Connection reset")));
        assertEquals("offline",mixed.state(false));assertEquals("offline",mixed.state(true));assertEquals(before.toString(),cached.snapshot().toString());assertNotNull(cached.find("android-game"));
    }
    @Test public void catalogMalformedGameEntriesDoNotMasqueradeAsEmptyStore()throws Exception {
        for(String item:new String[]{"null","42","\"broken\"","[]"}){
            CatalogTransport transport=new CatalogTransport("{\"format\":\"playhub-catalog-v1\",\"games\":["+item+"]}",VALID_CATALOG);assertEquals("api",Catalog.load("auto",transport).route);
        }
    }
    @Test public void catalogMixed404AndResetKeepBothFailureTypes()throws Exception {
        for(boolean resetFirst:new boolean[]{true,false}){
            IOException reset=new java.net.SocketException("Connection reset"),missing=new Net.HttpError(404);Catalog.LoadFailure failure=failedCatalog("auto",new CatalogTransport(resetFirst?reset:missing,resetFirst?missing:reset));
            assertFalse(failure.allMissing());assertEquals("network",failure.failures.get(resetFirst?0:1).kind);assertSame(reset,failure.failures.get(resetFirst?0:1).getCause());assertEquals(404,failure.failures.get(resetFirst?1:0).httpCode);assertTrue(failure.getMessage().contains("HTTP 404"));assertTrue(failure.getMessage().contains("Connection reset"));
        }
    }
    @Test public void catalogApiRateLimitIsNotMissingAndCanFallback()throws Exception {
        for(int code:new int[]{403,429}){Catalog.LoadFailure failure=failedCatalog("auto",new CatalogTransport(new Net.HttpError(404),new Net.HttpError(code)));assertFalse(failure.allMissing());assertEquals(code,failure.failures.get(1).httpCode);assertTrue(failure.getMessage().contains("限流"));
            CatalogTransport transport=new CatalogTransport(new Net.HttpError(code),VALID_CATALOG);assertEquals("raw",Catalog.load("api",transport).route);}
    }
    @Test public void catalogOtherHttpErrorsAlsoFallback()throws Exception {
        for(int code:new int[]{401,500,503}){CatalogTransport transport=new CatalogTransport(new Net.HttpError(code),VALID_CATALOG);assertEquals("api",Catalog.load("auto",transport).route);assertEquals(2,transport.urls.size());}
    }
    @Test public void catalogOversizeResponseFallsBackAndKeepsLimitType()throws Exception {
        CatalogTransport transport=new CatalogTransport("x".repeat(Catalog.MAX_BYTES+1),VALID_CATALOG);assertEquals("api",Catalog.load("auto",transport).route);
        Catalog.LoadFailure failure=failedCatalog("auto",new CatalogTransport(new Net.ResponseLimitError(),new Net.HttpError(404)));assertEquals("limit",failure.failures.get(0).kind);assertFalse(failure.allMissing());
    }
    @Test public void catalogNeverFollowsApiDownloadUrlEnvelope()throws Exception {
        CatalogTransport transport=new CatalogTransport("{\"download_url\":\"https://evil.example/catalog.json\",\"content\":\"ignored\"}",VALID_CATALOG);assertEquals("raw",Catalog.load("api",transport).route);assertEquals(List.of(Catalog.API_URL,Catalog.URL),transport.urls);
    }
    @Test public void catalogValidatedSnapshotDropsOtherPlatformsAndMerchandising()throws Exception {
        String json="{\"format\":\"playhub-catalog-v1\",\"games\":[{\"id\":\"pc\",\"platform\":\"windows\"},{\"id\":\"android-game\",\"platform\":\"android\"}],\"merchandising\":{\"hero\":{\"game_id\":\"pc\"},\"weekly_ids\":[\"pc\",\"android-game\"]}}";
        Catalog catalog=Catalog.load("auto",new CatalogTransport(json));JSONObject snapshot=catalog.snapshot();assertEquals(1,snapshot.getJSONArray("games").length());assertEquals(0,snapshot.getJSONObject("merchandising").getJSONObject("hero").length());assertEquals(List.of("android-game"),Catalog.parse(snapshot.toString()).weekly);assertFalse(snapshot.toString().contains("windows"));
    }
    @Test public void catalogEmptyValidAndroidStoreIsStillSuccessful()throws Exception {
        CatalogTransport transport=new CatalogTransport("{\"format\":\"playhub-catalog-v1\",\"games\":[]}");assertTrue(Catalog.load("auto",transport).games.isEmpty());assertEquals(1,transport.urls.size());
    }
    @Test public void catalogErrorsDoNotLeakRequestSecrets()throws Exception {
        Catalog.LoadFailure failure=failedCatalog("auto",new CatalogTransport(new IOException("https://example.com/?token=private-secret"),new java.net.SocketException("Connection reset token=private-secret")));assertFalse(failure.getMessage().contains("private-secret"));assertFalse(failure.getMessage().contains("token="));
    }
    @Test public void catalogRedirectWhitelistRejectsDowngradesAndLookalikes()throws Exception {
        for(String url:new String[]{"http://raw.githubusercontent.com/a","https://raw.githubusercontent.com.evil.example/a","https://evil.example/a","https://api.github.com:8443/a","https://user:pass@api.github.com/a","https://github.com/a"})rejected(()->Net.checkedUrl(url,Catalog.HOSTS));
        assertEquals("api.github.com",Net.checkedUrl(Catalog.API_URL,Catalog.HOSTS).getHost());assertEquals("raw.githubusercontent.com",Net.checkedUrl(Catalog.URL,Catalog.HOSTS).getHost());
    }
    @Test public void responseLimitClosesInputAndAcceptsExactByteBoundary()throws Exception {
        boolean[] closed={false};InputStream input=new ByteArrayInputStream(new byte[11]){@Override public void close()throws IOException{closed[0]=true;super.close();}};
        try{Net.readText(input,10);fail("必须拒绝超限响应");}catch(Net.ResponseLimitError expected){assertTrue(closed[0]);}
        assertEquals(10,Net.readText(new ByteArrayInputStream(new byte[10]),10).length());
    }
    private File zip(String path,String value)throws Exception{File archive=temporary.newFile("archive-"+UUID.randomUUID()+".zip");try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){out.putNextEntry(new ZipEntry(path));out.write(value.getBytes(StandardCharsets.UTF_8));out.closeEntry();}return archive;}
    @Test public void extractsZipInsidePrivateDirectory()throws Exception{File parent=temporary.newFolder();File extracted=SafeExtractor.extract(zip("nested/game.txt","内容"),parent);assertEquals("内容",new String(Files.readAllBytes(new File(extracted,"nested/game.txt").toPath()),StandardCharsets.UTF_8));}
    @Test public void zipTraversalRejectedAndPartialCleaned()throws Exception{File parent=temporary.newFolder();rejected(()->SafeExtractor.extract(zip("../outside.txt","x"),parent));assertEquals(0,Objects.requireNonNull(parent.list()).length);}
    @Test public void refusesApkAsArchive()throws Exception{File apk=temporary.newFile("game.apk");rejected(()->SafeExtractor.extract(apk,temporary.newFolder()));}
    @Test public void zipDirectoryFileConflictRejected()throws Exception{File parent=temporary.newFolder(),archive=temporary.newFile("conflict.zip");try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(archive))){out.putNextEntry(new ZipEntry("folder/file"));out.write(1);out.closeEntry();out.putNextEntry(new ZipEntry("folder"));out.write(1);out.closeEntry();}rejected(()->SafeExtractor.extract(archive,parent));assertEquals(0,Objects.requireNonNull(parent.list()).length);}
    @Test public void decompressesGzip()throws Exception{File archive=temporary.newFile("hello.txt.gz");try(GZIPOutputStream out=new GZIPOutputStream(new FileOutputStream(archive))){out.write("hello".getBytes(StandardCharsets.UTF_8));}File root=SafeExtractor.extract(archive,temporary.newFolder());assertEquals("hello",new String(Files.readAllBytes(new File(root,"hello.txt").toPath()),StandardCharsets.UTF_8));}
    @Test public void unsupportedArchivesCleanUp()throws Exception{File archive=temporary.newFile("unknown.rar"),parent=temporary.newFolder();rejected(()->SafeExtractor.extract(archive,parent));assertEquals(0,Objects.requireNonNull(parent.list()).length);}
}
