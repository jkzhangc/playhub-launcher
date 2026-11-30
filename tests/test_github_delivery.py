import threading
import unittest
from pathlib import Path
from unittest.mock import patch
from playhub.core import FileEntry,DownloadError
from playhub.http_engine import Paused
from playhub.github_delivery import candidates,public_release_url,ranked_sources,download_release,release_files

URL='https://github.com/example/game/releases/download/v1/game.zip'
ENTRY=FileEntry('1','game.zip',100,URL,sha256='a'*64)
class DeliveryTests(unittest.TestCase):
    def test_only_public_assets(self):
        self.assertTrue(public_release_url(URL))
        for value in [URL+'?token=secret',URL+'#fragment',URL.replace('github.com','github.com.evil.test'),URL.replace('https:','http:'),'https://user:pass@github.com/a/b/releases/download/v/a.zip']:
            self.assertFalse(public_release_url(value))
    def test_default_origin_only(self):
        self.assertEqual(candidates(ENTRY),[('GitHub 源站',URL)])
    def test_no_hash_no_mirror(self):
        self.assertEqual(len(candidates(FileEntry('1','x',100,URL),'auto')),1)
    def test_mirror_order_and_no_token(self):
        options=candidates(ENTRY,'mirror');self.assertTrue(options[0][1].startswith('https://gh-proxy.com/'));self.assertEqual(options[-1][1],URL)
    def test_short_probe_ranks_success(self):
        def fake(name,url,size,stop):return {'name':name,'url':url,'ok':True,'mib_per_second':5 if url==URL else 10}
        with patch('playhub.github_delivery.probe_source',side_effect=fake):
            ordered,records=ranked_sources(ENTRY,'auto',['ghproxy'],threading.Event());self.assertIn('gh-proxy.com',ordered[0][1]);self.assertEqual(len(records),2)
    def test_failed_probe_not_repeated(self):
        def fake(name,url,size,stop):return {'name':name,'url':url,'ok':False,'error':'timeout'}
        with patch('playhub.github_delivery.probe_source',side_effect=fake):
            ordered,_=ranked_sources(ENTRY,'auto',['ghproxy'],threading.Event());self.assertEqual(ordered,[('GitHub 源站',URL)])
    def test_mirror_failure_falls_back_once(self):
        with patch('playhub.github_delivery.download_file',side_effect=[DownloadError('mismatch'),{'bytes':100}]) as mocked:
            result=download_release(ENTRY,Path('.'),threading.Event(),mode='mirror');self.assertEqual(mocked.call_count,2);self.assertFalse(result['mirror_used']);self.assertEqual(len(result['fallbacks']),1)
    def test_pause_not_retried(self):
        with patch('playhub.github_delivery.download_file',side_effect=Paused()) as mocked:
            with self.assertRaises(Paused):download_release(ENTRY,Path('.'),threading.Event(),mode='mirror')
            self.assertEqual(mocked.call_count,1)
    def test_release_manifest_keeps_trusted_digest(self):
        class Fake:
            def json(self,url):return {'tag_name':'v1','assets':[{'id':3,'name':'game.zip','size':100,'browser_download_url':URL,'digest':'sha256:'+'a'*64}]}
        metadata,files=release_files('example/game',web=Fake());self.assertEqual(files[0].sha256,'a'*64);self.assertEqual(files[0].size,100)

    def test_slow_origin_switches_then_returns_if_mirror_fails(self):
        attempts=[]
        def fetch(entry, root, stop, limiter, progress, web):
            attempts.append(entry.url)
            if len(attempts)==1:
                progress(65536, 8*1024**2, 0)
                progress(131072, 8*1024**2, 0)
            elif len(attempts)==2:raise DownloadError('mirror unavailable')
            return {'bytes':100}
        with patch('playhub.github_delivery.download_file',side_effect=fetch), patch('playhub.github_delivery.time.monotonic',side_effect=[0,9]), patch('playhub.github_delivery.probe_source',return_value={'ok':True,'mib_per_second':1}):
            result=download_release(ENTRY,Path('.'),threading.Event(),mode='smart')
        self.assertEqual(len(attempts),3)
        self.assertEqual(attempts[0],attempts[2])
        self.assertIn('gh-proxy.com',attempts[1])
        self.assertFalse(result['mirror_used'])

    def test_smart_probes_sub_mib_origin_and_picks_fastest_mirror(self):
        attempts=[]
        def fetch(entry, root, stop, limiter, progress, web):
            attempts.append(entry.url)
            if entry.url==URL:
                progress(0, 16*1024**2, 0)
                progress(4*1024**2, 16*1024**2, 0)
            return {'bytes':100}
        def probe(name,url,size,stop,**kwargs):
            return {'ok':True,'mib_per_second':2 if 'ghfast.top' in url else 1}
        with patch('playhub.github_delivery.download_file',side_effect=fetch), patch('playhub.github_delivery.time.monotonic',side_effect=[0,9]), patch('playhub.github_delivery.probe_source',side_effect=probe):
            result=download_release(ENTRY,Path('.'),threading.Event(),mode='smart',mirror_ids=['ghproxy','ghfast'])
        self.assertEqual(attempts,[URL,'https://ghfast.top/'+URL])
        self.assertTrue(result['mirror_used'])

    def test_update_manifest_mirror_never_supplies_trusted_hash(self):
        import io,json
        from playhub.github_delivery import update_files, OFFICIAL_REPOSITORY
        package='PlayHub-0.2.2-alpha-win-x64.zip'
        url='https://github.com/'+OFFICIAL_REPOSITORY+'/releases/download/v0.2.2-alpha/'+package
        feed=('<feed xmlns="http://www.w3.org/2005/Atom"><entry><link href="https://github.com/'+OFFICIAL_REPOSITORY+'/releases/tag/v0.2.2-alpha"/></entry></feed>').encode()
        with patch('playhub.github_delivery.PublicWebClient.open',side_effect=[DownloadError('offline'),io.BytesIO(feed)]) as opened:
            tag,line,entry,verified=update_files(mirror_ids=['ghproxy'])
        self.assertEqual(tag,'v0.2.2-alpha');self.assertFalse(verified);self.assertEqual(entry.sha256,'')
        self.assertIn('gh-proxy.com',opened.call_args.args[0])
        self.assertNotIn('api.github.com',opened.call_args.args[0])
        self.assertEqual(entry.url,url)
        self.assertEqual(entry.size,-1)
        self.assertEqual(candidates(entry,'mirror'),[('GitHub 源站',url)])

