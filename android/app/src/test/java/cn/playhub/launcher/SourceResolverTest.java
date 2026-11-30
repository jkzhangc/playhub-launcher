package cn.playhub.launcher;

import org.json.*;
import org.junit.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

public class SourceResolverTest {
    private static final String URL="https://github.com/owner/repo/releases/download/v1/game.apk";
    private static final String HASH=String.join("",Collections.nCopies(64,"a"));
    private JSONObject source(String url,boolean hash)throws Exception{
        JSONObject value=new JSONObject().put("type","github").put("url",url);
        if(hash)value.put("sha256",HASH);return value;
    }
    private SourceResolver.TextTransport unavailable(){return (url,limit)->{throw new IOException("offline");};}
    private String metadata(String download,String hash)throws Exception{
        JSONObject asset=new JSONObject().put("name","game.apk").put("browser_download_url",download).put("size",123);
        if(hash!=null)asset.put("digest","sha256:"+hash);
        return new JSONObject().put("assets",new JSONArray().put(asset)).toString();
    }
    @Test public void configuredTrustedHashPermitsExactPublicUrlWhenApiOffline()throws Exception{
        List<SourceResolver.Choice> result=SourceResolver.resolve(source(URL,true),unavailable());
        assertEquals(1,result.size());assertEquals(URL,result.get(0).url());assertEquals(HASH,result.get(0).sha256());
    }
    @Test public void offlineWithoutHashDoesNotGuessOrTrustMirror()throws Exception{
        try{SourceResolver.resolve(source(URL,false),unavailable());fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("SHA-256"));}
    }
    @Test public void tokenizedAndNonExactUrlsCannotUseOfflineFallback()throws Exception{
        for(String url:new String[]{URL+"?token=secret",URL+"#fragment","https://github.com/owner/repo/releases/latest"}){
            try{SourceResolver.resolve(source(url,true),unavailable());fail(url);}catch(IOException expected){}
        }
    }
    @Test public void recognizedMirrorNormalizesBeforeOfficialApiLookup()throws Exception{
        List<String> calls=new ArrayList<>();String body=metadata(URL,HASH);
        List<SourceResolver.Choice> result=SourceResolver.resolve(source("https://ghproxy.net/"+URL,true),(url,limit)->{calls.add(url);return body;});
        assertEquals(Collections.singletonList("https://api.github.com/repos/owner/repo/releases/tags/v1"),calls);
        assertEquals(URL,result.get(0).url());
    }
    @Test public void metadataCannotRedirectAssetToAnotherRepositoryOrTag()throws Exception{
        for(String url:new String[]{"https://github.com/evil/repo/releases/download/v1/game.apk","https://github.com/owner/repo/releases/download/v2/game.apk","https://mirror.public.net/game.apk"}){
            String body=metadata(url,HASH);try{SourceResolver.resolve(source(URL,true),(u,l)->body);fail(url);}catch(IOException expected){}
        }
    }
    @Test public void configuredAndOfficialDigestConflictFails()throws Exception{
        String body=metadata(URL,String.join("",Collections.nCopies(64,"b")));
        try{SourceResolver.resolve(source(URL,true),(u,l)->body);fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("冲突"));}
    }
    @Test public void officialDigestRemainsTrustedMetadata()throws Exception{
        String body=metadata(URL,HASH);List<SourceResolver.Choice> result=SourceResolver.resolve(source(URL,false),(u,l)->body);
        assertEquals(HASH,result.get(0).sha256());assertEquals(123,result.get(0).size());
    }
}
