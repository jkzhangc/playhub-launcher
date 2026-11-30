package cn.playhub.launcher;

import org.junit.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.Assert.*;

public class AkamsNodesTest {
    @Test public void parsesDeclaredLabelValuePairsAndDeduplicates(){
        String js="[{label:\"contribute\",value:\"gh.dpik.top\"},{label:\"search\",value:\"gh-proxy.com\"},{label:\"contribute\",value:\"gh.dpik.top\"}]";
        assertEquals(Arrays.asList("gh.dpik.top","gh-proxy.com"),AkamsNodes.parse(js));
    }
    @Test public void nodesRequireStrictPublicDomainNames(){
        for(String host:new String[]{"localhost","127.0.0.1","10.0.0.1","0x7f000001","proxy.local","proxy.internal","a.test","a.invalid","user:pass@host.com","a.com/path","a.com:443","-host.com","host-.com","a..com","github.com","api.github.com","github.akams.cn"})assertFalse(host,AkamsNodes.validHost(host));
        assertTrue(AkamsNodes.validHost("gh.dpik.top"));assertTrue(AkamsNodes.validHost("github-proxy.memory-echoes.cn"));
    }
    @Test public void parserDoesNotAcceptUnsafeOrOffsiteMetadata(){
        assertTrue(AkamsNodes.parse("{label:\"x\",value:\"127.0.0.1\"},{label:\"x\",value:\"a.local\"},{name:\"x\",url:\"https://evil.example/\"}").isEmpty());
    }
    @Test public void scriptDiscoveryOnlyFollowsExactSiteHashedChunks(){
        String html="<script src='/_next/static/chunks/abc-123.js'></script><script src='https://evil.example/_next/static/chunks/x.js'></script><script src='https://github.akams.cn.evil.example/a.js'></script><script src='https://user:pw@github.akams.cn/_next/static/chunks/x.js'></script><script src='/_next/static/chunks/a.js?token=x'></script><script src='/private.js'></script>";
        assertEquals(Collections.singletonList("https://github.akams.cn/_next/static/chunks/abc-123.js"),AkamsNodes.scripts(html));
    }
    @Test public void followsOnlyDeclaredScriptsAndReadsNodesWithoutFileUrls()throws Exception{
        List<String> requested=new ArrayList<>();List<String> nodes=AkamsNodes.fetch((url,limit,timeout)->{
            requested.add(url);assertTrue(limit>0&&limit<=3*1024*1024);assertTrue(timeout>0&&timeout<=6000);
            return url.equals(AkamsNodes.SITE)?"<script src='/_next/static/chunks/app.js'></script>":"[{label:'contribute',value:'gh.dpik.top'}]";
        });
        assertEquals(Collections.singletonList("gh.dpik.top"),nodes);assertEquals(Arrays.asList(AkamsNodes.SITE,"https://github.akams.cn/_next/static/chunks/app.js"),requested);
    }
    @Test public void discoveryFailureIsExplicitAndDoesNotInventAnEndpoint()throws Exception{
        List<String> requested=new ArrayList<>();try{AkamsNodes.fetch((url,limit,timeout)->{requested.add(url);return "<html>No nodes</html>";});fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("Akams"));}
        assertEquals(Collections.singletonList(AkamsNodes.SITE),requested);
    }
    @Test public void rejectsOversizedLandingPageFromAnyTransport()throws Exception{
        try{AkamsNodes.fetch((url,limit,timeout)->String.join("",Collections.nCopies(1024*1024+1,"x")));fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("上限"));}
    }
    @Test public void rejectsOversizedNodeScriptFromAnyTransport()throws Exception{
        try{AkamsNodes.fetch((url,limit,timeout)->url.equals(AkamsNodes.SITE)?"<script src='/_next/static/chunks/app.js'></script>":String.join("",Collections.nCopies(3*1024*1024+1,"x"))+"{label:'x',value:'gh-proxy.com'}");fail();}catch(IOException expected){assertTrue(expected.getMessage().contains("Akams"));}
    }
    @Test public void boundsNodeAndScriptCounts(){
        StringBuilder script=new StringBuilder(),html=new StringBuilder();for(int i=0;i<100;i++){script.append("{label:'x',value:'node").append(i).append(".example.com'},");html.append("<script src='/_next/static/chunks/x").append(i).append(".js'></script>");}
        assertEquals(80,AkamsNodes.parse(script.toString()).size());assertEquals(12,AkamsNodes.scripts(html.toString()).size());
    }
}