class MirrorSecurityTests(unittest.TestCase):
    def test_multi_mirror_order_and_deduplication(self):
        ids=['ghproxy_net','bgithub','ghproxy_net','ghfast','ghproxy','ur1','tuna','bgithub']
        urls=[url for _,url in candidates(ENTRY,'mirror',ids)]
        self.assertEqual(urls,[
            'https://ghproxy.net/'+URL,
            'https://bgithub.xyz/example/game/releases/download/v1/game.zip',
            'https://ghfast.top/'+URL,'https://gh-proxy.com/'+URL,
            'https://github.ur1.fun/'+URL,
            'https://mirrors.tuna.tsinghua.edu.cn/github-release/example/game/v1/game.zip',
            'https://mirrors.tuna.tsinghua.edu.cn/github-release/example/game/game.zip',URL])
        self.assertEqual([url for _,url in candidates(ENTRY,'smart',ids)],[URL]+urls[:-1])

    def test_manual_unknown_and_malformed_ids_are_not_candidates(self):
        from playhub.github_delivery import MIRROR_REGISTRY
        self.assertTrue(all(key in MIRROR_REGISTRY for key in ('gitclone','gitee','akams')))
        for ids in (['gitclone','gitee','akams','unknown'],[],None,'ghproxy',[None,{},[]]):
            if ids is None:continue  # 保留直接调用时既有的 ghproxy 默认行为。
            with self.subTest(ids=ids):
                self.assertEqual(candidates(ENTRY,'mirror',ids),[('GitHub 源站',URL)])

    def test_sensitive_and_malformed_urls_never_reach_mirrors(self):
        from dataclasses import replace
        bad=[URL+'?token=secret',URL+'?',URL+'#',URL+'\n',
             URL.replace('github.com','user:pass@github.com'),
             URL.replace('github.com','@github.com'),URL.replace('github.com','github.com:bad'),
             URL.replace('github.com','github.com:443'),URL.replace('https:','http:'),
             URL.replace('github.com','api.github.com'),
             'https://api.github.com/repos/example/game/releases/assets/1',
             'https://github.com/example/game/private/game.zip',
             'https://[github.com/example/game/releases/download/v1/game.zip',
             URL.replace('game.zip','bad%ZZ.zip'),URL.replace('game.zip','%FF.zip')]
        for url in bad:
            with self.subTest(url=url):
                self.assertFalse(public_release_url(url))
                self.assertEqual(candidates(replace(ENTRY,url=url),'mirror',['tuna','bgithub','ghproxy']),[('GitHub 源站',url)])

    def test_encoded_traversal_and_separators_are_rejected(self):
        from dataclasses import replace
        for segment in ('.','..','%2e%2e','%2E','%2fetc','%5cfoo','%252e%252e','%252f','%00','%0A','%3Ftoken','%23x'):
            for url in (URL.replace('/v1/','/'+segment+'/'),URL.replace('game.zip',segment),URL.replace('/example/','/'+segment+'/')):
                with self.subTest(url=url):
                    self.assertFalse(public_release_url(url))
                    self.assertEqual(len(candidates(replace(ENTRY,url=url),'mirror',['tuna'])),1)

    def test_tuna_segments_are_encoded_without_double_encoding(self):
        from dataclasses import replace
        url=URL.replace('/v1/','/v1%20beta/').replace('game.zip','%E6%B8%B8%E6%88%8F%20linux.zip')
        urls=[u for _,u in candidates(replace(ENTRY,url=url),'mirror',['tuna'])]
        root='https://mirrors.tuna.tsinghua.edu.cn/github-release/example/game/'
        self.assertEqual(urls,[root+'v1%20beta/%E6%B8%B8%E6%88%8F%20linux.zip',root+'%E6%B8%B8%E6%88%8F%20linux.zip',url])

    def test_no_digest_or_nonpublic_provider_cannot_use_mirrors(self):
        from dataclasses import replace
        for entry in (replace(ENTRY,sha256=''),replace(ENTRY,sha256='a'*63),replace(ENTRY,provider='private')):
            self.assertEqual(candidates(entry,'mirror',['tuna','ur1','bgithub']),[('GitHub 源站',URL)])

    def test_tuna_404_and_hash_failure_fall_back_to_origin(self):
        with patch('playhub.github_delivery.download_file',side_effect=[DownloadError('HTTP 404'),DownloadError('SHA-256 mismatch'),{'bytes':100}]) as fetch:
            result=download_release(ENTRY,Path('.'),threading.Event(),mode='mirror',mirror_ids=['tuna','tuna'])
        self.assertEqual(fetch.call_count,3)
        self.assertEqual(fetch.call_args.args[0].url,URL)
        self.assertFalse(result['mirror_used'])
        self.assertEqual(len(result['fallbacks']),2)

    def test_failed_routes_are_bounded_and_never_success(self):
        with patch('playhub.github_delivery.download_file',side_effect=DownloadError('invalid hash')) as fetch:
            with self.assertRaises(DownloadError):
                download_release(ENTRY,Path('.'),threading.Event(),mode='mirror',mirror_ids=['bgithub','bgithub','ur1'])
        self.assertEqual(fetch.call_count,3)

    def test_download_receives_clean_public_client(self):
        from urllib import request
        from playhub.github_delivery import PublicWebClient,_HTTPSRedirect
        with patch('playhub.github_delivery.download_file',return_value={'bytes':100}) as fetch:
            download_release(ENTRY,Path('.'),threading.Event(),mode='mirror',mirror_ids=['ghproxy_net'])
        web=fetch.call_args.args[5]
        self.assertIsInstance(web,PublicWebClient)
        self.assertTrue(any(isinstance(h,_HTTPSRedirect) for h in web.opener.handlers))
        self.assertFalse(any(isinstance(h,(request.HTTPCookieProcessor,request.HTTPBasicAuthHandler,request.HTTPDigestAuthHandler,request.ProxyBasicAuthHandler)) for h in web.opener.handlers))

    def test_bad_redirect_rejected_before_following(self):
        from urllib import request
        from playhub.github_delivery import _HTTPSRedirect
        handler=_HTTPSRedirect();req=request.Request(URL)
        for url in ('http://example.org/file','https://user:password@example.org/file','https://@example.org/file','https://example.org:bad/file'):
            with self.subTest(url=url),patch.object(request.HTTPRedirectHandler,'redirect_request') as follow:
                with self.assertRaises(DownloadError):handler.redirect_request(req,None,302,'Found',{},url)
                follow.assert_not_called()

    def test_official_api_cannot_redirect_to_untrusted_digest_source(self):
        from urllib import request
        from playhub.github_delivery import _HTTPSRedirect
        req=request.Request('https://api.github.com/repos/example/game/releases')
        with patch.object(request.HTTPRedirectHandler,'redirect_request') as follow:
            with self.assertRaises(DownloadError):
                _HTTPSRedirect().redirect_request(req,None,302,'Found',{},'https://gh-proxy.com/manifest.json')
            follow.assert_not_called()
        redirected=_HTTPSRedirect().redirect_request(req,None,302,'Found',{},'https://api.github.com/repositories/123/releases')
        self.assertEqual(redirected.full_url,'https://api.github.com/repositories/123/releases')

    def test_environment_proxy_credentials_are_not_reused(self):
        import os
        from urllib import request
        from playhub.github_delivery import PublicWebClient
        with patch.dict(os.environ,{'https_proxy':'http://user:secret@proxy.invalid:8080','HTTPS_PROXY':'http://user:secret@proxy.invalid:8080'}):
            web=PublicWebClient()
        self.assertFalse(any(isinstance(handler,request.ProxyHandler) and handler.proxies for handler in web.opener.handlers))

    def test_update_without_explicit_selection_never_visits_a_mirror(self):
        from playhub.github_delivery import update_files
        with patch('playhub.github_delivery.PublicWebClient.open',side_effect=DownloadError('offline')) as opened:
            with self.assertRaises(DownloadError):update_files()
        self.assertEqual(opened.call_count,1)
        self.assertTrue(opened.call_args.args[0].startswith('https://api.github.com/'))

    def test_https_signed_redirect_allowed_but_sensitive_headers_stripped(self):
        from urllib import request
        from playhub.github_delivery import _HTTPSRedirect
        req=request.Request(URL,headers={'Cookie':'secret=1','Authorization':'Bearer secret','Proxy-Authorization':'Basic secret','Range':'bytes=0-1'})
        redirected=_HTTPSRedirect().redirect_request(req,None,302,'Found',{},'https://release-assets.githubusercontent.com/file?sig=value')
        self.assertIsNotNone(redirected)
        self.assertEqual(redirected.get_header('Range'),'bytes=0-1')
        for key in ('Cookie','Authorization','Proxy-authorization'):self.assertIsNone(redirected.get_header(key))

    def test_client_rejects_initial_credentials_http_and_sensitive_headers(self):
        from playhub.github_delivery import PublicWebClient
        web=PublicWebClient()
        with patch.object(web.opener,'open') as opened:
            for url in ('http://example.org/file','https://user:pass@example.org/file'):
                with self.assertRaises(DownloadError):web.open(url)
            for header in ('Cookie','COOKIE2','authorization','Proxy-Authorization'):
                with self.assertRaises(DownloadError):web.open(URL,headers={header:'secret'})
            opened.assert_not_called()

    def test_probe_reads_at_most_256_kib(self):
        import io
        from email.message import Message
        from playhub.github_delivery import probe_source,MAX_PROBE
        class Response(io.BytesIO):
            url=URL;status=200
            headers=Message()
            def __init__(self):
                super().__init__(b'x'*(MAX_PROBE*2));self.received=0
            def read(self,size=-1):
                data=super().read(size);self.received+=len(data);return data
        response=Response()
        with patch('playhub.github_delivery.PublicWebClient.open',return_value=response) as opened:
            result=probe_source('test',URL,MAX_PROBE*10,threading.Event())
        self.assertTrue(result['ok']);self.assertEqual(response.received,MAX_PROBE)
        self.assertEqual(opened.call_args.kwargs['headers']['Range'],'bytes=0-262143')

    def test_probe_uses_redirect_guard_and_reports_failure(self):
        from urllib import request
        from playhub.github_delivery import probe_source,PublicWebClient,_HTTPSRedirect
        def open_redirect(web,url,headers=None,method='GET',timeout=25):
            self.assertTrue(any(isinstance(h,_HTTPSRedirect) for h in web.opener.handlers))
            _HTTPSRedirect().redirect_request(request.Request(url),None,302,'Found',{},'http://example.org/file')
        with patch.object(PublicWebClient,'open',autospec=True,side_effect=open_redirect):
            result=probe_source('test',URL,100,threading.Event())
        self.assertFalse(result['ok']);self.assertEqual(result['bytes'],0)

    def test_official_metadata_digest_is_preserved(self):
        import io,json
        from playhub.github_delivery import update_files,OFFICIAL_REPOSITORY
        package='PlayHub-0.3.2-alpha-win-x64.zip'
        url='https://github.com/'+OFFICIAL_REPOSITORY+'/releases/download/v0.3.2-alpha/'+package
        data=[{'tag_name':'v0.3.2-alpha','assets':[{'id':7,'name':package,'size':100,'state':'uploaded','browser_download_url':url,'digest':'sha256:'+'e'*64}]}]
        with patch('playhub.github_delivery.PublicWebClient.open',return_value=io.BytesIO(json.dumps(data).encode())) as opened:
            tag,_,entry,verified=update_files(mirror_ids=['tuna','gitee','ghproxy'])
        self.assertEqual(tag,'v0.3.2-alpha');self.assertTrue(verified);self.assertEqual(entry.sha256,'e'*64)
        self.assertEqual(opened.call_count,1);self.assertTrue(opened.call_args.args[0].startswith('https://api.github.com/'))

    def test_mirror_json_cannot_supply_official_digest(self):
        import io,json
        from playhub.github_delivery import update_files
        forged=json.dumps([{'tag_name':'v9.9.9-alpha','digest':'sha256:'+'f'*64}]).encode()
        with patch('playhub.github_delivery.PublicWebClient.open',side_effect=[DownloadError('offline'),io.BytesIO(forged)]) as opened:
            with self.assertRaises(DownloadError):update_files(mirror_ids=['ghproxy','ghproxy','tuna','gitee'])
        self.assertEqual(opened.call_count,2)
        self.assertNotIn('api.github.com',opened.call_args.args[0])

if __name__=='__main__':unittest.main(verbosity=2)
