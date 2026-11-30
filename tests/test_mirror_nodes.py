import io
import json
import socket
import threading
import unittest
from email.message import Message
from pathlib import Path
from unittest.mock import Mock, patch

from playhub.core import DownloadError, FileEntry
from playhub.github_delivery import MIRRORS, candidates, download_release, update_files
from playhub.mirror_nodes import (
    AKAMS_URL, MAX_PAGE, MAX_CHUNK, MAX_CHUNKS, MAX_NODES,
    SafeMirrorClient, _Scripts, _PinnedHTTPSConnection, approved_registry,
    import_akams_nodes, node_record, parse_nodes, public_addresses, valid_host,
)


URL = 'https://github.com/example/game/releases/download/v1/game.zip'
ENTRY = FileEntry('1', 'game.zip', 100, URL, sha256='a' * 64)
NODE = node_record('mirror.public.net')


class Response(io.BytesIO):
    def __init__(self, content=b'', status=200, headers=None):
        super().__init__(content)
        self.status = status
        self.headers = Message()
        for key, value in (headers or {}).items():
            self.headers[key] = value

    def getheader(self, key, default=None):
        return self.headers.get(key, default)


class MirrorNodeTests(unittest.TestCase):
    def test_strict_ascii_hosts(self):
        self.assertTrue(valid_host('mirror.public.net'))
        self.assertTrue(valid_host('GHFAST.TOP'))
        for value in (None, '', 'github.com', 'GITHUB.COM', 'localhost', 'host.localhost',
                      '127.0.0.1', '2130706433', '[::1]', '0x7f000001', 'abc.123',
                      'user@host.com', 'host.com:443', 'host.com/a', 'host.com?x=1',
                      'host.com#x', 'host.com.', 'host..com', '-host.com', 'a_b.com',
                      '域名.com', 'host.local', 'host.internal', 'host.test',
                      'host.com\n', ' host.com', 'host.com\\x'):
            with self.subTest(value=value):
                self.assertFalse(valid_host(value))

    def test_parse_pairs_without_executing_javascript(self):
        text = '''const ignored={value:"github.com",label:"原站"}; const nodes=[
        {label:"线路一",value:"MIRROR.PUBLIC.NET"},{value:"mirror.two.net",label:"线路二"},
        {label:"重复",value:"mirror.public.net"},{label:"私网",value:"127.0.0.1"},
        {label:"路径",value:"mirror.two.net/path"},{label:"认证",value:"x@mirror.net"},
        {label:"unicode",value:"中文.com"},{label:"",value:"empty.public.net"}];'''
        self.assertEqual(parse_nodes(text), [
            {'name': '线路一', 'host': 'mirror.public.net'},
            {'name': '线路二', 'host': 'mirror.two.net'},
        ])
        self.assertEqual(parse_nodes("[{label:'单引号',value:'mirror.public.net'}]")[0]['name'], '单引号')

    def test_parser_unique_limit(self):
        text = '[' + ','.join(json.dumps({'label': str(i), 'value': f'node{i}.public.net'}) for i in range(100)) + ']'
        self.assertEqual(len(parse_nodes(text)), MAX_NODES)

    def test_script_sources_are_same_host_and_bounded(self):
        parser = _Scripts()
        parser.feed('''<a href="/_next/static/chunks/linked.js">非脚本</a>
        <script src="https://evil.net/_next/static/chunks/external.js"></script>
        <script src="https://github.akams.cn.evil.net/_next/static/chunks/wrong.js"></script>
        <script src="https://x@github.akams.cn/_next/static/chunks/auth.js"></script>
        <script src="/_next/static/chunks/../bad.js"></script>
        <script src="/api/nodes"></script><script src="/_next/static/chunks/query.js?token=x"></script>''')
        for i in range(20):
            parser.feed(f'<script src="/_next/static/chunks/{i}.js"></script>')
        self.assertEqual(len(parser.urls), MAX_CHUNKS)
        self.assertTrue(all(url.startswith(AKAMS_URL + '_next/static/chunks/') for url in parser.urls))
        self.assertFalse(any('/api/' in url or 'evil' in url for url in parser.urls))

    def test_import_only_fixed_page_and_same_site_scripts(self):
        page = b'<script src="/_next/static/chunks/main.js"></script><script src="https://evil.net/a.js"></script>'
        chunk = b'x=[{label:"one",value:"mirror.public.net"}]'
        calls = []
        def opened(url, **kwargs):
            calls.append((url, kwargs))
            return Response(page if url == AKAMS_URL else chunk)
        with patch('playhub.mirror_nodes.SafeMirrorClient.open', side_effect=opened):
            nodes = import_akams_nodes()
        self.assertEqual(nodes, [{'name': 'one', 'host': 'mirror.public.net'}])
        self.assertEqual([url for url, _ in calls], [AKAMS_URL, AKAMS_URL + '_next/static/chunks/main.js'])
        self.assertTrue(all(options == {'timeout': 8, 'same_host': 'github.akams.cn'} for _, options in calls))

    def test_import_bounded_page_and_chunks(self):
        with patch('playhub.mirror_nodes.SafeMirrorClient.open', return_value=Response(b'x' * (MAX_PAGE + 1))):
            with self.assertRaises(DownloadError):
                import_akams_nodes()
        page = b'<script src="/_next/static/chunks/main.js"></script>'
        with patch('playhub.mirror_nodes.SafeMirrorClient.open', side_effect=[Response(page), Response(b'x' * (MAX_CHUNK + 1))]):
            with self.assertRaises(DownloadError):
                import_akams_nodes()
        with patch('playhub.mirror_nodes.SafeMirrorClient.open', return_value=Response(b'', headers={'Content-Length': str(MAX_PAGE + 1)})):
            with self.assertRaises(DownloadError):
                import_akams_nodes()

    def test_registry_is_canonical_and_cannot_override_static(self):
        invalid = [
            {**NODE, 'id': 'ghproxy'}, {**NODE, 'prefix': 'http://mirror.public.net/'},
            {**NODE, 'prefix': 'https://mirror.public.net/path/'},
            {**NODE, 'prefix': 'https://user:pass@mirror.public.net/'},
            {**NODE, 'prefix': 'https://mirror.public.net:443/'},
            {**NODE, 'prefix': 'https://mirror.public.net/?token=x'},
            {**NODE, 'prefix': 'https://127.0.0.1/'}, {**NODE, 'source': 'other'},
        ]
        self.assertEqual(approved_registry(invalid), {})
        self.assertEqual(approved_registry([{**NODE, 'name': '伪造官方名称'}]), {NODE['id']: ('Akams · mirror.public.net', NODE['prefix'])})
        self.assertEqual(approved_registry(None), {})

    def test_custom_ids_require_per_call_approval_and_hash(self):
        original = dict(MIRRORS)
        options = candidates(ENTRY, 'mirror', [NODE['id']], extra_mirrors=[NODE])
        self.assertEqual(options[0][1], NODE['prefix'] + URL)
        self.assertEqual(candidates(ENTRY, 'mirror', [NODE['id']]), [('GitHub 源站', URL)])
        self.assertEqual(candidates(FileEntry('1', 'game.zip', 100, URL), 'mirror', [NODE['id']], extra_mirrors=[NODE]), [('GitHub 源站', URL)])
        self.assertEqual(MIRRORS, original)

    def test_download_forwards_private_registry(self):
        with patch('playhub.github_delivery.download_file', return_value={'bytes': 100}) as downloaded:
            result = download_release(ENTRY, Path('.'), threading.Event(), mode='mirror', mirror_ids=[NODE['id']], extra_mirrors=[NODE])
        self.assertTrue(result['mirror_used'])
        self.assertEqual(downloaded.call_args.args[0].url, NODE['prefix'] + URL)
        from playhub.github_delivery import PublicWebClient
        self.assertIsInstance(downloaded.call_args.args[-1], PublicWebClient)
        self.assertTrue(downloaded.call_args.args[-1].public_dns)

    def test_metadata_never_uses_custom_node(self):
        with patch('playhub.github_delivery.PublicWebClient.open', side_effect=DownloadError('offline')) as opened:
            with self.assertRaises(DownloadError):
                update_files(mirror_ids=[NODE['id']])
        self.assertEqual(opened.call_count, 1)
        self.assertTrue(opened.call_args.args[0].startswith('https://api.github.com/'))

    def test_dns_rejects_private_loopback_and_mixed_answers(self):
        for addresses in (['127.0.0.1'], ['10.0.0.1'], ['169.254.169.254'], ['::1'], ['fc00::1'], ['8.8.8.8', '192.168.1.1']):
            infos = [(socket.AF_INET, socket.SOCK_STREAM, 6, '', (address, 443)) for address in addresses]
            with self.subTest(addresses=addresses), patch('playhub.mirror_nodes.socket.getaddrinfo', return_value=infos):
                with self.assertRaises(DownloadError):
                    public_addresses('mirror.public.net')
        with patch('playhub.mirror_nodes.socket.getaddrinfo', return_value=[(socket.AF_INET, socket.SOCK_STREAM, 6, '', ('8.8.8.8', 443))]):
            self.assertEqual(public_addresses('mirror.public.net'), ['8.8.8.8'])

    def test_tls_uses_approved_ip_and_original_hostname(self):
        context = Mock()
        connection = _PinnedHTTPSConnection('mirror.public.net', context=context)
        with patch('playhub.mirror_nodes.public_addresses', return_value=['8.8.8.8']), patch('playhub.mirror_nodes.socket.create_connection') as opened:
            connection.connect()
        self.assertEqual(opened.call_args.args[0], ('8.8.8.8', 443))
        self.assertEqual(context.wrap_socket.call_args.kwargs['server_hostname'], 'mirror.public.net')

    def test_redirect_never_forwards_credentials(self):
        first, second = Mock(), Mock()
        first.getresponse.return_value = Response(status=302, headers={'Location': 'https://other.public.net/file'})
        second.getresponse.return_value = Response(b'ok')
        with patch('playhub.mirror_nodes._PinnedHTTPSConnection', side_effect=[first, second]):
            with SafeMirrorClient().open(NODE['prefix'], headers={'Authorization': 'secret', 'Cookie': 'token', 'Proxy-Authorization': 'secret', 'Referer': 'private', 'Range': 'bytes=0-1'}) as result:
                self.assertEqual(result.read(), b'ok')
        for connection in (first, second):
            headers = {key.lower(): value for key, value in connection.request.call_args.kwargs['headers'].items()}
            self.assertFalse(set(headers) & {'authorization', 'cookie', 'proxy-authorization', 'referer'})
            self.assertEqual(headers['range'], 'bytes=0-1')

    def test_redirect_rejects_downgrade_ip_credentials_and_cross_site_discovery(self):
        for target in ('http://other.public.net/file', 'https://127.0.0.1/file', 'https://user:secret@other.public.net/file'):
            first = Mock()
            first.getresponse.return_value = Response(status=302, headers={'Location': target})
            with self.subTest(target=target), patch('playhub.mirror_nodes._PinnedHTTPSConnection', return_value=first) as connection:
                with self.assertRaises(DownloadError):
                    SafeMirrorClient().open(NODE['prefix'])
                self.assertEqual(connection.call_count, 1)
        first = Mock()
        first.getresponse.return_value = Response(status=302, headers={'Location': 'https://other.public.net/chunk.js'})
        with patch('playhub.mirror_nodes._PinnedHTTPSConnection', return_value=first) as connection:
            with self.assertRaises(DownloadError):
                SafeMirrorClient().open(AKAMS_URL, same_host='github.akams.cn')
            self.assertEqual(connection.call_count, 1)


if __name__ == '__main__':
    unittest.main()
